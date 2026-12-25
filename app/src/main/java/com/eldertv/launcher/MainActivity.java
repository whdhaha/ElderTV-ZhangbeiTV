package com.eldertv.launcher;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Outline;
import android.os.Bundle;
import android.os.Handler;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private TextView tvClock, tvDate, tvWeather, tvHint, tvStatus;
    private Button btnSettings;
    private View contentLayer, topBar, topSpacer, cardStage, cardViewport;
    private GridView gridView;
    private ChannelAdapter adapter;
    private List<Channel> channels = new ArrayList<>();

    private final Handler handler = new Handler();
    // 让浮起阴影严格贴合 14dp 圆角卡片，而不是被外发光层撑成矩形
    private static final ViewOutlineProvider CARD_OUTLINE = new ViewOutlineProvider() {
        @Override public void getOutline(View view, Outline outline) {
            int w = view.getWidth(), h = view.getHeight();
            if (w <= 0 || h <= 0) return;
            float radius = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 14,
                    view.getResources().getDisplayMetrics());
            outline.setRoundRect(0, 0, w, h, radius);
        }
    };
    private AutoRepair repair;
    private WeatherHelper weather;
    private FestiveEffectView festiveEffect;
    private VoicePrompt voicePrompt;
    private boolean patrolRunning = false;
    private boolean foreground = false;
    /** 停留在首页且无操作时，每 20 分钟轻声提醒一次怎么选台 */
    private static final long VOICE_REPEAT_MS = 20 * 60 * 1000L;
    private final Runnable voiceFirstTick = () -> {
        if (foreground) voicePrompt.playIfElapsed(VOICE_REPEAT_MS);
    };
    private final Runnable voiceRepeatTick = new Runnable() {
        @Override public void run() {
            if (foreground) {
                voicePrompt.play();
                handler.postDelayed(this, VOICE_REPEAT_MS);
            }
        }
    };
    private final Runnable clockTick = new Runnable() {
        @Override public void run() { updateClock(); handler.postDelayed(this, 30000); }
    };
    private final Runnable weatherTick = new Runnable() {
        @Override public void run() {
            if (foreground) weather.refresh(tvWeather);
            handler.postDelayed(this, 30 * 60 * 1000L);
        }
    };
    private final Runnable updateTick = new Runnable() {
        @Override public void run() {
            if (foreground && !AutoRepair.isPlaybackActive()) AutoUpdater.check(MainActivity.this, false);
            handler.postDelayed(this, 30 * 60 * 1000L);
        }
    };

    // 两位数频道选台：例如按 1 再按 0 打开第 10 个频道
    private int pendingFirst = -1;
    private final Runnable pendingCommit = new Runnable() {
        @Override public void run() {
            if (pendingFirst >= 0) {
                int pos = pendingFirst - 1;
                pendingFirst = -1;
                openChannel(pos);
            }
        }
    };
    private final Runnable hideStatus = () -> tvStatus.setText("");

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        repair = new AutoRepair(this);
        weather = new WeatherHelper(this);
        voicePrompt = new VoicePrompt(this);
        cleanupOldMismatchOnce();

        tvClock = findViewById(R.id.tvClock);
        tvDate = findViewById(R.id.tvDate);
        tvWeather = findViewById(R.id.tvWeather);
        tvHint = findViewById(R.id.tvHint);
        tvStatus = findViewById(R.id.tvStatus);
        btnSettings = findViewById(R.id.btnSettings);
        contentLayer = findViewById(R.id.contentLayer);
        topBar = findViewById(R.id.topBar);
        topSpacer = findViewById(R.id.topSpacer);
        cardStage = findViewById(R.id.cardStage);
        cardViewport = findViewById(R.id.cardViewport);
        gridView = findViewById(R.id.gridView);
        festiveEffect = findViewById(R.id.festiveEffect);

        adapter = new ChannelAdapter();
        gridView.setAdapter(adapter);
        gridView.setOnItemClickListener((parent, view, position, id) -> openChannel(position));
        topBar.post(this::fitTopBar);

        btnSettings.setOnClickListener(v -> {
            startActivity(new Intent(this, SettingsActivity.class));
            overridePendingTransition(0, 0);
        });

        updateClock();
        // 先显示缓存天气，按需刷新（10 分钟节流），不再在开机首屏强制联网抢带宽
        weather.showAndRefresh(tvWeather, false);
        handler.postDelayed(clockTick, 30000);
        handler.postDelayed(weatherTick, 30 * 60 * 1000L);
        handler.postDelayed(updateTick, 30 * 60 * 1000L);
        // 开机/回到首页后延迟检查远程更新，错开首屏动效、天气与巡检，全程后台静默
        handler.postDelayed(() -> {
            if (foreground && !AutoRepair.isPlaybackActive()) AutoUpdater.check(this, false);
        }, 45000);
        // 按用户在设置里选择的「打开软件后直接进入」跳转，默认仍停留在首页
        handler.postDelayed(this::applyStartupMode, 150);
    }

    /** 0=首页选台，1=中央一套，2=上次停留的频道；找不到目标时安全留在首页 */
    private void applyStartupMode() {
        int mode = ElderApp.store.getStartupMode();
        if (mode == 0 || isFinishing()) return;
        List<Channel> list = ElderApp.store.loadLive();
        int target = -1;
        if (mode == 1) {
            for (int i = 0; i < list.size(); i++) {
                if ("中央一套".equals(list.get(i).name)) { target = i; break; }
            }
        } else if (mode == 2) {
            String last = ElderApp.store.getLastChannelName();
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).name != null && list.get(i).name.equals(last)) { target = i; break; }
            }
        }
        if (target < 0 || list.get(target).url == null || list.get(target).url.trim().isEmpty()) return;
        channels = list;
        openChannel(target);
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        festiveEffect.resume();
        weather.showAndRefresh(tvWeather, false);
        loadChannels();
        maybeAutoPatrol();
        handler.removeCallbacks(voiceFirstTick);
        handler.removeCallbacks(voiceRepeatTick);
        handler.postDelayed(voiceFirstTick, 8000);
        handler.postDelayed(voiceRepeatTick, VOICE_REPEAT_MS);
    }

    @Override
    protected void onPause() {
        foreground = false;
        festiveEffect.pause();
        handler.removeCallbacks(voiceFirstTick);
        handler.removeCallbacks(voiceRepeatTick);
        voicePrompt.stop();
        super.onPause();
    }

    /** 长辈正在按遥控器时不打断，等待 20 分钟无操作再提醒 */
    private void resetVoiceRepeat() {
        handler.removeCallbacks(voiceFirstTick);
        handler.removeCallbacks(voiceRepeatTick);
        if (foreground) handler.postDelayed(voiceRepeatTick, VOICE_REPEAT_MS);
    }

    /** 升级到 v5.2 时，把被旧版误换成其它频道的默认频道恢复回来 */
    private void cleanupOldMismatchOnce() {
        SharedPreferences sp = getSharedPreferences("eldertv_prefs", MODE_PRIVATE);
        if (!sp.getBoolean("cleanup_v52", false)) {
            sp.edit().putBoolean("cleanup_v52", true).apply();
            repair.cleanupMismatched();
        }
    }

    /** 低配电视放宽巡检频率、每次只检少量频道并轮换，避免周期性占满 CPU 与网络 */
    private void maybeAutoPatrol() {
        if (!ElderApp.store.isAutoRepair() || patrolRunning || AutoRepair.isPlaybackActive()) return;
        long now = System.currentTimeMillis();
        boolean lowEnd = AutoRepair.isLowEndDevice();
        long interval = lowEnd ? 20 * 60 * 1000L : 8 * 60 * 1000L;
        if (now - ElderApp.store.getLastPatrol() < interval) return;
        final int batch = lowEnd ? 3 : 8;
        patrolRunning = true;
        ElderApp.store.setLastPatrol(now);
        SharedPreferences sp = getSharedPreferences("eldertv_prefs", MODE_PRIVATE);
        final int start = Math.max(0, sp.getInt("patrol_cursor", 0));
        repair.patrol(batch, start, (checked, broken, fixed) -> {
            patrolRunning = false;
            int total = channels.size();
            if (total > 0) sp.edit().putInt("patrol_cursor", (start + batch) % total).apply();
            if (fixed > 0) {
                loadChannels();
                tvStatus.setText("已自动修复 " + fixed + " 个失效频道");
                handler.removeCallbacks(hideStatus);
                handler.postDelayed(hideStatus, 3000);
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(clockTick);
        handler.removeCallbacks(weatherTick);
        handler.removeCallbacks(updateTick);
        handler.removeCallbacks(pendingCommit);
        handler.removeCallbacks(hideStatus);
        handler.removeCallbacks(voiceFirstTick);
        handler.removeCallbacks(voiceRepeatTick);
        festiveEffect.pause();
        voicePrompt.stop();
    }

    private void updateClock() {
        Date now = new Date();
        tvClock.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(now));
        tvDate.setText(new SimpleDateFormat("yyyy年M月d日  E", Locale.getDefault()).format(now));
    }

    private static boolean sameChannels(List<Channel> a, List<Channel> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Channel x = a.get(i), y = b.get(i);
            if (x == null || y == null) {
                if (x != y) return false;
            } else if (!String.valueOf(x.name).equals(String.valueOf(y.name))
                    || !String.valueOf(x.url).equals(String.valueOf(y.url))) {
                return false;
            }
        }
        return true;
    }

    private void loadChannels() {
        List<Channel> next = ElderApp.store.loadLive();
        boolean changed = !sameChannels(channels, next);
        channels = next;
        // 从播放页返回且直播源没变时，不重刷整个 GridView，回首页更快更跟手
        if (!changed) return;
        adapter.notifyDataSetChanged();
        gridView.post(() -> {
            fitTopBar();
            fitGridHeight();
            if (gridView.getChildCount() > 0) gridView.getChildAt(0).requestFocus();
        });
    }

    /** 顶部栏浮在最上层，用等高占位把卡片舞台压到顶部栏下方，绝不重叠 */
    private void fitTopBar() {
        int h = topBar.getHeight();
        if (h <= 0) return;
        ViewGroup.LayoutParams sp = topSpacer.getLayoutParams();
        if (sp.height != h) {
            sp.height = h;
            topSpacer.setLayoutParams(sp);
            topSpacer.post(this::fitGridHeight);
        }
    }

    /** 卡片视窗固定在居中区域：内容放得下时贴合内容居中，超出时视窗高度不变、只在视窗内滚动 */
    private void fitGridHeight() {
        int maxH = cardStage.getHeight();
        if (maxH <= 0 || channels.isEmpty()) return;
        float d = getResources().getDisplayMetrics().density;
        int itemH = Math.round(96 * d); // 与 grid_item.xml 的 96dp 一致
        int gap = Math.round(14 * d);   // 与 activity_main.xml 的 verticalSpacing 14dp 一致
        int rows = (channels.size() + 2) / 3;
        int padV = cardViewport.getPaddingTop() + cardViewport.getPaddingBottom();
        int need = rows * itemH + Math.max(0, rows - 1) * gap + padV;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) cardViewport.getLayoutParams();
        int target = Math.min(need, maxH);
        if (lp.height != target) {
            lp.height = target;
            cardViewport.setLayoutParams(lp);
        }
    }

    private void openChannel(int position) {
        pendingFirst = -1;
        handler.removeCallbacks(pendingCommit);
        if (position < 0 || position >= channels.size()) {
            tvStatus.setText("没有这个频道");
            handler.removeCallbacks(hideStatus);
            handler.postDelayed(hideStatus, 3000);
            return;
        }
        Channel c = channels.get(position);
        if (c.url == null || c.url.trim().isEmpty()) {
            tvStatus.setText("「" + c.name + "」还没有直播地址，请到设置里导入直播源");
            handler.removeCallbacks(hideStatus);
            handler.postDelayed(hideStatus, 3000);
            return;
        }
        tvStatus.setText("");
        Intent i = new Intent(this, PlayerActivity.class);
        i.putExtra("index", position);
        startActivity(i);
        overridePendingTransition(0, 0);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            resetVoiceRepeat();
            int key = event.getKeyCode();
            int digit = -1;
            if (key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9) digit = key - KeyEvent.KEYCODE_0;
            else if (key >= KeyEvent.KEYCODE_NUMPAD_0 && key <= KeyEvent.KEYCODE_NUMPAD_9)
                digit = key - KeyEvent.KEYCODE_NUMPAD_0;
            if (digit >= 0) {
                if (pendingFirst >= 0) {
                    // 第二位数字：组成两位频道号，例如 1 + 0 = 第 10 个频道
                    int num = pendingFirst * 10 + digit;
                    pendingFirst = -1;
                    handler.removeCallbacks(pendingCommit);
                    openChannel(num - 1);
                } else if (digit >= 1 && digit <= 9) {
                    // 存在两位数频道时短暂等待第二位输入，否则立即打开
                    if (channels.size() >= digit * 10) {
                        pendingFirst = digit;
                        handler.removeCallbacks(pendingCommit);
                        handler.postDelayed(pendingCommit, 800);
                    } else {
                        openChannel(digit - 1);
                    }
                }
                return true;
            }
            if (pendingFirst >= 0) {
                pendingFirst = -1;
                handler.removeCallbacks(pendingCommit);
            }
            if (key == KeyEvent.KEYCODE_SETTINGS || key == KeyEvent.KEYCODE_MENU) {
                startActivity(new Intent(this, SettingsActivity.class));
                overridePendingTransition(0, 0);
                return true;
            }
            // 遥控器确定键：只要焦点不在「设置」按钮上，就打开当前选中的频道
            if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                    || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                View focus = getCurrentFocus();
                if (focus != null && focus.getId() == R.id.btnSettings) {
                    return super.dispatchKeyEvent(event);
                }
                int pos = gridView.getSelectedItemPosition();
                if (pos < 0) pos = 0;
                openChannel(pos);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private static class CardHolder {
        TextView no, text, digit;
        int position;
    }

    private class ChannelAdapter extends BaseAdapter {
        private final LayoutInflater inflater = LayoutInflater.from(MainActivity.this);
        // 右下角花朵配色：粉/金/白/粉 四张一循环（与效果图一致），第 11 台起继续按序号循环
        // 三套卡片背景（含花朵）都是静态 9-patch 资源、随布局在 XML 里指定，运行时不再叠加任何图层/花朵位图
        private final int[] layouts = {
                R.layout.grid_item_pink, R.layout.grid_item_gold,
                R.layout.grid_item_white, R.layout.grid_item_pink
        };
        // 复用 ViewHolder 与点击监听，滚动/刷新时不做重复 findViewById，减少 GC 卡顿
        private final View.OnClickListener cardClick = v -> {
            CardHolder h = (CardHolder) v.getTag();
            if (h != null) openChannel(h.position);
        };

        @Override public int getCount() { return channels.size(); }
        @Override public Object getItem(int p) { return channels.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public int getViewTypeCount() { return layouts.length; }
        @Override public int getItemViewType(int position) { return position % layouts.length; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            CardHolder h;
            if (v == null) {
                v = inflater.inflate(layouts[position % layouts.length], parent, false);
                v.setOutlineProvider(CARD_OUTLINE);
                v.setClipToOutline(false);
                h = new CardHolder();
                h.no = v.findViewById(R.id.itemNo);
                h.text = v.findViewById(R.id.itemText);
                h.digit = v.findViewById(R.id.itemDigit);
                v.setTag(h);
                // 直接给按钮绑定点击，避免 GridView 子 View 消费事件导致点击/确定键无效
                v.setOnClickListener(cardClick);
            } else {
                h = (CardHolder) v.getTag();
            }
            h.position = position;
            Channel c = channels.get(position);
            h.no.setText(String.valueOf(position + 1));
            h.text.setText(c.name);
            h.digit.setText("按遥控器数字" + (position + 1));
            return v;
        }
    }
}
