package com.eldertv.launcher;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 直播源自动修复引擎（v5.8：全自动、无需长辈操作）：
 * - 内置一份实测可用的兜底源库，每个默认频道都有多条备用线路；
 * - 低并发、按服务器分散探测，避免触发直播服务器限流造成误判；
 * - 常规修复失败时自动强制联网重扫全部公开源库再重试；
 * - 严格按频道名 / 央视编号匹配，排除广告、测试、地方台等错配线路；
 * - 自动替换失效 URL 并保存最多 6 条备用线路池。
 */
public class AutoRepair {
    public interface Callback {
        void onDone(boolean fixed, String detail);
    }

    public interface PatrolCallback {
        void onDone(int checked, int broken, int fixed);
    }

    public interface LineCallback {
        /** 后台实测后返回的更优线路；当前线路已最优时 url 为 null，currentAlive 表示主线路是否仍可播 */
        void onPicked(String url, boolean currentAlive);
    }

    public interface AliveCallback {
        void onResult(boolean alive);
    }

    private static final String[] CATALOG_URLS = {
            ChannelStore.DEFAULT_M3U_URL,
            "https://cdn.jsdelivr.net/gh/Guovin/iptv-api@gd/output/result.m3u",
            "https://raw.githubusercontent.com/Qingyxiong/live-sources/main/live.m3u",
            "https://cdn.jsdelivr.net/gh/Qingyxiong/live-sources@main/cctv.m3u",
            "https://cdn.jsdelivr.net/gh/Qingyxiong/live-sources@main/weishi.m3u",
            "https://iptv-org.github.io/iptv/countries/cn.m3u",
            "https://live.zbds.top/tv/iptv4.txt",
            "https://live.zbds.top/tv/iptv4.m3u"
    };

