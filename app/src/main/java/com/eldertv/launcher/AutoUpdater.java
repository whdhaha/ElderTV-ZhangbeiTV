package com.eldertv.launcher;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 远程自动更新：开机/回首页/每 30 分钟检查一次固定公网地址上的 update.json，
 * 发现更高版本则自动下载同签名 APK 并调起系统安装（配合 AutoInstallService 无人值守）。
 * 首页不增加任何按钮，长辈全程无需操作。
 */
public final class AutoUpdater {
    /** 固定公网更新地址（发布后写入，同一目录覆盖发布链接不变） */
    public static final String UPDATE_INFO_URL =
            "https://eldertv-update.app.workbuddy.host/update.json?sharecode=H32BU5B2CA";

    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long CHECK_INTERVAL_MS = 30 * 60 * 1000L;
    private static long lastCheckAt = 0;
    private static boolean running = false;

    public interface Callback {
        void onStatus(String text);
    }
    private static volatile Callback callback;

    public static void setCallback(Callback cb) { callback = cb; }

    private static void status(String text) {
        final Callback cb = callback;
        if (cb != null) MAIN.post(() -> cb.onStatus(text));
    }

    /** @param manual 是否用户主动点击「立即检查更新」（忽略检查间隔） */
    public static void check(Context ctx, boolean manual) {
        if (ctx == null) return;
        if (!manual && running) return;
        if (!manual && System.currentTimeMillis() - lastCheckAt < CHECK_INTERVAL_MS) return;
        lastCheckAt = System.currentTimeMillis();
        running = true;
        final Context app = ctx.getApplicationContext();
        POOL.execute(() -> {
            try {
                run(app, manual);
            } catch (Exception e) {
                status("检查更新失败：" + e.getMessage());
            } finally {
                running = false;
            }
        });
    }

    private static void run(Context ctx, boolean manual) throws Exception {
        String sep = UPDATE_INFO_URL.contains("?") ? "&" : "?";
        String jsonText = downloadText(UPDATE_INFO_URL + sep + "t=" + System.currentTimeMillis(), 8000);
        if (jsonText == null || jsonText.trim().isEmpty()) {
            if (manual) status("暂时连不上更新服务器，稍后会自动重试");
            return;
        }
        JSONObject jo = new JSONObject(jsonText);
        int remoteCode = jo.optInt("versionCode", 0);
        String remoteName = jo.optString("versionName", "");
        String apkUrl = jo.optString("apkUrl", "");
        String md5 = jo.optString("md5", "");
        if (remoteCode <= BuildConfig.VERSION_CODE || apkUrl.isEmpty()) {
            if (manual) status("当前已是最新版本（v" + BuildConfig.VERSION_NAME + "）");
            return;
        }
        if (apkUrl.startsWith("/") || !apkUrl.startsWith("http")) {
            apkUrl = new URL(new URL(UPDATE_INFO_URL), apkUrl).toString();
        }
        status("发现新版本 v" + remoteName + "，正在自动下载…");

        File dir = new File(ctx.getCacheDir(), "update");
        if (!dir.exists() && !dir.mkdirs()) return;
        File tmp = new File(dir, "eldertv.apk.tmp");
        File apk = new File(dir, "eldertv.apk");
        downloadFile(apkUrl, tmp, 60000);
        if (tmp.length() < 100000) throw new IllegalStateException("安装包不完整");
        if (!md5.isEmpty() && !md5.equalsIgnoreCase(md5Of(tmp))) {
            tmp.delete();
            throw new IllegalStateException("安装包校验失败");
        }
        if (apk.exists()) apk.delete();
        if (!tmp.renameTo(apk)) throw new IllegalStateException("无法保存安装包");
        status("新版本 v" + remoteName + " 已下载，正在自动安装…");
        MAIN.post(() -> {
            try {
                installApk(ctx, apk);
                if (manual) Toast.makeText(ctx, "正在安装 v" + remoteName + "，请稍候", Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                status("调起安装失败：" + e.getMessage());
            }
        });
    }

    private static void installApk(Context ctx, File apk) {
        Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", apk);
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 26 && !ctx.getPackageManager().canRequestPackageInstalls()) {
            // 未开启「安装未知应用」时，先引导打开系统设置页（通常首次装过本 App 后已授权）
            Intent settings = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + ctx.getPackageName()));
            settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(settings);
            return;
        }
        ctx.startActivity(intent);
    }

    private static String downloadText(String urlStr, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(true);
        try {
            if (conn.getResponseCode() != 200) return null;
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[8192];
            StringBuilder sb = new StringBuilder();
            int n;
            while ((n = in.read(buf)) > 0 && sb.length() < 65536) sb.append(new String(buf, 0, n, "UTF-8"));
            in.close();
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    private static void downloadFile(String urlStr, File out, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(true);
        try {
            if (conn.getResponseCode() != 200) throw new IllegalStateException("HTTP " + conn.getResponseCode());
            InputStream in = conn.getInputStream();
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
            fos.close();
            in.close();
        } finally {
            conn.disconnect();
        }
    }

    private static String md5Of(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        InputStream in = new java.io.FileInputStream(f);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        in.close();
        byte[] d = md.digest();
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }
}
