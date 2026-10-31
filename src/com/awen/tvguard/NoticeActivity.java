package com.awen.tvguard;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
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
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;
import java.util.Random;

/**
 * 到点提示页 —— 标题 + 原因 + 关机倒计时 + 今日剩余, 外加一条家长解锁的路。
 *
 * 2026-10-02 起的行为(机主定的): 到点先在这一页上倒计时 **5 分钟**(可配), 到点还是关机;
 * 家长要自己看, 就在这一页上解锁 —— 先答对一道随机数学题, 再输对家长密码, 解锁后
 * 放行半小时(见 GuardService.parentUnlock)。
 *
 * 入口: 电视上按遥控器【确定】(或方向键走到「家长解锁」按钮上按确定), 触屏设备上
 * 点「家长解锁」按钮或点这一页任意位置。
 *
 * 锁键跟看护页一致: 只放行电源键和"打开解锁面板/面板里导航"要用的键, 其余吞掉
 * (不然孩子能按电视自己的设置键在提示页上翻出别的界面)。面板开着时关机倒计时会在
 * 服务里暂停(最多停 5 分钟), 免得家长输到一半电视关了。
 */
public class NoticeActivity extends Activity {
    private static final String EXTRA_TEXT = "text";
    private static final String EXTRA_COUNTDOWN = "countdown";
    private static final String EXTRA_UNLOCK = "unlock";
    private static final int MAX_STRIKES = 3;

    /** 家长解锁面板开着没有 —— 服务据此暂停关机倒计时(同进程, 直接读静态量) */
    private static volatile boolean unlockPanelOpen = false;
    private static volatile long unlockPanelOpenedAt = 0L;

    private static final Random RANDOM = new Random();

    /** 当前这一页 */
    private static NoticeActivity current;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private View blockSection;
    private View unlockSection;
    private TextView bodyView;
    private TextView countdownView;
    /** 家长解锁入口: 电视上遥控器按确定也行, 手机上直接点这个按钮(手机没有确定键) */
    private View unlockButton;
    private TextView questionView;
    private TextView inputView;
    private TextView messageView;
    /** 屏幕键盘: 焦点落在它上面时, 遥控器【确定】归按钮自己处理(见 dispatchKeyEvent) */
    private GridLayout keypad;
    /** 「家长解锁」按钮的两张软糖底: 遥控器上没有鼠标, 焦点必须看得出来 */
    private Drawable unlockIdle;
    private Drawable unlockFocused;

    /** 这一页允不允许家长解锁(家长自己发起的关机不给解) */
    private boolean unlockOffered = false;
    /** 0 = 面板关着, 1 = 出数学题, 2 = 输家长密码 */
    private int stage = 0;
    private int strike = 0;
    private String input = "";
    private int qa;
    private int qb;
    private int qOp;          // 0 = +, 1 = -, 2 = ×
    private int qAnswer;

    static void show(Context context, String text, String countdown, boolean unlock) {
        Intent intent = new Intent(context, NoticeActivity.class);
        intent.putExtra(EXTRA_TEXT, text);
        intent.putExtra(EXTRA_COUNTDOWN, countdown);
        intent.putExtra(EXTRA_UNLOCK, unlock);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try {
            context.startActivity(intent);
        } catch (Exception e) {
            Log.w(Config.TAG, "弹出提示页失败", e);
        }
    }

    /** 关机失败 / 重新计时 / 家长解锁: 把提示页收掉 */
    static void hide() {
        NoticeActivity activity = current;
        if (activity != null) {
            activity.finish();
        }
    }

    static boolean isUnlockPanelOpen() {
        return unlockPanelOpen;
    }

