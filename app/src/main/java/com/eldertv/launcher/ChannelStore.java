package com.eldertv.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ChannelStore {
    private static final String PREF = "eldertv_prefs";
    private static final String KEY_LIVE = "channels_live";
    private static final String KEY_BOOT = "boot_autostart";
    private static final String KEY_AUTO_REPAIR = "auto_repair";
    /** 打开软件后进入：0=首页选台（默认），1=中央一套，2=上次停留的频道 */
    private static final String KEY_STARTUP_MODE = "startup_mode";
    private static final String KEY_LAST_CHANNEL = "last_channel_name";
    private static final String KEY_CATALOG = "m3u_cache";
    private static final String KEY_CATALOG_TIME = "m3u_cache_time";
    private static final String KEY_LAST_PATROL = "last_patrol";
    /** v5.4：升级时按数字 1-10 标准顺序重排频道，保留已验证的线路 */
    private static final String KEY_INIT = "initialized_v54";
    /** v5.8：为已有用户的默认频道补齐实测可用备用线路 */
    private static final String KEY_BACKUPS_V58 = "backups_v58";
    /** v5.9：去掉第 11 个及以后的频道，保证 10 个频道一屏完整显示 */
    private static final String KEY_TRIM_V59 = "trim_to_10_v59";
    /** v5.14：为辽宁卫视补齐多条跨服务器备用线路，替换分片失效的旧地址 */
    private static final String KEY_LIAONING_V514 = "liaoning_backups_v514";
    /** v5.21：辽宁卫视换成实测可用的公网 CDN + tsfile 线路，自动替换已失效的旧内置地址 */
    private static final String KEY_LIAONING_V521 = "liaoning_backups_v521";
    /** v5.24：弱网省流量，默认主线路统一切到实测约 3.3Mbps 的稳定 CDN（原高码率保留备用） */
    private static final String KEY_LOW_BITRATE_V524 = "low_bitrate_v524";
    /** v5.27：剔除实测错标的湖南备用线路（实际播湖北卫视 / 亚洲卫视） */
    private static final String KEY_HUNAN_FIX_V527 = "hunan_fix_v527";
    /** v5.32：辽宁备用 61.136 实测仅 2~17KB/s，属于假活线路，从主备中移除并恢复主线路 */
    private static final String KEY_LIAONING_SPEED_V532 = "liaoning_speed_v532";
    /** v5.36：剔除湖南备用中混入的固定点播录像，避免每次点进去播同一段内容 */
    private static final String KEY_HUNAN_VOD_V536 = "hunan_vod_fix_v536";
    /** v5.38：修复央视 2/3/7/8 被误换到慢速备用后反复卡顿的问题 */
    private static final String KEY_CCTV_SMOOTH_V538 = "cctv_smooth_fix_v538";
    /** v5.60：修复央视 1~8 被「首包最快」误判换成慢速 IPTV 线路后全系卡顿 */
    private static final String KEY_CCTV_CDN_RESTORE = "cctv_cdn_restore_v560";
    /** v5.61：修复平滑换线把慢速备用永久写成央视主线路的问题 */
    private static final String KEY_CCTV_CDN_RESTORE_V561 = "cctv_cdn_restore_v561";
    /** v5.46：首页固定 10 台锁定；额外搜索/导入频道单独存放，不影响首页 */
    private static final String KEY_EXTRA_LIVE = "channels_extra";
    private static final String KEY_LOCK10_V546 = "lock_home10_v546";

    private static final String HUNAN_VOD_URL = "txmov2.a.kwimgs.com/bs3/video-hls/5199687338554291078_hlsb.m3u8";

    /** 实测「名字标湖南、实际播别的台」或「点播录像伪装直播」的线路，全局禁用 */
    public static final String[] BLOCKED_URLS = {
            "120.198.95.220:9901/tsfile/live/1053_1.m3u8",   // 实际：湖北卫视
            "p8.vzan.com/slowlive/415983998730568937/live.m3u8", // 实际：亚洲卫视 ASTV
            HUNAN_VOD_URL,                                    // 实际：2小时55分固定点播录像，每次从头重复
            "hlsal-ldvt.qing.mgtv.com/nn_live/nn_x64/dWlwPTEyNy4wLjAuMSZ1aWQ9", // 实测 403
            "38.75.136.137:98/gslb/dsdqbv/hnwshd.m3u8"         // 实测分片 404
    };

    public static boolean isBlockedUrl(String url) {
        if (url == null) return false;
        String u = url.toLowerCase();
        for (String bad : BLOCKED_URLS) {
            if (u.contains(bad)) return true;
        }
        return false;
    }

    private static final String[] STANDARD_NAMES = {
            "中央一套", "中央二套", "中央三套", "中央四套",
            "中央五套", "中央六套", "中央七套", "中央八套",
            "辽宁卫视", "湖南卫视"
    };

    private static final Map<String, String> OLD_NAME_ALIAS = new HashMap<>();
    static {
        OLD_NAME_ALIAS.put("中央一台", "中央一套");
        OLD_NAME_ALIAS.put("中央二台", "中央二套");
        OLD_NAME_ALIAS.put("中央三台", "中央三套");
        OLD_NAME_ALIAS.put("中央四台", "中央四套");
        OLD_NAME_ALIAS.put("体育频道", "中央五套");
        OLD_NAME_ALIAS.put("中央五台", "中央五套");
        OLD_NAME_ALIAS.put("电影频道", "中央六套");
        OLD_NAME_ALIAS.put("中央六台", "中央六套");
        OLD_NAME_ALIAS.put("中央七台", "中央七套");
        OLD_NAME_ALIAS.put("电视剧台", "中央八套");
        OLD_NAME_ALIAS.put("中央八台", "中央八套");
    }

    /** 实时测活的全量源订阅地址（央视+卫视+地方台），供搜索、导入与自动修复 */
    public static final String DEFAULT_M3U_URL =
            "https://cdn.jsdelivr.net/gh/Qingyxiong/live-sources@main/live.m3u";

    private final SharedPreferences prefs;

    public ChannelStore(Context context) {
        prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        // 最先执行：把旧版第 11 台及以后的频道迁到扩展列表，首页从此永久锁定 10 台
        if (!prefs.getBoolean(KEY_LOCK10_V546, false)) {
            lockHomeTenV546();
            prefs.edit().putBoolean(KEY_LOCK10_V546, true).apply();
        }
        if (!prefs.getBoolean(KEY_INIT, false)) {
            upgradeDefaults();
            prefs.edit().putBoolean(KEY_INIT, true).apply();
        }
        if (!prefs.getBoolean(KEY_TRIM_V59, false)) {
            trimToTen();
            prefs.edit().putBoolean(KEY_TRIM_V59, true).apply();
        }
        if (!prefs.getBoolean(KEY_BACKUPS_V58, false)) {
            fillDefaultBackups();
            prefs.edit().putBoolean(KEY_BACKUPS_V58, true).apply();
        }
        if (!prefs.getBoolean(KEY_LIAONING_V514, false)) {
            upgradeLiaoningV514();
            prefs.edit().putBoolean(KEY_LIAONING_V514, true).apply();
        }
        if (!prefs.getBoolean(KEY_LIAONING_V521, false)) {
            upgradeLiaoningV521();
            prefs.edit().putBoolean(KEY_LIAONING_V521, true).apply();
        }
        if (!prefs.getBoolean(KEY_LOW_BITRATE_V524, false)) {
            upgradeLowBitrateV524();
            prefs.edit().putBoolean(KEY_LOW_BITRATE_V524, true).apply();
        }
        if (!prefs.getBoolean(KEY_HUNAN_FIX_V527, false)) {
            fixHunanV527();
            prefs.edit().putBoolean(KEY_HUNAN_FIX_V527, true).apply();
        }
        if (!prefs.getBoolean(KEY_LIAONING_SPEED_V532, false)) {
            upgradeLiaoningSpeedV532();
            prefs.edit().putBoolean(KEY_LIAONING_SPEED_V532, true).apply();
        }
        if (!prefs.getBoolean(KEY_HUNAN_VOD_V536, false)) {
            fixHunanVodV536();
            prefs.edit().putBoolean(KEY_HUNAN_VOD_V536, true).apply();
        }
        if (!prefs.getBoolean(KEY_CCTV_SMOOTH_V538, false)) {
            fixCctvSmoothV538();
            prefs.edit().putBoolean(KEY_CCTV_SMOOTH_V538, true).apply();
        }
        if (!prefs.getBoolean(KEY_CCTV_CDN_RESTORE, false)) {
            restoreCctvCdnV560();
            prefs.edit().putBoolean(KEY_CCTV_CDN_RESTORE, true).apply();
        }
        if (!prefs.getBoolean(KEY_CCTV_CDN_RESTORE_V561, false)) {
            restoreCctvCdnV561();
            prefs.edit().putBoolean(KEY_CCTV_CDN_RESTORE_V561, true).apply();
        }
    }

    /** 实测仅 59~394KB/s 的慢速 IPTV 线路：索引首包快，但分片下载极慢，绝不能当央视主线路 */
    public static boolean isSlowCctvUrl(String url) {
        return url != null && (url.contains("39.165.39.49:85")
                || url.contains("39.165.39.49:19901")
                || url.contains("39.165.150.207:19901")
                || url.contains("120.198.95.220:9901")
                || url.contains("107.150.60.122/live/cctv8hd"));
    }

    /** 是否为前 10 台默认的稳定 CDN 主线路：这类线路已是最优，缓冲时不应再后台探测抢带宽 */
    public static boolean isDefaultMainUrl(String url) {
        if (TextUtils.isEmpty(url)) return false;
        String u = url.trim();
        for (Channel d : defaultLive()) {
            if (u.equals(d.url)) return true;
        }
        return false;
    }

    /** 固定频道（前 10 台）的默认主线路：每次进台都确保直接走已实测最优的 CDN */
    public static String defaultUrlFor(String name) {
        if (name == null || !isFixedName(name)) return null;
        for (Channel d : defaultLive()) {
            if (name.equals(d.name)) return d.url;
        }
        return null;
    }

    private static boolean isSlowCctvBackup(String url) {
        return isSlowCctvUrl(url);
    }

    /** v5.38：恢复被误切到慢速备用的央视 2/3/7/8，并把实测流畅的低码率线路排在备用最前 */
    private void fixCctvSmoothV538() {
        List<Channel> cur = loadLive();
        boolean changed = false;
        for (int i = 0; i < cur.size(); i++) {
            Channel c = cur.get(i);
            if (!"中央二套".equals(c.name) && !"中央三套".equals(c.name)
                    && !"中央七套".equals(c.name) && !"中央八套".equals(c.name)) continue;
            Channel def = null;
            for (Channel d : defaultLive()) {
                if (d.name.equals(c.name)) { def = d; break; }
            }
            if (def == null) continue;
            if (isSlowCctvBackup(c.url)) {
                c.url = def.url;
                changed = true;
            }
            // 用默认备用池重建（快且低码率的线路在前），保留用户额外添加的其它有效线路
            List<String> merged = new ArrayList<>();
            for (String u : def.backups) if (!TextUtils.isEmpty(u)) merged.add(u);
            if (c.backups != null) {
                for (String u : c.backups) {
                    if (TextUtils.isEmpty(u) || isSlowCctvBackup(u) || merged.contains(u)) changed = true;
                    else merged.add(u);
                }
            }
            c.backups = merged;
        }
        if (changed) saveLive(cur);
    }

    /** v5.60：把被「首包最快」误判切到慢速 IPTV 的央视 1~8 主线路恢复为稳定 CDN，慢速线路降为末位备用 */
    private void restoreCctvCdnV560() {
        List<Channel> cur = loadLive();
        boolean changed = false;
        for (Channel c : cur) {
            if (c == null || c.name == null || !c.name.startsWith("中央")) continue;
            Channel def = null;
            for (Channel d : defaultLive()) {
                if (d.name.equals(c.name)) { def = d; break; }
            }
            if (def == null) continue;
            // 前 10 台永久锁定，主线路以实测 7~8MB/s 的稳定 CDN 为准
            if (!def.url.equals(c.url)) {
                c.url = def.url;
                changed = true;
            }
            if (c.backups != null && !c.backups.isEmpty()) {
                List<String> fast = new ArrayList<>();
                List<String> slow = new ArrayList<>();
                for (String u : c.backups) {
                    if (TextUtils.isEmpty(u) || u.equals(c.url)) { changed = true; continue; }
                    if (isSlowCctvUrl(u)) slow.add(u); else fast.add(u);
                }
                List<String> ordered = new ArrayList<>(fast);
                ordered.addAll(slow);
                if (!ordered.equals(c.backups)) {
                    c.backups = ordered;
                    changed = true;
                }
            }
        }
        if (changed) saveLive(cur);
    }

    /**
     * v5.61：修复「播放中反复缓冲 → 未探测直接把 backups[0] 写成主线路」造成的前 10 台卡慢。
     * 把默认 10 台主线路恢复为实测 4.3~6.6MB/s 的默认 CDN，并从备用池剔除实测 59~394KB/s 的慢速 IPTV
     * 及已失效（403/404/录像）的备用，避免下次缓冲或自动修复又把慢线、死链请回来。
     */
    private void restoreCctvCdnV561() {
        List<Channel> cur = loadLive();
        boolean changed = false;
        for (Channel c : cur) {
            if (c == null || c.name == null || !isFixedName(c.name)) continue;
            Channel def = null;
            for (Channel d : defaultLive()) {
                if (d.name.equals(c.name)) { def = d; break; }
            }
            if (def == null) continue;
            if (!def.url.equals(c.url)) {
                c.url = def.url;
                changed = true;
            }
            List<String> fast = new ArrayList<>();
            if (c.backups != null) {
                for (String u : c.backups) {
                    if (TextUtils.isEmpty(u) || u.equals(c.url) || isSlowCctvUrl(u) || isBlockedUrl(u)) {
                        changed = true;
                        continue;
                    }
                    if (!fast.contains(u)) fast.add(u); else changed = true;
                }
            }
            if (!fast.equals(c.backups)) {
                c.backups = fast;
                changed = true;
            }
        }
        if (changed) saveLive(cur);
    }

    private static boolean isFixedName(String name) {
        for (String n : STANDARD_NAMES) if (n.equals(name)) return true;
        return false;
    }

    /** v5.36：清理已装机用户湖南频道中被切到的固定录像地址，恢复真直播主线路与备用 */
    private void fixHunanVodV536() {
        Channel def = null;
        for (Channel x : defaultLive()) {
            if ("湖南卫视".equals(x.name)) { def = x; break; }
        }
        if (def == null) return;
        List<Channel> cur = loadLive();
        boolean changed = false;
        for (Channel c : cur) {
            if (!"湖南卫视".equals(c.name)) continue;
            if (c.url != null && c.url.contains(HUNAN_VOD_URL)) {
                c.url = def.url;
                changed = true;
            }
            if (c.backups != null) {
                List<String> kept = new ArrayList<>();
                for (String u : c.backups) {
                    if (u == null || u.contains(HUNAN_VOD_URL)) changed = true;
                    else kept.add(u);
                }
                c.backups = kept;
            }
            break;
        }
        if (changed) saveLive(cur);
    }

    /** v5.32：清理已被误切到慢速备用的辽宁频道，恢复实测 10MB/s 的主线路 */
    private void upgradeLiaoningSpeedV532() {
        Channel def = null;
        for (Channel x : defaultLive()) {
            if ("辽宁卫视".equals(x.name)) { def = x; break; }
        }
        if (def == null) return;
        List<Channel> cur = loadLive();
        boolean changed = false;
        for (Channel c : cur) {
            if (!"辽宁卫视".equals(c.name)) continue;
            if (c.url != null && c.url.contains("61.136.172.236:9901")) {
                c.url = def.url;
                changed = true;
            }
            if (c.backups != null) {
                List<String> kept = new ArrayList<>();
                for (String u : c.backups) {
                    if (u == null || u.contains("61.136.172.236:9901")) changed = true;
                    else kept.add(u);
                }
                c.backups = kept;
            }
            break;
        }
        if (changed) saveLive(cur);
    }

    /** v5.27：清理已装机用户湖南卫视里错标的备用/主线路，换成逐帧核验过的真湖南线路 */
    private void fixHunanV527() {
        List<Channel> cur = loadLive();
        Channel def = null;
        for (Channel x : defaultLive()) {
            if ("湖南卫视".equals(x.name)) { def = x; break; }
        }
        if (def == null) return;
        boolean changed = false;
        for (int i = 0; i < cur.size(); i++) {
            Channel c = cur.get(i);
            // 第 10 台若被误写成湖北卫视，一并改回湖南卫视
            boolean isHunan = "湖南卫视".equals(c.name) || (i == 9 && "湖北卫视".equals(c.name));
            if (!isHunan) continue;
            c.name = "湖南卫视";
            if (isBlockedUrl(c.url)) {
                c.url = def.url;
                changed = true;
            }
            List<String> bs = new ArrayList<>();
            if (c.backups != null) {
                for (String u : c.backups) {
                    if (!isBlockedUrl(u) && !bs.contains(u)) bs.add(u);
                }
            }
            for (String u : def.backups) {
                if (!bs.contains(u)) bs.add(u);
            }
            c.backups = bs;
            changed = true;
        }
        if (changed) saveLive(cur);
    }

    /** v5.24：把 10 个默认频道主线路切到实测低码率稳定 CDN，旧主线路保留到备用池 */
    private void upgradeLowBitrateV524() {
        List<Channel> cur = loadLive();
        Map<String, Channel> defaults = new HashMap<>();
        for (Channel d : defaultLive()) defaults.put(d.name, d);
        boolean changed = false;
        for (Channel c : cur) {
            Channel d = defaults.get(c.name);
            if (d == null || TextUtils.isEmpty(d.url)) continue;
            if (!d.url.equals(c.url)) {
                String old = c.url;
                c.url = d.url;
                List<String> bs = new ArrayList<>();
                if (!TextUtils.isEmpty(old) && !old.equals(c.url) && !bs.contains(old)) bs.add(old);
                for (String u : d.backups) {
                    if (!TextUtils.isEmpty(u) && !u.equals(c.url) && !bs.contains(u)) bs.add(u);
                }
                if (c.backups != null) {
                    for (String u : c.backups) {
                        if (bs.size() >= 6) break;
                        if (!TextUtils.isEmpty(u) && !u.equals(c.url) && !bs.contains(u)) bs.add(u);
                    }
                }
                c.backups = new ArrayList<>(bs.subList(0, Math.min(6, bs.size())));
                changed = true;
            }
        }
        if (changed) saveLive(cur);
    }

    /** v5.21：辽宁卫视旧内置地址实测全部不可用，换成公网 CDN + tsfile 双活线路并补入备用池 */
    private void upgradeLiaoningV521() {
        List<Channel> cur = loadLive();
        Channel def = null;
        for (Channel d : defaultLive()) {
            if ("辽宁卫视".equals(d.name)) { def = d; break; }
        }
        if (def == null) return;
        boolean changed = false;
        final String primary = def.url;
        final String second = def.backups.isEmpty() ? "" : def.backups.get(0);
        for (Channel c : cur) {
            if (!"辽宁卫视".equals(c.name)) continue;
            String old = c.url == null ? "" : c.url.trim();
            // 当前主线路不是两条实测可用线路之一时，直接换新主线路（旧地址保留进备用池）
            if (!primary.equals(old) && !second.equals(old)) c.url = primary;
            List<String> bs = new ArrayList<>();
            if (!primary.equals(c.url) && !bs.contains(primary)) bs.add(primary);
            for (String u : def.backups) {
                if (!u.equals(c.url) && !bs.contains(u)) bs.add(u);
            }
            if (!TextUtils.isEmpty(old) && !old.equals(c.url) && !bs.contains(old)) bs.add(old);
            if (c.backups != null) {
                for (String u : c.backups) {
                    if (bs.size() >= 6) break;
                    if (!TextUtils.isEmpty(u) && !u.equals(c.url) && !bs.contains(u)) bs.add(u);
                }
            }
            c.backups = new ArrayList<>(bs.subList(0, Math.min(6, bs.size())));
            changed = true;
            break;
        }
        if (changed) saveLive(cur);
    }

    /** 辽宁卫视旧地址索引可打开但视频分片超时，升级时换主线路并补齐多条备用 */
    private void upgradeLiaoningV514() {
        List<Channel> cur = loadLive();
        Channel def = null;
        for (Channel d : defaultLive()) {
            if ("辽宁卫视".equals(d.name)) { def = d; break; }
        }
        if (def == null) return;
        boolean changed = false;
        for (Channel c : cur) {
            if (!"辽宁卫视".equals(c.name)) continue;
            String old = c.url == null ? "" : c.url.trim();
            if ("http://120.76.248.139/live/bfgd/4200000058.m3u8".equals(old)) {
                c.url = def.url;
                changed = true;
            }
            List<String> bs = new ArrayList<>();
            if (c.backups != null) {
                for (String u : c.backups) if (!TextUtils.isEmpty(u) && !bs.contains(u)) bs.add(u);
            }
            for (String u : def.backups) {
                if (!bs.contains(u) && !u.equals(c.url)) bs.add(u);
            }
            if (!TextUtils.isEmpty(old) && !old.equals(c.url) && !bs.contains(old)) bs.add(old);
            c.backups = new ArrayList<>(bs.subList(0, Math.min(6, bs.size())));
            changed = true;
            break;
        }
        if (changed) saveLive(cur);
    }

    /** 一次性去掉第 11 个及以后的频道（如误加的新闻频道），保证一屏显示 10 个 */
    private void trimToTen() {
        List<Channel> cur = loadLive();
        if (cur.size() > 10) {
            saveLive(new ArrayList<>(cur.subList(0, 10)));
        }
    }

    private void fillDefaultBackups() {
        List<Channel> cur = loadLive();
        Map<String, Channel> defaults = new HashMap<>();
        for (Channel d : defaultLive()) defaults.put(d.name, d);
        boolean changed = false;
        for (Channel c : cur) {
            Channel d = defaults.get(c.name);
            if (d != null && (c.backups == null || c.backups.isEmpty())) {
                c.backups = new ArrayList<>(d.backups);
                changed = true;
            }
        }
        if (changed) saveLive(cur);
    }

    public boolean isBootAutostart() {
        return prefs.getBoolean(KEY_BOOT, true);
    }

    public void setBootAutostart(boolean enabled) {
        prefs.edit().putBoolean(KEY_BOOT, enabled).apply();
    }

    /** 自动检测并更换失效直播源，默认开启 */
    public boolean isAutoRepair() {
        return prefs.getBoolean(KEY_AUTO_REPAIR, true);
    }

    public void setAutoRepair(boolean enabled) {
        prefs.edit().putBoolean(KEY_AUTO_REPAIR, enabled).apply();
    }

    /** 0=首页选台，1=中央一套，2=上次停留的频道 */
    public int getStartupMode() {
        return prefs.getInt(KEY_STARTUP_MODE, 0);
    }

    public void setStartupMode(int mode) {
        prefs.edit().putInt(KEY_STARTUP_MODE, mode).apply();
    }

    public String getLastChannelName() {
        return prefs.getString(KEY_LAST_CHANNEL, "");
    }

    public void setLastChannelName(String name) {
        prefs.edit().putString(KEY_LAST_CHANNEL, name == null ? "" : name).apply();
    }

    public String getCatalogCache() {
        return prefs.getString(KEY_CATALOG, "");
    }

    public long getCatalogCacheTime() {
        return prefs.getLong(KEY_CATALOG_TIME, 0);
    }

    public void saveCatalogCache(String text) {
        if (TextUtils.isEmpty(text)) return;
        prefs.edit().putString(KEY_CATALOG, text).putLong(KEY_CATALOG_TIME, System.currentTimeMillis()).apply();
    }

    public long getLastPatrol() {
        return prefs.getLong(KEY_LAST_PATROL, 0);
    }

    public void setLastPatrol(long time) {
        prefs.edit().putLong(KEY_LAST_PATROL, time).apply();
    }

    /** 升级时按 1-10 标准顺序重排，保留原有已验证的直播地址与备用线路 */
    private void upgradeDefaults() {
        List<Channel> cur = loadLive();
        List<Channel> defaults = defaultLive();
        List<Channel> result = new ArrayList<>();
        Set<Integer> used = new HashSet<>();

        for (String std : STANDARD_NAMES) {
            int found = -1;
            for (int i = 0; i < cur.size(); i++) {
                if (used.contains(i)) continue;
                String name = cur.get(i).name;
                String mapped = OLD_NAME_ALIAS.get(name);
                if (mapped == null) mapped = name;
                if (std.equals(mapped)) { found = i; break; }
            }
            if (found >= 0) {
                Channel c = cur.get(found);
                c.name = std;
                result.add(c);
                used.add(found);
            } else {
                for (Channel d : defaults) {
                    if (std.equals(d.name)) { result.add(d); break; }
                }
            }
        }
        // 其余频道（如新闻频道、用户搜索添加的频道）按原相对顺序保留在后面
        for (int i = 0; i < cur.size(); i++) {
            if (!used.contains(i)) result.add(cur.get(i));
        }
        saveLive(result);
    }

    private static Channel parseChannel(JSONObject o, int i) {
        Channel c = new Channel(
                o.optString("name", "频道" + (i + 1)),
                o.optString("url", ""));
        JSONArray ba = o.optJSONArray("backups");
        if (ba != null) {
            for (int j = 0; j < ba.length(); j++) {
                String u = ba.optString(j, "");
                if (!TextUtils.isEmpty(u)) c.backups.add(u);
            }
        }
        return c;
    }

    /** 首页频道：前 10 台名称/顺序/数量永久锁定（仅同步可用线路），扩展频道从第 11 台起追加 */
    public List<Channel> loadLive() {
        List<Channel> fixed = defaultLive();
        String json = prefs.getString(KEY_LIVE, null);
        if (!TextUtils.isEmpty(json)) {
            try {
                JSONArray arr = new JSONArray(json);
                Map<String, Channel> stored = new HashMap<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    String name = o.optString("name", "");
                    if (!TextUtils.isEmpty(name)) stored.put(name, parseChannel(o, 0));
                }
                for (Channel c : fixed) {
                    Channel s = stored.get(c.name);
                    if (s != null && !TextUtils.isEmpty(s.url)) {
                        c.url = s.url;
                        c.backups = s.backups == null ? new ArrayList<>() : new ArrayList<>(s.backups);
                    }
                }
            } catch (Exception ignored) {}
        }
        fixed.addAll(loadExtraLive());
        return fixed;
    }

    /** 前 10 台名称/顺序/数量以 defaultLive() 为准，仅同步线路；非固定频道保持顺序写入扩展列表 */
    public void saveLive(List<Channel> channels) {
        Map<String, Channel> incoming = new HashMap<>();
        List<Channel> extraIncoming = new ArrayList<>();
        boolean hasExtra = false;
        if (channels != null) {
            for (Channel c : channels) {
                if (c == null || TextUtils.isEmpty(c.name)) continue;
                if (isFixedChannel(c.name)) incoming.put(c.name, c);
                else { extraIncoming.add(c); hasExtra = true; }
            }
        }
        String json = prefs.getString(KEY_LIVE, null);
        if (!TextUtils.isEmpty(json)) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    String name = o.optString("name", "");
                    if (!TextUtils.isEmpty(name) && !incoming.containsKey(name)) {
                        incoming.put(name, parseChannel(o, 0));
                    }
                }
            } catch (Exception ignored) {}
        }
        JSONArray arr = new JSONArray();
        for (Channel c : defaultLive()) {
            Channel src = incoming.get(c.name);
            JSONObject o = new JSONObject();
            try {
                o.put("name", c.name);
                o.put("url", src != null && !TextUtils.isEmpty(src.url) ? src.url : c.url);
                JSONArray ba = new JSONArray();
                List<String> backups = src != null ? src.backups : c.backups;
                if (backups != null) {
                    for (String u : backups) if (!TextUtils.isEmpty(u)) ba.put(u);
                }
                o.put("backups", ba);
            } catch (Exception ignored) {}
            arr.put(o);
        }
        prefs.edit().putString(KEY_LIVE, arr.toString()).apply();
        if (hasExtra) saveExtraLive(extraIncoming);
    }

    /** 替换某个频道的主线路，并更新备用线路池（按名称定位） */
    public boolean replaceUrl(String name, String newUrl, List<String> backups) {
        List<Channel> list = loadLive();
        boolean changed = false;
        for (Channel c : list) {
            if (name != null && name.equals(c.name)) {
                c.url = newUrl;
                c.backups = backups == null ? new ArrayList<>() : new ArrayList<>(backups);
                changed = true;
                break;
            }
        }
        if (changed) saveLive(list);
        return changed;
    }

    /** 是否为首页固定的 10 个频道之一 */
    public static boolean isFixedChannel(String name) {
        if (name == null) return false;
        for (String s : STANDARD_NAMES) {
            if (s.equals(name)) return true;
        }
        return false;
    }

    /** 扩展频道列表（首页固定 10 台之后的第 11 台起） */
    public List<Channel> loadExtraLive() {
        String json = prefs.getString(KEY_EXTRA_LIVE, null);
        if (TextUtils.isEmpty(json)) return new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(json);
            List<Channel> list = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                list.add(parseChannel(arr.getJSONObject(i), i));
            }
            return list;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public void saveExtraLive(List<Channel> channels) {
        JSONArray arr = new JSONArray();
        if (channels != null) {
            for (Channel c : channels) {
                if (c == null || TextUtils.isEmpty(c.name) || isFixedChannel(c.name)) continue;
                JSONObject o = new JSONObject();
                try {
                    o.put("name", c.name);
                    o.put("url", c.url == null ? "" : c.url);
                    JSONArray ba = new JSONArray();
                    if (c.backups != null) {
                        for (String u : c.backups) ba.put(u);
                    }
                    o.put("backups", ba);
                } catch (Exception ignored) {}
                arr.put(o);
            }
        }
        prefs.edit().putString(KEY_EXTRA_LIVE, arr.toString()).apply();
    }

    /** 追加扩展频道（按名称去重，固定 10 台不进扩展列表），返回扩展频道总数 */
    public int appendExtraLive(List<Channel> parsed) {
        List<Channel> cur = loadExtraLive();
        if (parsed != null) {
            for (Channel p : parsed) {
                if (p == null || TextUtils.isEmpty(p.name) || TextUtils.isEmpty(p.url)) continue;
                if (isFixedChannel(p.name)) continue;
                boolean exists = false;
                for (Channel c : cur) {
                    if (p.name.equals(c.name)) { exists = true; break; }
                }
                if (!exists) cur.add(p);
            }
        }
        saveExtraLive(cur);
        return cur.size();
    }

    /** 兼容旧调用：新增频道只进扩展列表，不改变首页固定 10 台 */
    public int appendLive(List<Channel> parsed) {
        return appendExtraLive(parsed);
    }

    public void resetLive() {
        saveLive(defaultLive());
        prefs.edit().remove(KEY_EXTRA_LIVE).apply();
    }

    /** v5.46 一次性迁移：把旧版第 11 台及以后的频道移入扩展列表，首页永久锁定 10 台 */
    private void lockHomeTenV546() {
        String json = prefs.getString(KEY_LIVE, null);
        List<Channel> extra = loadExtraLive();
        if (!TextUtils.isEmpty(json)) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 10; i < arr.length(); i++) {
                    Channel c = parseChannel(arr.getJSONObject(i), i);
                    if (c == null || TextUtils.isEmpty(c.name) || isFixedChannel(c.name)) continue;
                    boolean exists = false;
                    for (Channel e : extra) {
                        if (c.name.equals(e.name)) { exists = true; break; }
                    }
                    if (!exists) extra.add(c);
                }
            } catch (Exception ignored) {}
        }
        saveExtraLive(extra);
        saveLive(loadLive());
    }

    private static Channel liveWithBackups(String name, String url, String... backups) {
        Channel c = Channel.live(name, url);
        for (String b : backups) {
            if (!TextUtils.isEmpty(b)) c.backups.add(b);
        }
        return c;
    }

    /** 默认 10 个频道：1-8 中央一套~八套，9 辽宁卫视，10 湖南卫视（主线路实测约 3.3Mbps，弱网更稳） */
    public static List<Channel> defaultLive() {
        String cdn = "http://shangyan-livod-cdn.cmsrict.com/gitv_live/";
        List<Channel> list = new ArrayList<>();
        list.add(liveWithBackups("中央一套", cdn + "G_CCTV-1-HQ/G_CCTV-1-HQ.m3u8",
                "http://39.165.39.49:19901/tsfile/live/1001_1.m3u8",
                "http://39.165.150.207:19901/tsfile/live/0001_1.m3u8?key=txiptv&playlive=1&authid=0"));
        list.add(liveWithBackups("中央二套", cdn + "G_CCTV-2-HQ/G_CCTV-2-HQ.m3u8",
                "http://120.70.60.179:9901/tsfile/live/1014_1.m3u8",
                "http://39.165.39.49:85/tsfile/live/1002_1.m3u8?key=txiptv&playlive=1&authid=0"));
        list.add(liveWithBackups("中央三套", cdn + "G_CCTV-3-HQ/G_CCTV-3-HQ.m3u8",
                "http://gaoyitv.6600.org:9901/tsfile/live/faacts/0003_1.m3u8",
                "http://39.165.39.49:19901/tsfile/live/1003_1.m3u8"));
        list.add(liveWithBackups("中央四套", cdn + "G_CCTV-4-HQ/G_CCTV-4-HQ.m3u8",
                "https://dash2.antik.sk/live/test_cctv_tizen/playlist.m3u8",
                "http://39.165.39.49:19901/tsfile/live/1004_1.m3u8",
                "http://120.198.95.220:9901/tsfile/live/1018_1.m3u8?key=txiptv&playlive=1&down=1"));
        list.add(liveWithBackups("中央五套", cdn + "G_CCTV-5-HQ/G_CCTV-5-HQ.m3u8",
                "http://39.165.39.49:85/tsfile/live/1005_1.m3u8?key=txiptv&playlive=1&authid=0",
                "http://gaoyitv.6600.org:9901/tsfile/live/faacts/0005_1.m3u8"));
        list.add(liveWithBackups("中央六套", cdn + "G_CCTV-6-HQ/G_CCTV-6-HQ.m3u8",
                "http://39.165.39.49:19901/tsfile/live/1006_1.m3u8",
                "http://gaoyitv.6600.org:9901/tsfile/live/faacts/0006_1.m3u8"));
        list.add(liveWithBackups("中央七套", cdn + "G_CCTV-7-HQ/G_CCTV-7-HQ.m3u8",
                "http://gaoyitv.6600.org:9901/tsfile/live/faacts/0007_1.m3u8",
                "http://39.165.39.49:19901/tsfile/live/1007_1.m3u8"));
        list.add(liveWithBackups("中央八套", cdn + "G_CCTV-8-HQ/G_CCTV-8-HQ.m3u8",
                "http://gaoyitv.6600.org:9901/tsfile/live/faacts/0008_1.m3u8",
                "http://39.165.39.49:85/tsfile/live/1008_1.m3u8?key=txiptv&playlive=1&authid=0"));
        list.add(liveWithBackups("辽宁卫视", cdn + "G_LIAONING-HQ/G_LIAONING-HQ.m3u8",
                "http://39.134.39.37/PLTV/88888888/224/3221226209/index.m3u8",
                "http://120.76.248.139/live/bfgd/4200000058.m3u8",
                "http://by4.nty.tv189.cn/tm-liaoninghd-800k.m3u8"));
        // 湖南原两条备用实测已失效（芒果 403、38.75.136.137 分片 404），暂只保留高速 CDN 主线路；
        // 全部失效时由自动修复从公开源库按实测吞吐重新择优，不再被死链顶替主线路
        list.add(liveWithBackups("湖南卫视", cdn + "G_HUNAN-HQ/G_HUNAN-HQ.m3u8"));
        return list;
    }
}
