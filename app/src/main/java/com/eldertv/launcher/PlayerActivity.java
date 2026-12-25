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
    private final Runnable retryRepair = this::autoRepairCurrent;
    /** 无可用源时的退避重试间隔：5→10→20→30 秒，避免源全失效时持续空转 */
    private int repairRetryDelay = 5000;
    private long bufferingSince = 0;
    private long lastBufferAt = 0;
    private int bufferCountInWindow = 0;

    /** 首次起播 9 秒仍无画面才检查；若仍在积极加载，再宽限 7 秒，兼顾低配电视起播慢与坏源快速切换 */
    private int stallExtends = 0;
    private final Runnable stallWatchdog = new Runnable() {
        @Override public void run() {
            if (prepared || repairing) return;
            int state = player.getPlaybackState();
            if (stallExtends < 1 && (state == Player.STATE_BUFFERING || player.isLoading())) {
                stallExtends++;
                showHint("网络较慢，正在加载…", false);
                handler.postDelayed(this, 7000);
                return;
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
        // 网络层提速：Media3 默认连接/读取超时各 8 秒，慢源会长时间占着不起播也不换线；
        // 收紧到连接 3s / 读取 6s（两次数据到达间隔），坏源更快触发自动换源；
        // 统一 UA 与源探测一致、允许 http→https 跳转，避免部分源站对默认 UA 限速或 302 失败
        DefaultHttpDataSource.Factory httpFactory = new DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(3000)
                .setReadTimeoutMs(6000)
                .setAllowCrossProtocolRedirects(true)
                .setUserAgent("okhttp/4.9");
        DefaultDataSource.Factory dataSourceFactory =
                new DefaultDataSource.Factory(this, httpFactory);

        player = new ExoPlayer.Builder(this, renderersFactory)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSourceFactory))
                .setTrackSelector(trackSelector)
                .setLoadControl(new DefaultLoadControl.Builder()
                        // 起播门槛保持短（快出画），最大缓冲与内存目标放宽到 12s / 4MB，
                        // 抗网络波动、减少二次缓冲；1GB 内存电视完全承受得住
                        .setBufferDurationsMs(1000, 12000, 500, 1000)
                        .setTargetBufferBytes(4 * 1024 * 1024)
                        .setPrioritizeTimeOverSizeThresholds(true)
                        .build())
                .build();
        player.setAudioAttributes(AudioAttributes.DEFAULT, true);
        playerView.setPlayer(player);
        player.addListener(playerListener);

        channels = ElderApp.store.loadLive();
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

    /** 播放中反复缓冲：切换备用线路或自动换源 */
    private void smoothSwitch() {
        if (smoothSwitchCount >= 3 || repairing || !prepared) return;
        smoothSwitchNow();
    }

    private void smoothSwitchNow() {
        if (smoothSwitchCount >= 3 || repairing || !prepared) return;
        smoothSwitchCount++;
        handler.removeCallbacks(longBufferWatchdog);
        bufferingSince = 0;
        bufferCountInWindow = 0;
        final Channel c = channels.get(currentIndex);
        if (c.backups != null && !c.backups.isEmpty()) {
            final String backup = c.backups.get(0);
            if (!backup.equals(c.url) && !ChannelStore.isBlockedUrl(backup)) {
                showHint("网络不稳，正在切换更流畅的线路", false);
                handler.postDelayed(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    String oldUrl = c.url;
                    c.url = backup;
                    c.backups.remove(0);
                    if (!TextUtils.isEmpty(oldUrl)) c.backups.add(oldUrl);
                    ElderApp.store.saveLive(channels);
                    playCurrent();
                }, 100);
                return;
            }
        }
        autoRepairCurrent();
    }

    /** 自动寻找可用直播源并立即重播；找不到就持续后台重扫重试，绝不让长辈自己搜索 */
    private void autoRepairCurrent() {
        if (channels.isEmpty() || currentIndex >= channels.size()) return;
        if (repairing) return;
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
