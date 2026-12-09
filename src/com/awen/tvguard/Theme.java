package com.awen.tvguard;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.DisplayMetrics;

/**
 * 全 App 统一的「夜空卡通」色板和缩放口径。
 *
 * 以前五个界面各自抄一份 GitHub 深色常量，改一处要翻五个文件；字号口径也不一致
 * （认字页按屏幕短边缩放、提示页按 density、答题页干脆写死像素）。这里收口成
 * 一套：颜色只有下面这些常量，尺寸只有 px()/sp()/dip() 三个函数。
 *
 * 底色仍是深色 —— 电视挂在客厅，白天背景光强，白底会晃小孩的眼睛。
 */
public final class Theme {

    private Theme() {
    }

    /** 页面底色：深夜蓝 */
    public static final int NIGHT = 0xFF0B1026;
    /** 页面底色最深一档（::before 星空 / 焦点环内圈） */
    public static final int NIGHT_DEEP = 0xFF080D20;
    /** 页面顶部那层稍亮的蓝（渐变起点） */
    public static final int NIGHT_TOP = 0xFF0A1128;
    /** 卡片底色 */
    public static final int CARD = 0xFF161F3D;
    /** 卡片渐变：上沿微亮 */
    public static final int CARD_TOP = 0x16FFFFFF;
    /** 卡片渐变：下沿沉下去 */
    public static final int CARD_BOTTOM = 0x08FFFFFF;
    /** 卡片描边 / 分隔线 */
    public static final int CARD_EDGE = 0xFF2B3A6B;
    /** 更淡的一圈描边（大卡片用） */
    public static final int EDGE_SOFT = 0x2E7FD1FF;
    /** 分隔线 */
    public static final int LINE = 0x14FFFFFF;

    /** 主文字 */
    public static final int TEXT = 0xFFF1F5FF;
    /** 次一级文字(仍要保证电视上看得清, 别拿 DIM 顶替) */
    public static final int TEXT_SOFT = 0xFFC9D6FF;
    /** 次要文字：说明、脚注 */
    public static final int DIM = 0xFF8FA3C8;
    /** 深色文字(压在亮色软糖按钮上的字) */
    public static final int INK = 0xFF08102A;
    /** 薄荷色系文字 */
    public static final int TEXT_MINT = 0xFFD7FFE4;
    /** 珊瑚色系文字 */
    public static final int TEXT_CORAL = 0xFFFFC9C4;
    /** 柠檬色系文字 */
    public static final int TEXT_LEMON = 0xFFFFE6A8;
    /** 天蓝色系文字 */
    public static final int TEXT_SKY = 0xFFCFEAFF;

    /** 柠檬黄：强调、例句 */
    public static final int LEMON = 0xFFFFD166;
    /** 珊瑚粉：警示但不刺眼（原来的 #F85149 在 TV 上像报警） */
    public static final int CORAL = 0xFFFF8E86;
    /** 薄荷绿：可以点、充裕 */
    public static final int MINT = 0xFF3FD06A;
    /** 薄荷绿的深一档，软糖按钮的下沿和渐变起点 */
    public static final int MINT_DEEP = 0xFF1F883D;
    /** 天蓝：笔顺、聚焦 */
    public static final int SKY = 0xFF7FD1FF;
    /** 葡萄紫：点缀 */
    public static final int GRAPE = 0xFFA78BFA;

    /** 剩余时间充足 */
    public static final int PLENTY = MINT;
    /** 快用完了 */
    public static final int RUNNING_OUT = LEMON;
    /** 用完了 */
    public static final int EXHAUSTED = CORAL;

    /** 版面定稿时的屏幕短边（dp），其它屏按这个比例缩放 */
    public static final float BASE_SHORT_SIDE_DP = 540f;

