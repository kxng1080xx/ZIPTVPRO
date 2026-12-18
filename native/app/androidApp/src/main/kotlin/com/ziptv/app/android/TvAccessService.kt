package com.ziptv.app.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Ongoing "ZIPTV is on your TV" notification while a TV browser (the /tv page) or a cast
 * receiver is using this phone's LAN server. Being a foreground service keeps the app (and Wi-Fi)
 * awake with the phone locked or in another app; it stops itself after [IDLE_LIMIT] of silence.
 */
class TvAccessService : Service() {
    companion object {
        @Volatile var lan: com.ziptv.core.LanServer? = null
        @Volatile private var running = false
        private const val CHANNEL = "tv_access"
        private const val ID = 9924
        private const val STOP = "com.ziptv.app.TV_ACCESS_STOP"
        private const val IDLE_LIMIT = 900uL // 15 min

        /** Shows the notification if a TV asked for anything in the last [withinSecs]. Call while the app is visible. */
        /** [force]: send it again even if running, which re-posts the notification. */
        fun startIfTvActive(ctx: Context, withinSecs: ULong = 60uL, force: Boolean = false) {
            val l = lan ?: return
            if ((running && !force) || l.port().toInt() == 0 || l.idleSecs() > withinSecs) return
            val i = Intent(ctx, TvAccessService::class.java)
            runCatching { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) }
        }
    }

    private var wifi: WifiManager.WifiLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val idleCheck = object : Runnable {
        override fun run() {
            if ((lan?.idleSecs() ?: ULong.MAX_VALUE) > IDLE_LIMIT) stopSelf() else handler.postDelayed(this, 60_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "TV access", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Shown while your TV is using ZIPTV from this phone" })
        }
        wifi = runCatching {
            @Suppress("DEPRECATION")
            (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ziptv:tv").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            // ponytail: Stop lets Android pause the app in the background again; the server itself stays
            // up for casting, so using the TV page while the app is open brings the notification back.
            stopSelf()
            return START_NOT_STICKY
        }
        val pi = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), pi)
        val stop = PendingIntent.getService(this, 2, Intent(this, TvAccessService::class.java).setAction(STOP), pi)
        val url = lan?.tvUrl()
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        val n = b.setContentTitle("ZIPTV is on your TV")
            .setContentText(if (url != null) "TV browser: $url" else "Your TV is using this phone")
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(@Suppress("DEPRECATION") Notification.Action.Builder(0, "Stop", stop).build()) // int-icon form: API 20 (Fire OS 5)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(ID, n)
        running = true
        handler.removeCallbacks(idleCheck)
        handler.postDelayed(idleCheck, 60_000)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(idleCheck)
        wifi?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
