package com.awen.tvguard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/**
 * 米字格：外框 + 中十字 + 两条对角线。
 *
 * 认字页左边的笔顺动画垫在它上面。以前那块是纯深色方块，看着像"图没加载出来"，
 * 有了格子孩子才知道自己在往哪儿写。
 */
final class MiGridView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    MiGridView(Context context) {
        super(context);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0x4D7FD1FF);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float stroke = Math.max(1f, Math.min(w, h) * 0.004f);
        paint.setStrokeWidth(stroke);

        // 外框
        paint.setColor(0x667FD1FF);
        float inset = stroke / 2f;
        canvas.drawRect(inset, inset, w - inset, h - inset, paint);

        // 中十字
        paint.setColor(0x4D7FD1FF);
        canvas.drawLine(w / 2f, 0, w / 2f, h, paint);
        canvas.drawLine(0, h / 2f, w, h / 2f, paint);

        // 对角线
        float len = (float) Math.sqrt(w * w + h * h);
        float dx = w / len;
        float dy = h / len;
        canvas.drawLine(w / 2f - dx * len / 2f, h / 2f - dy * len / 2f,
                w / 2f + dx * len / 2f, h / 2f + dy * len / 2f, paint);
        canvas.drawLine(w / 2f - dx * len / 2f, h / 2f + dy * len / 2f,
                w / 2f + dx * len / 2f, h / 2f - dy * len / 2f, paint);
    }
}
