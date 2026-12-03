package com.example.tunnel

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

class OverlayService : Service() {

    companion object {
        private const val CHANNEL = "overlay"
        private const val NOTIF = 2001
        @Volatile
        var active = false
            private set
    }

    private lateinit var wm: WindowManager
    private var bubble: TextView? = null
    private var params: WindowManager.LayoutParams? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            val on = i?.getBooleanExtra("running", false) ?: false
            paint(on)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Burbuja", NotificationManager.IMPORTANCE_MIN)
            )
        }
        registerReceiver(
            receiver, IntentFilter(TunService.ACTION_STATS), Context.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notif = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Burbuja activa")
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(
            this, NOTIF, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )

        if (bubble == null) showBubble()
        active = true
        return START_STICKY
    }

    private fun showBubble() {
        val v = TextView(this).apply {
            text = "T"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 16f
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_bubble)
            paint(TunService.running)
        }

        val p = WindowManager.LayoutParams(
            130, 130,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 300
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = p.x
                    startY = p.y
                    touchX = e.rawX
                    touchY = e.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - touchX).toInt()
                    val dy = (e.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > 12 || kotlin.math.abs(dy) > 12) moved = true
                    p.x = startX + dx
                    p.y = startY + dy
                    try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        startService(
                            Intent(this, TunService::class.java).setAction(TunService.ACTION_TOGGLE)
                        )
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(v, p)
            bubble = v
            params = p
        } catch (_: Exception) {
        }
    }

    private fun paint(on: Boolean) {
        bubble?.setBackgroundResource(if (on) R.drawable.bg_bubble_on else R.drawable.bg_bubble)
    }

    override fun onDestroy() {
        active = false
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null
        super.onDestroy()
    }
}
