package com.iptv.player.zero;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;

/**
 * Ongoing "ZIPTV is on your TV" notification while TvServerPlugin's web server runs.
 * Keeps the process and Wi-Fi alive with the phone locked; Stop shuts the server down.
 */
public class TvServerService extends Service {
    private static final String CHANNEL_ID = "tv_server_channel";
    private static final int NOTIFICATION_ID = 9924;
    static final String ACTION_STOP = "com.iptv.player.zero.TV_SERVER_STOP";

    private WifiManager.WifiLock wifiLock;

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "TV web server", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shown while your TV's browser can open ZIPTV from this phone");
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ziptv:tvserver");
            wifiLock.acquire();
        } catch (Exception e) {
            wifiLock = null;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            TvServerPlugin.stopFromNotification(); // closes the server and tells the UI
            stopSelf();
            return START_NOT_STICKY;
        }
        String url = intent != null ? intent.getStringExtra("url") : null;

        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPI = PendingIntent.getActivity(this, 1, open, piFlags);
        PendingIntent stopPI = PendingIntent.getService(this, 2, new Intent(this, TvServerService.class).setAction(ACTION_STOP), piFlags);

        Notification n = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("ZIPTV is on your TV")
                .setContentText(url != null && !url.isEmpty() ? "TV browser: " + url : "TV web server is running")
                .setSmallIcon(android.R.drawable.ic_menu_upload)
                .setContentIntent(openPI)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPI)
                .build();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
