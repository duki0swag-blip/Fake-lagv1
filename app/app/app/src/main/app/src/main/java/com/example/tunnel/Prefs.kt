package com.example.tunnel

import android.content.Context
import android.content.SharedPreferences

class Prefs(ctx: Context) {

    private val sp: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("tunnel", Context.MODE_PRIVATE)

    var host: String
        get() = sp.getString("host", "") ?: ""
        set(v) = sp.edit().putString("host", v).apply()

    var port: Int
        get() = sp.getInt("port", 51820)
        set(v) = sp.edit().putInt("port", v).apply()

    // 0 = normal, 1 = lag fijo, 2 = jitter
    var mode: Int
        get() = sp.getInt("mode", 1)
        set(v) = sp.edit().putInt("mode", v).apply()

    var delayMs: Int
        get() = sp.getInt("delay", 300)
        set(v) = sp.edit().putInt("delay", v).apply()

    var jitterMs: Int
        get() = sp.getInt("jitter", 60)
        set(v) = sp.edit().putInt("jitter", v).apply()

    var lossPct: Int
        get() = sp.getInt("loss", 0)
        set(v) = sp.edit().putInt("loss", v).apply()

    var mtu: Int
        get() = sp.getInt("mtu", 1400)
        set(v) = sp.edit().putInt("mtu", v).apply()

    var discreet: Boolean
        get() = sp.getBoolean("discreet", false)
        set(v) = sp.edit().putBoolean("discreet", v).apply()

    var overlayOn: Boolean
        get() = sp.getBoolean("overlay", false)
        set(v) = sp.edit().putBoolean("overlay", v).apply()

    var routes: String
        get() = sp.getString("routes", DEFAULT_ROUTES) ?: DEFAULT_ROUTES
        set(v) = sp.edit().putString("routes", v).apply()

    fun routeList(): List<String> =
        routes.split('\n', ',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    companion object {
        const val DEFAULT_ROUTES = "0.0.0.0/0"
    }
}
