package com.awen.tvguard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

/**
 * 笔顺动画：一笔一笔把字写出来，正在写的那一笔亮一点，写完停一下再来一遍。
 *
 * 数据是 makemeahanzi 的笔顺轮廓（1024×1024，y 轴向上）+ 每笔中线。当前笔画用
 * 「沿中线推进的笔尖区域」去裁剪轮廓，看起来就是笔尖在写。
 */
public class StrokeOrderView extends View {

    private static final float DATA = 1024f;      // 数据坐标系边长
    private static final float BRUSH = 135f;      // 笔尖扫过的宽度（数据坐标）
    private static final long TICK_MS = 33L;      // 帧间隔（电视上 30fps 够用，软渲染别太贪）
    private static final long STROKE_MS = 1100L;  // 一笔写多久（放慢：小孩要跟得上）
    private static final long GAP_MS = 900L;      // 一笔写完停一下（顺便留给"念笔名"）
    private static final long LOOP_MS = 2200L;    // 整字写完停一下
    private static final long START_MS = 1000L;   // 刚切到这个字先空一下
    private static final int MAX_ROUNDS = 3;      // 写 3 遍就停（边写边念也念 3 遍）

    /** 每开始写一笔时回调一次（认字页拿它来念"横/撇/竖…"） */
    public interface Listener {
        void onStrokeStart(int index, String name);

        /** 规定次数写完了（认字页拿它来念"你认识这个字了吗…"） */
        void onFinished();
    }

    private final Paint panelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint donePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint currentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint brushPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path scratch = new Path();

    private Path[] strokes = new Path[0];
    private float[][][] medians = new float[0][][];
    private String[] names = new String[0];
    private int strokeCount;
    /** 实际墨迹范围（数据坐标, y 轴向上） */
    private final RectF ink = new RectF();
    /** 墨迹与名义方框(0..1024)的并集 —— 缩放按它算, 保证再怪的字也装得下 */
    private final RectF frame = new RectF();
    private final RectF scratchBounds = new RectF();

