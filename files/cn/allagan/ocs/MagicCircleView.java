package cn.allagan.ocs;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * 连接按钮的「魔法阵」：三圈不等长、不等间距的断裂圆弧 + 中心菱形符文。
 *
 * <p>设计要点（对齐 PC 端仪表盘的符文环）：
 * - 外圈金色、4 段不等长弧，12 秒顺时针
 * - 中圈幽蓝虚线，18 秒逆时针
 * - 内圈细实线 + 6 个刻度点，30 秒顺时针
 * - 中心菱形符文，连接中呼吸，点击时整体回弹 + 金色辉光扩散
 *
 * <p>所有动画只改 Canvas 角度/alpha/scale，单 View 单帧绘制，不引入任何第三方库。
 */
public class MagicCircleView extends View {

    private static final int GOLD = Color.parseColor("#C8A558");
    private static final int GOLD_HI = Color.parseColor("#ECD9A3");
    private static final int CYAN = Color.parseColor("#58E0D4");

    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint runePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final Path rune = new Path();

    private float sweepOuter = 0f;
    private float sweepMid = 0f;
    private float sweepInner = 0f;
    private float breath = 1f;
    private float pressScale = 1f;
    private float glowAlpha = 0f;
    private boolean connecting = false;

    private ValueAnimator outerAnim, midAnim, innerAnim, breathAnim, pressAnim, glowAnim;

    // 外圈 4 段弧：起点与扫过角度都刻意不等，看起来是"破碎的"
    private static final float[] OUTER_START = {8f, 96f, 199f, 287f};
    private static final float[] OUTER_SWEEP = {62f, 41f, 78f, 33f};

