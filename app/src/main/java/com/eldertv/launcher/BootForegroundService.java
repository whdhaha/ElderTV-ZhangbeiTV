package com.eldertv.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * 开机自启前台过渡服务。
 * Android 10+ 限制后台应用从广播直接 startActivity，先进入前台取得合法身份再拉起首页，
 * 拉起后立即结束前台服务与通知，不残留常驻通知。
 */
public class BootForegroundService extends Service {
    private static final String CHANNEL_ID = "eldertv_boot";
    private static final int NOTIFY_ID = 2026;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            enterForeground();
        } catch (Exception ignored) {
        }
        handler.postDelayed(() -> {
            try {
                Intent i = new Intent(this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception ignored) {
            } finally {
                try {
                    stopForeground(true);
                } catch (Exception ignored) {
                }
                stopSelf();
            }
        }, 300);
        return START_NOT_STICKY;
    }

    private void enterForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "开机启动", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            if (nm != null) nm.createNotificationChannel(ch);
        }
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        builder.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("长辈电视")
                .setContentText("正在启动…")
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE);
        startForeground(NOTIFY_ID, builder.build());
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
