package com.awen.tvguard;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;

/**
 * 开机/唤醒的第一屏: 三道生活习惯题(机主 2026-10-02 定的), 按时间裁到 1~3 道,
 * 见 {@link #active}。
 *
 *   ① 请问你今天吃完早饭了吗？
 *   ② 请问你刷牙了吗？
 *   ③ 请问现在到上学时间了吗？
 *
 * 三道都要答「是」才放行去认字页; 答「没有」就停在那一题上, 按钮锁
 * {@link Prefs#studyWaitSeconds} 秒(默认 60 秒), 提示先去把事做了再来 ——
 * 也就是"回答没有就不允许进入"。
 *
 * 顺序: **先问这三题 → 再进认字页(认字+闯关)** → 才放行看哔哩哔哩。
 * 遥控器: 左右选、OK 确认; 触屏直接点。长按 OK 5 秒是家长入口(回 CleanYourTV 桌面)。
 *
 * 版面: 2026-12 按 design/index.html 重做 —— 顶栏 / 问候 + 进度点 / 一张问题卡 /
 * 底部遥控器提示。答「没有」时选项变灰, 卡片底下多一条倒计时。
 */
public class HabitQuizActivity extends Activity {

    private static final String[] QUESTIONS = {
            "请问你今天吃完早饭了吗？",
            "请问你刷牙了吗？",
            "请问现在到上学时间了吗？",
    };
    private static final String[] TODO = {
            "先去把早饭吃完，吃完再按「是」",
            "先去刷牙，刷完再按「是」",
            "先去准备上学，准备好了再按「是」",
    };
    private static final String[] SHORT = {"早饭", "刷牙", "上学时间"};
    /** 机主 2026-10-24: 早饭、刷牙都是早上的事, 过了这点别再问(早上刷牙, 下午刷什么) */
    private static final int MORNING_GATE_MINUTES = 8 * 60 + 30;

    /** 家长入口: 长按确定键这么久 -> 回 VIDAA 桌面 */
    private static final long PARENT_EXIT_HOLD_MS = 5000L;

    /** 这一页正开着没有(看护页用它防重复拉起) */
    private static volatile boolean running = false;

    private final Handler handler = new Handler(Looper.getMainLooper());

    /**
     * 这一轮实际要问哪几道(0=早饭 1=刷牙 2=上学时间)。
     *
     * 机主 2026-10-02: "下午 4 点以后不用问上学这道题了" —— 放学之后那题没意义,
     * 就只问前两道。上学之前同理不问: 禁看时段从 school_start 才开始, 8 点前答
     * "还没到上学时间"是实话, 不该按"没把该做的事做了"罚一道锁(机主 2026-10-20
     * 发现 7 点开机就被锁)。所以只有正落在上学时段里才问第③题, 时段关掉
     * (start >= end)时整天都不问 —— 那时"上不上学"这条规则本来就没生效。
     *
     * 机主 2026-10-24: 第①②题(早饭、刷牙)是早上的事, 过了 {@link #MORNING_GATE_MINUTES}
     * 就别再问 —— 那时"吃完早饭了吗""刷牙了吗"已经不是孩子能补做的事, 答"没有"只会
     * 白锁 60 秒。两道都过点、又不问上学时, 一道都不剩, 由 {@link MainActivity} 直接
     * 跳过答题页放行去认字。
     */
    private int[] active = {0, 1, 2};
    /** 这一轮问的是第几道(值取自 active) */
    private int question = 0;

    private TextView titleView;
    private LinearLayout dotsRow;
    private TextView badgeView;
    private TextView promptView;
    private LinearLayout optionsRow;
    private TextView feedbackView;
    private LinearLayout lockRow;
    private TextView lockView;
    private LinearLayout lockTrack;
    private View lockFill;
    private View lockRest;

    private int index = 0;
    private int waitSeconds = 60;
    private final StringBuilder answers = new StringBuilder();
    private long lockedUntilElapsed = 0L;
    private long okDownAtElapsed = 0L;
    private final Runnable waitTick = new Runnable() {
        @Override
        public void run() {
            long left = (lockedUntilElapsed - SystemClock.elapsedRealtime() + 999) / 1000;
            if (left > 0) {
                updateLock(left);
                handler.postDelayed(this, 1000L);
                return;
            }
            lockRow.setVisibility(View.GONE);
            showQuestion();
        }
    };