    public MagicCircleView(Context ctx) {
        super(ctx);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);
        dashPaint.setStyle(Paint.Style.STROKE);
        dashPaint.setStrokeCap(Paint.Cap.BUTT);
        runePaint.setStyle(Paint.Style.FILL);
        setLayerType(LAYER_TYPE_SOFTWARE, null); // RadialGradient + 阴影需要软件层，单 View 开销可忽略
        startIdle();
    }

    public void setConnecting(boolean on) {
        if (connecting == on) return;
        connecting = on;
        if (on) {
            breathAnim = ValueAnimator.ofFloat(0.55f, 1f);
            breathAnim.setDuration(1600);
            breathAnim.setRepeatMode(ValueAnimator.REVERSE);
            breathAnim.setRepeatCount(ValueAnimator.INFINITE);
            breathAnim.addUpdateListener(a -> { breath = (float) a.getAnimatedValue(); invalidate(); });
            breathAnim.start();
        } else {
            if (breathAnim != null) { breathAnim.cancel(); breathAnim = null; }
            breath = 1f;
            invalidate();
        }
    }

    /** 点击反馈：回弹 + 金色辉光扩散（500ms，一次性）。 */
    public void pulsePress() {
        pressAnim = ValueAnimator.ofFloat(1f, 0.93f, 1.07f, 1f);
        pressAnim.setDuration(420);
        pressAnim.addUpdateListener(a -> { pressScale = (float) a.getAnimatedValue(); invalidate(); });
        pressAnim.start();

        glowAnim = ValueAnimator.ofFloat(0f, 0.9f, 0f);
        glowAnim.setDuration(560);
        glowAnim.addUpdateListener(a -> { glowAlpha = (float) a.getAnimatedValue(); invalidate(); });
        glowAnim.start();
    }

    private void startIdle() {
        outerAnim = spin(0f, 360f, 12000, v -> sweepOuter = v);
        midAnim = spin(360f, 0f, 18000, v -> sweepMid = v);
        innerAnim = spin(0f, 360f, 30000, v -> sweepInner = v);
    }

    private ValueAnimator spin(float from, float to, long dur, FloatSink sink) {
        ValueAnimator a = ValueAnimator.ofFloat(from, to);
        a.setDuration(dur);
        a.setRepeatCount(ValueAnimator.INFINITE);
        a.setInterpolator(new LinearInterpolator());
        a.addUpdateListener(an -> { sink.set((float) an.getAnimatedValue()); invalidate(); });
        a.start();
        return a;
    }

    private interface FloatSink { void set(float v); }

    @Override
    protected void onDetachedFromWindow() {
        for (ValueAnimator a : new ValueAnimator[]{outerAnim, midAnim, innerAnim, breathAnim, pressAnim, glowAnim}) {
            if (a != null) a.cancel();
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float base = Math.min(w, h) / 2f - dp(10);
        float r = base * pressScale;
        if (r <= 0) return;

        float alphaMul = connecting ? breath : 1f;

        // 点击辉光：中心向外扩散的金色径向渐变
        if (glowAlpha > 0.01f) {
            glowPaint.setShader(new RadialGradient(cx, cy, r * 1.15f,
                    new int[]{((int) (glowAlpha * 140) << 24) | (GOLD_HI & 0xFFFFFF),
                            0x00000000},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r * 1.15f, glowPaint);
            glowPaint.setShader(null);
        }

        // 外圈：4 段不等长金弧
        ringPaint.setColor(GOLD);
        ringPaint.setStrokeWidth(dp(2));
        ringPaint.setAlpha((int) (255 * alphaMul));
        for (int i = 0; i < OUTER_START.length; i++) {
            oval.set(cx - r, cy - r, cx + r, cy + r);
            c.drawArc(oval, sweepOuter + OUTER_START[i], OUTER_SWEEP[i], false, ringPaint);
        }

        // 中圈：幽蓝虚线（dash 长度不等）
        float rm = r * 0.76f;
        dashPaint.setColor(CYAN);
        dashPaint.setStrokeWidth(dp(1.4f));
        dashPaint.setAlpha((int) (180 * alphaMul));
        oval.set(cx - rm, cy - rm, cx + rm, cy + rm);
        c.save();
        c.rotate(sweepMid, cx, cy);
        for (int i = 0; i < 3; i++) {
            float start = i * 120f;
            for (int k = 0; k < 7; k++) {
                float len = (k % 3 == 0) ? 13f : 7f;
                c.drawArc(oval, start + k * 16f, len, false, dashPaint);
            }
        }
        c.restore();

        // 内圈：细实线 + 6 个刻度
        float ri = r * 0.5f;
        ringPaint.setColor(GOLD);
        ringPaint.setStrokeWidth(dp(0.8f));
        ringPaint.setAlpha((int) (90 * alphaMul));
        oval.set(cx - ri, cy - ri, cx + ri, cy + ri);
        c.drawCircle(cx, cy, ri, ringPaint);
        ringPaint.setAlpha((int) (200 * alphaMul));
        ringPaint.setStrokeWidth(dp(2));
        for (int i = 0; i < 6; i++) {
            double ang = Math.toRadians(sweepInner + i * 60);
            float x1 = cx + (float) Math.cos(ang) * (ri - dp(3));
            float y1 = cy + (float) Math.sin(ang) * (ri - dp(3));
            float x2 = cx + (float) Math.cos(ang) * (ri + dp(3));
            float y2 = cy + (float) Math.sin(ang) * (ri + dp(3));
            c.drawLine(x1, y1, x2, y2, ringPaint);
        }

        // 中心：菱形符文（不对称偏移一点，避免过于工整）
        float d = r * 0.16f;
        rune.reset();
        rune.moveTo(cx, cy - d * 1.25f);
        rune.lineTo(cx + d * 0.86f, cy - d * 0.1f);
        rune.lineTo(cx + d * 0.2f, cy + d * 1.1f);
        rune.lineTo(cx - d * 0.9f, cy + d * 0.25f);
        rune.close();
        runePaint.setColor(GOLD_HI);
        runePaint.setAlpha((int) (235 * alphaMul));
        c.drawPath(rune, runePaint);
    }

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }
}