    static long unlockPanelOpenedAt() {
        return unlockPanelOpenedAt;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setBackgroundDrawable(new ColorDrawable(Theme.NIGHT));
        // 不设 FLAG_KEEP_SCREEN_ON: 那会跟待机打架, 让电视关不掉
        setContentView(buildContentView());
        current = this;
        applyIntent(getIntent());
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
        boolean unlock = intent != null && intent.getBooleanExtra(EXTRA_UNLOCK, false);
        if (unlock != unlockOffered) {
            unlockOffered = unlock;
            closePanel();
        }
        unlockButton.setVisibility(unlockOffered && stage == 0 ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (current == this) {
            current = null;
        }
        unlockPanelOpen = false;
        super.onDestroy();
    }

    /**
     * 锁键: 电源键放行(家长随手能关电视); 这一页上其余按键都不往外走。
     *
     * 面板关着时: 按确定(或直接按数字)打开面板, 返回键吞掉。
     * 面板开着时: 数字/退格自己收, 方向键和确定放给面板上的按钮, 返回关面板。
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_POWER || code == KeyEvent.KEYCODE_SLEEP
                || code == KeyEvent.KEYCODE_WAKEUP || code == KeyEvent.KEYCODE_SOFT_SLEEP) {
            return super.dispatchKeyEvent(event);
        }

        if (stage != 0) {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    closePanel();
                }
                return true;
            }
            int digit = digitOf(code);
            if (digit >= 0) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    appendDigit(digit);
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_FORWARD_DEL) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    backspace();
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                // 这台遥控器没有数字键(实测只发方向/频道/星号), 家长只能走屏幕键盘,
                // 所以【确定】必须先给焦点上的按钮: 焦点停在数字上就输入这个数字,
                // 停在"确定"上才提交。以前一律当提交, 焦点压在数字上也输不进去,
                // 面板就永远卡在"先填答案"(2026-10-04 机主反馈)。
                if (keypadHasFocus()) {
                    return super.dispatchKeyEvent(event);
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    submit();
                }
                return true;
            }
            // 方向键还是放给面板(触屏/按键走位用), 数字键上面已经吃掉
            return super.dispatchKeyEvent(event);
        }

        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && unlockOffered) {
                openPanel();
            }
            return true;
        }
        int digit = digitOf(code);
        if (digit >= 0 && unlockOffered) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                openPanel();
                appendDigit(digit);
            }
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            Log.i(Config.TAG, "提示页拦下按键: " + KeyEvent.keyCodeToString(code));
        }
        return true;   // 吞掉
    }

    @Override
    public void onBackPressed() {
        // 故意什么都不做: 这一页不是能随便关掉的弹窗(面板开着时由 dispatchKeyEvent 收)
    }

    // ---- 家长解锁面板 ----

    private void openPanel() {
        if (!unlockOffered) {
            return;
        }
        strike = 0;
        newQuestion();
        stage = 1;
        input = "";
        messageView.setText("答对这道题再输家长密码(输满自动确认)");
        blockSection.setVisibility(View.GONE);
        unlockSection.setVisibility(View.VISIBLE);
        unlockPanelOpen = true;
        unlockPanelOpenedAt = SystemClock.elapsedRealtime();
        Log.i(Config.TAG, "打开家长解锁面板(" + questionText() + ")");
        renderPanel();
        // 焦点放进屏幕键盘, 否则面板一开就按【确定】只会又弹一句"先填答案"
        if (keypad != null && keypad.getChildCount() > 0) {
            keypad.getChildAt(0).requestFocus();
        }
    }

    /** 焦点是不是在屏幕键盘上: 在键盘上时【确定】放给按钮, 由按钮决定输入还是提交 */
    private boolean keypadHasFocus() {
        View focus = getCurrentFocus();
        return focus != null && keypad != null && focus.getParent() == keypad;
    }

    private void closePanel() {
        stage = 0;
        input = "";
        unlockPanelOpen = false;
        if (blockSection != null && unlockSection != null) {
            unlockSection.setVisibility(View.GONE);
            blockSection.setVisibility(View.VISIBLE);
            unlockButton.setVisibility(unlockOffered ? View.VISIBLE : View.GONE);
            messageView.setText("");
        }
    }

    /** 随机出一道题: 两位数×一位数 / 三位数加减两位数, 每次重开都换 */
    private void newQuestion() {
        switch (RANDOM.nextInt(3)) {
            case 0:
                qOp = 2;
                qa = 11 + RANDOM.nextInt(89);       // 11..99
                qb = 3 + RANDOM.nextInt(7);         // 3..9
                break;
            case 1:
                qOp = 0;
                qa = 120 + RANDOM.nextInt(760);     // 120..879
                qb = 21 + RANDOM.nextInt(69);       // 21..89
                break;
            default:
                qOp = 1;
                qb = 21 + RANDOM.nextInt(69);
                qa = qb + 40 + RANDOM.nextInt(700);
                break;
        }
        qAnswer = qOp == 0 ? qa + qb : qOp == 1 ? qa - qb : qa * qb;
    }

    private String questionText() {
        String op = qOp == 0 ? "+" : qOp == 1 ? "−" : "×";
        return qa + " " + op + " " + qb + " = ?";
    }

    private void appendDigit(int digit) {
        int limit = Math.max(8, expectedLength());
        if (stage == 0 || input.length() >= limit) {
            return;
        }
        input += digit;
        renderPanel();
        // 位数够了就自己提交, 家长不用再用方向键挪到「确定」(机主要求, 2026-10-08)
        if (expectedLength() > 0 && input.length() >= expectedLength()) {
            submit();
        }
    }

    /**
     * 这一阶段输满多少位该自动提交:
     *   数学题 = 答案的位数(2~3 位), 密码 = 家长设的密码位数(默认 4 位)。
     */
    private int expectedLength() {
        if (stage == 1) {
            return String.valueOf(qAnswer).length();
        }
        if (stage == 2) {
            return Prefs.parentPassword(this).length();
        }
        return 0;
    }

    private void backspace() {
        if (input.isEmpty()) {
            return;
        }
        input = input.substring(0, input.length() - 1);
        renderPanel();
    }

    /** 面板"确定": 数学题对 -> 进密码; 密码对 -> 解锁 */
    private void submit() {
        if (stage == 1) {
            if (input.isEmpty()) {
                messageView.setText("先填答案");
                return;
            }
            if (Integer.parseInt(input) == qAnswer) {
                Log.i(Config.TAG, "数学题答对: " + questionText() + " " + input);
                stage = 2;
                input = "";
                messageView.setText("答对了, 再输家长密码("
                        + expectedLength() + " 位, 输满自动确认)");
                renderPanel();
            } else {
                wrong("答案不对, 换一道再来");
            }
            return;
        }
        if (stage == 2) {
            String password = Prefs.parentPassword(this);
            if (!password.isEmpty() && input.equals(password)) {
                doUnlock();
            } else {
                wrong("密码不对");
            }
        }
    }

    private void wrong(String message) {
        strike++;
        input = "";
        Log.i(Config.TAG, "家长解锁失败(" + strike + "/" + MAX_STRIKES + "): " + message);
        if (strike >= MAX_STRIKES) {
            messageView.setText("试太多次了, 老老实实等关机吧");
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    closePanel();
                }
            }, 2000L);
            return;
        }
        newQuestion();
        stage = 1;
        messageView.setText(message);
        renderPanel();
    }

    private void doUnlock() {
        Log.i(Config.TAG, "家长密码正确, 解锁放行");
        messageView.setText("解锁成功");
        unlockPanelOpen = false;
        stage = 0;
        GuardService.sendCommand(this, GuardService.EXTRA_PARENT_UNLOCK);
    }

    private void renderPanel() {
        if (stage == 1) {
            questionView.setText(questionText());
            inputView.setText(input.isEmpty() ? "—" : input);
            return;
        }
        questionView.setText("家长密码");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            sb.append('●');
        }
        inputView.setText(sb.length() == 0 ? "—" : sb.toString());
    }

    private static int digitOf(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return keyCode - KeyEvent.KEYCODE_0;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return keyCode - KeyEvent.KEYCODE_NUMPAD_0;
        }
        return -1;
    }

    private static String extract(Intent intent, String key) {
        String text = intent == null ? null : intent.getStringExtra(key);
        return text == null ? "" : text;
    }

    // ---- 界面 ----

    private View buildContentView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.NIGHT);
        root.addView(buildBlockSection());
        root.addView(buildUnlockSection());
        return root;
    }

    /**
     * 云朵卡片: 大圆角 + 一圈亮色描边, 底下一层微渐变做出蓬松感。
     * 圆角走 Theme.px(和字号同一个缩放口径), 写死像素的话小屏上会圆成药丸。
     */
    private LinearLayout newCloud() {
        LinearLayout cloud = new LinearLayout(this);
        cloud.setOrientation(LinearLayout.VERTICAL);
        cloud.setGravity(Gravity.CENTER_HORIZONTAL);
        cloud.setBackground(Theme.card(Theme.CARD, Theme.NIGHT, Theme.CARD_EDGE,
                Theme.px(this, 32f), Theme.dip(this, 2f)));
        int inner = Theme.dip(this, 20f);
        cloud.setPadding(inner, inner, inner, inner);
        return cloud;
    }

    /**
     * 「到点睡觉」吉祥物。PNG 是 NIGHT 纯色底, 直接坐在 CARD 上会露出一块深色方框,
     * 所以外面再裹一层 NIGHT 底的圆角容器; 图还没生成时 newView 返回 GONE 的控件,
     * 整块容器跟着收起, 版面不塌。
     */
    private View sleepingMascot() {
        ImageView mascot = Mascot.newView(this, Mascot.SLEEP, Theme.px(this, 120f));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(Theme.card(Theme.NIGHT, Theme.NIGHT, 0, Theme.px(this, 24f), 0f));
        int air = Theme.dip(this, 10f);
        box.setPadding(air, air, air, air);
        box.addView(mascot);
        box.setVisibility(mascot.getVisibility() == View.GONE ? View.GONE : View.VISIBLE);
        return box;
    }

    private View buildBlockSection() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Theme.NIGHT);
        blockSection = scroll;
        // 触屏设备(手机/平板)没有"确定"键: 点这一页任何位置都能进解锁面板
        scroll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPanel();
            }
        });

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        int pad = Theme.dip(this, 20f);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout cloud = newCloud();
        root.addView(cloud, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("电视看护");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 24f));
        title.setTextColor(Theme.DIM);
        title.setGravity(Gravity.CENTER);
        cloud.addView(title);

        int gap = Theme.dip(this, 14f);

        LinearLayout.LayoutParams mascotParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mascotParams.bottomMargin = gap / 2;
        cloud.addView(sleepingMascot(), mascotParams);

        bodyView = new TextView(this);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 30f));
        bodyView.setTextColor(Theme.TEXT);
        bodyView.setGravity(Gravity.CENTER);
        bodyView.setPadding(0, gap, 0, gap);
        cloud.addView(bodyView);

        countdownView = new TextView(this);
        countdownView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 54f));
        countdownView.setTextColor(Theme.CORAL);
        countdownView.setGravity(Gravity.CENTER);
        countdownView.setTypeface(null, Typeface.BOLD);
        countdownView.setPadding(0, gap / 2, 0, gap);
        cloud.addView(countdownView);

        Button unlock = new Button(this);
        unlock.setText("家长解锁");
        unlock.setAllCaps(false);
        unlock.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 24f));
        unlock.setFocusable(true);
        // 这个 Activity 跑在 Theme.NoTitleBar.Fullscreen(深色主题)上, 默认字色是浅的,
        // 换成亮色的软糖底必须自己压成深色, 否则"家长解锁"糊成一团
        unlock.setTextColor(Theme.NIGHT);
        unlockIdle = Theme.candy(Theme.SKY, Theme.GRAPE, Theme.CARD_EDGE,
                Theme.px(this, 26f), Theme.dip(this, 4f));
        unlockFocused = Theme.candy(Theme.LEMON, Theme.CORAL, Theme.CARD_EDGE,
                Theme.px(this, 26f), Theme.dip(this, 4f));
        unlock.setBackground(unlockIdle);
        int unlockPadH = Theme.dip(this, 28f);
        int unlockPadV = Theme.dip(this, 12f);
        unlock.setPadding(unlockPadH, unlockPadV, unlockPadH, unlockPadV);
        bindFocusShine(unlock, unlockIdle, unlockFocused);
        unlock.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPanel();
            }
        });
        LinearLayout.LayoutParams unlockParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        unlockParams.setMargins(0, 0, 0, gap / 2);
        cloud.addView(unlock, unlockParams);
        unlockButton = unlock;
        unlockButton.setVisibility(View.GONE);

        TextView hint = new TextView(this);
        hint.setText(String.format(Locale.getDefault(), "%s 今天还可以看 %s",
                Config.WATCHER_NAME,
                DailyUsage.remainingMs(this) < 0
                        ? "不限" : Formats.duration(DailyUsage.remainingMs(this))));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 22f));
        hint.setTextColor(Theme.CORAL);
        hint.setGravity(Gravity.CENTER);
        cloud.addView(hint);
        return scroll;
    }

    /**
     * 遥控器上没有鼠标, 焦点落在哪个按钮上必须一眼看出来 —— 换掉系统底之后
     * 只剩这一条路: 聚焦时换成亮色那张底。只改画法, 不碰焦点顺序和按键分发。
     *
     * idle/shine 由调用方各自 new: 同一个 Drawable 实例挂在多个 View 上,
     * 边界和 invalidate 回调会互相抢, 不如一开始就不共用。
     */
    private void bindFocusShine(final View view, final Drawable idle, final Drawable shine) {
        view.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus ? shine : idle);
            }
        });
    }

    private View buildUnlockSection() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Theme.NIGHT);
        unlockSection = scroll;
        unlockSection.setVisibility(View.GONE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        int pad = Theme.dip(this, 20f);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout cloud = newCloud();
        root.addView(cloud, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("家长解锁");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 24f));
        title.setTextColor(Theme.DIM);
        title.setGravity(Gravity.CENTER);
        cloud.addView(title);

        questionView = new TextView(this);
        questionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 48f));
        questionView.setTextColor(Theme.TEXT);
        questionView.setGravity(Gravity.CENTER);
        questionView.setTypeface(null, Typeface.BOLD);
        questionView.setPadding(0, Theme.dip(this, 12f), 0, 0);
        cloud.addView(questionView);

        inputView = new TextView(this);
        inputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 40f));
        inputView.setTextColor(Theme.CORAL);
        inputView.setGravity(Gravity.CENTER);
        int inputPad = Theme.dip(this, 8f);
        inputView.setPadding(0, inputPad, 0, inputPad);
        cloud.addView(inputView);

        messageView = new TextView(this);
        messageView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 22f));
        messageView.setTextColor(Theme.DIM);
        messageView.setGravity(Gravity.CENTER);
        messageView.setPadding(0, 0, 0, Theme.dip(this, 10f));
        cloud.addView(messageView);

        GridLayout keys = new GridLayout(this);
        keys.setColumnCount(3);
        keys.setRowCount(4);
        keypad = keys;
        LinearLayout.LayoutParams keysParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        keysParams.gravity = Gravity.CENTER_HORIZONTAL;
        cloud.addView(keys, keysParams);
        for (int i = 1; i <= 9; i++) {
            final int digit = i;
            keys.addView(keyButton(String.valueOf(i), new Runnable() {
                @Override
                public void run() {
                    appendDigit(digit);
                }
            }));
        }
        keys.addView(keyButton("退格", new Runnable() {
            @Override
            public void run() {
                backspace();
            }
        }));
        keys.addView(keyButton("0", new Runnable() {
            @Override
            public void run() {
                appendDigit(0);
            }
        }));
        keys.addView(keyButton("确定", new Runnable() {
            @Override
            public void run() {
                submit();
            }
        }));
        return scroll;
    }

    private Button keyButton(String label, final Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 22f));
        button.setFocusable(true);
        // 键位尺寸是电视上量出来的 86dp x 50dp, 一个像素都不动: 只把系统灰底换成同尺寸的小云朵
        float keyRadius = Theme.px(this, 18f);
        Drawable keyIdle = Theme.card(Theme.CARD, Theme.NIGHT, Theme.CARD_EDGE,
                keyRadius, Theme.dip(this, 2f));
        Drawable keyFocused = Theme.card(Theme.CARD, Theme.NIGHT, Theme.LEMON,
                keyRadius, Theme.dip(this, 3f));
        button.setBackground(keyIdle);
        bindFocusShine(button, keyIdle, keyFocused);
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = Theme.dip(this, 86f);
        params.height = Theme.dip(this, 50f);
        int margin = Theme.dip(this, 5f);
        params.setMargins(margin, margin, margin, margin);
        button.setLayoutParams(params);
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
            }
        });
        return button;
    }
}
