package com.eldertv.launcher;

import android.app.Activity;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.ui.PlayerView;

import java.util.List;

/**
 * 直播播放器（v5.3 流畅优化）：
 * - ExoPlayer 大缓冲 + HLS 自适应码率，网络波动不易卡顿
 * - 播放期间持有 Wi-Fi 高性能锁，后台巡检避让，不与播放抢带宽
 * - 播放中频繁缓冲时自动切换更低码率/备用线路，无需老人操作
 */
public class PlayerActivity extends Activity {
    private PlayerView playerView;
    private ExoPlayer player;
    private WifiManager.WifiLock wifiLock;
    private TextView tvName, tvHint, tvMessage;
    private LinearLayout controlBar;
    private List<Channel> channels;
    private int currentIndex;
    private final Handler handler = new Handler();
    private AutoRepair repair;
    private final Runnable hideControls = () -> controlBar.setVisibility(View.GONE);
    private final Runnable hideName = () -> tvName.setVisibility(View.GONE);
    private final Runnable hideHint = () -> tvHint.setVisibility(View.GONE);

    private int smoothSwitchCount = 0;
    private boolean prepared = false;
    private boolean repairing = false;
    private boolean everRepaired = false;
    /** 默认 CDN 后台探活中：避免起播看门狗反复发起重复探测 */
    private boolean probingDefault = false;
    private final Runnable retryRepair = this::autoRepairCurrent;
    /** 无可用源时的退避重试间隔：5→10→20→30 秒，避免源全失效时持续空转 */
    private int repairRetryDelay = 5000;
    private long bufferingSince = 0;
    private long lastBufferAt = 0;
    private int bufferCountInWindow = 0;

    /**
     * 首次起播看门狗：低配电视首次打开播放页时，首页动效收尾、DNS/TCP 建连与首个 4MB 分片
     * 下载会叠加，不能在此时再起后台探测抢带宽。只要播放器仍在积极加载就静默等足 25 秒，
     * 真卡死（不再加载）才走换源。
     */
    private int stallExtends = 0;
    private final Runnable stallWatchdog = new Runnable() {
        @Override public void run() {
            if (prepared || repairing) return;
            int state = player.getPlaybackState();
            boolean loading = state == Player.STATE_BUFFERING || player.isLoading();
            if (loading) {
                if (stallExtends < 2) {
                    stallExtends++;
                    showHint("网络较慢，正在加载…", false);
                    handler.postDelayed(this, 8000);
                    return;
                }
                // 已积极加载 25 秒仍无画面：默认 CDN 是实测最优线路，继续等它缓冲出画，
                // 不再后台探测抢带宽，也不把主线路换成慢备用
                if (!channels.isEmpty() && currentIndex < channels.size()
                        && ChannelStore.isDefaultMainUrl(channels.get(currentIndex).url)) {
                    showHint("正在加载，请稍候…", false);
                    handler.postDelayed(this, 10000);
                    return;
                }
            }
            autoRepairCurrent();
        }
    };

    /** 单次缓冲超过 9 秒，主动换更稳的线路 */
    private final Runnable longBufferWatchdog = new Runnable() {
        @Override public void run() {
            if (bufferingSince > 0 && prepared && !repairing) smoothSwitch();
        }
    };

