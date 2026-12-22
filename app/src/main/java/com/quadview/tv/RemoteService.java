package com.quadview.tv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/**
 * Keeps the phone remote's web server running while QuadView isn't on screen
 * (started when the app opens and when the TV boots), so the remote always loads.
 */
public class RemoteService extends Service {

    private static final String CHANNEL = "remote";

    static void start(Context c) {
        try {
            Intent i = new Intent(c, RemoteService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception e) {
            // Some Android versions refuse to start it from the background; the server still runs while the app is open
            RemoteServer.start(c);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Phone remote",
                        NotificationManager.IMPORTANCE_MIN));
            }
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("QuadView phone remote is ready")
                .setContentText("Open the remote on your phone to start streams")
                .setOngoing(true)
                .build();
        try {
            startForeground(1, n);
        } catch (Exception ignored) {
        }
        RemoteServer.start(this);
        MdnsResponder.start(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        RemoteServer.start(this);
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
