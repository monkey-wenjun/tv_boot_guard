package com.awen.tvguard;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/**
 * 到点提示页 —— 标题 + 原因 + 大字倒计时 + 今日剩余, 没有按钮, 按返回也关不掉。
 *
 * 时间用完/还在休息间隔里, 电视上先弹这一页倒计时十几秒, 然后再待机;
 * 否则小孩只会看到屏幕一黑, 不知道发生了什么。
 *
 * 布局套了一层 ScrollView: 以前全部文案塞在一个 52sp 的文本框里, 长文案
 * ("看够 N 分钟 + 休息 + 今日剩余") 会超出 1080p 屏高, 底行的倒计时被裁掉
 * 看不见。现在倒计时是独立的一行, 字号向内容总高度让步。
 */
public class NoticeActivity extends Activity {
    private static final String EXTRA_TEXT = "text";
    private static final String EXTRA_COUNTDOWN = "countdown";
    private static final int BACKGROUND_COLOR = 0xFF0D1117;
    private static final int TITLE_COLOR = 0xFFF85149;
    private static final int TEXT_COLOR = 0xFFF0F6FC;
    private static final int DIM_COLOR = 0xFF8B949E;
    /** 兜底: 待机没成功时别让提示页一直挂着 */
    private static final long AUTO_FINISH_MS = 5 * 60_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView bodyView;
    private TextView countdownView;
    private static NoticeActivity current;

    static void show(Context context, String text, String countdown) {
        Intent intent = new Intent(context, NoticeActivity.class);
        intent.putExtra(EXTRA_TEXT, text);
        intent.putExtra(EXTRA_COUNTDOWN, countdown);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try {
            context.startActivity(intent);
        } catch (Exception e) {
            Log.w(Config.TAG, "弹出提示页失败", e);
        }
    }

    /** 关机失败/重新计时时把提示页收掉 */
    static void hide() {
        NoticeActivity activity = current;
        if (activity != null) {
            activity.finish();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setBackgroundDrawable(new ColorDrawable(BACKGROUND_COLOR));
        // 不设 FLAG_KEEP_SCREEN_ON: 那会跟待机打架, 让电视关不掉
        setContentView(buildContentView());
        current = this;
        applyIntent(getIntent());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                finish();
            }
        }, AUTO_FINISH_MS);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyIntent(intent);
    }

    private void applyIntent(Intent intent) {
        bodyView.setText(extract(intent, EXTRA_TEXT));
        String countdown = extract(intent, EXTRA_COUNTDOWN);
        countdownView.setText(countdown);
        countdownView.setVisibility(countdown.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (current == this) {
            current = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // 故意什么都不做: 这一页是通知, 不是能随便关掉的弹窗
    }

    private static String extract(Intent intent, String key) {
        String text = intent == null ? null : intent.getStringExtra(key);
        return text == null ? "" : text;
    }

    private View buildContentView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND_COLOR);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (40 * density);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(BACKGROUND_COLOR);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("电视看护");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f);
        title.setTextColor(DIM_COLOR);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        int gap = (int) (20 * density);

        bodyView = new TextView(this);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f);
        bodyView.setTextColor(TEXT_COLOR);
        bodyView.setGravity(Gravity.CENTER);
        bodyView.setPadding(0, gap, 0, gap);
        root.addView(bodyView);

        countdownView = new TextView(this);
        countdownView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 54f);
        countdownView.setTextColor(TITLE_COLOR);
        countdownView.setGravity(Gravity.CENTER);
        countdownView.setTypeface(null, Typeface.BOLD);
        countdownView.setPadding(0, gap / 2, 0, gap);
        root.addView(countdownView);

        TextView hint = new TextView(this);
        hint.setText(String.format(Locale.getDefault(), "%s 今天还可以看 %s",
                Config.WATCHER_NAME,
                DailyUsage.remainingMs(this) < 0
                        ? "不限" : Formats.duration(DailyUsage.remainingMs(this))));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        hint.setTextColor(TITLE_COLOR);
        hint.setGravity(Gravity.CENTER);
        root.addView(hint);
        return scroll;
    }
}
