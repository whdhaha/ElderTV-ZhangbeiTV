package com.eldertv.launcher;

import android.app.Application;
import android.content.SharedPreferences;

import java.io.PrintWriter;
import java.io.StringWriter;

public class ElderApp extends Application {
    public static ChannelStore store;
    public static ElderApp instance;

    private static final String CRASH_PREFS = "eldertv_crash";
    private static final String KEY_STACK = "last_stack";
    private static final String KEY_TIME = "last_time";
    private static final long MAX_AGE_MS = 24L * 60 * 60 * 1000;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        installCrashRecorder();
        store = new ChannelStore(this);
    }

    /** 记录未捕获异常堆栈，供设置页诊断；不拦截系统默认崩溃处理 */
    private void installCrashRecorder() {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                StringWriter sw = new StringWriter();
                throwable.printStackTrace(new PrintWriter(sw));
                SharedPreferences sp = getSharedPreferences(CRASH_PREFS, MODE_PRIVATE);
                sp.edit()
                        .putLong(KEY_TIME, System.currentTimeMillis())
                        .putString(KEY_STACK, sw.toString())
                        .apply();
            } catch (Throwable ignored) {
            }
            if (previous != null) previous.uncaughtException(thread, throwable);
        });
    }

    /** 最近 24 小时内的崩溃堆栈，没有则返回 null */
    public static String getRecentCrash() {
        if (instance == null) return null;
        try {
            SharedPreferences sp = instance.getSharedPreferences(CRASH_PREFS, MODE_PRIVATE);
            long time = sp.getLong(KEY_TIME, 0);
            if (time <= 0 || System.currentTimeMillis() - time > MAX_AGE_MS) return null;
            return sp.getString(KEY_STACK, null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void clearRecentCrash() {
        if (instance == null) return;
        try {
            instance.getSharedPreferences(CRASH_PREFS, MODE_PRIVATE)
                    .edit().remove(KEY_STACK).remove(KEY_TIME).apply();
        } catch (Throwable ignored) {
        }
    }
}
