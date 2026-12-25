package com.eldertv.launcher;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.provider.Settings;
import android.util.AttributeSet;
import android.view.Choreographer;
import android.view.View;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

/**
 * 首页新春背景动效层（位于频道卡片之下）：
 * 1) 直接绘制新春背景图，并让底部花带、左右两侧花簇及上角牡丹/灯笼按连续相位轻轻摇曳；
 *    使用同一摆动场与细竖条切片，相邻条带位移连续，无接缝、无重影；
 * 2) 金色烟花从底部升空，到上部后绽放成放射状光点并缓缓飘落；
 * 3) 牡丹花从底部花带缓缓飘起，花瓣由花苞逐层张开、轻微摇摆旋转后淡出。
 * 克制亮度与粒子数，不影响长辈阅读与遥控器操作。
 */
public class FestiveEffectView extends View {

    private static final float FRAME_INTERVAL_MS = 1000f / 30f;
    private static final float LOW_END_FRAME_INTERVAL_MS = 1000f / 15f; // 1GB 内存电视：15fps 足够柔和，CPU 占用减半
    private static final int MAX_ROCKETS = 3;
    private static final int MAX_BURSTS = 4;
    private static final int MAX_FLOWERS = 6;
    private static final int LOW_END_MAX_ROCKETS = 2;
    private static final int LOW_END_MAX_BURSTS = 2;
    private static final int LOW_END_MAX_FLOWERS = 3;

    private static final int[][] PALETTES = {
            {0xFFF48FB1, 0xFFF8BBD0, 0xFFFFE3EC, 0xFFFFD54F}, // 粉牡丹
            {0xFFF6C445, 0xFFFFE082, 0xFFFFF5C4, 0xFFE68A00}, // 金牡丹
            {0xFFFFF6E5, 0xFFFFE4C4, 0xFFFFD1B3, 0xFFF6C445}, // 白牡丹
            {0xFFE53935, 0xFFFF7043, 0xFFFFC1A6, 0xFFFFD54F}  // 红牡丹
    };
    private static final int[] FIREWORK_COLORS = {
            0xFFFFE082, 0xFFFFD54F, 0xFFFFF8E1, 0xFFFFAB91, 0xFFFFCCBC, 0xFFFFECB3,
            0xFFFFD740, 0xFFFF8A65, 0xFFFFF59D, 0xFFFFC107
    };

    /**
     * 花朵摇曳场：共享同一角度函数，底部花带与左右下花簇在交界处位移完全一致，不会出现裂缝。
     * 每条竖条以 pivotYNorm 所在水平线为锚点旋转，越远离锚点摆幅越大，符合花枝受风的自然形态。
     */
    private static final SwayBand[] SWAY_BANDS = {
            new SwayBand(0.000f, 1.000f, 0.760f, 1.000f, 1.0f, 3.2f, 4.0f, 0.025f, 0f),
            new SwayBand(0.000f, 0.225f, 0.480f, 0.760f, 1.0f, 3.2f, 4.0f, 0.025f, 0f),
            new SwayBand(0.775f, 1.000f, 0.480f, 0.760f, 1.0f, 3.2f, 4.0f, 0.025f, 0f),
            new SwayBand(0.000f, 0.250f, 0.000f, 0.260f, 0.0f, 1.7f, 4.8f, 0.025f, 0.6f),
            new SwayBand(0.750f, 1.000f, 0.000f, 0.260f, 0.0f, 1.7f, 4.8f, 0.025f, 0.6f)
    };

    private final Random random = new Random();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    // 背景已预缩放到视图尺寸，1:1 绘制不需要 FILTER_BITMAP_FLAG，省掉每帧双线性采样
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path petalPath = new Path();
    private final Rect srcRect = new Rect();
    private final Rect dstRect = new Rect();

    /** 只保留与 View 等尺寸的预缩放背景，避免每帧全屏缩放 1920x1080 原图 */
    private Bitmap displayBitmap;
    private boolean lowEnd = false;
    private float frameIntervalMs = FRAME_INTERVAL_MS;
    private int maxRockets = MAX_ROCKETS;
    private int maxBursts = MAX_BURSTS;
    private int maxFlowers = MAX_FLOWERS;

