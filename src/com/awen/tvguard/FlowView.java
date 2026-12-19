package com.awen.tvguard;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/**
 * 极简的"一行装不下就换行"容器。
 *
 * 为什么需要它: 认字页那排笔画名药丸以前是横着一条 {@code LinearLayout} 塞进
 * {@code HorizontalScrollView}, 笔画多的字(熊 14 画、鹅 12 画)加起来有一千多 dp,
 * 直接顶出卡片右边界; 而电视只有遥控器, 滚动条又没焦点, 孩子根本看不到后几笔
 * (机主 2026-12-19 反馈: "认字笔画太多会超出边界, 比如今天认的字熊")。
 *
 * 这里只做换行, 不做测量优化: 子 View 用 {@link MarginLayoutParams}(和
 * {@code LinearLayout.LayoutParams} 兼容), 高度按内容 wrap。
 */
final class FlowView extends ViewGroup {

    /** 同一行里两个子 View 之间的间距(px) */
    private final int hGap;
    /** 换行时行与行之间的间距(px) */
    private final int vGap;

    FlowView(Context context) {
        super(context);
        hGap = Theme.dip(context, 5f);
        vGap = Theme.dip(context, 5f);
    }

    @Override
    protected LayoutParams generateDefaultLayoutParams() {
        return new MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }

    @Override
    protected boolean checkLayoutParams(LayoutParams p) {
        return p instanceof MarginLayoutParams;
    }

    @Override
    protected LayoutParams generateLayoutParams(LayoutParams p) {
        MarginLayoutParams out = new MarginLayoutParams(p);
        if (p instanceof MarginLayoutParams) {
            out.leftMargin = ((MarginLayoutParams) p).leftMargin;
            out.rightMargin = ((MarginLayoutParams) p).rightMargin;
            out.topMargin = ((MarginLayoutParams) p).topMargin;
            out.bottomMargin = ((MarginLayoutParams) p).bottomMargin;
        }
        return out;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int maxWidth = MeasureSpec.getSize(widthMeasureSpec);
        int left = getPaddingLeft();
        int right = maxWidth - getPaddingRight();
        int x = left;
        int y = getPaddingTop();
        int rowHeight = 0;
        int used = 0;

        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) {
                continue;
            }
            measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, 0);
            MarginLayoutParams lp = (MarginLayoutParams) child.getLayoutParams();
            int cw = child.getMeasuredWidth() + lp.leftMargin + lp.rightMargin;
            int ch = child.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
            boolean wrap = x != left && x + cw > right;
            if (wrap) {
                used = Math.max(used, x - left);
                x = left;
                y += rowHeight + vGap;
                rowHeight = 0;
            }
            child.setTag(cw);                 // 给 onLayout 用的行内偏移
            x += cw;
            rowHeight = Math.max(rowHeight, ch);
        }
        used = Math.max(used, x - left);

        setMeasuredDimension(
                resolveSize(used + getPaddingLeft() + getPaddingRight(), widthMeasureSpec),
                resolveSize(y + rowHeight + getPaddingBottom() - getPaddingTop()
                        + getPaddingTop(), heightMeasureSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int left = getPaddingLeft();
        int width = r - l;
        int x = left;
        int y = getPaddingTop();
        int rowHeight = 0;

        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) {
                continue;
            }
            MarginLayoutParams lp = (MarginLayoutParams) child.getLayoutParams();
            int cw = child.getMeasuredWidth() + lp.leftMargin + lp.rightMargin;
            int ch = child.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
            if (x != left && x + cw > width - getPaddingRight()) {
                x = left;
                y += rowHeight + vGap;
                rowHeight = 0;
            }
            child.layout(x + lp.leftMargin, y + lp.topMargin,
                    x + lp.leftMargin + child.getMeasuredWidth(),
                    y + lp.topMargin + child.getMeasuredHeight());
            x += cw;
            rowHeight = Math.max(rowHeight, ch);
        }
    }
}
