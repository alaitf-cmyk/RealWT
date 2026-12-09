package com.alai.manager;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

/** Держит процесс живым, пока идёт передача файлов. */
public class KeepAliveService extends Service {
    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("rwt_xfer", "Передача файлов",
                NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "rwt_xfer")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("RealW&T")
                .setContentText("Передача файлов…")
                .setOngoing(true)
                .build();
        startForeground(77, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