    private final List<Rocket> rockets = new ArrayList<>();
    private final List<Burst> bursts = new ArrayList<>();
    private final List<Flower> flowers = new ArrayList<>();

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!running) return;
            long nowMs = frameTimeNanos / 1_000_000L;
            if (lastFrameMs == 0) lastFrameMs = nowMs - (long) FRAME_INTERVAL_MS;
            float dt = (nowMs - lastFrameMs) / 1000f;
            if (dt >= frameIntervalMs / 1000f) {
                lastFrameMs = nowMs;
                step(Math.min(dt, 0.08f));
                invalidate();
            }
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private boolean running = false;
    /** 页面是否希望动效运行：首次 onResume 早于布局完成时先记住意图，等 onSizeChanged 再启动 */
    private boolean wanted = false;
    private boolean reduceMotion = false;
    private long lastFrameMs = 0;
    private float nextFireworkAt = 0.25f;
    private float nextFlowerAt = 0.8f;
    private float elapsed = 0f;
    private float density = 1f;
    private float width = 0f;
    private float height = 0f;

    public FestiveEffectView(Context context) {
        super(context);
        init();
    }

    public FestiveEffectView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public FestiveEffectView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        density = getResources().getDisplayMetrics().density;
        // 1GB 内存 / 小堆电视自动降频减粒子：保持同样的花朵摇曳与烟花观感，不重装点
        try {
            ActivityManager am = (ActivityManager) getContext().getSystemService(Context.ACTIVITY_SERVICE);
            lowEnd = (am != null && am.getMemoryClass() <= 128)
                    || Runtime.getRuntime().maxMemory() < 256L * 1024 * 1024;
        } catch (Exception ignored) {
            lowEnd = false;
        }
        if (lowEnd) {
            frameIntervalMs = LOW_END_FRAME_INTERVAL_MS;
            maxRockets = LOW_END_MAX_ROCKETS;
            maxBursts = LOW_END_MAX_BURSTS;
            maxFlowers = LOW_END_MAX_FLOWERS;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            try {
                reduceMotion = Settings.Global.getFloat(getContext().getContentResolver(),
                        Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
            } catch (Exception ignored) {
                reduceMotion = false;
            }
        }
        setWillNotDraw(false);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (displayBitmap == null && width > 0 && height > 0) loadBackground();
    }

    @Override
    protected void onDetachedFromWindow() {
        // 退出应用时及时释放 1080p 背景位图，给 1GB 内存电视留出空间
        pause();
        if (displayBitmap != null) {
            displayBitmap.recycle();
            displayBitmap = null;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        width = w;
        height = h;
        loadBackground();
        reset();
        invalidate();
        if (wanted && !running) resume();
    }

    /** 与 ImageView centerCrop 完全一致的映射：一次性预缩放到 View 尺寸，之后每帧按 1:1 绘制 */
    private void loadBackground() {
        if (displayBitmap != null) {
            displayBitmap.recycle();
            displayBitmap = null;
        }
        int vw = Math.round(width), vh = Math.round(height);
        if (vw <= 0 || vh <= 0) return;
        Bitmap src = BitmapFactory.decodeResource(getResources(), R.drawable.bg_newyear);
        if (src == null) return;
        float scale = Math.max(vw / (float) src.getWidth(), vh / (float) src.getHeight());
        int dw = Math.max(vw, Math.round(src.getWidth() * scale));
        int dh = Math.max(vh, Math.round(src.getHeight() * scale));
        int ox = (dw - vw) / 2;
        int oy = (dh - vh) / 2;
        // 尺寸正好一致时直接复用解码结果，不多占一份内存
        if (dw == src.getWidth() && dh == src.getHeight() && ox == 0 && oy == 0) {
            displayBitmap = src;
            return;
        }
        // 单次绘制到与 View 等尺寸的位图：相比「先全图缩放再裁剪」少一次全图拷贝，
        // 首屏解码内存峰值从 3 张全图降到 2 张，1080p 裁切映射仍与 centerCrop 一致
        Bitmap out = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
        Matrix matrix = new Matrix();
        matrix.setScale(scale, scale);
        matrix.postTranslate(-ox, -oy);
        Paint decodePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        new Canvas(out).drawBitmap(src, matrix, decodePaint);
        src.recycle();
        displayBitmap = out;
    }

    private float toBitmapX(float screenX) {
        return Math.max(0f, Math.min(width, screenX));
    }

    private float toBitmapY(float screenY) {
        return Math.max(0f, Math.min(height, screenY));
    }

    public void resume() {
        wanted = true;
        if (reduceMotion || width <= 0 || height <= 0) return;
        if (running) return;
        running = true;
        lastFrameMs = 0;
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    public void pause() {
        wanted = false;
        running = false;
        Choreographer.getInstance().removeFrameCallback(frameCallback);
    }

    private void reset() {
        rockets.clear();
        bursts.clear();
        flowers.clear();
        elapsed = 0f;
        nextFireworkAt = 0.25f;
        nextFlowerAt = 0.8f;
    }

    private float dp(float value) {
        return value * density;
    }

    private void step(float dt) {
        elapsed += dt;

        if (elapsed >= nextFireworkAt && rockets.size() < maxRockets) {
            spawnRocket();
            nextFireworkAt = elapsed + (lowEnd ? 2.2f : 1.6f) + random.nextFloat() * 1.2f;
        }
        if (elapsed >= nextFlowerAt && flowers.size() < maxFlowers) {
            spawnFlower();
            nextFlowerAt = elapsed + (lowEnd ? 2.6f : 2.0f) + random.nextFloat() * 1.4f;
        }

        // 烟花升空
        for (Iterator<Rocket> it = rockets.iterator(); it.hasNext(); ) {
            Rocket r = it.next();
            r.age += dt;
            r.t = Math.min(1f, r.age / r.duration);
            float ease = 1f - (1f - r.t) * (1f - r.t) * (1f - r.t);
            r.x = r.startX + (float) Math.sin(r.t * Math.PI) * r.drift;
            r.y = r.startY + (r.targetY - r.startY) * ease;
            r.trail.add(new float[]{r.x, r.y});
            if (r.trail.size() > 7) r.trail.remove(0);
            if (r.t >= 1f) {
                spawnBurst(r.x, r.y);
                it.remove();
            }
        }

        // 绽放粒子
        for (Iterator<Burst> it = bursts.iterator(); it.hasNext(); ) {
            Burst b = it.next();
            b.age += dt;
            float drag = (float) Math.pow(0.978, dt * 60f);
            for (Iterator<Spark> si = b.sparks.iterator(); si.hasNext(); ) {
                Spark s = si.next();
                s.x += s.vx * dt;
                s.y += s.vy * dt;
                s.vy += dp(75f) * dt;
                s.vx *= drag;
                s.vy *= drag;
                s.age += dt;
                if (s.age >= s.life) si.remove();
            }
            if (b.age >= b.life) it.remove();
        }

        // 牡丹飘起与张开
        for (Iterator<Flower> it = flowers.iterator(); it.hasNext(); ) {
            Flower f = it.next();
            f.age += dt;
            f.baseY -= f.riseSpeed * dt;
            f.x = f.baseX + (float) Math.sin(f.age * f.swayFreq + f.phase) * f.swayAmp;
            f.rotation += f.rotSpeed * dt;
            f.bloom = Math.min(1f, f.bloom + dt / f.bloomDuration);
            if (f.age >= f.life) it.remove();
        }
    }

    private void spawnRocket() {
        Rocket r = new Rocket();
        r.startX = width * (0.06f + random.nextFloat() * 0.88f);
        r.startY = height + dp(20f);
        r.x = r.startX;
        r.y = r.startY;
        // 绽放点偏画面上部，尽量避开中部频道卡片区
        r.targetY = height * (0.06f + random.nextFloat() * 0.26f);
        r.drift = (random.nextFloat() - 0.5f) * width * 0.14f;
        r.duration = 0.80f + random.nextFloat() * 0.40f;
        r.color = FIREWORK_COLORS[random.nextInt(FIREWORK_COLORS.length)];
        rockets.add(r);
    }

    private void spawnBurst(float cx, float cy) {
        Burst b = new Burst();
        b.x = cx;
        b.y = cy;
        b.life = 1.55f;
        int count = lowEnd ? 14 + random.nextInt(8) : 26 + random.nextInt(14);
        float radiusScale = 0.90f + random.nextFloat() * 0.45f;
        for (int i = 0; i < count; i++) {
            double angle = (Math.PI * 2 * i) / count + (random.nextFloat() - 0.5f) * 0.14;
            float speed = (dp(65f) + random.nextFloat() * dp(50f)) * radiusScale;
            Spark s = new Spark();
            s.x = cx;
            s.y = cy;
            s.dirX = (float) Math.cos(angle);
            s.dirY = (float) Math.sin(angle);
            s.vx = s.dirX * speed;
            s.vy = s.dirY * speed;
            s.life = 0.9f + random.nextFloat() * 0.6f;
            s.size = dp(1.4f + random.nextFloat() * 1.1f);
            s.color = FIREWORK_COLORS[random.nextInt(FIREWORK_COLORS.length)];
            b.sparks.add(s);
        }
        bursts.add(b);
        if (bursts.size() > maxBursts) bursts.remove(0);
    }

    private void spawnFlower() {
        Flower f = new Flower();
        f.size = dp(22f + random.nextFloat() * 15f);
        // 从底部花带附近升起，略偏两侧，中间卡片区留出呼吸空间
        float lane = random.nextFloat();
        if (lane < 0.38f) f.baseX = width * (0.04f + random.nextFloat() * 0.18f);
        else if (lane < 0.76f) f.baseX = width * (0.78f + random.nextFloat() * 0.18f);
        else f.baseX = width * (0.25f + random.nextFloat() * 0.50f);
        f.x = f.baseX;
        f.baseY = height + f.size * 0.8f;
        f.riseSpeed = dp(30f) + random.nextFloat() * dp(22f);
        f.swayAmp = dp(10f + random.nextFloat() * 18f);
        f.swayFreq = 0.5f + random.nextFloat() * 0.45f;
        f.phase = random.nextFloat() * 6.28f;
        f.rotSpeed = (random.nextFloat() - 0.5f) * 22f;
        f.bloomDuration = 2.0f + random.nextFloat() * 0.8f;
        f.life = (height + f.size) / f.riseSpeed;
        f.palette = PALETTES[random.nextInt(PALETTES.length)];
        f.maxAlpha = 0.48f + random.nextFloat() * 0.18f;
        flowers.add(f);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (width <= 0 || height <= 0) return;
        drawBackground(canvas);
        drawFlowers(canvas);
        drawFireworks(canvas);
    }

    /** 绘制新春背景并让底部花带与两侧花朵随风轻轻摆动 */
    private void drawBackground(Canvas canvas) {
        if (displayBitmap == null) return;
        bgPaint.setAlpha(255);
        canvas.drawBitmap(displayBitmap, 0, 0, bgPaint);
        if (!running || reduceMotion) return;

        // 低配电视放宽切片宽度：摆动依然连续，但每帧 drawBitmap 次数降到原来的约 1/3
        float sliceWidthScale = lowEnd ? 3f : 1f;
        for (SwayBand band : SWAY_BANDS) {
            float omega = (float) (Math.PI * 2.0 / band.period);
            int slices = Math.max(1, (int) Math.ceil((band.nx1 - band.nx0) / (band.sliceWidth * sliceWidthScale)));
            float step = (band.nx1 - band.nx0) / slices;
            for (int i = 0; i < slices; i++) {
                float nx0 = band.nx0 + i * step;
                float nx1 = Math.min(band.nx1, nx0 + step);
                float nxCenter = (nx0 + nx1) * 0.5f;
                // 相位沿水平方向缓慢推进：同一条带内角度统一，相邻条带角度平滑过渡
                float angle = band.ampDeg * (float) Math.sin(
                        omega * elapsed + (float) Math.PI * nxCenter + band.phaseOffset);
                if (Math.abs(angle) < 0.02f) continue;

                float dx0 = nx0 * width;
                float dx1 = nx1 * width;
                float dy0 = band.ny0 * height;
                float dy1 = band.ny1 * height;
                srcRect.set(Math.round(toBitmapX(dx0)), Math.round(toBitmapY(dy0)),
                        Math.round(toBitmapX(dx1)), Math.round(toBitmapY(dy1)));
                if (srcRect.width() <= 0 || srcRect.height() <= 0) continue;
                // 目标条带左右各扩 1px 与相邻条带重叠，旋转时不会出现细缝
                dstRect.set(Math.round(dx0) - 1, Math.round(dy0),
                        Math.round(dx1) + 1, Math.round(dy1));

                float pivotX = (dx0 + dx1) * 0.5f;
                float pivotY = band.pivotYNorm * height;
                canvas.save();
                canvas.translate(pivotX, pivotY);
                canvas.rotate(angle);
                canvas.translate(-pivotX, -pivotY);
                canvas.drawBitmap(displayBitmap, srcRect, dstRect, bgPaint);
                canvas.restore();
            }
        }
    }

    private void drawFlowers(Canvas canvas) {
        for (Flower f : flowers) {
            float fadeIn = Math.min(1f, f.age / 1.2f);
            float fadeOut = Math.min(1f, (f.life - f.age) / 2.8f);
            float alpha = f.maxAlpha * Math.max(0f, Math.min(fadeIn, fadeOut));
            if (alpha <= 0.01f) continue;
            drawBloomingFlower(canvas, f, alpha);
        }
    }

    private void drawBloomingFlower(Canvas canvas, Flower f, float alpha) {
        float bloom = easeOutCubic(f.bloom);
        int[] colors = f.palette;
        int outerPetals = lowEnd ? 5 : 7;
        int innerPetals = lowEnd ? 3 : 5;
        float spread = 0.22f + 0.78f * bloom; // 花苞 -> 完全张开
        float petalLen = f.size * 0.62f * spread;
        float petalWid = f.size * 0.30f * (0.35f + 0.65f * bloom);

        canvas.save();
        canvas.translate(f.x, f.baseY);
        canvas.rotate(f.rotation + (1f - bloom) * 28f);

        // 外层花瓣
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < outerPetals; i++) {
            float angle = 360f * i / outerPetals;
            canvas.save();
            canvas.rotate(angle);
            paint.setAlpha((int) (255 * alpha * 0.88f));
            paint.setColor(colors[i % 2]);
            drawPetal(canvas, petalLen, petalWid);
            canvas.restore();
        }
        // 内层花瓣（错开角度、更亮更小）
        float innerLen = petalLen * 0.62f;
        float innerWid = petalWid * 0.72f;
        for (int i = 0; i < innerPetals; i++) {
            float angle = 360f * i / innerPetals + 25f;
            canvas.save();
            canvas.rotate(angle);
            paint.setAlpha((int) (255 * alpha));
            paint.setColor(colors[2]);
            drawPetal(canvas, innerLen, innerWid);
            canvas.restore();
        }
        // 花芯
        paint.setAlpha((int) (255 * alpha));
        paint.setColor(colors[3]);
        canvas.drawCircle(0, 0, f.size * 0.16f * spread, paint);
        paint.setAlpha((int) (255 * alpha * 0.85f));
        paint.setColor(0xFFFFF8E1);
        for (int i = 0; i < 6; i++) {
            double a = Math.PI * 2 * i / 6;
            float r = f.size * 0.11f * spread;
            canvas.drawCircle((float) Math.cos(a) * r, (float) Math.sin(a) * r,
                    f.size * 0.035f, paint);
        }
        canvas.restore();
    }

    /** 沿 -Y 方向生长的水滴形花瓣，便于 rotate 后呈放射状排列 */
    private void drawPetal(Canvas canvas, float length, float halfWidth) {
        petalPath.reset();
        petalPath.moveTo(0, 0);
        petalPath.cubicTo(-halfWidth, -length * 0.25f, -halfWidth * 1.05f, -length * 0.78f,
                0, -length);
        petalPath.cubicTo(halfWidth * 1.05f, -length * 0.78f, halfWidth, -length * 0.25f, 0, 0);
        petalPath.close();
        canvas.drawPath(petalPath, paint);
    }

    private void drawFireworks(Canvas canvas) {
        paint.setStyle(Paint.Style.FILL);
        // 升空拖尾与弹头
        for (Rocket r : rockets) {
            int n = r.trail.size();
            for (int i = 0; i < n; i++) {
                float[] p = r.trail.get(i);
                float ratio = (i + 1f) / n;
                paint.setAlpha((int) (225 * ratio * ratio));
                paint.setColor(r.color);
                canvas.drawCircle(p[0], p[1], dp(1.3f) + dp(2.0f) * ratio, paint);
            }
            paint.setAlpha(250);
            paint.setColor(0xFFFFFFF8);
            canvas.drawCircle(r.x, r.y, dp(3.0f), paint);
        }
        // 绽放光点：细星芒拖尾 + 小亮点，透出半透明卡片时也是细密星点而非圆球
        for (Burst b : bursts) {
            float ringT = Math.min(1f, b.age / 0.55f);
            if (ringT < 1f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(1.6f));
                paint.setAlpha((int) (90 * (1f - ringT)));
                paint.setColor(0xFFFFE082);
                canvas.drawCircle(b.x, b.y, dp(12f) + dp(68f) * ringT, paint);
            }
            paint.setStyle(Paint.Style.STROKE);
            for (Spark s : b.sparks) {
                float lifeRatio = 1f - s.age / s.life;
                float a = Math.max(0f, lifeRatio * lifeRatio);
                paint.setAlpha((int) (150 * a));
                paint.setColor(s.color);
                paint.setStrokeWidth(s.size * 0.75f);
                canvas.drawLine(s.x - s.dirX * s.size * 2.6f, s.y - s.dirY * s.size * 2.6f,
                        s.x, s.y, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            for (Spark s : b.sparks) {
                float lifeRatio = 1f - s.age / s.life;
                float a = Math.max(0f, lifeRatio * lifeRatio);
                if (!lowEnd) {
                    paint.setAlpha((int) (55 * a));
                    paint.setColor(s.color);
                    canvas.drawCircle(s.x, s.y, s.size * 1.55f, paint);
                }
                paint.setAlpha((int) (240 * a));
                paint.setColor(s.color);
                canvas.drawCircle(s.x, s.y, s.size, paint);
            }
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setAlpha(255);
        paint.setColor(Color.WHITE);
    }

    private static float easeOutCubic(float t) {
        float u = 1f - t;
        return 1f - u * u * u;
    }

    private static class Rocket {
        float startX, startY, x, y, targetY, drift;
        float duration, age, t;
        int color;
        final List<float[]> trail = new ArrayList<>();
    }

    private static class Burst {
        float x, y, age, life;
        final List<Spark> sparks = new ArrayList<>();
    }

    private static class Spark {
        float x, y, vx, vy, dirX, dirY;
        float age, life, size;
        int color;
    }

    private static class Flower {
        float size, baseX, baseY, x, riseSpeed;
        float swayAmp, swayFreq, phase, rotation, rotSpeed;
        float bloom, bloomDuration, age, life, maxAlpha;
        int[] palette;
    }

    private static class SwayBand {
        final float nx0, nx1, ny0, ny1;
        final float pivotYNorm, ampDeg, period, sliceWidth, phaseOffset;

        SwayBand(float nx0, float nx1, float ny0, float ny1,
                 float pivotYNorm, float ampDeg, float period,
                 float sliceWidth, float phaseOffset) {
            this.nx0 = nx0;
            this.nx1 = nx1;
            this.ny0 = ny0;
            this.ny1 = ny1;
            this.pivotYNorm = pivotYNorm;
            this.ampDeg = ampDeg;
            this.period = period;
            this.sliceWidth = sliceWidth;
            this.phaseOffset = phaseOffset;
        }
    }
}