    private int pendingFirst = -1;
    private final Runnable pendingCommit = new Runnable() {
        @Override public void run() {
            if (pendingFirst >= 0) {
                int pos = pendingFirst - 1;
                pendingFirst = -1;
                if (pos >= 0 && pos < channels.size()) switchChannel(pos);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_player);
        repair = new AutoRepair(this);
        AutoRepair.setPlaybackActive(true);
        acquireWifiLock();

        playerView = findViewById(R.id.playerView);
        tvName = findViewById(R.id.tvName);
        tvHint = findViewById(R.id.tvHint);
        tvMessage = findViewById(R.id.tvMessage);
        controlBar = findViewById(R.id.controlBar);

        // 低配电视（1GB 内存 / 43 寸 1080p）：限制最高 1080p 与 1.5Mbps，
        // 避免个别 4K/高码率源把软解 CPU 打满；若直播源提供多档码率，只在中低码率档自适应
        DefaultTrackSelector trackSelector = new DefaultTrackSelector(this);
        trackSelector.setParameters(trackSelector.buildUponParameters()
                .setMaxVideoSize(1920, 1080)
                .setMaxVideoBitrate(1_500_000)
                .setForceHighestSupportedBitrate(false));

        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(this) {
            @Override
            protected AudioSink buildAudioSink(Context context, boolean enableFloatOutput,
                                               boolean enableAudioTrackPlaybackParams) {
                // 央视/卫视 IPTV 源平均响度约 -30dB，适度增益 +8dB 并软限幅
                return new DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(new AudioProcessor[]{new GainAudioProcessor()})
                        .build();
            }
        };
        // 网络层：连接超时 5s、读取超时恢复 Media3 默认 8s（HLS 分片生成间隔常 6~10 秒，
        // 6s 会让央视等源反复超时换线）；保留 http→https 跳转，UA 用 Media3 默认，
        // 与 v5.58 已验证的央视稳定播放表现一致
        DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(5000)
                .setReadTimeoutMs(8000)
                .setAllowCrossProtocolRedirects(true);
        DefaultDataSource.Factory dataSourceFactory =
                new DefaultDataSource.Factory(this, httpFactory);

        player = new ExoPlayer.Builder(this, renderersFactory)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSourceFactory))
                .setTrackSelector(trackSelector)
                .setLoadControl(new DefaultLoadControl.Builder()
                        // 央1/央视 CDN 为 10 秒 / 约 4MB 长分片：起播门槛 1 秒保证快出画，
                        // 最大缓冲 24s + 8MB 可同时预载后续 2 个分片，避免首次进台一顿一顿
                        // 与分片边界二次缓冲；重缓冲门槛 2s 过滤偶发抖动
                        .setBufferDurationsMs(1000, 24000, 1000, 1000)
                        .setTargetBufferBytes(8 * 1024 * 1024)
                        .setPrioritizeTimeOverSizeThresholds(true)
                        .build())
                .build();
        player.setAudioAttributes(AudioAttributes.DEFAULT, true);
        playerView.setPlayer(player);
        player.addListener(playerListener);

        channels = ElderApp.store.loadLive();
        ensureFixedMainLines();
        currentIndex = getIntent().getIntExtra("index", 0);
        if (currentIndex >= channels.size()) currentIndex = 0;

