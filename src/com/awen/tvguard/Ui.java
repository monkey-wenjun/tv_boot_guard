package com.awen.tvguard;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;

/**
 * 界面零件：设计稿（design/index.html）里那些重复出现的块 —— 顶栏、胶囊、三步进度、
 * 软糖按钮、焦点反馈 —— 都收在这里，四个页面共用。
 *
 * 尺寸口径和 {@link Theme} 一致：参数写的是「电视上定稿的 dp/sp」，实际像素一律走
 * Theme.px / Theme.sp，所以手机上、1080p 电视上比例都一致。
 */
final class Ui {

    private Ui() {
    }

    // ── 基础布局 ──────────────────────────────────────────────────

    static LinearLayout column(Context context) {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setClipChildren(false);
        view.setClipToPadding(false);
        return view;
    }

    static LinearLayout row(Context context) {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setClipChildren(false);
        view.setClipToPadding(false);
        return view;
    }

    static View spacer(Context context, float dp) {
        View view = new View(context);
        view.setLayoutParams(new LinearLayout.LayoutParams(1, Theme.dip(context, dp)));
        return view;
    }

    static View gap(Context context, float dp) {
        View view = new View(context);
        view.setLayoutParams(new LinearLayout.LayoutParams(Theme.dip(context, dp), 1));
        return view;
    }

    /** 占位：flex-grow 的空 View，把后面的东西顶到另一头 */
    static View flex(Context context) {
        View view = new View(context);
        view.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        return view;
    }

    static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams matchWidth() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** 胶囊里那颗文字（图标后面的那个 TextView） */
    static TextView chipLabel(LinearLayout chip) {
        for (int i = chip.getChildCount() - 1; i >= 0; i--) {
            View child = chip.getChildAt(i);
            if (child instanceof TextView) {
                return (TextView) child;
            }
        }
        return null;
    }

    // ── 文字 ──────────────────────────────────────────────────────

    static TextView text(Context context, String content, float sizeSp, int color) {
        return text(context, content, sizeSp, color, Gravity.CENTER);
    }

