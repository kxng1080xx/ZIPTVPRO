package com.ziptv.app.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Keeps the app running while a download is, with its progress in the notification. The work itself is [com.ziptv.app.Downloads]. */
class DownloadService : Service() {
    companion object {
        private const val CHANNEL = "downloads"
        private const val ID = 9925
        @Volatile private var service: DownloadService? = null
        @Volatile private var title: String? = null
        @Volatile private var progress = 0f

        /** null = nothing downloading any more. */
        fun show(ctx: Context, title: String?, progress: Float) {
            this.title = title; this.progress = progress
            val s = service
            when {
                title == null -> s?.stopSelf()
                s != null -> (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, s.notification())
                // Refused while the app is in the background (Android 12+): the download runs on as long as the app does.
                else -> Intent(ctx, DownloadService::class.java).let { i ->
                    runCatching { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) }
                }
            }
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return b.setContentTitle(title ?: "Downloading").setSmallIcon(android.R.drawable.stat_sys_download)
            .setProgress(100, (progress * 100).toInt(), progress <= 0f)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).setCategory(Notification.CATEGORY_PROGRESS).build()
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always, even if the download ended meanwhile: a service started as foreground must become one.
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, notification())
        service = this
        if (title == null) stopSelf()
        return START_NOT_STICKY
    }

    /** Android 15+: six hours a day of this, then the service has to end. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() { service = null; super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