        findViewById(R.id.btnPrev).setOnClickListener(v -> switchChannel(wrap(currentIndex - 1)));
        findViewById(R.id.btnNext).setOnClickListener(v -> switchChannel(wrap(currentIndex + 1)));
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());

        playCurrent();
        showControls();
    }

    private final Player.Listener playerListener = new Player.Listener() {
        @Override
        public void onPlaybackStateChanged(int state) {
            if (state == Player.STATE_READY) {
                handler.removeCallbacks(stallWatchdog);
                handler.removeCallbacks(longBufferWatchdog);
                bufferingSince = 0;
                if (!prepared) {
                    prepared = true;
                    repairing = false;
                    Channel c = channels.get(currentIndex);
                    String label = (currentIndex + 1) + "  " + c.name;
                    showName(label, true);
                    if (everRepaired) {
                        everRepaired = false;
                        showHint("已自动更换直播源，正在播放", true);
                    } else if (smoothSwitchCount > 0) {
                        smoothSwitchCount = 0;
                        showHint("已切换到更流畅的线路", true);
                    } else {
                        showHint("方向键 ← → 换台   ·   确定键显示控制条   ·   返回键回到列表", true);
                    }
                }
            } else if (state == Player.STATE_BUFFERING) {
                if (prepared && !repairing) {
                    long now = System.currentTimeMillis();
                    if (now - lastBufferAt > 30000) bufferCountInWindow = 0;
                    lastBufferAt = now;
                    bufferCountInWindow++;
                    if (bufferingSince == 0) {
                        bufferingSince = now;
                        handler.postDelayed(longBufferWatchdog, 9000);
                    }
                    if (bufferCountInWindow >= 3) smoothSwitch();
                }
            }
        }

        @Override
        public void onPlayerError(PlaybackException error) {
            handler.removeCallbacks(stallWatchdog);
            handler.removeCallbacks(longBufferWatchdog);
            bufferingSince = 0;
            handlePlaybackError();
        }
    };

    private void handlePlaybackError() {
        if (ElderApp.store.isAutoRepair()) {
            autoRepairCurrent();
        } else {
            String label = (currentIndex + 1) + "  " + channels.get(currentIndex).name;
            showName(label, true);
            showHint(null, false);
            showMessage("这个频道暂时没有可用线路\n按 ← → 换台");
        }
    }

    private void acquireWifiLock() {
        try {
            WifiManager wm = (WifiManager) getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ElderTVPlayback");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Exception ignored) {}
    }

    private void releaseWifiLock() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Exception ignored) {}
        wifiLock = null;
    }

    private int wrap(int i) {
        if (channels.isEmpty()) return 0;
        return (i + channels.size()) % channels.size();
    }

    private void showMessage(String text) {
        tvMessage.setText(text);
        tvMessage.setVisibility(View.VISIBLE);
    }

    /** 顶部频道名：5 秒后自动消失，不挡画面 */
    private void showName(String text, boolean autoHide) {
        handler.removeCallbacks(hideName);
        if (text == null || text.isEmpty()) {
            tvName.setVisibility(View.GONE);
            return;
        }
        tvName.setText(text);
        tvName.setVisibility(View.VISIBLE);
        if (autoHide) handler.postDelayed(hideName, 5000);
    }

    /** 顶部操作提示：5 秒后自动消失，不挡画面 */
    private void showHint(String text, boolean autoHide) {
        handler.removeCallbacks(hideHint);
        if (text == null || text.isEmpty()) {
            tvHint.setVisibility(View.GONE);
            return;
        }
        tvHint.setText(text);
        tvHint.setVisibility(View.VISIBLE);
        if (autoHide) handler.postDelayed(hideHint, 5000);
    }

    /**
     * 每次进入播放页时把前 10 台锁定频道的主线路校准为默认高速 CDN。
     * 不依赖一次性升级迁移：即便旧版本残留被污染的主线路，也能一进台直接走最优线路，
     * 避免「先一顿一顿 → 触发换线 → 换完才流畅」；本页内自动换源后的重播不受影响。
     */
    private void ensureFixedMainLines() {
        boolean changed = false;
        for (Channel c : channels) {
            if (c == null) continue;
            String defUrl = ChannelStore.defaultUrlFor(c.name);
            if (defUrl != null && !defUrl.equals(c.url) && !ChannelStore.isBlockedUrl(defUrl)) {
                c.url = defUrl;
                changed = true;
            }
        }
        if (changed) ElderApp.store.saveLive(channels);
    }

    private void playCurrent() {
        tvMessage.setVisibility(View.GONE);
        handler.removeCallbacks(stallWatchdog);
        handler.removeCallbacks(longBufferWatchdog);
        prepared = false;
        repairing = false;
        bufferingSince = 0;
        bufferCountInWindow = 0;
        // 不再 stop() + clearMediaItems()：setMediaItem 由 ExoPlayer 内部复用解码器，
        // 换台不用完整销毁重建 MediaCodec，低配电视换台明显更快、内存抖动更小
        if (channels.isEmpty()) {
            player.stop();
            player.clearMediaItems();
            showName("暂无频道", false);
            showHint(null, false);
            showMessage("请到设置里导入直播源");
            return;
        }
        Channel c = channels.get(currentIndex);
        ElderApp.store.setLastChannelName(c.name);
        String label = (currentIndex + 1) + "  " + c.name;
        if (c.url == null || c.url.trim().isEmpty()) {
            if (ElderApp.store.isAutoRepair()) {
                autoRepairCurrent();
                return;
            }
            player.stop();
            player.clearMediaItems();
            showName(label, false);
            showHint(null, false);
            showMessage("该频道还没有地址\n按 ← → 换台");
            return;
        }
        showName(label, false);
        showHint("正在连接…", false);
        stallExtends = 0;
        player.setMediaItem(MediaItem.fromUri(c.url.trim()));
        player.prepare();
        player.play();
        handler.postDelayed(stallWatchdog, 9000);
    }

    /** 播放中反复缓冲：先实测线路吞吐，只有确实更优才切换，绝不盲目轮换备用 */
    private void smoothSwitch() {
        if (smoothSwitchCount >= 3 || repairing || !prepared) return;
        smoothSwitchNow();
    }

    private void smoothSwitchNow() {
        if (smoothSwitchCount >= 3 || repairing || !prepared) return;
        handler.removeCallbacks(longBufferWatchdog);
        bufferingSince = 0;
        bufferCountInWindow = 0;
        final Channel c = channels.get(currentIndex);
        // 前 10 台默认 CDN 已是实测最优线路：缓冲时并发探测只会抢走本就紧张的带宽，让中央 1 更卡
        if (ChannelStore.isDefaultMainUrl(c.url)) return;
        smoothSwitchCount++;
        showHint("网络不稳，正在选择更流畅的线路", false);
        repair.probeFasterLine(c, (best, currentAlive) -> {
            if (isFinishing() || isDestroyed()) return;
            if (TextUtils.isEmpty(best)) {
                // 主线路已是最优就保持不动；只有确认主线路失效时才走完整自动换源
                if (!currentAlive && ElderApp.store.isAutoRepair()) autoRepairCurrentNow();
                return;
            }
            if (currentIndex >= channels.size() || !c.name.equals(channels.get(currentIndex).name)) return;
            String oldUrl = c.url;
            if (best.equals(oldUrl)) return;
            c.url = best;
            if (c.backups != null) {
                c.backups.remove(best);
                if (!TextUtils.isEmpty(oldUrl)) {
                    c.backups.remove(oldUrl);
                    c.backups.add(0, oldUrl);
                }
            }
            ElderApp.store.saveLive(channels);
            playCurrent();
        });
    }

    /** 自动寻找可用直播源并立即重播；找不到就持续后台重扫重试，绝不让长辈自己搜索 */
    private void autoRepairCurrent() {
        if (channels.isEmpty() || currentIndex >= channels.size()) return;
        if (repairing || probingDefault) return;
        final Channel now = channels.get(currentIndex);
        if (prepared && ElderApp.store.isAutoRepair() && ChannelStore.isDefaultMainUrl(now.url)) {
            // 默认 CDN 已是最优线路：先不 stop 播放器，后台宽容探活确认是否真失效，
            // 只要还能连通就继续等缓冲，绝不因一次偶发卡顿把主线路换成慢速 IPTV
            probingDefault = true;
            repair.checkAlive(now.url, alive -> {
                probingDefault = false;
                if (isFinishing() || isDestroyed()) return;
                if (currentIndex >= channels.size() || !now.name.equals(channels.get(currentIndex).name)) return;
                if (alive) {
                    bufferingSince = 0;
                    bufferCountInWindow = 0;
                    showHint("网络较慢，正在缓冲…", false);
                    handler.postDelayed(prepared ? longBufferWatchdog : stallWatchdog, 9000);
                } else {
                    autoRepairCurrentNow();
                }
            });
            return;
        }
        autoRepairCurrentNow();
    }

    private void autoRepairCurrentNow() {
        if (channels.isEmpty() || currentIndex >= channels.size() || repairing) return;
        handler.removeCallbacks(retryRepair);
        repairing = true;
        prepared = false;
        handler.removeCallbacks(stallWatchdog);
        handler.removeCallbacks(longBufferWatchdog);
        bufferingSince = 0;
        player.stop();
        final Channel target = channels.get(currentIndex);
        final String label = (currentIndex + 1) + "  " + target.name;
        showName(label, false);
        showHint(null, false);
        showMessage("直播源暂时不可用\n正在自动扫描可用线路，请稍候…");

        repair.repairChannel(target, (fixed, detail) -> {
            if (isFinishing() || isDestroyed()) return;
            repairing = false;
            if (fixed) {
                everRepaired = true;
                repairRetryDelay = 5000;
                channels = ElderApp.store.loadLive();
                if (currentIndex >= channels.size()) currentIndex = 0;
                playCurrent();
            } else {
                showName(label, true);
                showHint(null, false);
                showMessage("正在自动扫描可用线路，请稍候…\n马上会自动重播，无需操作");
                handler.postDelayed(retryRepair, repairRetryDelay);
                repairRetryDelay = Math.min(30000, repairRetryDelay * 2);
            }
        });
    }

    @Override
    public void finish() {
        super.finish();
        // 低配电视省掉系统默认转场动画，回首页更快
        overridePendingTransition(0, 0);
    }

    private void switchChannel(int index) {
        handler.removeCallbacks(retryRepair);
        repairRetryDelay = 5000;
        currentIndex = index;
        everRepaired = false;
        smoothSwitchCount = 0;
        repairing = false;
        probingDefault = false;
        playCurrent();
        showControls();
    }

    private void showControls() {
        controlBar.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideControls);
        handler.postDelayed(hideControls, 6000);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int key = event.getKeyCode();
            int digit = -1;
            if (key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9) digit = key - KeyEvent.KEYCODE_0;
            else if (key >= KeyEvent.KEYCODE_NUMPAD_0 && key <= KeyEvent.KEYCODE_NUMPAD_9)
                digit = key - KeyEvent.KEYCODE_NUMPAD_0;
            if (digit >= 0) {
                if (pendingFirst >= 0) {
                    int num = pendingFirst * 10 + digit;
                    pendingFirst = -1;
                    handler.removeCallbacks(pendingCommit);
                    if (num - 1 >= 0 && num - 1 < channels.size()) switchChannel(num - 1);
                } else if (digit >= 1 && digit <= 9) {
                    if (channels.size() >= digit * 10) {
                        pendingFirst = digit;
                        handler.removeCallbacks(pendingCommit);
                        handler.postDelayed(pendingCommit, 800);
                    } else if (digit - 1 < channels.size()) {
                        switchChannel(digit - 1);
                    }
                }
                return true;
            }
            pendingFirst = -1;
            handler.removeCallbacks(pendingCommit);
            if (key == KeyEvent.KEYCODE_DPAD_LEFT) { switchChannel(wrap(currentIndex - 1)); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) { switchChannel(wrap(currentIndex + 1)); return true; }
            if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                    || key == KeyEvent.KEYCODE_NUMPAD_ENTER || key == KeyEvent.KEYCODE_MENU) {
                showControls();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(stallWatchdog);
        handler.removeCallbacks(longBufferWatchdog);
        handler.removeCallbacks(hideControls);
        handler.removeCallbacks(hideName);
        handler.removeCallbacks(hideHint);
        handler.removeCallbacks(pendingCommit);
        handler.removeCallbacks(retryRepair);
        if (player != null) {
            playerView.setPlayer(null);
            player.release();
            player = null;
        }
        releaseWifiLock();
        AutoRepair.setPlaybackActive(false);
        // 退出播放时不再立刻全量重扫 8 个公开源库，避免刚回首页就抢 CPU/网络导致卡顿
    }
}
