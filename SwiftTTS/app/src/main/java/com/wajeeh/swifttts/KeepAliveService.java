package com.wajeeh.swifttts;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/** Foreground service with a persistent notification. It keeps this app's process alive so the TTS engine is not killed. */
public class KeepAliveService extends Service {
    private static final String CHANNEL = "keepalive";
    private static final int NOTE_ID = 7101;

    static void start(Context c) {
        try {
            Intent i = new Intent(c.getApplicationContext(), KeepAliveService.class);
            if (Build.VERSION.SDK_INT >= 26) c.getApplicationContext().startForegroundService(i);
            else c.getApplicationContext().startService(i);
        } catch (Throwable t) {
            DebugLog.add("keep-alive start refused: " + t);
        }
    }

    static void stop(Context c) {
        try {
            c.getApplicationContext().stopService(new Intent(c.getApplicationContext(), KeepAliveService.class));
        } catch (Throwable t) {
            DebugLog.add("keep-alive stop: " + t);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        CallVolumeWatcher.start(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        boolean shown = false;
        try {
            startForeground(NOTE_ID, buildNotification());
            shown = true;
        } catch (Throwable t) {
            DebugLog.add("keep-alive foreground failed: " + t);
        }
        if (!shown || !Prefs.keepAlive(this)) {
            try { stopForeground(true); } catch (Throwable ignored) { }
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "Keep TTS active",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
        Intent open = new Intent(this, SettingsActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setContentTitle("Swift TTS is active")
                .setContentText("Keeping text-to-speech running")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .setContentIntent(pi);
        return b.build();
    }
}
