package com.awen.tvguard;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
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
 * 遥控器: 左右选、OK 确认; 触屏直接点。长按 OK 5 秒是家长入口(回 VIDAA 桌面)。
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

    /** 选项卡片圆角 / 软糖厚度的版面基准数（实际像素走 Theme.px，小屏不至于变成药丸） */
    private static final float CARD_RADIUS = 28f;
    /** 全答完那一刻的欢呼吉祥物高度（版面基准数） */
    private static final float CHEER_RESULT_HEIGHT = 160f;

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

    private TextView progressView;
    private TextView promptView;
    private LinearLayout optionsRow;
    private TextView feedbackView;

    private int index = 0;
    private final StringBuilder answers = new StringBuilder();
    private long lockedUntilElapsed = 0L;
    private long okDownAtElapsed = 0L;
    private final Runnable waitTick = new Runnable() {
        @Override
        public void run() {
            long left = (lockedUntilElapsed - SystemClock.elapsedRealtime() + 999) / 1000;
            if (left > 0) {
                feedbackView.setText(TODO[question] + "（还要等 " + left + " 秒）");
                handler.postDelayed(this, 1000L);
                return;
            }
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

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(Theme.NIGHT);
        root.setPadding(Theme.px(this, 80), Theme.px(this, 70), Theme.px(this, 80), Theme.px(this, 60));

        root.addView(text("先回答几个问题", 28, Theme.SKY, Gravity.CENTER));
        progressView = text("", 26, Theme.LEMON, Gravity.CENTER);
        progressView.setPadding(0, Theme.px(this, 30), 0, Theme.px(this, 20));
        root.addView(progressView);
        promptView = text("", 44, Theme.TEXT, Gravity.CENTER);
        promptView.setPadding(0, Theme.px(this, 20), 0, Theme.px(this, 50));
        root.addView(promptView);

        optionsRow = new LinearLayout(this);
        optionsRow.setOrientation(LinearLayout.HORIZONTAL);
        optionsRow.setGravity(Gravity.CENTER);
        root.addView(optionsRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        feedbackView = text("", 30, Theme.DIM, Gravity.CENTER);
        feedbackView.setPadding(0, Theme.px(this, 50), 0, 0);
        root.addView(feedbackView);
        root.addView(text("遥控器：左右选择，按 OK 确认", 18, Theme.DIM, Gravity.CENTER));
        return root;
    }

    private void startQuiz() {
        index = 0;
        answers.setLength(0);
        showQuestion();
    }

    private void showQuestion() {
        question = active[index];
        feedbackView.setText("");
        progressView.setText("第 " + (index + 1) + " 题 / 共 " + active.length + " 题");
        promptView.setText(QUESTIONS[question]);
        speak(QUESTIONS[question]);
        optionsRow.removeAllViews();
        optionsRow.addView(option("是", true));
        optionsRow.addView(option("没有", false));
        if (optionsRow.getChildCount() > 0) {
            optionsRow.getChildAt(0).requestFocus();
        }
    }

    private Button option(final String label, final boolean yes) {
        final Button button = new Button(this);
        button.setText(label);
        // 别做那么大: 之前 56sp/最小 320dp, 1080p 电视上是一整块占半屏(机主嫌大)
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 34));
        button.setMinWidth(Theme.px(this, 190));
        button.setAllCaps(false);
        button.setTextColor(Theme.TEXT);
        button.setBackground(optionCard(false));
        button.setFocusable(true);
        button.setPadding(Theme.px(this, 28), Theme.px(this, 10), Theme.px(this, 28), Theme.px(this, 10));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = Theme.px(this, 44);
        params.rightMargin = Theme.px(this, 44);
        button.setLayoutParams(params);
        button.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean focused) {
                if (focused) {
                    button.setBackground(optionCard(true));
                    button.setTextColor(Theme.NIGHT);   // 软糖是亮色底，白字压不住
                    button.setText("▶ " + label);
                } else {
                    button.setBackground(optionCard(false));
                    button.setTextColor(Theme.TEXT);
                    button.setText(label);
                }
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
        feedbackView.setTextColor(Theme.CORAL);
        feedbackView.setText("还没做完呀，" + TODO[question]);
        speak("还没做完呀，" + TODO[question]);
        Log.i(Config.TAG, "开机问答回答「没有」: " + SHORT[question] + ", 锁 " + wait + " 秒");
        handler.removeCallbacks(waitTick);
        handler.postDelayed(waitTick, 1000L);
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
        progressView.setText("都答完了，真棒！");
        promptView.setText("现在去认今天的字吧");
        feedbackView.setTextColor(Theme.MINT);
        feedbackView.setText("开始认字…");
        speak("都答完了，真棒！现在去认今天的字吧");
        optionsRow.removeAllViews();
        // 全答完的欢呼：没有 PNG 时这个 view 自己 GONE，选项行本来就清空了，不会多出空洞
        optionsRow.addView(Mascot.newView(this, Mascot.CHEER, Theme.px(this, CHEER_RESULT_HEIGHT)));
        setResult(RESULT_OK);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                finish();
            }
        }, 1800L);
    }

    /** 家长入口: 长按 OK 5 秒直接回 VIDAA 桌面(并把问答标记成过了, 免得一直拦) */
    private void openVidaaDesktop() {
        Prefs.setHabitPending(this, false);
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_HOME);
        intent.setComponent(new ComponentName(
                Config.VIDAA_LAUNCHER_PACKAGE, Config.VIDAA_LAUNCHER_ACTIVITY));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
        } catch (Exception e) {
            Log.w(Config.TAG, "打开 VIDAA 桌面失败", e);
        }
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

    /** size 是电视上定稿的字号(sp)，本机按 uiScale 折一下，手机上不会一个大字顶掉半屏 */
    private TextView text(String content, float size, int color, int gravity) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, size));
        view.setTextColor(color);
        view.setGravity(gravity);
        return view;
    }

    /**
     * 选项卡片底。未聚焦是夜空里的暗卡片 + 亮色描边，聚焦是「天蓝→葡萄紫」的软糖（下沿
     * 露出一条深色当厚度）—— 只有遥控器，孩子必须一眼看出焦点压在「是」还是「没有」上。
     */
    private Drawable optionCard(boolean focused) {
        float radius = Theme.px(this, CARD_RADIUS);
        if (focused) {
            return Theme.candy(Theme.SKY, Theme.GRAPE, Theme.CARD_EDGE, radius, Theme.px(this, 8f));
        }
        return Theme.card(Theme.CARD, Theme.CARD, Theme.CARD_EDGE, radius, Theme.px(this, 3f));
    }
}
