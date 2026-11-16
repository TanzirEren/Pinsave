package com.pinsave.app.data

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** Reads screen, RAM and network to suggest the best quality for this phone. */
data class DeviceProfile(val w: Int, val h: Int, val ramMb: Long, val network: String, val metered: Boolean) {
    private val shortSide get() = minOf(w, h)

    fun target(): Int {
        var t = shortSide
        if (ramMb < 3000) t = minOf(t, 720)
        if (metered) t = minOf(t, 720)
        return t
    }

    fun suggest(opts: List<MediaOption>): MediaOption? {
        val v = opts.filter { !it.isImage }
        if (v.isEmpty()) return opts.firstOrNull()
        val t = target()
        return v.filter { it.quality <= t }.maxByOrNull { it.quality } ?: v.minByOrNull { it.quality }
    }

    val summary: String get() = "${w}×${h} · ${String.format("%.1f", ramMb / 1024.0)} GB RAM · $network"

    companion object {
        fun read(ctx: Context): DeviceProfile {
            val dm = ctx.resources.displayMetrics
            val am = ctx.getSystemService(ActivityManager::class.java)
            val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            val net = when {
                caps == null -> "Offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
                else -> "Network"
            }
            return DeviceProfile(dm.widthPixels, dm.heightPixels, mi.totalMem / 1048576L, net, cm.isActiveNetworkMetered)
        }
    }
}