    /**
     * 本机相对电视屏的缩放倍数，夹在 [0.6, 1.4]：手机上是 0.6 左右，
     * 不会一个大字顶掉半屏；4K 电视上也别大到盖住画面。
     */
    public static float uiScale(Context context) {
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        float shortSideDp = Math.min(metrics.widthPixels, metrics.heightPixels) / metrics.density;
        return Math.max(0.6f, Math.min(1.4f, shortSideDp / BASE_SHORT_SIDE_DP));
    }

    /** 版面里写的"数"到本机像素（原来 MainActivity 里的 Math.round(N * uiScale)） */
    public static int px(Context context, float base) {
        return Math.round(base * uiScale(context));
    }

    /** 电视上定稿的字号(sp) -> 本机字号(sp)，配 setTextSize(COMPLEX_UNIT_SP, ...) 用 */
    public static float sp(Context context, float tvSizeSp) {
        return tvSizeSp * uiScale(context);
    }

    /** 真正的 dp -> 像素（叠加窗口的边距、描边宽度这类不随版面缩放的量） */
    public static int dip(Context context, float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    /** 圆角卡片底：竖向微渐变 + 一圈亮色描边 */
    public static GradientDrawable card(int topColor, int bottomColor, int strokeColor,
                                        float radiusPx, float strokeWidthPx) {
        GradientDrawable drawable = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{topColor, bottomColor});
        drawable.setCornerRadius(radiusPx);
        if (strokeColor != 0 && strokeWidthPx > 0f) {
            drawable.setStroke((int) Math.max(1f, strokeWidthPx), strokeColor);
        }
        return drawable;
    }

    /** 半透明柔光卡片（设计稿里的 .card）：上亮下暗 + 一圈淡描边 */
    public static Drawable softCard(Context context, float radiusPx) {
        return card(CARD_TOP, CARD_BOTTOM, EDGE_SOFT, radiusPx, dip(context, 1f));
    }

    /**
     * 整页底色：深夜蓝竖向渐变 + 左上角一团天光、右下角一团紫光。
     *
     * 原来五个界面都是一块纯色 NIGHT，看着像"没画完"；这里用 Drawable 叠三层就够，
     * 不用贴图，也没有额外内存。
     */
    public static Drawable screenBackground(Context context) {
        GradientDrawable base = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{NIGHT_TOP, NIGHT, NIGHT_DEEP});

        GradientDrawable skyGlow = new GradientDrawable();
        skyGlow.setShape(GradientDrawable.RECTANGLE);
        skyGlow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        skyGlow.setColors(new int[]{0x247FD1FF, 0x007FD1FF});
        skyGlow.setGradientRadius(Math.max(1f, dip(context, 700f)));
        skyGlow.setGradientCenter(0.10f, -0.05f);

        GradientDrawable grapeGlow = new GradientDrawable();
        grapeGlow.setShape(GradientDrawable.RECTANGLE);
        grapeGlow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        grapeGlow.setColors(new int[]{0x22A78BFA, 0x00A78BFA});
        grapeGlow.setGradientRadius(Math.max(1f, dip(context, 600f)));
        grapeGlow.setGradientCenter(0.94f, 1.08f);

        return new LayerDrawable(new Drawable[]{base, skyGlow, grapeGlow});
    }

    /**
     * 软糖按钮底：深色那层垫在下面露出一条下沿，上面是左→右渐变，看着就有厚度。
     *
     * @param radiusPx    圆角，调用方按字号给（写死像素的话在小屏上会变成药丸）
     * @param thicknessPx 下沿露出多厚
     */
    public static Drawable candy(int fromColor, int toColor, int edgeColor,
                                 float radiusPx, float thicknessPx) {
        GradientDrawable bottom = new GradientDrawable();
        bottom.setColor(edgeColor);
        bottom.setCornerRadius(radiusPx);

        GradientDrawable top = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT, new int[]{fromColor, toColor});
        top.setCornerRadius(radiusPx);

        LayerDrawable layered = new LayerDrawable(new Drawable[]{bottom, top});
        layered.setLayerInset(1, 0, 0, 0, Math.round(thicknessPx));
        return layered;
    }
}
