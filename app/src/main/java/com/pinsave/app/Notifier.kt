package com.pinsave.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

object Notifier {
    const val CHANNEL = "downloads"
    const val ID = 1001

    fun build(ctx: Context, title: String, text: String, progress: Int?, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setContentText(text)
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(ongoing).setAutoCancel(!ongoing)
        if (progress != null) b.setProgress(100, progress, false)
        return b.build()
    }

    fun start(ctx: Context) {
        runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, KeepAliveService::class.java)) }
    }

    fun stop(ctx: Context) { ctx.stopService(Intent(ctx, KeepAliveService::class.java)) }

    @SuppressLint("MissingPermission")
    fun update(ctx: Context, title: String, text: String, progress: Int?) {
        runCatching { NotificationManagerCompat.from(ctx).notify(ID, build(ctx, title, text, progress, true)) }
    }

    @SuppressLint("MissingPermission")
    fun done(ctx: Context, title: String, text: String) {
        runCatching { NotificationManagerCompat.from(ctx).notify(ID + 1, build(ctx, title, text, null, false)) }
    }
}

/** Keeps the process alive (with a notification) while a download is running in the background. */
class KeepAliveService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = Notifier.build(this, "Pinsave", "Downloading…", null, true)
        runCatching {
            ServiceCompat.startForeground(this, Notifier.ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
        return START_NOT_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
