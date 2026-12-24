package com.eldertv.launcher;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 直播源可播性检测：入口 + 分片双重校验，失败给出中文原因（回调在主线程） */
public class SourceChecker {
    public interface Callback {
        void onResult(boolean ok, String detail);
    }

    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    private static final ExecutorService POOL_SEARCH = Executors.newFixedThreadPool(8);
    private final Handler main = new Handler(Looper.getMainLooper());

    public void check(final String url, final Callback cb) {
        POOL.execute(() -> run(url, cb));
    }

    /** 搜索页批量检测：更高并发，缩短等待时间 */
    public void checkFast(final String url, final Callback cb) {
        POOL_SEARCH.execute(() -> run(url, cb));
    }

    private void run(final String url, final Callback cb) {
        final String reason = AutoRepair.checkDetail(url, 4200);
        final boolean ok = reason == null;
        final String detail = ok ? "正常" : reason;
        main.post(() -> cb.onResult(ok, detail));
    }
}
