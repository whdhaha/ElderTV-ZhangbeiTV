package com.eldertv.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class SettingsActivity extends Activity {
    private EditText etSearch, etM3uUrl, etM3uText, etCity;
    private TextView tvSearchStatus, tvImportStatus, tvCheckResult, tvAutoFixStatus, tvUpdateStatus, tvCityStatus;
    private Button btnAutoFix, btnToggleChannels;
    private Button btnStartHome, btnStartCctv1, btnStartLast;
    private LinearLayout searchResultList, channelList, channelEditPanel;
    private final List<SearchItem> searchItems = new ArrayList<>();
    private CheckBox cbBoot, cbAutoRepair;
    private LayoutInflater inflater;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final SourceChecker checker = new SourceChecker();
    private AutoRepair autoRepair;

    /** 进入设置页时的基线，用于判断是否有未点「保存」的改动 */
    private String baselineChannels = "";
    private boolean baselineBoot;
    private boolean baselineAutoRepair;

    private static class SearchItem {
        String name;
        List<Channel> candidates = new ArrayList<>();
        List<String> okUrls = new ArrayList<>();
        boolean ok;
        boolean done;
        String detail = "检测中…";
        TextView statusView;
        Button addButton;
    }

    /** 搜索时同时查询的公开源库（并发下载） */
    private static final String[] SEARCH_SOURCES = {
            ChannelStore.DEFAULT_M3U_URL,
            "https://cdn.jsdelivr.net/gh/Guovin/iptv-api@gd/output/result.m3u",
            "https://live.zbds.top/tv/iptv4.txt",
            "https://live.zbds.top/tv/iptv4.m3u",
            "https://cdn.jsdelivr.net/gh/iptv-org/iptv@master/streams/cn.m3u"
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        autoRepair = new AutoRepair(this);
        inflater = LayoutInflater.from(this);

        etSearch = findViewById(R.id.etSearch);
        tvSearchStatus = findViewById(R.id.tvSearchStatus);
        searchResultList = findViewById(R.id.searchResultList);
        etM3uUrl = findViewById(R.id.etM3uUrl);
        etM3uText = findViewById(R.id.etM3uText);
        tvImportStatus = findViewById(R.id.tvImportStatus);
        tvCheckResult = findViewById(R.id.tvCheckResult);
        cbBoot = findViewById(R.id.cbBoot);
        cbAutoRepair = findViewById(R.id.cbAutoRepair);
        btnAutoFix = findViewById(R.id.btnAutoFix);
        tvAutoFixStatus = findViewById(R.id.tvAutoFixStatus);
        tvUpdateStatus = findViewById(R.id.tvUpdateStatus);
        channelList = findViewById(R.id.channelList);
        channelEditPanel = findViewById(R.id.channelEditPanel);
        btnToggleChannels = findViewById(R.id.btnToggleChannels);
        etCity = findViewById(R.id.etCity);
        tvCityStatus = findViewById(R.id.tvCityStatus);

        btnStartHome = findViewById(R.id.btnStartHome);
        btnStartCctv1 = findViewById(R.id.btnStartCctv1);
        btnStartLast = findViewById(R.id.btnStartLast);
        updateStartModeButtons(ElderApp.store.getStartupMode());
        btnStartHome.setOnClickListener(v -> setStartupMode(0));
        btnStartCctv1.setOnClickListener(v -> setStartupMode(1));
        btnStartLast.setOnClickListener(v -> setStartupMode(2));

        cbBoot.setChecked(ElderApp.store.isBootAutostart());
        cbAutoRepair.setChecked(ElderApp.store.isAutoRepair());
        etM3uUrl.setText(ChannelStore.DEFAULT_M3U_URL);
        etCity.setText(WeatherHelper.getCity(this));
        renderChannelRows();

        // 手动编辑频道默认收起，右侧按钮展开/收起，避免长辈误改频道
        btnToggleChannels.setOnClickListener(v -> {
            boolean willShow = channelEditPanel.getVisibility() != View.VISIBLE;
            channelEditPanel.setVisibility(willShow ? View.VISIBLE : View.GONE);
            btnToggleChannels.setText(willShow ? "收起 ▴" : "展开 ▾");
        });
        findViewById(R.id.btnSaveCity).setOnClickListener(v -> {
            String city = etCity.getText().toString().trim();
            if (TextUtils.isEmpty(city)) {
                tvCityStatus.setText("请输入城市名称，如 沈阳");
                return;
            }
            WeatherHelper.setCity(this, city);
            tvCityStatus.setText("已保存「" + city + "」，回到首页后自动显示天气");
            Toast.makeText(this, "已保存城市：" + city, Toast.LENGTH_SHORT).show();
        });

        findViewById(R.id.btnSearch).setOnClickListener(v -> searchChannels());
        findViewById(R.id.btnImportUrl).setOnClickListener(v -> importFromUrl());
        findViewById(R.id.btnImportText).setOnClickListener(v -> importFromText());
        findViewById(R.id.btnAutoFix).setOnClickListener(v -> autoFixNow());
        findViewById(R.id.btnCheck).setOnClickListener(v -> checkSources());
        findViewById(R.id.btnAddChannel).setOnClickListener(v -> addRow("新频道", "", false));
        findViewById(R.id.btnSave).setOnClickListener(v -> save());
        findViewById(R.id.btnReset).setOnClickListener(v -> reset());
        findViewById(R.id.btnHome).setOnClickListener(v -> goHome());

        findViewById(R.id.btnAutoInstall).setOnClickListener(v -> {
            // 第一步：先确保系统允许本应用安装 APK（仅首次）
            if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName())));
                    Toast.makeText(this, "请先允许「长辈电视」安装应用，之后再次点此按钮", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    tvUpdateStatus.setText("本设备无安装来源设置，更新时请在系统弹窗点「安装」");
                }
                return;
            }
            if (AutoInstallService.isEnabled(this)) {
                tvUpdateStatus.setText("已开启无人值守安装，后续更新无需任何操作");
                return;
            }
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                Toast.makeText(this, "请打开「长辈电视自动安装」开关，只需一次", Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                tvUpdateStatus.setText("本设备无无障碍设置，更新时请在系统弹窗点「安装」");
            }
        });
        findViewById(R.id.btnCheckUpdate).setOnClickListener(v -> {
            tvUpdateStatus.setText("正在检查更新…");
            AutoUpdater.check(this, true);
        });
        showCrashDiagnostic();
        captureBaseline();
    }

    /** 若 24 小时内发生过闪退，在设置页底部显示堆栈，便于截图定位 */
    private void showCrashDiagnostic() {
        TextView tvCrash = findViewById(R.id.tvCrash);
        String stack = ElderApp.getRecentCrash();
        if (stack == null || stack.trim().isEmpty()) {
            tvCrash.setVisibility(View.GONE);
            return;
        }
        String text = stack.length() > 1800 ? stack.substring(0, 1800) + "\n…" : stack;
        tvCrash.setText("最近一次异常（请截图发给维护者）：\n" + text);
        tvCrash.setVisibility(View.VISIBLE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        AutoUpdater.setCallback(tvUpdateStatus::setText);
        boolean canInstall = Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls();
        if (canInstall && AutoInstallService.isEnabled(this)) {
            tvUpdateStatus.setText("已开启无人值守安装 · 当前版本 v" + BuildConfig.VERSION_NAME);
        } else if (!canInstall) {
            tvUpdateStatus.setText("首次请点上方按钮开启安装权限与无人值守 · 当前版本 v" + BuildConfig.VERSION_NAME);
        } else {
            tvUpdateStatus.setText("首次请开启无人值守安装 · 当前版本 v" + BuildConfig.VERSION_NAME);
        }
    }

    @Override
    public void finish() {
        super.finish();
        // 低配电视省掉系统默认转场动画，返回首页更快
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onDestroy() {
        AutoUpdater.setCallback(null);
        // 搜索/导入用的线程池随页面释放，避免反复进出设置页累积常驻线程
        pool.shutdownNow();
        super.onDestroy();
    }

    // ---------- 未保存改动检测与返回确认 ----------
    private String currentChannelSignature() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < channelList.getChildCount(); i++) {
            View row = channelList.getChildAt(i);
            EditText etName = row.findViewById(R.id.rowName);
            EditText etUrl = row.findViewById(R.id.rowUrl);
            sb.append(etName.getText().toString().trim()).append('|')
                    .append(etUrl.getText().toString().trim()).append('\n');
        }
        return sb.toString();
    }

    private void captureBaseline() {
        baselineChannels = currentChannelSignature();
        baselineBoot = cbBoot.isChecked();
        baselineAutoRepair = cbAutoRepair.isChecked();
    }

    /** 搜索添加、M3U 导入、自动修复等已即时生效，同步刷新频道基线，避免误报未保存 */
    private void refreshChannelBaseline() {
        baselineChannels = currentChannelSignature();
    }

    private boolean hasUnsavedChanges() {
        return !baselineChannels.equals(currentChannelSignature())
                || baselineBoot != cbBoot.isChecked()
                || baselineAutoRepair != cbAutoRepair.isChecked();
    }

    @Override
    public void onBackPressed() {
        confirmUnsaved(super::onBackPressed);
    }

    private void confirmUnsaved(Runnable onLeave) {
        if (!hasUnsavedChanges()) {
            onLeave.run();
            return;
        }
        View view = inflater.inflate(R.layout.dialog_unsaved, null);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(view)
                .setCancelable(true)
                .create();
        Button btnSave = view.findViewById(R.id.btnDialogSave);
        Button btnDiscard = view.findViewById(R.id.btnDialogDiscard);
        Button btnCancel = view.findViewById(R.id.btnDialogCancel);
        btnSave.setOnClickListener(v -> {
            saveOnly();
            dialog.dismiss();
            onLeave.run();
        });
        btnDiscard.setOnClickListener(v -> {
            dialog.dismiss();
            onLeave.run();
        });
        btnCancel.setOnClickListener(v -> dialog.dismiss());
        dialog.show();
        btnSave.requestFocus();
    }

    // ---------- 搜索 + 检测 + 一键添加 ----------
    private void searchChannels() {
        final String keyword = etSearch.getText().toString().trim();
        if (TextUtils.isEmpty(keyword)) {
            tvSearchStatus.setText("请先输入频道名称，如 辽宁、湖南、CCTV");
            return;
        }
        searchResultList.removeAllViews();
        searchItems.clear();
        tvSearchStatus.setText("正在从多个直播源库搜索「" + keyword + "」…");

        pool.execute(() -> {
            // 内置源 + 本机已有频道 + 并发下载多个公开源库
            List<Channel> all = new ArrayList<>(AutoRepair.loadBuiltinCatalog());
            all.addAll(ElderApp.store.loadLive());
            final int n = SEARCH_SOURCES.length;
            ExecutorService tmp = Executors.newFixedThreadPool(Math.min(n, 4));
            List<Future<String>> futures = new ArrayList<>();
            for (final String u : SEARCH_SOURCES) {
                futures.add(tmp.submit(() -> download(u)));
            }
            tmp.shutdown();
            for (int i = 0; i < n; i++) {
                String text = null;
                try { text = futures.get(i).get(18, TimeUnit.SECONDS); } catch (Exception ignored) {}
                if (!TextUtils.isEmpty(text)) all.addAll(M3UParser.parse(text));
            }

            final String kw = keyword.toLowerCase();
            // 按频道名分组，组内收集多条线路（按 URL 去重）
            Map<String, SearchItem> groups = new LinkedHashMap<>();
            for (Channel c : all) {
                if (c == null || c.name == null || c.url == null) continue;
                String name = c.name.trim();
                String url = c.url.trim();
                if (name.isEmpty() || url.isEmpty()) continue;
                if (ChannelStore.isBlockedUrl(url)) continue;
                if (!name.toLowerCase().contains(kw)) continue;
                SearchItem g = groups.get(name);
                if (g == null) {
                    if (groups.size() >= 24) continue;
                    g = new SearchItem();
                    g.name = name;
                    groups.put(name, g);
                }
                if (g.candidates.size() < 8 && !containsUrl(g.candidates, url)) {
                    g.candidates.add(new Channel(name, url));
                }
            }
            final List<SearchItem> matched = new ArrayList<>(groups.values());

            main.post(() -> {
                if (matched.isEmpty()) {
                    tvSearchStatus.setText("没有找到匹配「" + keyword + "」的频道（或直播源库暂时连不上）");
                    return;
                }
                for (SearchItem item : matched) {
                    View row = buildSearchRow(item);
                    searchResultList.addView(row);
                    searchItems.add(item);
                }
                tvSearchStatus.setText("找到 " + matched.size() + " 个频道，正在逐条检测线路…");
                for (final SearchItem item : searchItems) {
                    final int[] pending = {item.candidates.size()};
                    final int[] okN = {0};
                    final String[] lastReason = {""};
                    for (final Channel cand : item.candidates) {
                        checker.checkFast(cand.url, (ok, detail) -> {
                            if (ok) {
                                okN[0]++;
                                item.okUrls.add(cand.url);
                            } else {
                                lastReason[0] = detail;
                            }
                            pending[0]--;
                            if (pending[0] <= 0) {
                                item.done = true;
                                item.ok = okN[0] > 0;
                                item.detail = item.ok
                                        ? "可用（" + okN[0] + " 条线路）"
                                        : "不可用（" + (lastReason[0].isEmpty() ? "无可用线路" : lastReason[0]) + "）";
                                updateSearchRow(item);
                                refreshSearchSummary();
                            }
                        });
                    }
                }
            });
        });
    }

    private static boolean containsUrl(List<Channel> list, String url) {
        for (Channel c : list) {
            if (c != null && url.equals(c.url)) return true;
        }
        return false;
    }

    private void refreshSearchSummary() {
        int done = 0, okCount = 0;
        for (SearchItem item : searchItems) {
            if (!item.done) return;
            done++;
            if (item.ok) okCount++;
        }
        tvSearchStatus.setText("检测完成：" + okCount + "/" + done
                + " 个频道可用，点右侧「更新线路」或「添加」即可；固定 10 台不变，新频道从第 11 台起显示");
    }

    private String actionLabel(SearchItem item) {
        return ChannelStore.isFixedChannel(item.name) ? "更新线路" : "添加";
    }

    private View buildSearchRow(SearchItem item) {
        View row = inflater.inflate(R.layout.search_row, searchResultList, false);
        ((TextView) row.findViewById(R.id.searchName)).setText(item.name);
        item.statusView = row.findViewById(R.id.searchStatus);
        item.statusView.setText("检测中…");
        item.statusView.setTextColor(0xFFFFFFFF);
        item.addButton = row.findViewById(R.id.btnAddOne);
        item.addButton.setText(actionLabel(item));
        item.addButton.setEnabled(false);
        item.addButton.setOnClickListener(v -> addSearchItem(item));
        return row;
    }

    private void updateSearchRow(SearchItem item) {
        if (item.ok) {
            item.statusView.setText(item.detail);
            item.statusView.setTextColor(0xFF86EFAC);
            item.addButton.setText(actionLabel(item));
            item.addButton.setEnabled(true);
        } else {
            item.statusView.setText(item.detail);
            item.statusView.setTextColor(0xFFFCA5A5);
            item.addButton.setEnabled(false);
        }
    }

    private void addSearchItem(SearchItem item) {
        boolean fixed = ChannelStore.isFixedChannel(item.name);
        applySearchItem(item);
        renderChannelRows();
        refreshChannelBaseline();
        item.addButton.setEnabled(false);
        item.statusView.setText(fixed ? "已更新线路" : "已添加，从第 11 台起显示");
        item.statusView.setTextColor(0xFFFDE047);
        Toast.makeText(this, fixed
                ? "已更新「" + item.name + "」的可用线路，记得点底部保存"
                : "已添加「" + item.name + "」，将从首页第 11 台起显示", Toast.LENGTH_SHORT).show();
    }

    /** 固定 10 台只更新线路；其它频道写入扩展列表，从第 11 台起追加到首页 */
    private void applySearchItem(SearchItem item) {
        List<String> urls = new ArrayList<>();
        for (String u : item.okUrls) {
            if (!TextUtils.isEmpty(u) && !urls.contains(u)) urls.add(u);
        }
        if (urls.isEmpty()) return;
        String best = urls.get(0);
        List<String> backups = new ArrayList<>();
        for (int i = 1; i < urls.size() && backups.size() < 6; i++) backups.add(urls.get(i));
        if (ChannelStore.isFixedChannel(item.name)) {
            ElderApp.store.replaceUrl(item.name, best, backups);
        } else {
            Channel nc = Channel.live(item.name, best);
            nc.backups = backups;
            List<Channel> one = new ArrayList<>();
            one.add(nc);
            ElderApp.store.appendExtraLive(one);
        }
    }

    // ---------- 频道编辑行 ----------
    /** 固定 10 台在前（名称不可改、不可删），扩展频道在第 11 台起（可增删改） */
    private void renderChannelRows() {
        channelList.removeAllViews();
        for (Channel c : ElderApp.store.loadLive()) {
            addRow(c.name, c.url, ChannelStore.isFixedChannel(c.name));
        }
    }

    private void addRow(String name, String url, boolean fixed) {
        View row = inflater.inflate(R.layout.channel_row, channelList, false);
        EditText etName = row.findViewById(R.id.rowName);
        etName.setText(name);
        ((EditText) row.findViewById(R.id.rowUrl)).setText(url);
        View del = row.findViewById(R.id.rowDelete);
        if (fixed) {
            etName.setEnabled(false);
            etName.setTextColor(0xFFA0C4FF);
            del.setVisibility(View.GONE);
        } else {
            del.setOnClickListener(v -> channelList.removeView(row));
        }
        channelList.addView(row);
    }

    private List<Channel> collectHomeRows() {
        List<Channel> live = ElderApp.store.loadLive();
        Map<String, String> edited = new HashMap<>();
        for (int i = 0; i < channelList.getChildCount(); i++) {
            View row = channelList.getChildAt(i);
            EditText etName = row.findViewById(R.id.rowName);
            if (!etName.isEnabled()) {
                edited.put(etName.getText().toString().trim(),
                        ((EditText) row.findViewById(R.id.rowUrl)).getText().toString().trim());
            }
        }
        List<Channel> fixed = new ArrayList<>();
        for (Channel c : live) {
            if (!ChannelStore.isFixedChannel(c.name)) continue;
            if (edited.containsKey(c.name)) c.url = edited.get(c.name);
            fixed.add(c);
        }
        return fixed;
    }

    private List<Channel> collectExtraRows() {
        List<Channel> extra = new ArrayList<>();
        for (int i = 0; i < channelList.getChildCount(); i++) {
            View row = channelList.getChildAt(i);
            EditText etName = row.findViewById(R.id.rowName);
            if (etName.isEnabled()) {
                String name = etName.getText().toString().trim();
                String url = ((EditText) row.findViewById(R.id.rowUrl)).getText().toString().trim();
                if (!TextUtils.isEmpty(name)) extra.add(Channel.live(name, url));
            }
        }
        return extra;
    }

    private List<Channel> collectRows() {
        List<Channel> all = new ArrayList<>();
        for (int i = 0; i < channelList.getChildCount(); i++) {
            View row = channelList.getChildAt(i);
            String name = ((EditText) row.findViewById(R.id.rowName)).getText().toString().trim();
            String url = ((EditText) row.findViewById(R.id.rowUrl)).getText().toString().trim();
            if (!TextUtils.isEmpty(name)) all.add(Channel.live(name, url));
        }
        return all;
    }

    // ---------- M3U 导入 ----------
    private void importFromText() {
        String text = etM3uText.getText().toString().trim();
        if (TextUtils.isEmpty(text)) {
            tvImportStatus.setText("请先粘贴 M3U 文本内容");
            return;
        }
        applyParsed(M3UParser.parse(text));
    }

    private void importFromUrl() {
        String url = etM3uUrl.getText().toString().trim();
        if (TextUtils.isEmpty(url)) {
            tvImportStatus.setText("请先填写 M3U 播放列表的网址");
            return;
        }
        tvImportStatus.setText("正在下载播放列表…");
        pool.execute(() -> {
            String text = download(url);
            main.post(() -> {
                if (TextUtils.isEmpty(text)) {
                    tvImportStatus.setText("下载失败：地址不可达或不是有效的 M3U 文本");
                } else {
                    applyParsed(M3UParser.parse(text));
                }
            });
        });
    }

    private void applyParsed(List<Channel> parsed) {
        if (parsed.isEmpty()) {
            tvImportStatus.setText("没有解析出有效频道，请检查 M3U 内容格式");
            return;
        }
        int total = ElderApp.store.appendExtraLive(parsed);
        tvImportStatus.setText("成功导入 " + parsed.size() + " 个频道（扩展共 " + total + " 个），将从第 11 台起显示");
        renderChannelRows();
        refreshChannelBaseline();
        Toast.makeText(this, "导入完成：" + total + " 个新频道从第 11 台起显示，固定 10 台不变", Toast.LENGTH_LONG).show();
    }

    private String download(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "okhttp/4.9");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) return null;
            BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > 2_000_000) break; // 防止超大文件
            }
            reader.close();
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ---------- 自动检测并修复 ----------
    private void autoFixNow() {
        // 先保存当前编辑的内容，避免修复结果被旧数据覆盖
        ElderApp.store.saveLive(collectHomeRows());
        ElderApp.store.saveExtraLive(collectExtraRows());
        refreshChannelBaseline();
        btnAutoFix.setEnabled(false);
        tvAutoFixStatus.setText("正在检测全部频道并自动更换失效源，请稍候…");
        autoRepair.patrol(0, (checked, broken, fixed) -> {
            btnAutoFix.setEnabled(true);
            renderChannelRows();
            refreshChannelBaseline();
            if (broken == 0) {
                tvAutoFixStatus.setText("检测完成：" + checked + " 个频道全部可用");
            } else {
                tvAutoFixStatus.setText("检测 " + checked + " 个，发现 " + broken + " 个失效，已自动修复 "
                        + fixed + " 个" + (fixed < broken ? "（未找到可用新源的频道会在播放时继续自动重试，也可点上方搜索）" : ""));
            }
        });
    }

    // ---------- 源检测 ----------
    private void checkSources() {
        List<Channel> list = collectRows();
        if (list.isEmpty()) {
            tvCheckResult.setText("没有可检测的频道");
            return;
        }
        tvCheckResult.setText("正在检测 " + list.size() + " 个频道，请稍候…");
        final StringBuilder sb = new StringBuilder();
        final int[] done = {0};
        final int[] okCount = {0};
        for (int i = 0; i < list.size(); i++) {
            final int no = i + 1;
            final Channel c = list.get(i);
            if (TextUtils.isEmpty(c.url)) {
                sb.append(no).append(". ").append(c.name).append("：未设置地址\n");
                done[0]++;
                continue;
            }
            checker.check(c.url, (ok, detail) -> {
                if (ok) okCount[0]++;
                sb.append(no).append(". ").append(c.name).append(ok ? "  可用" : "  不可用(" + detail + ")").append('\n');
                done[0]++;
                if (done[0] >= list.size()) {
                    tvCheckResult.setText("检测完成：" + okCount[0] + "/" + list.size() + " 个可用\n" + sb.toString());
                }
            });
        }
    }

    // ---------- 打开软件后直接进入 ----------
    private void setStartupMode(int mode) {
        ElderApp.store.setStartupMode(mode);
        updateStartModeButtons(mode);
        String msg = mode == 0 ? "已设为：打开软件先进首页"
                : mode == 1 ? "已设为：打开软件直接进中央一套"
                : "已设为：打开软件直接进上次看的频道";
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private void updateStartModeButtons(int mode) {
        btnStartHome.setBackgroundResource(mode == 0 ? R.drawable.btn_start_on : R.drawable.btn_start_off);
        btnStartCctv1.setBackgroundResource(mode == 1 ? R.drawable.btn_start_on : R.drawable.btn_start_off);
        btnStartLast.setBackgroundResource(mode == 2 ? R.drawable.btn_start_on : R.drawable.btn_start_off);
    }

    // ---------- 保存 / 恢复 ----------
    private void saveOnly() {
        ElderApp.store.saveLive(collectHomeRows());
        ElderApp.store.saveExtraLive(collectExtraRows());
        ElderApp.store.setBootAutostart(cbBoot.isChecked());
        ElderApp.store.setAutoRepair(cbAutoRepair.isChecked());
        captureBaseline();
        Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
    }

    private void save() {
        saveOnly();
        finish();
    }

    private void reset() {
        ElderApp.store.resetLive();
        renderChannelRows();
        refreshChannelBaseline();
        cbBoot.setChecked(true);
        setStartupMode(0);
        tvImportStatus.setText("已恢复默认 10 台并清空扩展列表，可点上方按钮更新直播源");
    }

    private void goHome() {
        confirmUnsaved(() -> {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
        });
    }
}
