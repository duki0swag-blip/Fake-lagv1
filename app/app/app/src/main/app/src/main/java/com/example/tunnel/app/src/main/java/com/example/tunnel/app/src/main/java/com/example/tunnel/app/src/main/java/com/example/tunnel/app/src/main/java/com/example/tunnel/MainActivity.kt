package com.example.tunnel

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var logView: TextView
    private lateinit var hostEt: EditText
    private lateinit var portEt: EditText
    private lateinit var routesEt: EditText
    private lateinit var delaySeek: SeekBar
    private lateinit var jitterSeek: SeekBar
    private lateinit var lossSeek: SeekBar
    private lateinit var mtuSeek: SeekBar
    private lateinit var delayLabel: TextView
    private lateinit var jitterLabel: TextView
    private lateinit var lossLabel: TextView
    private lateinit var mtuLabel: TextView
    private lateinit var modeGroup: RadioGroup
    private lateinit var switchOn: Switch
    private lateinit var bubbleBtn: Button

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val vpnPermission = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) launchTunnel()
        else toast("Permiso de VPN denegado")
    }

    private val overlayPermission = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) toggleBubble()
        else toast("Sin permiso de superposicion")
    }

    private val notifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                TunService.ACTION_STATE -> {
                    val msg = i.getStringExtra("msg") ?: ""
                    status.text = msg
                    appendLog(msg)
                }
                TunService.ACTION_STATS -> {
                    val tx = i.getLongExtra("tx", 0)
                    val rx = i.getLongExtra("rx", 0)
                    val drop = i.getLongExtra("drop", 0)
                    val on = i.getBooleanExtra("running", false)
                    switchOn.isChecked = on
                    if (on) status.text = "Activo | env $tx/s | rec $rx/s | perdidos $drop/s"
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        status = findViewById(R.id.status)
        logView = findViewById(R.id.log)
        hostEt = findViewById(R.id.host)
        portEt = findViewById(R.id.port)
        routesEt = findViewById(R.id.routes)
        delaySeek = findViewById(R.id.delay)
        jitterSeek = findViewById(R.id.jitter)
        lossSeek = findViewById(R.id.loss)
        mtuSeek = findViewById(R.id.mtu)
        delayLabel = findViewById(R.id.delayLabel)
        jitterLabel = findViewById(R.id.jitterLabel)
        lossLabel = findViewById(R.id.lossLabel)
        mtuLabel = findViewById(R.id.mtuLabel)
        modeGroup = findViewById(R.id.modeGroup)
        switchOn = findViewById(R.id.switchOn)
        bubbleBtn = findViewById(R.id.bubbleBtn)

        bindValues()

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        registerReceiver(receiver, IntentFilter().apply {
            addAction(TunService.ACTION_STATE)
            addAction(TunService.ACTION_STATS)
        }, Context.RECEIVER_NOT_EXPORTED)

        switchOn.setOnCheckedChangeListener { _, checked ->
            if (checked) requestStart() else stopTunnel()
        }

        bubbleBtn.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                overlayPermission.launch(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                )
            } else {
                toggleBubble()
            }
        }

        findViewById<Button>(R.id.saveBtn).setOnClickListener {
            saveAll()
            toast("Guardado")
        }

        findViewById<Button>(R.id.pingBtn).setOnClickListener { measurePing() }

        status.text = if (TunService.running) "Activo" else "Apagado"
        switchOn.isChecked = TunService.running
    }

    private fun bindValues() {
        hostEt.setText(prefs.host)
        portEt.setText(prefs.port.toString())
        routesEt.setText(prefs.routes)
        delaySeek.max = 1950
        delaySeek.progress = (prefs.delayMs - 50).coerceIn(0, 1950)
        jitterSeek.max = 500
        jitterSeek.progress = prefs.jitterMs
        lossSeek.max = 50
        lossSeek.progress = prefs.lossPct
        mtuSeek.max = 300
        mtuSeek.progress = prefs.mtu - 1200

        modeGroup.check(
            when (prefs.mode) {
                0 -> R.id.modeNormal
                2 -> R.id.modeJitter
                else -> R.id.modeLag
            }
        )

        delayLabel.text = "Latencia: ${prefs.delayMs} ms"
        jitterLabel.text = "Jitter: ${prefs.jitterMs} ms"
        lossLabel.text = "Perdida: ${prefs.lossPct} %"
        mtuLabel.text = "MTU: ${prefs.mtu}"

        delaySeek.setOnSeekBarChangeListener(simple { p ->
            delayLabel.text = "Latencia: ${p + 50} ms"
            prefs.delayMs = p + 50
            notifyUpdate()
        })
        jitterSeek.setOnSeekBarChangeListener(simple { p ->
            jitterLabel.text = "Jitter: $p ms"
            prefs.jitterMs = p
            notifyUpdate()
        })
        lossSeek.setOnSeekBarChangeListener(simple { p ->
            lossLabel.text = "Perdida: $p %"
            prefs.lossPct = p
            notifyUpdate()
        })
        mtuSeek.setOnSeekBarChangeListener(simple { p ->
            mtuLabel.text = "MTU: ${p + 1200}"
            prefs.mtu = p + 1200
            notifyUpdate()
        })
        modeGroup.setOnCheckedChangeListener { _, id ->
            prefs.mode = when (id) {
                R.id.modeNormal -> 0
                R.id.modeJitter -> 2
                else -> 1
            }
            notifyUpdate()
        }
    }

    private fun simple(block: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
            if (fromUser) block(p)
        }
        override fun onStartTrackingTouch(sb: SeekBar?) {}
        override fun onStopTrackingTouch(sb: SeekBar?) {}
    }

    private fun saveAll() {
        prefs.host = hostEt.text.toString().trim()
        prefs.port = portEt.text.toString().toIntOrNull() ?: 51820
        prefs.routes = routesEt.text.toString()
        prefs.discreet = findViewById<Switch>(R.id.discreet).isChecked
        notifyUpdate()
    }

    private fun notifyUpdate() {
        if (TunService.running) {
            startService(Intent(this, TunService::class.java).setAction(TunService.ACTION_UPDATE))
        }
    }

    private fun requestStart() {
        saveAll()
        if (prefs.host.isEmpty()) {
            toast("Escribe el host del relay")
            switchOn.isChecked = false
            return
        }
        val prepare = VpnService.prepare(this)
        if (prepare != null) vpnPermission.launch(prepare) else launchTunnel()
    }

    private fun launchTunnel() {
        ContextCompat.startForegroundService(
            this, Intent(this, TunService::class.java).setAction(TunService.ACTION_START)
        )
        appendLog("Iniciando tunel")
    }

    private fun stopTunnel() {
        startService(Intent(this, TunService::class.java).setAction(TunService.ACTION_STOP))
        appendLog("Deteniendo tunel")
    }

    private fun toggleBubble() {
        if (OverlayService.active) {
            stopService(Intent(this, OverlayService::class.java))
            bubbleBtn.text = "Mostrar burbuja"
        } else {
            ContextCompat.startForegroundService(this, Intent(this, OverlayService::class.java))
            bubbleBtn.text = "Ocultar burbuja"
        }
    }

    private fun measurePing() {
        val host = prefs.host.ifEmpty { "1.1.1.1" }
        val port = if (prefs.host.ifEmpty { "" }.isEmpty()) 53 else prefs.port
        scope.launch {
            val ms = withContext(Dispatchers.IO) {
                try {
                    val s = Socket()
                    val t0 = System.nanoTime()
                    s.connect(InetSocketAddress(host, port), 3000)
                    s.close()
                    (System.nanoTime() - t0) / 1_000_000
                } catch (e: Exception) {
                    -1L
                }
            }
            runOnUiThread {
                appendLog(if (ms >= 0) "Ping $host: $ms ms" else "Ping fallido")
            }
        }
    }

    private fun appendLog(line: String) {
        val old = logView.text.toString().lines().take(12)
        logView.text = (listOf(line) + old).joinToString("\n")
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        scope.cancel()
        super.onDestroy()
    }
}