    static boolean isRunning() {
        return running;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        running = true;
        // 放假的日子(周末/法定节假日)、上学时段关着 → 都不问"到上学时间了吗" —— 机主 2026-10-03
        boolean morning = morningQuestionsNow();
        boolean inSchoolWindow = QuietHours.inSchoolWindowNow(this);
        active = questionsFor(morning, inSchoolWindow);
        waitSeconds = Math.max(5, Prefs.studyWaitSeconds(this));
        Log.i(Config.TAG, "开机问答: 上学时段[" + QuietHours.schoolText(this) + "], "
                + "问 " + active.length + " 道题"
                + (morning ? "" : "(早饭/刷牙已过点)")
                + (inSchoolWindow ? "" : "(不问上学时间)"));
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Theme.NIGHT));
        setContentView(buildUi());
        startQuiz();
    }

    /** 这一轮该问哪几道; 返回空数组表示没题可问, 调用方该跳过答题页 */
    static int[] questionsFor(Context context) {
        return questionsFor(morningQuestionsNow(), QuietHours.inSchoolWindowNow(context));
    }

    /** 早上那两道(早饭/刷牙)现在还在点上吗 */
    private static boolean morningQuestionsNow() {
        Calendar now = Calendar.getInstance();
        return now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
                < MORNING_GATE_MINUTES;
    }

    private static int[] questionsFor(boolean morning, boolean inSchoolWindow) {
        if (morning) {
            return inSchoolWindow ? new int[]{0, 1, 2} : new int[]{0, 1};
        }
        return inSchoolWindow ? new int[]{2} : new int[]{};
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        running = false;
        HanziVoice.stopFor(this);   // 只收自己起的声音（下一页可能已经接班了）
        super.onDestroy();
    }

    /**
     * 把题目念出来(机主: "这三句话也念 tts")。
     *
     * 走的是认字页同一套: 电视上没装中文语音包, 系统 TTS 念不了中文, 所以用
     * {@link HanziVoice}(服务端合成 + 本地缓存), 断网时静默跳过, 不挡答题。
     */
    private void speak(final String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                HanziVoice.play(HabitQuizActivity.this, text, null, null);
            }
        }, "habit-voice").start();
    }

    // ── 版面 ──────────────────────────────────────────────────────

    private View buildUi() {
        LinearLayout root = Ui.column(this);
        // 整页内容水平居中：问题卡是固定宽度，根布局不加这条会贴在左边，
        // 标题/进度点看着就"没对齐"（机主 2026-12-10 反馈）
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackground(Theme.screenBackground(this));
        int padH = Theme.dip(this, 48f);
        root.setPadding(padH, Theme.dip(this, 27f), padH, Theme.dip(this, 26f));

        root.addView(Ui.topbar(this, "电视看护"));
        root.addView(Ui.spacer(this, 8f));

        // 问候 + 标题 + 进度点
        LinearLayout head = Ui.column(this);
        head.setGravity(Gravity.CENTER_HORIZONTAL);
        head.addView(Ui.eyebrow(this, greeting() + "，" + childName()));

        titleView = Ui.strong(this, "", 28f, Theme.TEXT, Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = Ui.wrap();
        titleParams.topMargin = Theme.dip(this, 7f);
        head.addView(titleView, titleParams);

        dotsRow = Ui.row(this);
        dotsRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dotParams = Ui.wrap();
        dotParams.topMargin = Theme.dip(this, 10f);
        head.addView(dotsRow, dotParams);
        root.addView(head);

        root.addView(Ui.flex(this));

        // 问题卡
        LinearLayout card = Ui.column(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(Theme.card(0x1AFFFFFF, 0x08FFFFFF, 0x337FD1FF,
                Theme.dip(this, 22f), Theme.dip(this, 1f)));
        card.setPadding(Theme.dip(this, 36f), Theme.dip(this, 27f),
                Theme.dip(this, 36f), Theme.dip(this, 26f));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 660f), ViewGroup.LayoutParams.WRAP_CONTENT);
        root.addView(card, cardParams);

        LinearLayout badgeWrap = Ui.row(this);
        badgeWrap.setGravity(Gravity.CENTER);
        badgeView = Ui.circleBadge(this, SHORT[0], 42f, Theme.INK, Theme.LEMON, 0);
        // 圈里放的是文字, 稍微小一点才塞得下
        badgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 14f));
        badgeWrap.addView(badgeView);
        card.addView(badgeWrap);

        promptView = Ui.strong(this, "", 34f, Theme.TEXT, Gravity.CENTER);
        promptView.setLineSpacing(Theme.dip(this, 6f), 1f);
        LinearLayout.LayoutParams promptParams = Ui.matchWidth();
        promptParams.topMargin = Theme.dip(this, 13f);
        card.addView(promptView, promptParams);

        optionsRow = Ui.row(this);
        optionsRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams optionsParams = Ui.wrap();
        optionsParams.topMargin = Theme.dip(this, 20f);
        card.addView(optionsRow, optionsParams);

        feedbackView = Ui.text(this, "", 13.5f, Theme.TEXT_CORAL, Gravity.CENTER);
        LinearLayout.LayoutParams feedbackParams = Ui.matchWidth();
        feedbackParams.topMargin = Theme.dip(this, 14f);
        card.addView(feedbackView, feedbackParams);

        // 答「没有」之后才出现: 一条倒计时
        lockRow = Ui.column(this);
        lockRow.setVisibility(View.GONE);
        lockRow.setBackground(Theme.card(0x1AFF8E86, 0x10FF8E86, 0x57FF8E86,
                Theme.dip(this, 20f), Theme.dip(this, 1f)));
        lockRow.setPadding(Theme.dip(this, 16f), Theme.dip(this, 9f),
                Theme.dip(this, 16f), Theme.dip(this, 11f));
        LinearLayout.LayoutParams lockParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 480f), ViewGroup.LayoutParams.WRAP_CONTENT);
        lockParams.topMargin = Theme.dip(this, 14f);
        card.addView(lockRow, lockParams);

        lockView = Ui.text(this, "", 13f, Theme.TEXT_CORAL, Gravity.CENTER);
        lockRow.addView(lockView);

        lockTrack = Ui.row(this);
        lockTrack.setBackground(Theme.card(0x33FF8E86, 0x33FF8E86, 0,
                Theme.dip(this, 3f), 0));
        lockTrack.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams trackParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dip(this, 3f));
        trackParams.topMargin = Theme.dip(this, 8f);
        lockRow.addView(lockTrack, trackParams);

        lockFill = new View(this);
        lockFill.setBackground(Theme.card(0xFFFF8E86, 0xFFFF8E86, 0,
                Theme.dip(this, 3f), 0));
        lockRest = new View(this);
        lockTrack.addView(lockFill, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        lockTrack.addView(lockRest, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 0f));

        root.addView(Ui.flex(this));
        root.addView(Ui.text(this,
                "左右选择，按 OK 确认 · 题目会自动念出来", 12f, Theme.DIM, Gravity.CENTER));
        return root;
    }

    private void startQuiz() {
        if (active.length == 0) {
            // 按时间裁完一道题都不剩（下午开机 / 上学时段关着）时不该停在这一页
            Log.i(Config.TAG, "开机问答: 没有要问的题目, 直接放行");
            Prefs.setHabitPending(this, false);
            setResult(RESULT_OK);
            finish();
            return;
        }
        index = 0;
        answers.setLength(0);
        titleView.setText("先回答 " + active.length + " 个小问题");
        buildDots();
        showQuestion();
    }

    private void buildDots() {
        dotsRow.removeAllViews();
        for (int i = 0; i < active.length; i++) {
            View dot = new View(this);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(i <= index ? Theme.LEMON : 0x22FFFFFF);
            dot.setBackground(bg);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    Theme.dip(this, i == index ? 22f : 7f), Theme.dip(this, 7f));
            params.leftMargin = Theme.dip(this, i == 0 ? 0 : 5f);
            params.rightMargin = Theme.dip(this, 5f);
            dot.setLayoutParams(params);
            dotsRow.addView(dot);
        }
    }

    private void showQuestion() {
        question = active[index];
        feedbackView.setText("");
        lockRow.setVisibility(View.GONE);
        buildDots();
        badgeView.setText(SHORT[question]);
        promptView.setText(QUESTIONS[question]);
        speak(QUESTIONS[question]);
        optionsRow.removeAllViews();
        optionsRow.addView(option("是", true));
        optionsRow.addView(option("没有", false));
        if (optionsRow.getChildCount() > 0) {
            final View first = optionsRow.getChildAt(0);
            // 窗口还没挂上时 requestFocus 会落空，等一帧再要焦点
            optionsRow.post(new Runnable() {
                @Override
                public void run() {
                    first.requestFocus();
                }
            });
        }
    }

    /**
     * 选项卡片。未聚焦是暗卡片 + 亮色描边；聚焦时「是」变薄荷实心、「没有」变柠檬实心，
     * 前面加 ▶ —— 只有遥控器，孩子必须一眼看出焦点压在哪个上。
     */
    private Button option(final String label, final boolean yes) {
        final Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 22f));
        button.setTextColor(Theme.TEXT);
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);
        button.setPadding(Theme.dip(this, 21f), Theme.dip(this, 13f),
                Theme.dip(this, 21f), Theme.dip(this, 13f));

        final float radius = Theme.dip(this, 15f);
        final Drawable idle;
        if (yes) {
            idle = Theme.card(0x263FD06A, 0x123FD06A, 0x663FD06A, radius, Theme.dip(this, 1.5f));
        } else {
            idle = Theme.card(Theme.CARD_TOP, Theme.CARD_BOTTOM, Theme.CARD_EDGE, radius,
                    Theme.dip(this, 1.5f));
        }
        final Drawable hot;
        if (yes) {
            GradientDrawable green = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0xFF7CF0A1, Theme.MINT});
            green.setCornerRadius(radius);
            green.setStroke(Theme.dip(this, 2.5f), Theme.LEMON);
            hot = green;
        } else {
            GradientDrawable lemon = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0xFFFFE08C, Theme.LEMON});
            lemon.setCornerRadius(radius);
            lemon.setStroke(Theme.dip(this, 2.5f), 0x66FFFFFF);
            hot = lemon;
        }

        button.setBackground(idle);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                Theme.dip(this, 150f), ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = Theme.dip(this, 16f);
        params.rightMargin = Theme.dip(this, 16f);
        button.setLayoutParams(params);

        button.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean focused) {
                button.setBackground(focused ? hot : idle);
                button.setTextColor(focused ? Theme.INK : Theme.TEXT);
                button.setText(focused ? "▶ " + label : label);
                button.animate().scaleX(focused ? 1.05f : 1f)
                        .scaleY(focused ? 1.05f : 1f).setDuration(140L).start();
            }
        });
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (SystemClock.elapsedRealtime() < lockedUntilElapsed) {
                    return;   // 锁着: 先把该做的事做了
                }
                answer(yes);
            }
        });
        return button;
    }

    private void answer(boolean yes) {
        record(question, yes);
        if (yes) {
            index++;
            if (index >= active.length) {
                finishAllYes();
            } else {
                showQuestion();
            }
            return;
        }
        // 回答"没有": 不允许进入, 停在本题, 按钮锁一会儿
        int wait = Math.max(5, Prefs.studyWaitSeconds(this));
        lockedUntilElapsed = SystemClock.elapsedRealtime() + wait * 1000L;
        waitSeconds = wait;
        feedbackView.setTextColor(Theme.TEXT_CORAL);
        feedbackView.setText("还没做完呀，" + TODO[question]);
        optionsRow.removeAllViews();
        optionsRow.addView(option("是", true));
        optionsRow.addView(option("没有", false));
        setChoicesDimmed(true);
        updateLock(wait);
        lockRow.setVisibility(View.VISIBLE);
        speak("还没做完呀，" + TODO[question]);
        Log.i(Config.TAG, "开机问答回答「没有」: " + SHORT[question] + ", 锁 " + wait + " 秒");
        handler.removeCallbacks(waitTick);
        handler.postDelayed(waitTick, 1000L);
    }

    private void setChoicesDimmed(boolean dimmed) {
        for (int i = 0; i < optionsRow.getChildCount(); i++) {
            View child = optionsRow.getChildAt(i);
            child.setAlpha(dimmed ? 0.38f : 1f);
            child.setFocusable(!dimmed);
            child.setClickable(!dimmed);
        }
    }

    private void updateLock(long left) {
        lockView.setText("还没做完，还要等 " + left + " 秒才能重新回答");
        int total = Math.max(1, waitSeconds);
        float done = Math.max(0.02f, (total - left) / (float) total);
        LinearLayout.LayoutParams fillParams = (LinearLayout.LayoutParams) lockFill.getLayoutParams();
        LinearLayout.LayoutParams restParams = (LinearLayout.LayoutParams) lockRest.getLayoutParams();
        fillParams.weight = done;
        restParams.weight = Math.max(0.001f, 1f - done);
        lockFill.setLayoutParams(fillParams);
        lockRest.setLayoutParams(restParams);
    }

    /** 记一行答案给家长看(状态里会带出去) */
    private void record(int question, boolean yes) {
        String line = SHORT[question] + "=" + (yes ? "是" : "没有");
        // 同一题重答就替换掉旧的那段
        String all = Prefs.habitAnswers(this);
        StringBuilder sb = new StringBuilder();
        for (String part : all.split(" ")) {
            if (part.isEmpty() || part.startsWith(SHORT[question] + "=")) {
                continue;
            }
            sb.append(part).append(' ');
        }
        sb.append(line);
        Prefs.setHabitAnswers(this, sb.toString());
    }

    private void finishAllYes() {
        Prefs.setHabitPending(this, false);
        Log.i(Config.TAG, "开机问答全过: " + Prefs.habitAnswers(this));
        titleView.setText("都答完了，真棒！");
        promptView.setText("现在去认今天的字吧");
        feedbackView.setTextColor(Theme.TEXT_MINT);
        feedbackView.setText("开始认字…");
        badgeView.setBackground(null);
        badgeView.setText("✓");
        badgeView.setTextColor(Theme.MINT);
        badgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 34f));
        optionsRow.removeAllViews();
        setResult(RESULT_OK);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                finish();
            }
        }, 1800L);
    }

    /** 家长入口: 长按 OK 5 秒直接回 CleanYourTV 桌面(并把问答标记成过了, 免得一直拦) */
    private void openVidaaDesktop() {
        Prefs.setHabitPending(this, false);
        Desktop.goHome(this);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (okDownAtElapsed == 0L) {
                    okDownAtElapsed = SystemClock.elapsedRealtime();
                }
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                long held = okDownAtElapsed == 0L
                        ? 0L : SystemClock.elapsedRealtime() - okDownAtElapsed;
                okDownAtElapsed = 0L;
                if (held >= PARENT_EXIT_HOLD_MS) {
                    Log.i(Config.TAG, "开机问答页: 长按确定 " + held / 1000 + " 秒, 家长入口");
                    openVidaaDesktop();
                    return true;
                }
            }
            return super.dispatchKeyEvent(event);
        }
        if (code == KeyEvent.KEYCODE_POWER || code == KeyEvent.KEYCODE_SLEEP
                || code == KeyEvent.KEYCODE_WAKEUP || code == KeyEvent.KEYCODE_SOFT_SLEEP) {
            return super.dispatchKeyEvent(event);
        }
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            return true;      // 这一页也不能退出去
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        // 不给退: 答完才走
    }

    // ── 小工具 ────────────────────────────────────────────────────

    private String childName() {
        String name = Prefs.childName(this).trim();
        return name.isEmpty() ? "小朋友" : name;
    }

    private static String greeting() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (hour < 11) {
            return "早上好";
        }
        if (hour < 18) {
            return "下午好";
        }
        return "晚上好";
    }
}
