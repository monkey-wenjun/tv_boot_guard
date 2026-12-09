package com.awen.tvguard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * 几个极简线条图标（时钟 / 喇叭 / 锁 / 播放 / 铅笔 / 勾）。
 *
 * 不用 emoji：电视的字体不一定带彩色 emoji，画出来容易是方框或者一片糊。
 * 也不用 PNG：这里就六七个形状，Canvas 画比塞十张图省事，还能跟着主题色走。
 */
final class GlyphView extends View {

    static final int CLOCK = 1;
    static final int SPEAKER = 2;
    static final int LOCK = 3;
    static final int PLAY = 4;
    static final int PENCIL = 5;
    static final int CHECK = 6;

    private final int kind;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    GlyphView(Context context, int kind, int color) {
        super(context);
        this.kind = kind;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float size = Math.min(w, h);
        float cx = w / 2f;
        float cy = h / 2f;
        float stroke = Math.max(2f, size * 0.09f);
        paint.setStrokeWidth(stroke);

        switch (kind) {
            case CLOCK: {
                float r = size * 0.36f;
                canvas.drawCircle(cx, cy, r, paint);
                canvas.drawLine(cx, cy, cx, cy - r * 0.55f, paint);
                canvas.drawLine(cx, cy, cx + r * 0.42f, cy + r * 0.16f, paint);
                break;
            }
            case SPEAKER: {
                paint.setStyle(Paint.Style.FILL);
                path.reset();
                path.moveTo(cx - size * 0.30f, cy - size * 0.10f);
                path.lineTo(cx - size * 0.14f, cy - size * 0.10f);
                path.lineTo(cx + size * 0.02f, cy - size * 0.26f);
                path.lineTo(cx + size * 0.02f, cy + size * 0.26f);
                path.lineTo(cx - size * 0.14f, cy + size * 0.10f);
                path.lineTo(cx - size * 0.30f, cy + size * 0.10f);
                path.close();
                canvas.drawPath(path, paint);
                paint.setStyle(Paint.Style.STROKE);
                RectF arc = new RectF(cx - size * 0.12f, cy - size * 0.22f,
                        cx + size * 0.34f, cy + size * 0.22f);
                canvas.drawArc(arc, -55f, 110f, false, paint);
                RectF arc2 = new RectF(cx - size * 0.12f, cy - size * 0.36f,
                        cx + size * 0.48f, cy + size * 0.36f);
                canvas.drawArc(arc2, -50f, 100f, false, paint);
                break;
            }
            case LOCK: {
                RectF body = new RectF(cx - size * 0.28f, cy - size * 0.04f,
                        cx + size * 0.28f, cy + size * 0.34f);
                canvas.drawRoundRect(body, size * 0.10f, size * 0.10f, paint);
                RectF shackle = new RectF(cx - size * 0.17f, cy - size * 0.30f,
                        cx + size * 0.17f, cy + size * 0.08f);
                canvas.drawArc(shackle, 180f, 180f, false, paint);
                break;
            }
            case PLAY: {
                paint.setStyle(Paint.Style.FILL);
                path.reset();
                path.moveTo(cx - size * 0.16f, cy - size * 0.26f);
                path.lineTo(cx + size * 0.26f, cy);
                path.lineTo(cx - size * 0.16f, cy + size * 0.26f);
                path.close();
                canvas.drawPath(path, paint);
                break;
            }
            case PENCIL: {
                canvas.drawLine(cx - size * 0.28f, cy + size * 0.28f,
                        cx + size * 0.16f, cy - size * 0.16f, paint);
                canvas.drawLine(cx + size * 0.06f, cy - size * 0.26f,
                        cx + size * 0.26f, cy - size * 0.06f, paint);
                canvas.drawLine(cx + size * 0.10f, cy - size * 0.22f,
                        cx + size * 0.30f, cy - size * 0.02f, paint);
                break;
            }
            case CHECK: {
                canvas.drawLine(cx - size * 0.28f, cy + size * 0.02f,
                        cx - size * 0.06f, cy + size * 0.24f, paint);
                canvas.drawLine(cx - size * 0.06f, cy + size * 0.24f,
                        cx + size * 0.30f, cy - size * 0.24f, paint);
                break;
            }
            default:
                break;
        }
    }
}