    /** 低并发线程池：1GB 内存电视上减少线程与网络争抢，同一服务器不会同时打多条请求 */
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2);
    /** 独立探测池：避免与修复任务共用 POOL 造成嵌套等待 */
    private static final ExecutorService PROBE_POOL = Executors.newFixedThreadPool(3);
    private static volatile List<Channel> memoryCatalog;
    private static volatile long memoryCatalogAt;
    private static volatile boolean refreshing = false;
    /** 正在播放直播时暂停定时巡检与常规后台刷新，避免与播放器抢带宽 */
    private static volatile boolean playbackActive = false;

    private final Handler main = new Handler(Looper.getMainLooper());

    public AutoRepair(Context context) {
        // 所有数据访问通过 ElderApp.store 静态实例完成，不在构造阶段调用 getApplicationContext()
    }

    public static void setPlaybackActive(boolean active) {
        playbackActive = active;
    }

    public static boolean isPlaybackActive() {
        return playbackActive;
    }

    /** 低配电视（1GB 内存 / 小堆）：巡检与源库刷新进一步保守，避免抢 CPU 与带宽 */
    public static boolean isLowEndDevice() {
        try {
            if (ElderApp.instance == null) return false;
            ActivityManager am = (ActivityManager) ElderApp.instance.getSystemService(Context.ACTIVITY_SERVICE);
            return (am != null && am.getMemoryClass() <= 128)
                    || Runtime.getRuntime().maxMemory() < 256L * 1024 * 1024;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** 退出播放后可在空闲时刷新源库 */
    public static void refreshCatalogAsync() {
        if (!playbackActive) new AutoRepair(null).refreshCatalogNow(false);
    }

    // ---------- 央视频道编号与路径特征（防止换错台） ----------

    private static final Map<String, Integer> CCTV_NO = new LinkedHashMap<>();
    private static final Map<Integer, String> CCTV_PATH = new HashMap<>();
    static {
        CCTV_NO.put("中央一套", 1);
        CCTV_NO.put("中央二套", 2);
        CCTV_NO.put("中央三套", 3);
        CCTV_NO.put("中央四套", 4);
        CCTV_NO.put("中央五套", 5);
        CCTV_NO.put("中央六套", 6);
        CCTV_NO.put("中央七套", 7);
        CCTV_NO.put("中央八套", 8);
        CCTV_NO.put("中央一台", 1);
        CCTV_NO.put("中央二台", 2);
        CCTV_NO.put("中央三台", 3);
        CCTV_NO.put("中央四台", 4);
        CCTV_NO.put("中央五台", 5);
        CCTV_NO.put("中央六台", 6);
        CCTV_NO.put("中央八台", 8);
        CCTV_NO.put("新闻频道", 13);
        CCTV_NO.put("体育频道", 5);
        CCTV_NO.put("电影频道", 6);
        CCTV_NO.put("电视剧台", 8);

        CCTV_PATH.put(1, "1001_1");
        CCTV_PATH.put(2, "1002_1");
        CCTV_PATH.put(3, "1003_1");
        CCTV_PATH.put(4, "1018_1");
        CCTV_PATH.put(5, "1005_1");
        CCTV_PATH.put(6, "0006_1");
        CCTV_PATH.put(7, "1007_1");
        CCTV_PATH.put(8, "1008_1");
        CCTV_PATH.put(13, "1028_1");
    }

    private static final String[] BAD_WORDS = {
            "广告", "测试", "购物", "健康生活", "轮播", "宣传", "演示", "片花",
            "回放", "预告", "无信号", "占位", "demo", "test", "iptv推荐"
    };

    // ---------- 网络检测与目录获取 ----------

    public static boolean checkSync(String url) {
        return checkSync(url, 4000);
    }

    public static boolean checkSync(String url, int timeoutMs) {
        return probeReason(url, timeoutMs) == null;
    }

    /** 返回 null 表示可播放；否则返回中文原因（连接超时 / HTTP 403 / 无视频数据 等），用于设置页展示 */
    public static String checkDetail(String url, int timeoutMs) {
        return probeReason(url, timeoutMs);
    }

    private static String probeReason(String url, int timeoutMs) {
        return probeOnce(url, timeoutMs, 0, null);
    }

    /** 实测可播线路的下载吞吐（KB/s），失败返回 -1；用于择优，避免「索引首包快但分片极慢」的假快线路 */
    private static int probeSpeedKbps(String url, int timeoutMs) {
        long[] speed = new long[1];
        String reason = probeOnce(url, timeoutMs, 0, speed);
        return reason == null && speed[0] > 0 ? (int) (speed[0] / 1024) : -1;
    }

    /**
     * 真正可播校验：入口能取到数据，且若是 HLS 列表则其第一条子流/分片也能取到数据。
     * 兼容相对路径分片与 master playlist（#EXT-X-STREAM-INF），避免“索引 200 但实际不能播”的假活线路。
     * 最多递归 2 层：入口列表 → 子流列表 → 分片；outSpeed 回填真实分片下载速度（字节/秒）。
     */
    private static String probeOnce(String url, int timeoutMs, int depth, long[] outSpeed) {
        if (TextUtils.isEmpty(url) || !(url.startsWith("http://") || url.startsWith("https://"))) return "地址无效";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("GET");
            // 湖南等 CDN 索引首包偶发 1s 以上，索引超时单独放宽，避免把快线路误判为死链；
            // 分片下载仍按原 timeoutMs 与 2.8s 速度门槛判定，不影响快慢筛选
            int indexTimeout = Math.max(timeoutMs, 3500);
            conn.setConnectTimeout(indexTimeout);
            conn.setReadTimeout(indexTimeout);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "okhttp/4.9");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) return "HTTP " + code;
            byte[] buf = new byte[4096];
            java.io.InputStream in = conn.getInputStream();
            long tData = System.currentTimeMillis();
            int n = in.read(buf);
            if (n <= 0) return "无数据";
            String head = new String(buf, 0, n, "UTF-8");
            if (head.contains("#EXTM3U")) {
                // 读取完整索引（上限 256KB）以识别点播/录像源：点播每次进去都从头播同一段，绝不能当直播用
                StringBuilder playlist = new StringBuilder(head);
                if (!head.contains("#EXT-X-ENDLIST") && !head.contains("#EXT-X-PLAYLIST-TYPE:VOD")) {
                    byte[] extraBuf = new byte[4096];
                    int got = n;
                    while (got < 256 * 1024) {
                        int r = in.read(extraBuf);
                        if (r < 0) break;
                        playlist.append(new String(extraBuf, 0, r, "UTF-8"));
                        got += r;
                    }
                }
                String text = playlist.toString();
                if (text.contains("#EXT-X-ENDLIST")
                        || text.contains("#EXT-X-PLAYLIST-TYPE:VOD")
                        || (text.contains("#EXT-X-MEDIA-SEQUENCE:0") && text.contains(".00000.ts"))) {
                    return "点播录像，非直播";
                }
                String next = null;
                for (String line : text.split("\\r?\\n")) {
                    String s = line.trim();
                    if (s.isEmpty() || s.startsWith("#")) continue;
                    next = s;
                    break;
                }
                if (next == null) return "列表为空";
                if (depth >= 2) return null;
                String abs;
                try {
                    abs = new URL(new URL(url), next).toString();
                } catch (Exception e) {
                    return "列表地址无效";
                }
                String sub = probeOnce(abs, Math.min(timeoutMs, 3500), depth + 1, outSpeed);
                if (sub == null) return null;
                return "无视频数据(" + sub + ")";
            }
            // 分片速度门槛：2.8 秒内读不到 48KB 说明线路“假活”（索引 200 但下载只有几 KB/s），不能当可用线路
            long deadline = tData + Math.min(timeoutMs, 2800);
            int total = n;
            boolean eof = false;
            while (total < 48 * 1024 && System.currentTimeMillis() < deadline) {
                int r = in.read(buf);
                if (r < 0) { eof = true; break; }
                total += r;
            }
            if (!eof && total < 48 * 1024) return "网速过慢";
            if (outSpeed != null) {
                long elapsed = Math.max(1L, System.currentTimeMillis() - tData);
                outSpeed[0] = total * 1000L / elapsed;
            }
            return null;
        } catch (Exception e) {
            return describe(e);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String describe(Exception e) {
        if (e instanceof java.net.SocketTimeoutException) return "连接超时";
        if (e instanceof java.net.ConnectException) return "连接失败";
        if (e instanceof java.net.UnknownHostException) return "域名无法解析";
        if (e instanceof javax.net.ssl.SSLException) return "证书错误";
        if (e instanceof java.io.IOException) return "网络中断";
        return e.getClass().getSimpleName();
    }

    /** 读取 App 内置兜底源库（离线、无网也能自动换源） */
    public static List<Channel> loadBuiltinCatalog() {
        if (ElderApp.instance == null) return new ArrayList<>();
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    ElderApp.instance.getResources().openRawResource(R.raw.builtin_sources), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append('\n');
            reader.close();
            return M3UParser.parse(sb.toString());
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    /** 快速取源库：内置源 + 内存 → 本地缓存 → 首次仅下载主库，不触发全量后台扫描 */
    private List<Channel> getCatalogFast() {
        long now = System.currentTimeMillis();
        List<Channel> builtin = loadBuiltinCatalog();
        if (memoryCatalog != null && now - memoryCatalogAt < 30 * 60 * 1000L) {
            return merge(builtin, memoryCatalog);
        }
        String cached = ElderApp.store.getCatalogCache();
        List<Channel> parsed = new ArrayList<>();
        if (!TextUtils.isEmpty(cached)) parsed = M3UParser.parse(cached);
        if (!parsed.isEmpty()) {
            memoryCatalog = parsed;
            memoryCatalogAt = now;
            return merge(builtin, parsed);
        }
        if (!NetworkHelper.isOnline(ElderApp.instance)) return merge(builtin, parsed);
        String text = downloadText(CATALOG_URLS[0], 7000);
        if (TextUtils.isEmpty(text)) text = downloadText(CATALOG_URLS[1], 7000);
        if (!TextUtils.isEmpty(text)) {
            parsed = M3UParser.parse(text);
            ElderApp.store.saveCatalogCache(text);
            memoryCatalog = parsed;
            memoryCatalogAt = now;
        }
        // 不再顺带全量重扫 8 个源库；只有 repairOne 找不到可用线路时才联网重扫
        return merge(builtin, parsed);
    }

    private static List<Channel> merge(List<Channel> a, List<Channel> b) {
        Map<String, Channel> out = new LinkedHashMap<>();
        for (Channel c : a) if (c != null && !TextUtils.isEmpty(c.url)) out.put(c.url.trim(), c);
        for (Channel c : b) if (c != null && !TextUtils.isEmpty(c.url)) out.put(c.url.trim(), c);
        return new ArrayList<>(out.values());
    }

    /** 顺序抓取全部公开源库并合并内置源；force=true 时即使播放中也允许（自动修复失败后的强制重扫） */
    private void refreshCatalogNow(boolean force) {
        if (refreshing || (playbackActive && !force)) return;
        if (!NetworkHelper.isOnline(ElderApp.instance)) return;
        refreshing = true;
        POOL.execute(() -> {
            try {
                rescanCatalogs();
            } finally {
                refreshing = false;
            }
        });
    }

    /** 并发重扫全部源库，返回最新目录（调用方需已在 POOL 线程） */
    private List<Channel> rescanCatalogs() {
        if (!NetworkHelper.isOnline(ElderApp.instance)) {
            String cached = ElderApp.store.getCatalogCache();
            List<Channel> parsed = TextUtils.isEmpty(cached) ? new ArrayList<>() : M3UParser.parse(cached);
            return merge(loadBuiltinCatalog(), parsed);
        }
        Map<String, Channel> merged = new LinkedHashMap<>();
        StringBuilder cacheText = new StringBuilder();
        final int n = CATALOG_URLS.length;
        java.util.concurrent.ExecutorService tmp = Executors.newFixedThreadPool(Math.min(n, isLowEndDevice() ? 3 : 6));
        List<java.util.concurrent.Future<String>> futures = new ArrayList<>();
        for (final String u : CATALOG_URLS) {
            futures.add(tmp.submit(new Callable<String>() {
                @Override public String call() { return downloadText(u, 6000); }
            }));
        }
        tmp.shutdown();
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String t = null;
            try {
                t = futures.get(i).get(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception ignored) {}
            texts.add(TextUtils.isEmpty(t) ? null : t);
        }
        for (int i = 0; i < n; i++) {
            String text = texts.get(i);
            if (TextUtils.isEmpty(text)) continue;
            List<Channel> parsed = M3UParser.parse(text);
            if (parsed.isEmpty()) continue;
            if (cacheText.length() + text.length() <= 800_000) cacheText.append(text).append('\n');
            for (Channel c : parsed) {
                if (!merged.containsKey(c.url)) merged.put(c.url, c);
            }
        }
        List<Channel> all = merge(loadBuiltinCatalog(), new ArrayList<>(merged.values()));
        if (!all.isEmpty()) {
            if (cacheText.length() > 0) ElderApp.store.saveCatalogCache(cacheText.toString());
            memoryCatalog = all;
            memoryCatalogAt = System.currentTimeMillis();
        }
        return all;
    }

    private static String downloadText(String urlStr, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "okhttp/4.9");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) return null;
            BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > 1_200_000) break;
            }
            reader.close();
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ---------- 严格匹配（不换错台） ----------

    private static String norm(String s) {
        if (s == null) return "";
        s = s.replaceAll("[（(][^）)]*[）)]", "");
        s = s.replaceAll("(?i)(高清|标清|超清|4K|1080P|720P|HD|SD|频道|台)", "");
        s = s.replaceAll("[^\\u4e00-\\u9fa5a-zA-Z0-9+]", "");
        return s.toLowerCase();
    }

    private static String cnNumToDigit(String s) {
        return s.replace('一', '1').replace('二', '2').replace('三', '3')
                .replace('四', '4').replace('五', '5').replace('六', '6')
                .replace('七', '7').replace('八', '8').replace('九', '9');
    }

    private static boolean isBad(String name) {
        if (name == null) return true;
        String lower = name.toLowerCase();
        for (String w : BAD_WORDS) {
            if (lower.contains(w.toLowerCase())) return true;
        }
        return false;
    }

    /** 编号后必须是中文或结尾，不能是数字、+ 或英文字母（排除 CCTV-5+、CCTV-8K） */
    private static boolean isBoundaryChar(char ch) {
        if (Character.isDigit(ch) || ch == '+') return false;
        return !((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z'));
    }

    /** 兼容 CCTV-1 / CCTV-01 / cctv1 等写法 */
    private static boolean containsCctvNo(String c, int no) {
        int idx = 0;
        while (idx < c.length()) {
            int at = c.indexOf("cctv", idx);
            if (at < 0) break;
            int p = at + 4;
            if (p < c.length() && c.charAt(p) == '0') p++;
            if (c.startsWith(String.valueOf(no), p)) {
                int end = p + String.valueOf(no).length();
                boolean leftOk = at == 0 || !Character.isDigit(c.charAt(at - 1));
                boolean rightOk = end >= c.length() || isBoundaryChar(c.charAt(end));
                if (leftOk && rightOk) return true;
            }
            idx = at + 4;
        }
        return false;
    }

    /** 严格打分：不合格直接 0 分，宁可不换也不换错台 */
    static int score(String target, String candidateName, String candidateUrl) {
        if (isBad(candidateName)) return 0;
        // 实测错标线路（如标湖南实际播湖北/亚洲卫视），任何频道都不允许使用
        if (ChannelStore.isBlockedUrl(candidateUrl)) return 0;
        // 湖南卫视额外做 URL 层同台校验，宁可不换也不串到别的省台
        if ("湖南卫视".equals(target)) {
            String u = candidateUrl == null ? "" : candidateUrl.toLowerCase();
            boolean verified = u.contains("hunan") || u.contains("hnws") || u.contains("mgtv")
                    || u.contains("5199687338554291078") || u.contains("hnwshd");
            if (!verified) return 0;
        }
        String t = cnNumToDigit(norm(target));
        String c = cnNumToDigit(norm(candidateName));
        if (t.isEmpty() || c.isEmpty()) return 0;

        Integer no = CCTV_NO.get(target);
        if (no != null) {
            if (c.equals(t)) return 100;
            return containsCctvNo(c, no) ? 95 : 0;
        }
        if ("辽宁卫视".equals(target)) {
            if (c.contains("辽宁卫视") || c.equals("liaoningtv") || c.equals("liaoning")
                    || c.startsWith("liaoningtv") || c.startsWith("liaoningsatellite")) return 95;
            return 0;
        }
        if (c.equals(t)) return 100;
        if (c.startsWith(t) && c.length() <= t.length() + 4) return 85;
        return 0;
    }

    /** v5.24 弱网省流量：自动换源时明显偏向低码率线路，避免换到 8~12Mbps 的高码率流 */
    private static int bitrateHint(String url) {
        String u = url.toLowerCase();
        if (u.contains("4k") || u.contains("8k") || u.contains("1080p") || u.contains("uhd")
                || u.contains("4000000") || u.contains("4000k") || u.contains("10mb")) return -45;
        if (u.contains("2500k") || u.contains("2000k") || u.contains("3000k")
                || u.contains("2000000") || u.contains("hd-2500") || u.contains("4000")) return -25;
        if (u.matches(".*(800k|1000k|1200k|1500k|1300000|800000|1000000|1200000|1500000|slowlive|-sd|_sd|标清|576p|360p).*")) return 50;
        if (u.contains("-hq") || u.contains("_hq")) return -8;
        return 0;
    }

    /** 从源库找出严格同台候选，按匹配度 + 正规编号 + 已知可用服务器排序，并尽量分散到不同服务器 */
    static List<Channel> findCandidates(String name, List<Channel> catalog, Set<String> goodHosts) {
        final List<Map.Entry<Channel, Integer>> scored = new ArrayList<>();
        Integer no = CCTV_NO.get(name);
        String pathTag = no == null ? null : CCTV_PATH.get(no);
        for (Channel c : catalog) {
            if (c == null || TextUtils.isEmpty(c.url)) continue;
            int s = score(name, c.name, c.url);
            if (s <= 0) continue;
            String url = c.url.trim();
            if (pathTag != null && url.contains(pathTag)) s += 50;
            if (no != null && url.toLowerCase().contains("cctv" + no)) s += 20;
            String host = hostOf(url);
            if (goodHosts != null && goodHosts.contains(host)) s += 40;
            s += bitrateHint(url);
            scored.add(new java.util.AbstractMap.SimpleEntry<>(c, s));
        }
        Collections.sort(scored, (a, b) -> b.getValue() - a.getValue());
        List<Channel> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Map<String, Integer> perHost = new HashMap<>();
        // 先每个服务器取最多 2 条，保证候选分散、探测不挤在同一台服务器
        for (int pass = 0; pass < 2; pass++) {
            for (Map.Entry<Channel, Integer> e : scored) {
                String url = e.getKey().url.trim();
                String host = hostOf(url);
                int used = perHost.getOrDefault(host, 0);
                if (used <= pass && seen.add(url)) {
                    out.add(e.getKey());
                    perHost.put(host, used + 1);
                }
                if (out.size() >= 24) break;
            }
            if (out.size() >= 24) break;
        }
        return out;
    }

    private static String hostOf(String url) {
        try {
            URL u = new URL(url);
            return u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (Exception ignored) {
            return url;
        }
    }

    /** 提取当前频道列表中已验证可连通的服务器主机 */
    private static Set<String> knownHosts(List<Channel> channels) {
        Set<String> hosts = new HashSet<>();
        if (channels == null) return hosts;
        for (Channel c : channels) {
            if (c == null || TextUtils.isEmpty(c.url)) continue;
            hosts.add(hostOf(c.url.trim()));
        }
        return hosts;
    }

    /**
     * 按服务器分组串行探测：同一服务器同时只发 1 个请求，全局最多 4 个服务器并行。
     * 避免并发打爆同一直播服务器导致全部超时误判「没有可用线路」。
     */
    private List<String> probeUrls(List<String> urls, int maxOk) {
        return probeUrls(urls, maxOk, true);
    }

    private List<String> probeUrls(List<String> urls, int maxOk, final boolean retry) {
        if (urls.isEmpty() || !NetworkHelper.isOnline(ElderApp.instance)) return new ArrayList<>();
        Map<String, List<String>> byHost = new LinkedHashMap<>();
        for (String u : urls) {
            String h = hostOf(u);
            List<String> list = byHost.get(h);
            if (list == null) { list = new ArrayList<>(); byHost.put(h, list); }
            list.add(u);
        }
        /** 可用线路的实测分片吞吐（KB/s）：按真实带宽择优，绝不按索引首包耗时排序 */
        final Map<String, Integer> speed = new java.util.concurrent.ConcurrentHashMap<>();
        final java.util.concurrent.atomic.AtomicBoolean enough = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.ExecutorCompletionService<Boolean> ecs =
                new java.util.concurrent.ExecutorCompletionService<>(PROBE_POOL);
        int groups = byHost.size();
        for (Map.Entry<String, List<String>> e : byHost.entrySet()) {
            final List<String> group = e.getValue();
            ecs.submit(() -> {
                for (String u : group) {
                    if (enough.get() || !NetworkHelper.isOnline(ElderApp.instance)) break;
                    int kbps = probeSpeedKbps(u, retry ? (isLowEndDevice() ? 3000 : 3800)
                            : (isLowEndDevice() ? 2500 : 3200));
                    if (kbps >= 0) speed.put(u, kbps);
                    if (kbps >= 0) break; // 同服务器后续线路不必再测，尽快释放探测线程
                }
                return true;
            });
        }
        for (int i = 0; i < groups; i++) {
            try {
                ecs.take();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
            List<String> now = collectOk(urls, speed, maxOk);
            // 只有已凑够的线路都是流畅档才早退；慢速 IPTV 先完成时继续等 CDN，避免误选慢线路
            if (now.size() >= maxOk && isFastEnough(now, maxOk, speed)) {
                enough.set(true);
                return now;
            }
        }
        return collectOk(urls, speed, maxOk);
    }

    /**
     * 播放中反复缓冲时调用：后台并发实测当前主线路与前 3 条备用线路的真实分片吞吐，
     * 只有在存在明显更快（高一档以上）的线路时才回调该地址；当前线路已最优则回调 null。
     * 杜绝「未探测就直接把 backups[0] 写成主线路」把慢速 IPTV 永久固化的问题。
     */
    /**
     * 后台对当前线路做一次宽容探活（不停止播放器、不换线），仅用于确认默认 CDN 是否真的失效，
     * 避免带宽紧张时一次偶发缓冲就把已是最优的 CDN 换掉。
     */
    public void checkAlive(final String url, final AliveCallback cb) {
        POOL.execute(() -> {
            boolean alive = !TextUtils.isEmpty(url) && probeSpeedKbps(url.trim(), 6000) >= 0;
            main.post(() -> cb.onResult(alive));
        });
    }

    public void probeFasterLine(final Channel channel, final LineCallback cb) {
        POOL.execute(() -> {
            String picked = null;
            final boolean[] currentAlive = {false};
            if (channel != null) {
                String current = TextUtils.isEmpty(channel.url) ? "" : channel.url.trim();
                List<String> cands = new ArrayList<>();
                if (!TextUtils.isEmpty(current)) cands.add(current);
                if (channel.backups != null) {
                    for (String u : channel.backups) {
                        if (cands.size() >= 4) break;
                        if (TextUtils.isEmpty(u) || cands.contains(u)
                                || ChannelStore.isBlockedUrl(u) || ChannelStore.isSlowCctvUrl(u)) continue;
                        cands.add(u.trim());
                    }
                }
                final Map<String, Integer> speed = new java.util.concurrent.ConcurrentHashMap<>();
                java.util.concurrent.ExecutorCompletionService<Boolean> ecs =
                        new java.util.concurrent.ExecutorCompletionService<>(PROBE_POOL);
                for (final String u : cands) {
                    ecs.submit(() -> {
                        int kbps = probeSpeedKbps(u, isLowEndDevice() ? 2500 : 3200);
                        if (kbps >= 0) speed.put(u, kbps);
                        return true;
                    });
                }
                long deadline = System.currentTimeMillis() + (isLowEndDevice() ? 3000 : 3800);
                for (int i = 0; i < cands.size(); i++) {
                    long wait = deadline - System.currentTimeMillis();
                    if (wait <= 0) break;
                    try {
                        if (ecs.poll(wait, java.util.concurrent.TimeUnit.MILLISECONDS) == null) break;
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                String best = null;
                int bestTier = 99, bestKbps = -1;
                for (String u : cands) {
                    Integer k = speed.get(u);
                    if (k == null) continue;
                    int t = speedTier(u, k);
                    if (t < bestTier || (t == bestTier && k > bestKbps)) {
                        bestTier = t; bestKbps = k; best = u;
                    }
                }
                Integer curK = speed.get(current);
                currentAlive[0] = curK != null;
                int curTier = curK == null ? 99 : speedTier(current, curK);
                if (best != null && !best.equals(current) && bestTier < curTier) picked = best;
            }
            final String result = picked;
            final boolean alive = currentAlive[0];
            main.post(() -> cb.onPicked(result, alive));
        });
    }

    /** 0=流畅（CDN 通常数千 KB/s），1=一般，2=慢速 IPTV；已知慢速央视线路再降一档 */
    private static int speedTier(String url, int kbps) {
        int tier = kbps >= 600 ? 0 : (kbps >= 250 ? 1 : 2);
        if (ChannelStore.isSlowCctvUrl(url)) tier++;
        return tier;
    }

    private static boolean isFastEnough(List<String> ok, int maxOk, Map<String, Integer> speed) {
        for (int i = 0; i < maxOk && i < ok.size(); i++) {
            String u = ok.get(i);
            if (speedTier(u, speed.get(u)) != 0) return false;
        }
        return true;
    }

    /** 按真实分片吞吐分档择优，同档保持源库候选顺序（稳定排序），不再按索引首包耗时排序 */
    private static List<String> collectOk(List<String> urls, Map<String, Integer> speed, int maxOk) {
        List<String> ok = new ArrayList<>();
        for (String u : urls) {
            if (speed.containsKey(u)) ok.add(u);
        }
        Collections.sort(ok, (a, b) -> Integer.compare(
                speedTier(a, speed.get(a)), speedTier(b, speed.get(b))));
        return ok.size() > maxOk ? new ArrayList<>(ok.subList(0, maxOk)) : ok;
    }

    // ---------- 对外修复接口 ----------

    public void repairChannel(final Channel target, final Callback cb) {
        if (!NetworkHelper.isOnline(ElderApp.instance)) {
            main.post(() -> cb.onDone(false, "无网络"));
            return;
        }
        POOL.execute(() -> {
            RepairResult r = target == null || TextUtils.isEmpty(target.name)
                    ? new RepairResult()
                    : repairOne(target, getCatalogFast(), false);
            final boolean ok = r.fixed;
            final String d = r.detail;
            main.post(() -> cb.onDone(ok, d));
        });
    }

    private static class RepairResult {
        boolean fixed;
        String detail = "";
    }

    private RepairResult repairOne(Channel target, List<Channel> catalog, boolean forceRefresh) {
        RepairResult res = new RepairResult();
        String current = target.url == null ? "" : target.url.trim();
        List<String> keepBackups = new ArrayList<>();
        if (target.backups != null) {
            for (String u : target.backups) {
                if (!TextUtils.isEmpty(u) && !u.equals(current) && !keepBackups.contains(u)) keepBackups.add(u);
            }
        }

        // 1) 当前主线路与备用线路一起按实测吞吐择优：当前线路仍流畅时保持不动，
        //    只有主线路失效或明显更慢才把最快的备用提升为主线路（避免误触发把慢线路写死）
        List<String> probeList = new ArrayList<>();
        if (!TextUtils.isEmpty(current)) probeList.add(current);
        for (String u : keepBackups) if (!probeList.contains(u)) probeList.add(u);
        if (probeList.size() > 1) {
            List<String> ok = probeUrls(probeList, Math.min(2, probeList.size()), false);
            if (!ok.isEmpty()) {
                String best = ok.get(0);
                if (best.equals(current)) {
                    res.fixed = true;
                    res.detail = "当前线路仍可用";
                    return res;
                }
                saveFixed(target, best, ok, keepBackups, current);
                res.fixed = true;
                res.detail = "已切换到备用线路";
                return res;
            }
        }

        // 2) 从源库（含内置兜底源）严格匹配同频道候选
        List<String> urls = candidateUrls(target.name, catalog, current);
        List<String> working = probeUrls(urls, 5);
        if (working.isEmpty() && !forceRefresh) {
            // 3) 自动联网重扫全部公开源库后再试一次，全程无需长辈操作
            List<Channel> fresh = rescanCatalogs();
            List<String> freshUrls = candidateUrls(target.name, fresh, current);
            working = probeUrls(freshUrls, 5);
        }
        if (working.isEmpty()) return res;

        saveFixed(target, working.get(0), working, keepBackups, current);
        res.fixed = true;
        res.detail = "已更换为新直播源";
        return res;
    }

    private List<String> candidateUrls(String name, List<Channel> catalog, String current) {
        List<Channel> candidates = findCandidates(name, catalog, knownHosts(ElderApp.store.loadLive()));
        List<String> urls = new ArrayList<>();
        for (Channel c : candidates) {
            if (!c.url.equals(current) && !urls.contains(c.url)) urls.add(c.url);
        }
        return urls;
    }

    /** 保存主线路 + 最多 6 条分散的备用线路 */
    private void saveFixed(Channel target, String newUrl, List<String> working,
                           List<String> oldBackups, String current) {
        List<String> backups = new ArrayList<>();
        for (int i = 0; i < working.size(); i++) {
            if (!working.get(i).equals(newUrl) && !backups.contains(working.get(i))) backups.add(working.get(i));
        }
        for (String u : oldBackups) {
            if (backups.size() >= 6) break;
            if (!u.equals(newUrl) && !backups.contains(u)) backups.add(u);
        }
        if (!TextUtils.isEmpty(current) && backups.size() < 6 && !backups.contains(current)) backups.add(current);
        ElderApp.store.replaceUrl(target.name, newUrl, trim(backups, 6));
    }

    private static List<String> trim(List<String> list, int max) {
        return list.size() > max ? new ArrayList<>(list.subList(0, max)) : list;
    }

    /** 巡检并自动修复失效频道。maxCheck=0 表示检测全部 */
    public void patrol(final int maxCheck, final PatrolCallback cb) {
        patrol(maxCheck, 0, cb);
    }

    /** 从 startIndex 开始环绕巡检；低配电视跳过「顺手补备用」以省 CPU/流量 */
    public void patrol(final int maxCheck, final int startIndex, final PatrolCallback cb) {
        if (playbackActive || !NetworkHelper.isOnline(ElderApp.instance)) {
            main.post(() -> cb.onDone(0, 0, 0));
            return;
        }
        POOL.execute(() -> {
            List<Channel> list = ElderApp.store.loadLive();
            int total = list.size();
            if (total == 0) {
                main.post(() -> cb.onDone(0, 0, 0));
                return;
            }
            int limit = maxCheck <= 0 ? total : Math.min(maxCheck, total);
            final int[] broken = {0};
            final int[] fixed = {0};
            int start = startIndex <= 0 ? 0 : startIndex % total;
            List<Channel> subset = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) subset.add(list.get((start + i) % total));
            List<String> urls = new ArrayList<>();
            for (Channel c : subset) urls.add(c.url == null ? "" : c.url.trim());
            List<String> alive = probeUrls(urls, limit, false);
            Set<String> aliveSet = new HashSet<>(alive);
            List<Channel> catalog = null;
            for (int i = 0; i < limit; i++) {
                Channel c = subset.get(i);
                if (!aliveSet.contains(c.url == null ? "" : c.url.trim())) {
                    broken[0]++;
                    if (catalog == null) catalog = getCatalogFast();
                    if (repairOne(c, catalog, false).fixed) fixed[0]++;
                } else if (!isLowEndDevice() && (c.backups == null || c.backups.isEmpty())) {
                    // 顺手给可用但尚无备用线路的频道补充备用，提高后续自动修复速度
                    // 低配电视不做这项预防性探测，只在频道真的失效时才换源
                    if (catalog == null) catalog = getCatalogFast();
                    List<String> cands = candidateUrls(c.name, catalog, c.url);
                    List<String> ok = probeUrls(cands, 2);
                    if (!ok.isEmpty()) {
                        c.backups = ok;
                        ElderApp.store.saveLive(list);
                    }
                }
            }
            final int b = broken[0], f = fixed[0];
            main.post(() -> cb.onDone(limit, b, f));
        });
    }

    /** 修正旧版本误换到其它频道/广告台的默认频道 */
    public void cleanupMismatched() {
        if (!NetworkHelper.isOnline(ElderApp.instance)) return;
        POOL.execute(() -> {
            List<Channel> catalog = getCatalogFast();
            Map<String, String> urlToName = new HashMap<>();
            for (Channel c : catalog) {
                if (!TextUtils.isEmpty(c.url)) urlToName.put(c.url.trim(), c.name);
            }
            Map<String, String> defaults = new HashMap<>();
            for (Channel d : ChannelStore.defaultLive()) defaults.put(d.name, d.url);

            List<Channel> list = ElderApp.store.loadLive();
            boolean changed = false;
            for (Channel ch : list) {
                String found = urlToName.get(ch.url == null ? "" : ch.url.trim());
                if (found == null) continue;
                if (score(ch.name, found, ch.url) == 0 && defaults.containsKey(ch.name)) {
                    ch.url = defaults.get(ch.name);
                    ch.backups = new ArrayList<>();
                    changed = true;
                }
            }
            if (changed) ElderApp.store.saveLive(list);
        });
    }
}
