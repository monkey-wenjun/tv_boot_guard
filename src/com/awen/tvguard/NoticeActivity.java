package com.awen.tvguard;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * 到点提示页 —— 全屏一句话, 没有按钮, 按返回也关不掉。
 *
 * 时间用完/还在休息间隔里, 电视上先弹这一页停留十几秒, 然后再待机;
 * 否则小孩只会看到屏幕一黑, 不知道发生了什么。
 */
public class NoticeActivity extends Activity {
    private static final String EXTRA_TEXT = "text";
    private static final int BACKGROUND_COLOR = 0xFF0D1117;
    private static final int TITLE_COLOR = 0xFFF85149;
    private static final int TEXT_COLOR = 0xFFF0F6FC;
    private static final int DIM_COLOR = 0xFF8B949E;
    /** 兜底: 待机没成功时别让提示页一直挂着 */
    private static final long AUTO_FINISH_MS = 5 * 60_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView bodyView;
    private static NoticeActivity current;

    static void show(Context context, String text) {
        Intent intent = new Intent(context, NoticeActivity.class);
        intent.putExtra(EXTRA_TEXT, text);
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
        bodyView.setText(extractText(getIntent()));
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
        bodyView.setText(extractText(intent));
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

    private static String extractText(Intent intent) {
        String text = intent == null ? null : intent.getStringExtra(EXTRA_TEXT);
        return text == null ? "" : text;
    }

    private View buildContentView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(120, 80, 120, 80);
        root.setBackgroundColor(BACKGROUND_COLOR);

        TextView title = new TextView(this);
        title.setText("电视看护");
        title.setTextSize(28f);
        title.setTextColor(DIM_COLOR);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        bodyView = new TextView(this);
        bodyView.setTextSize(52f);
        bodyView.setTextColor(TEXT_COLOR);
        bodyView.setGravity(Gravity.CENTER);
        bodyView.setPadding(0, 40, 0, 40);
        root.addView(bodyView);

        TextView hint = new TextView(this);
        hint.setText(String.format(Locale.getDefault(), "%s 今天还可以看 %s",
                Config.WATCHER_NAME,
                DailyUsage.remainingMs(this) < 0
                        ? "不限" : Formats.duration(DailyUsage.remainingMs(this))));
        hint.setTextSize(24f);
        hint.setTextColor(TITLE_COLOR);
        hint.setGravity(Gravity.CENTER);
        root.addView(hint);
        return root;
    }
}
