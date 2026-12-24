package com.eldertv.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) return;
        if (!action.equals(Intent.ACTION_BOOT_COMPLETED)
                && !action.equals("android.intent.action.QUICKBOOT_POWERON")
                && !action.equals(Intent.ACTION_LOCKED_BOOT_COMPLETED)
                && !action.equals(Intent.ACTION_MEDIA_MOUNTED)) {
            return;
        }
        if (!ElderApp.store.isBootAutostart()) return;

        // Android 10+ 限制后台从广播直接拉起 Activity，先经前台服务过渡
        Intent boot = new Intent(context, BootForegroundService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(boot);
            } else {
                context.startService(boot);
            }
        } catch (Exception e) {
            Intent fallback = new Intent(context, MainActivity.class);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(fallback);
        }
    }
}