    private int index;
    private float progress;
    private long waitMs = START_MS;
    private long lastTick;
    private boolean ticking;
    /** 是否已经被"放行"开始写（念完字和例句才放行，见 MainActivity.playIntro） */
    private boolean allowed;
    private int rounds;
    private Listener listener;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!ticking) {
                return;
            }
            advance();
            invalidate();
            lastTick = SystemClock.uptimeMillis();
            postDelayed(this, TICK_MS);
        }
    };

    public StrokeOrderView(Context context) {
        this(context, null);
    }

    public StrokeOrderView(Context context, AttributeSet attrs) {
        super(context, attrs);
        // 认字页现在把米字格垫在下面（MiGridView），这一层只做"底"，不能挡住格子
        panelPaint.setColor(Color.TRANSPARENT);
        donePaint.setColor(Theme.DIM);              // 已经写过的笔画：暗一点但不至于看不见
        currentPaint.setColor(Theme.SKY);           // 正在写的这一笔：亮
        brushPaint.setStyle(Paint.Style.STROKE);
        brushPaint.setStrokeWidth(BRUSH);
        brushPaint.setStrokeCap(Paint.Cap.ROUND);
        brushPaint.setStrokeJoin(Paint.Join.ROUND);
        labelPaint.setColor(Theme.TEXT_SOFT);
        setLayerType(LAYER_TYPE_SOFTWARE, null);   // clipPath 在软件层最稳
    }

    /** 换字：把数据换成新字的，动画从头来 */
    void setData(HanziData data) {
        if (data == null) {
            strokes = new Path[0];
            medians = new float[0][][];
            names = new String[0];
            strokeCount = 0;
        } else {
            strokeCount = data.strokeCount();
            strokes = new Path[strokeCount];
            for (int i = 0; i < strokeCount; i++) {
                strokes[i] = parsePath(data.paths[i]);
            }
            medians = data.medians;
            names = data.strokeNames;
        }
        measureInk();
        reset();
        invalidate();
    }

    /**
     * 量一遍所有笔画的实际范围。
     *
     * 为什么不能假定字就在 0..1024 里: makemeahanzi 的坐标是字体 em 框, 点画会写到框
     * 外面去 —— 「熊」的四点底到 y=-32、「能」的右钩到 x=910。按固定 1024 缩放时这些
     * 笔画会顶出米字格(机主 2026-12-19 反馈"笔画太多会超出边界, 比如今天认的字熊")。
     * frame 取「墨迹 ∪ 名义方框」: 怪字整体缩小到装得下, 简单字仍按同一比例渲染,
     * 不会因为只有一横就被撑满整格。
     */
    private void measureInk() {
        ink.setEmpty();
        for (int i = 0; i < strokeCount; i++) {
            strokes[i].computeBounds(scratchBounds, true);   // true: 贝塞尔按控制点算, 宁大勿小
            if (scratchBounds.width() <= 0f && scratchBounds.height() <= 0f) {
                continue;
            }
            if (ink.isEmpty()) {
                ink.set(scratchBounds);
            } else {
                ink.union(scratchBounds);
            }
        }
        if (ink.isEmpty()) {
            ink.set(0, 0, DATA, DATA);
        }
        frame.set(Math.min(0f, ink.left), Math.min(0f, ink.top),
                Math.max(DATA, ink.right), Math.max(DATA, ink.bottom));
    }

    /** 从头开始写（认字页念完"字 + 例句"后调它；点 🔊 重来一遍也调它） */
    void start() {
        allowed = true;
        rounds = 0;
        reset();
        ticking = true;
        lastTick = SystemClock.uptimeMillis();
        postDelayed(tick, START_MS);
        notifyStrokeStart();   // 第一笔的名字也要念
        invalidate();
    }

    /** 收住动画：页面不在前台时不许还在后台一笔一笔念笔名 */
    void stop() {
        ticking = false;
        removeCallbacks(tick);
        invalidate();
    }

    /** 有没有笔顺数据：没有的话永远不会回调 onFinished，认字页得自己收尾 */
    boolean hasStrokes() {
        return strokeCount > 0;
    }

    /** 把 MAX_ROUNDS 遍写完总共要多久（认字页拿它算"播报最迟什么时候念完"） */
    long fullRunMs() {
        if (strokeCount == 0) {
            return 0L;
        }
        return START_MS + MAX_ROUNDS * strokeCount * (STROKE_MS + GAP_MS)
                + (MAX_ROUNDS - 1L) * LOOP_MS;
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    private void reset() {
        index = 0;
        progress = 0f;
        waitMs = START_MS;
        lastTick = SystemClock.uptimeMillis();
    }

    @Override
    protected void onDetachedFromWindow() {
        ticking = false;
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // 只有被 start() 放行过才自己动，否则等认字页念完再开始
    }

    private void advance() {
        if (strokeCount == 0) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        long dt = Math.max(0L, Math.min(120L, now - lastTick));
        if (waitMs > 0) {
            waitMs -= dt;
            return;
        }
        progress += dt / (float) STROKE_MS;
        if (progress >= 1f) {
            progress = 0f;
            index++;
            if (index >= strokeCount) {
                rounds++;
                if (rounds >= MAX_ROUNDS) {
                    // 3 遍写完就停住：笔画全留在画面里，也不再念笔名
                    ticking = false;
                    index = strokeCount;
                    invalidate();
                    if (listener != null) {
                        listener.onFinished();
                    }
                    return;
                }
                index = 0;
                waitMs = LOOP_MS;
            } else {
                waitMs = GAP_MS;
            }
            notifyStrokeStart();
        }
    }

    private void notifyStrokeStart() {
        if (listener == null || strokeCount == 0) {
            return;
        }
        String name = index < names.length ? names[index] : "";
        listener.onStrokeStart(index, name);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float radius = Math.min(w, h) * 0.06f;
        canvas.drawRoundRect(new RectF(0, 0, w, h), radius, radius, panelPaint);
        if (strokeCount == 0) {
            return;
        }

        float pad = Math.min(w, h) * 0.09f;
        float availW = w - 2 * pad;
        float availH = h - 2 * pad;
        float scale = Math.min(availW / frame.width(), availH / frame.height());
        // 墨迹(而不是方框)的中心对到格子中心: 字在米字格里看着是正的
        float inkCx = (ink.left + ink.right) / 2f;
        float inkCy = DATA - (ink.top + ink.bottom) / 2f;   // 翻转到 y 轴向下之后
        canvas.save();
        canvas.translate(w / 2f, h / 2f);
        canvas.scale(scale, scale);
        canvas.translate(-inkCx, -inkCy);
        canvas.translate(0, DATA);
        canvas.scale(1f, -1f);   // 数据是 y 轴向上
        for (int i = 0; i < strokeCount; i++) {
            if (i < index) {
                canvas.drawPath(strokes[i], donePaint);
            } else if (i == index) {
                drawWriting(canvas, i);
            }
        }
        canvas.restore();

        // 面板左下角写「第 N 笔 · 名称」（跳过刚切换时的空档）
        if (progress > 0f || index > 0) {
            String name = index < names.length ? names[index] : "";
            String text = "第 " + (index + 1) + " 笔" + (name.isEmpty() ? "" : " · " + name);
            labelPaint.setTextSize(Math.min(w, h) * 0.075f);
            float tx = Math.min(w, h) * 0.07f;
            float ty = h - Math.min(w, h) * 0.06f;
            canvas.drawText(text, tx, ty, labelPaint);
        }
    }

    /** 当前这一笔：没写完就用「笔尖扫过的区域」裁一刀 */
    private void drawWriting(Canvas canvas, int i) {
        if (progress >= 1f || medians.length <= i || medians[i].length < 2) {
            canvas.drawPath(strokes[i], currentPaint);
            return;
        }
        Path guide = medianPath(medians[i], progress);
        scratch.reset();
        brushPaint.getFillPath(guide, scratch);
        canvas.save();
        canvas.clipPath(scratch);
        canvas.drawPath(strokes[i], currentPaint);
        canvas.restore();
        // 笔尖：再点一下，让小孩看得出写到哪了
        float[] tip = medianPoint(medians[i], progress);
        // 笔尖就是个圆头，别画太大（比笔画本身粗就成"蓝球"了）
        canvas.drawCircle(tip[0], tip[1], BRUSH * 0.26f, currentPaint);
    }

    /** 中线走到 progress（0~1，按累计长度）处的点 */
    private float[] medianPoint(float[][] median, float progress) {
        float total = medianLength(median);
        float target = total * Math.max(0f, Math.min(1f, progress));
        float walked = 0f;
        for (int i = 1; i < median.length; i++) {
            float dx = median[i][0] - median[i - 1][0];
            float dy = median[i][1] - median[i - 1][1];
            float seg = (float) Math.hypot(dx, dy);
            if (walked + seg >= target || i == median.length - 1) {
                float t = seg <= 0f ? 0f : Math.max(0f, Math.min(1f, (target - walked) / seg));
                return new float[]{median[i - 1][0] + dx * t, median[i - 1][1] + dy * t};
            }
            walked += seg;
        }
        return new float[]{median[median.length - 1][0], median[median.length - 1][1]};
    }

    private Path medianPath(float[][] median, float progress) {
        Path path = new Path();
        path.moveTo(median[0][0], median[0][1]);
        float total = medianLength(median);
        float target = total * Math.max(0f, Math.min(1f, progress));
        float walked = 0f;
        for (int i = 1; i < median.length; i++) {
            float dx = median[i][0] - median[i - 1][0];
            float dy = median[i][1] - median[i - 1][1];
            float seg = (float) Math.hypot(dx, dy);
            if (walked + seg <= target) {
                path.lineTo(median[i][0], median[i][1]);
                walked += seg;
                continue;
            }
            float t = seg <= 0f ? 0f : Math.max(0f, Math.min(1f, (target - walked) / seg));
            path.lineTo(median[i - 1][0] + dx * t, median[i - 1][1] + dy * t);
            break;
        }
        return path;
    }

    private float medianLength(float[][] median) {
        float total = 0f;
        for (int i = 1; i < median.length; i++) {
            total += (float) Math.hypot(median[i][0] - median[i - 1][0],
                    median[i][1] - median[i - 1][1]);
        }
        return Math.max(1f, total);
    }

    /**
     * SVG path → Android Path。笔顺数据只用到 M/L/Q/C/Z 这几个绝对命令，
     * 顺手把相对命令和 H/V/S/T 也支持了，将来换数据源不用改这里。
     */
    static Path parsePath(String d) {
        Path path = new Path();
        if (d == null) {
            return path;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("([MLHVCQSTZmlhv cqstz])([^MLHVCQSTZmlhvcqstz]*)")
                .matcher(d);
        float cx = 0f, cy = 0f;      // 当前点
        float sx = 0f, sy = 0f;      // 起点
        while (m.find()) {
            char cmd = m.group(1).charAt(0);
            float[] v = numbers(m.group(2));
            boolean rel = Character.isLowerCase(cmd);
            char up = Character.toUpperCase(cmd);
            // Z 不带参数，单独处理：塞进下面那个循环容易写出死循环
            // （第一版就是这么把内存打爆的，跑 ParserTest 才抓到）
            if (up == 'Z') {
                path.close();
                cx = sx;
                cy = sy;
                continue;
            }
            int i = 0;
            int guard = 0;
            while (i < v.length && guard++ < 4096) {
                switch (up) {
                    case 'M':
                        if (i + 2 > v.length) {
                            i = v.length;
                            continue;
                        }
                        cx = rel ? cx + v[i] : v[i];
                        cy = rel ? cy + v[i + 1] : v[i + 1];
                        path.moveTo(cx, cy);
                        sx = cx;
                        sy = cy;
                        i += 2;
                        up = 'L';   // 后面跟的坐标按直线处理
                        rel = false;
                        continue;
                    case 'L':
                        if (i + 2 > v.length) {
                            i = v.length;
                            continue;
                        }
                        cx = rel ? cx + v[i] : v[i];
                        cy = rel ? cy + v[i + 1] : v[i + 1];
                        path.lineTo(cx, cy);
                        i += 2;
                        continue;
                    case 'H':
                        if (i + 1 > v.length) {
                            i = v.length;
                            continue;
                        }
                        cx = rel ? cx + v[i] : v[i];
                        path.lineTo(cx, cy);
                        i += 1;
                        continue;
                    case 'V':
                        if (i + 1 > v.length) {
                            i = v.length;
                            continue;
                        }
                        cy = rel ? cy + v[i] : v[i];
                        path.lineTo(cx, cy);
                        i += 1;
                        continue;
                    case 'Q':
                        if (i + 4 > v.length) {
                            i = v.length;
                            continue;
                        }
                        float qx = rel ? cx + v[i] : v[i];
                        float qy = rel ? cy + v[i + 1] : v[i + 1];
                        float ex = rel ? cx + v[i + 2] : v[i + 2];
                        float ey = rel ? cy + v[i + 3] : v[i + 3];
                        path.quadTo(qx, qy, ex, ey);
                        cx = ex;
                        cy = ey;
                        i += 4;
                        continue;
                    case 'C':
                        if (i + 6 > v.length) {
                            i = v.length;
                            continue;
                        }
                        float c1x = rel ? cx + v[i] : v[i];
                        float c1y = rel ? cy + v[i + 1] : v[i + 1];
                        float c2x = rel ? cx + v[i + 2] : v[i + 2];
                        float c2y = rel ? cy + v[i + 3] : v[i + 3];
                        float cex = rel ? cx + v[i + 4] : v[i + 4];
                        float cey = rel ? cy + v[i + 5] : v[i + 5];
                        path.cubicTo(c1x, c1y, c2x, c2y, cex, cey);
                        cx = cex;
                        cy = cey;
                        i += 6;
                        continue;
                    default:
                        // 数据里用不到的其他命令（S/T/A…）直接跳过，别死循环
                        i = v.length;
                        continue;
                }
            }
        }
        return path;
    }

    private static float[] numbers(String text) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("-?[0-9]*\\.?[0-9]+").matcher(text);
        int count = 0;
        while (m.find()) {
            count++;
        }
        float[] out = new float[count];
        m.reset();
        int i = 0;
        while (m.find()) {
            out[i++] = Float.parseFloat(m.group());
        }
        return out;
    }
}