    static TextView text(Context context, String content, float sizeSp, int color, int gravity) {
        TextView view = new TextView(context);
        view.setText(content);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(context, sizeSp));
        view.setTextColor(color);
        view.setGravity(gravity);
        view.setIncludeFontPadding(false);
        view.setLineSpacing(Theme.dip(context, 4f), 1f);
        return view;
    }

    static TextView strong(Context context, String content, float sizeSp, int color, int gravity) {
        TextView view = text(context, content, sizeSp, color, gravity);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    /**
     * 字号写死是「按最常见的字定稿」，笔画密或字形宽的字就会顶出边界：
     * 熊/鹰这类字在电视自带字体里比「一」宽出一截，128sp 塞不满 170dp 的格子。
     * 这里先按最大字号量一次真实宽度（含粗体、含系统字体），装不下就等比缩到
     * 装得下，下限 minSp —— 反正只是缩一点，比切掉半边字好。
     *
     * @param sizeSp 期望字号（未乘 uiScale 的"电视定稿 sp"）
     */
    static void fitText(Context context, TextView view, CharSequence text,
                        float sizeSp, int availWidthPx, int availHeightPx, float minSp) {
        float maxSp = Theme.sp(context, sizeSp);
        float floorSp = Theme.sp(context, minSp);
        if (text == null || text.length() == 0 || availWidthPx <= 0) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, maxSp);
            return;
        }
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, maxSp);
        android.graphics.Paint paint = view.getPaint();
        float width = paint.measureText(text, 0, text.length());
        android.graphics.Paint.FontMetrics fm = paint.getFontMetrics();
        float height = fm.descent - fm.ascent;      // 单行文本高度(不含额外行距)
        float ratio = 1f;
        if (width > availWidthPx) {
            ratio = Math.min(ratio, availWidthPx / width);
        }
        if (availHeightPx > 0 && height > availHeightPx) {
            ratio = Math.min(ratio, availHeightPx / height);
        }
        float sp = Math.max(floorSp, maxSp * ratio);
        if (sp != maxSp) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        }
    }

    /** 小标题：带字距的大写感（设计稿里的 eyebrow） */
    static TextView eyebrow(Context context, String content) {
        TextView view = strong(context, content, 13f, Theme.SKY, Gravity.CENTER);
        view.setLetterSpacing(0.18f);
        return view;
    }

    // ── 胶囊 / 顶栏 ───────────────────────────────────────────────

    /**
     * 一颗胶囊：可选图标 + 文字。
     * @param tone 0=安静(灰) 1=薄荷 2=柠檬 3=珊瑚 4=天蓝
     */
    static LinearLayout chip(Context context, String label, int tone, int glyphKind) {
        int textColor;
        int bg;
        int edge;
        switch (tone) {
            case 1:
                textColor = Theme.TEXT_MINT;
                bg = 0x1A3FD06A;
                edge = 0x573FD06A;
                break;
            case 2:
                textColor = Theme.TEXT_LEMON;
                bg = 0x1AFFD166;
                edge = 0x57FFD166;
                break;
            case 3:
                textColor = Theme.TEXT_CORAL;
                bg = 0x1AFF8E86;
                edge = 0x57FF8E86;
                break;
            case 4:
                textColor = Theme.TEXT_SKY;
                bg = 0x1A7FD1FF;
                edge = 0x577FD1FF;
                break;
            default:
                textColor = Theme.DIM;
                bg = 0x0DFFFFFF;
                edge = 0x2B7FA0E0;
                break;
        }

        LinearLayout chip = row(context);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setBackground(Theme.card(bg, bg, edge, Theme.dip(context, 30f), Theme.dip(context, 1f)));
        int padH = Theme.dip(context, 11f);
        chip.setPadding(padH, Theme.dip(context, 6f), padH, Theme.dip(context, 6f));

        if (glyphKind != 0) {
            GlyphView glyph = new GlyphView(context, glyphKind, textColor);
            int size = Theme.dip(context, 12f);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
            params.rightMargin = Theme.dip(context, 5f);
            chip.addView(glyph, params);
        }

        TextView labelView = text(context, label, 12.5f, textColor, Gravity.CENTER_VERTICAL);
        chip.addView(labelView);
        return chip;
    }

    /** 顶栏左侧的品牌块：一个渐变圆点 + 名字 */
    static LinearLayout brand(Context context, String name) {
        LinearLayout box = row(context);
        box.setGravity(Gravity.CENTER_VERTICAL);

        View dot = new View(context);
        GradientDrawable dotBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{Theme.SKY, Theme.GRAPE});
        dotBg.setCornerRadius(Theme.dip(context, 7f));
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(
                Theme.dip(context, 22f), Theme.dip(context, 22f));
        dotParams.rightMargin = Theme.dip(context, 8f);
        box.addView(dot, dotParams);

        TextView label = strong(context, name, 15f, Theme.TEXT, Gravity.CENTER_VERTICAL);
        label.setLetterSpacing(0.04f);
        box.addView(label);
        return box;
    }

    /** 顶栏：左边品牌、右边时钟（四个页面统一） */
    static LinearLayout topbar(Context context, String name) {
        LinearLayout bar = row(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setLayoutParams(matchWidth());
        bar.addView(brand(context, name));
        bar.addView(flex(context));

        Calendar now = Calendar.getInstance();
        int hour = now.get(Calendar.HOUR_OF_DAY);
        int minute = now.get(Calendar.MINUTE);
        String[] weeks = {"日", "一", "二", "三", "四", "五", "六"};
        String clock = String.format(java.util.Locale.CHINA, "%d:%02d 周%s",
                hour, minute, weeks[now.get(Calendar.DAY_OF_WEEK) - 1]);
        bar.addView(chip(context, clock, 0, GlyphView.CLOCK));
        return bar;
    }

    /**
     * 三步进度：认字 → 闯关 → 看动画。
     * 做完的一步打勾变薄荷色，当前这步是柠檬实心圆，最后一步只是预告。
     */
    static LinearLayout journey(Context context, int current) {
        String[] labels = {"认字", "闯关", "看动画"};
        LinearLayout bar = row(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setLayoutParams(matchWidth());

        for (int i = 0; i < labels.length; i++) {
            boolean done = i < current;
            boolean now = i == current;

            LinearLayout step = row(context);
            step.setGravity(Gravity.CENTER_VERTICAL);

            TextView number = strong(context, done ? "✓" : String.valueOf(i + 1), 10f,
                    done ? Theme.MINT : (now ? Theme.INK : Theme.DIM), Gravity.CENTER);
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            if (done) {
                circle.setColor(0x1F3FD06A);
                circle.setStroke(Theme.dip(context, 1.5f), 0x803FD06A);
            } else if (now) {
                circle.setColor(Theme.LEMON);
            } else {
                circle.setColor(0x00000000);
                circle.setStroke(Theme.dip(context, 1.5f), 0x33FFFFFF);
            }
            number.setBackground(circle);
            int size = Theme.dip(context, 20f);
            step.addView(number, new LinearLayout.LayoutParams(size, size));

            TextView label = text(context, labels[i], 12f,
                    done ? Theme.TEXT_SOFT : (now ? Theme.TEXT : Theme.DIM),
                    Gravity.CENTER_VERTICAL);
            if (now) {
                label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            }
            LinearLayout.LayoutParams labelParams = wrap();
            labelParams.leftMargin = Theme.dip(context, 6f);
            step.addView(label, labelParams);

            if (i < labels.length - 1) {
                View line = new View(context);
                line.setBackgroundColor(done ? 0x663FD06A : Theme.LINE);
                LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(
                        Theme.dip(context, 44f), Theme.dip(context, 1.5f));
                lineParams.leftMargin = Theme.dip(context, 10f);
                lineParams.rightMargin = Theme.dip(context, 10f);
                step.addView(line, lineParams);
            }
            bar.addView(step);
        }
        return bar;
    }

    // ── 按钮 / 卡片 ───────────────────────────────────────────────

    /** 软糖按钮（绿/蓝/黄/透明），自带焦点反馈 */
    static Button candyButton(Context context, String label, String focusLabel,
                              int from, int to, int edge, int textColor, float textSp) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(context, textSp));
        button.setTextColor(textColor);
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setPadding(Theme.dip(context, 23f), Theme.dip(context, 11f),
                Theme.dip(context, 23f), Theme.dip(context, 11f));
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);

        float radius = Theme.dip(context, 20f);
        Drawable idle = Theme.candy(from, to, edge, radius, Theme.dip(context, 6f));
        Drawable focus = Theme.candy(lighten(from), lighten(to), Theme.LEMON, radius,
                Theme.dip(context, 6f));
        button.setBackground(idle);
        button.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean hasFocus) {
                button.setBackground(hasFocus ? focus : idle);
                if (focusLabel != null) {
                    button.setText(hasFocus ? focusLabel : label);
                }
                view.animate().scaleX(hasFocus ? 1.045f : 1f)
                        .scaleY(hasFocus ? 1.045f : 1f)
                        .setDuration(140L).start();
            }
        });
        return button;
    }

    /**
     * 选项卡片（是 / 没有 / 四选一）：未选中是暗卡片，选中换成亮色软糖 + 前面加 ▶，
     * 孩子坐得远也能看出焦点压在哪。
     */
    static Button optionCard(Context context, String label, float textSp, int widthDp, int heightDp) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(context, textSp));
        button.setTextColor(Theme.TEXT);
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);
        button.setPadding(Theme.dip(context, 10f), Theme.dip(context, 6f),
                Theme.dip(context, 10f), Theme.dip(context, 6f));

        float radius = Theme.dip(context, 17f);
        Drawable idle = Theme.card(Theme.CARD_TOP, Theme.CARD_BOTTOM, Theme.CARD_EDGE, radius,
                Theme.dip(context, 1.5f));
        GradientDrawable hot = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF9ADCFF, Theme.SKY});
        hot.setCornerRadius(radius);
        hot.setStroke(Theme.dip(context, 4f), Theme.LEMON);
        Drawable focus = hot;

        button.setBackground(idle);
        button.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean hasFocus) {
                if (button.getTag() != null) {
                    return;   // 已经判过对错（绿/红）的按钮不再改外观
                }
                button.setBackground(hasFocus ? focus : idle);
                button.setTextColor(hasFocus ? Theme.INK : Theme.TEXT);
                button.setText(hasFocus ? "▶ " + label : label);
                view.animate().scaleX(hasFocus ? 1.05f : 1f)
                        .scaleY(hasFocus ? 1.05f : 1f)
                        .setDuration(140L).start();
            }
        });

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                widthDp > 0 ? Theme.dip(context, widthDp) : ViewGroup.LayoutParams.WRAP_CONTENT,
                heightDp > 0 ? Theme.dip(context, heightDp) : ViewGroup.LayoutParams.WRAP_CONTENT);
        button.setLayoutParams(params);
        return button;
    }

    /** 判完对错的实心卡片（绿对 / 红错） */
    static Drawable judgedCard(Context context, int color, float radiusDp) {
        return Theme.card(color, color, Theme.CARD_EDGE, Theme.dip(context, radiusDp),
                Theme.dip(context, 2f));
    }

    /** 把一个普通 View 包成可聚焦卡片（用于自绘控件的容器） */
    static void attachFocus(View view, Drawable idle, Drawable focused, boolean scale) {
        view.setBackground(idle);
        view.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus ? focused : idle);
                if (scale) {
                    v.animate().scaleX(hasFocus ? 1.045f : 1f)
                            .scaleY(hasFocus ? 1.045f : 1f)
                            .setDuration(140L).start();
                }
            }
        });
    }

    /** 透明的可聚焦容器：内容自己画，焦点只换外圈 */
    static Drawable focusRing(Context context, float radiusDp) {
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(Theme.dip(context, radiusDp));
        ring.setColor(0x00000000);
        ring.setStroke(Theme.dip(context, 2.5f), Theme.LEMON);
        return ring;
    }

    /** 蒙一层白：软糖按钮聚焦时提亮 */
    private static int lighten(int color) {
        int r = Math.min(255, (int) (((color >> 16) & 0xFF) * 1.12f) + 10);
        int g = Math.min(255, (int) (((color >> 8) & 0xFF) * 1.12f) + 10);
        int b = Math.min(255, (int) ((color & 0xFF) * 1.12f) + 10);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    // ── 圆形标签（问题编号 / 短标签） ─────────────────────────────

    static TextView circleBadge(Context context, String label, float sizeDp, int textColor,
                                int fillColor, int ringColor) {
        TextView view = strong(context, label, 11f, textColor, Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(fillColor);
        if (ringColor != 0) {
            bg.setStroke(Theme.dip(context, 1.5f), ringColor);
        }
        view.setBackground(bg);
        view.setLayoutParams(new LinearLayout.LayoutParams(
                Theme.dip(context, sizeDp), Theme.dip(context, sizeDp)));
        return view;
    }
}
