package com.example.tunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.DelayQueue
import java.util.concurrent.Delayed
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

class TunService : VpnService() {

    companion object {
        const val ACTION_START = "com.example.tunnel.START"
        const val ACTION_STOP = "com.example.tunnel.STOP"
        const val ACTION_TOGGLE = "com.example.tunnel.TOGGLE"
        const val ACTION_UPDATE = "com.example.tunnel.UPDATE"
        const val ACTION_STATE = "com.example.tunnel.STATE"
        const val ACTION_STATS = "com.example.tunnel.STATS"

        const val CHANNEL_ID = "tunnel"
        const val NOTIF_ID = 1001
        const val CLIENT_IP = "10.0.0.2"

        @Volatile
        var running = false
            private set
    }

    private var tun: ParcelFileDescriptor? = null
    private var socket: DatagramSocket? = null
    private var job: Job? = null
    private var scope: CoroutineScope? = null

    private val queue = DelayQueue<DelayedPacket>()
    private val tx = AtomicLong()
    private val rx = AtomicLong()
    private val dropped = AtomicLong()

    private lateinit var prefs: Prefs
    private var mode = 1
    private var baseDelay = 0
    private var jitter = 0
    private var loss = 0
    private var mtu = 1400

    private class DelayedPacket(
        val data: ByteArray,
        private val dueAt: Long
    ) : Delayed {
        override fun getDelay(unit: TimeUnit): Long =
            unit.convert(dueAt - System.currentTimeMillis(), TimeUnit.MILLISECONDS)

        override fun compareTo(other: Delayed): Int =
            getDelay(TimeUnit.MILLISECONDS).compareTo(other.getDelay(TimeUnit.MILLISECONDS))
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopTunnel()
            ACTION_TOGGLE -> if (running) stopTunnel() else startTunnel()
            ACTION_UPDATE -> loadConfig()
            else -> if (!running) startTunnel()
        }
        return START_STICKY
    }

    override fun onRevoke() {
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(CHANNEL_ID, "Tunel", NotificationManager.IMPORTANCE_LOW)
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggle = PendingIntent.getService(
            this, 1, Intent(this, TunService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Tunel")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, "Encender / apagar", toggle)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun loadConfig() {
        mode = prefs.mode
        baseDelay = prefs.delayMs
        jitter = prefs.jitterMs
        loss = prefs.lossPct
        mtu = prefs.mtu.coerceIn(1200, 1500)
    }

    private fun startTunnel() {
        if (running) return
        loadConfig()

        val host = prefs.host.trim()
        val port = prefs.port
        if (host.isEmpty()) {
            broadcastState("Falta el host del relay")
            return
        }

        ServiceCompat.startForeground(
            this, NOTIF_ID, notification("Conectando a $host:$port"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )

        try {
            val builder = Builder()
            builder.setSession("Tunel")
            builder.addAddress(CLIENT_IP, 32)
            if (!prefs.discreet) builder.addDnsServer("1.1.1.1")
            builder.setMtu(mtu)
            builder.setBlocking(true)

            val routes = prefs.routeList()
            if (routes.isEmpty()) {
                builder.addRoute("0.0.0.0", 0)
            } else {
                for (r in routes) {
                    val parts = r.split('/')
                    val addr = parts[0]
                    val prefix = parts.getOrNull(1)?.toIntOrNull() ?: 32
                    builder.addRoute(addr, prefix)
                }
            }

            val pfd = builder.establish() ?: throw IllegalStateException("VPN no autorizada")
            tun = pfd

            val sock = DatagramSocket()
            protect(sock)
            sock.connect(InetSocketAddress(host, port))
            socket = sock

            val input = FileInputStream(pfd.fileDescriptor)
            val output = FileOutputStream(pfd.fileDescriptor)

            running = true
            val s = CoroutineScope(Dispatchers.IO + SupervisorJob())
            scope = s

            job = s.launch {
                launch { readLoop(input) }
                launch { writeLoop() }
                launch { receiveLoop(output) }
                launch { statsLoop() }
            }

            broadcastState("Encendido")
            updateNotification("Activo, latencia ${baseDelay} ms")
        } catch (e: Exception) {
            cleanup()
            broadcastState("Error: ${e.message}")
        }
    }

    private fun stopTunnel() {
        if (!running && tun == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        running = false
        cleanup()
        broadcastState("Apagado")
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanup() {
        try { job?.cancel() } catch (_: Exception) {}
        try { scope?.cancel() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        try { tun?.close() } catch (_: Exception) {}
        socket = null
        tun = null
        queue.clear()
        running = false
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, notification(text))
    }

    private fun broadcastState(msg: String) {
        sendBroadcast(
            Intent(ACTION_STATE).setPackage(packageName).putExtra("msg", msg)
        )
    }

    private suspend fun statsLoop() {
        while (running) {
            delay(1000)
            sendBroadcast(
                Intent(ACTION_STATS)
                    .setPackage(packageName)
                    .putExtra("tx", tx.getAndSet(0))
                    .putExtra("rx", rx.getAndSet(0))
                    .putExtra("drop", dropped.getAndSet(0))
                    .putExtra("running", running)
            )
        }
    }

    private suspend fun readLoop(input: FileInputStream) = withContext(Dispatchers.IO) {
        val buf = ByteArray(32767)
        while (running) {
            val n = try {
                input.read(buf)
            } catch (e: Exception) {
                break
            }
            if (n < 20) continue

            val pkt = buf.copyOf(n)
            // Solo IPv4
            if ((pkt[0].toInt() shr 4) != 4) continue

            // Clamp MSS en SYN de TCP
            if (pkt[9].toInt() == 6) clampMss(pkt, mtu - 40)

            if (loss > 0 && Random.nextInt(100) < loss) {
                dropped.incrementAndGet()
                continue
            }

            val extra = when (mode) {
                0 -> 0L
                1 -> baseDelay.toLong()
                else -> {
                    val j = if (jitter > 0) Random.nextInt(-jitter, jitter + 1) else 0
                    (baseDelay + j).coerceAtLeast(0).toLong()
                }
            }

            queue.put(DelayedPacket(pkt, System.currentTimeMillis() + extra))
            tx.incrementAndGet()
        }
    }

    private suspend fun writeLoop() = withContext(Dispatchers.IO) {
        val sock = socket ?: return@withContext
        while (running) {
            val p = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
            try {
                sock.send(DatagramPacket(p.data, p.data.size))
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun receiveLoop(output: FileOutputStream) = withContext(Dispatchers.IO) {
        val sock = socket ?: return@withContext
        val buf = ByteArray(32767)
        while (running) {
            val dp = DatagramPacket(buf, buf.size)
            try {
                sock.receive(dp)
            } catch (e: Exception) {
                break
            }
            if (dp.length <= 0) continue
            try {
                output.write(buf, 0, dp.length)
            } catch (_: Exception) {
            }
            rx.incrementAndGet()
        }
    }

    /**
     * Reescribe la opcion MSS de un SYN y recalcula el checksum TCP
     * para que el remoto no envie paquetes mayores que nuestro MTU.
     */
    private fun clampMss(p: ByteArray, mss: Int) {
        val ihl = (p[0].toInt() and 0x0F) * 4
        if (p.size < ihl + 20) return
        val flags = p[ihl + 13].toInt() and 0xFF
        if (flags and 0x02 == 0) return

        val dataOffset = ((p[ihl + 12].toInt() and 0xF0) shr 4) * 4
        var i = ihl + 20
        val end = ihl + dataOffset
        while (i < end && i + 1 < p.size) {
            val kind = p[i].toInt() and 0xFF
            if (kind == 0) return
            if (kind == 1) { i++; continue }
            val olen = p[i + 1].toInt() and 0xFF
            if (kind == 2 && olen == 4 && i + 3 < p.size) {
                p[i + 2] = ((mss shr 8) and 0xFF).toByte()
                p[i + 3] = (mss and 0xFF).toByte()
                fixTcpChecksum(p, ihl)
                return
            }
            if (olen <= 0) return
            i += olen
        }
    }

    private fun fixTcpChecksum(p: ByteArray, ihl: Int) {
        val tcpLen = p.size - ihl
        p[ihl + 16] = 0
        p[ihl + 17] = 0

        var sum = 0
        var i = 12
        while (i < 20) {
            sum += ((p[i].toInt() and 0xFF) shl 8) or (p[i + 1].toInt() and 0xFF)
            i += 2
        }
        sum += 6
        sum += tcpLen

        i = ihl
        while (i + 1 < p.size) {
            sum += ((p[i].toInt() and 0xFF) shl 8) or (p[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < p.size) sum += (p[i].toInt() and 0xFF) shl 8

        while (sum shr 16 != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        val c = sum.inv() and 0xFFFF
        p[ihl + 16] = ((c shr 8) and 0xFF).toByte()
        p[ihl + 17] = (c and 0xFF).toByte()
    }
}
