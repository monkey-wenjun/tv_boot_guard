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
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
 *
 * 版面: 2026-12 按 design/index.html 重做 —— 月亮 + 大字标题 + 大倒计时(等宽数字) +
 * 次要位置的家长解锁 + 两步式解锁面板。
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
    private static final Pattern COUNTDOWN =
            Pattern.compile("(\\d+)\\s*分\\s*(\\d+)\\s*秒");

    /** 当前这一页 */
    private static NoticeActivity current;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private View blockSection;
    private View unlockSection;
    private TextView titleView;
    private TextView reasonView;
    private TextView countdownNumView;
    private TextView countdownSideView;
    private TextView countdownHintView;
    /** 家长解锁入口: 电视上遥控器按确定也行, 手机上直接点这个按钮(手机没有确定键) */
    private View unlockButton;
    private TextView questionView;
    private TextView inputView;
    private TextView messageView;
    private TextView stepTagView;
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
        setNotice(extract(intent, EXTRA_TEXT));
        setCountdown(extract(intent, EXTRA_COUNTDOWN));
        boolean unlock = intent != null && intent.getBooleanExtra(EXTRA_UNLOCK, false);
        if (unlock != unlockOffered) {
            unlockOffered = unlock;
            closePanel();
        }
        unlockButton.setVisibility(unlockOffered && stage == 0 ? View.VISIBLE : View.GONE);
        if (unlockOffered && stage == 0) {
            unlockButton.post(new Runnable() {
                @Override
                public void run() {
                    unlockButton.requestFocus();
                }
            });
        }
    }

    /**
     * 正文拆成两段：第一行是标题（该睡觉啦 / 休息一下），剩下的都是原因。
     * 服务端给的文本本来就是这么写的（见 GuardService.buildNotice）。
     */
    private void setNotice(String text) {
        String body = text == null ? "" : text.replace("\r", "");
        int cut = body.indexOf('\n');
        String title = cut < 0 ? body : body.substring(0, cut);
        String reason = cut < 0 ? "" : body.substring(cut + 1).trim();
        titleView.setText(title.isEmpty() ? "电视看护" : title);
        reasonView.setText(reason);
        reasonView.setVisibility(reason.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /**
     * 倒计时拆成「04:37」+「后自动关机」。
     * 服务端现在传的是 "4分37秒 后关机"；"正在关机…" 这种没有数字的原样显示。
     */
    private void setCountdown(String text) {
        String value = text == null ? "" : text.trim();
        if (value.isEmpty()) {
            countdownNumView.setVisibility(View.GONE);
            countdownSideView.setVisibility(View.GONE);
            countdownHintView.setVisibility(View.GONE);
            return;
        }
        countdownNumView.setVisibility(View.VISIBLE);
        Matcher matcher = COUNTDOWN.matcher(value);
        if (matcher.find()) {
            int minutes = Integer.parseInt(matcher.group(1));
            int seconds = Integer.parseInt(matcher.group(2));
            countdownNumView.setText(String.format(Locale.CHINA, "%02d:%02d", minutes, seconds));
            countdownNumView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 74f));
            countdownSideView.setText("后自动关机");
            // 这里别写具体分钟数：这个数是"家长放行时长"，写在到点页上会被当成
            // 单次额度（机主 2026-12-09 就问了"怎么一次 30 分钟"）。数字放到面板里。
            countdownHintView.setText("家长可以现在解锁");
            countdownSideView.setVisibility(View.VISIBLE);
            countdownHintView.setVisibility(View.VISIBLE);
        } else {
            countdownNumView.setText(value);
            countdownNumView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 26f));
            countdownSideView.setVisibility(View.GONE);
            countdownHintView.setVisibility(View.GONE);
        }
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
        stepTagView.setText("家长解锁 · 第一步");
        messageView.setText("答对这道题再输家长密码（输满自动确认）\n解锁后额外放行 "
                + Prefs.parentPassMinutes(this) + " 分钟");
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
                stepTagView.setText("家长解锁 · 第二步");
                messageView.setText("答对了，再输家长密码（"
                        + expectedLength() + " 位，输满自动确认）");
                renderPanel();
            } else {
                wrong("答案不对，换一道再来");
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
        stepTagView.setText("家长解锁 · 第一步");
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
            inputView.setTextColor(input.isEmpty() ? 0x33FFFFFF : Theme.CORAL);
            inputView.setLetterSpacing(0.14f);
            return;
        }
        questionView.setText("家长密码");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            sb.append('●');
        }
        inputView.setText(sb.length() == 0 ? "—" : sb.toString());
        inputView.setTextColor(sb.length() == 0 ? 0x33FFFFFF : Theme.LEMON);
        inputView.setLetterSpacing(0.28f);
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
        LinearLayout root = Ui.column(this);
        root.setBackground(Theme.screenBackground(this));
        root.setPadding(Theme.dip(this, 48f), Theme.dip(this, 27f),
                Theme.dip(this, 48f), Theme.dip(this, 26f));
        root.addView(Ui.topbar(this, "电视看护"));
        root.addView(buildBlockSection());
        root.addView(buildUnlockSection());
        return root;
    }

    /** 月亮：一个圆 + 三个环形山，纯 View 画的，不用贴图 */
    private View buildMoon() {
        FrameLayout box = new FrameLayout(this);
        View disc = new View(this);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFFFF8E2, 0xFFFFE6A8, 0xFFF0C766});
        bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        disc.setBackground(bg);
        box.addView(disc, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int[][] craters = {{38, 40, 15}, {66, 62, 9}, {48, 72, 6}};
        for (int[] crater : craters) {
            View dot = new View(this);
            android.graphics.drawable.GradientDrawable dotBg =
                    new android.graphics.drawable.GradientDrawable();
            dotBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            dotBg.setColor(0x38BE9646);
            dot.setBackground(dotBg);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    Theme.dip(this, crater[2]), Theme.dip(this, crater[2]));
            params.leftMargin = Theme.dip(this, crater[0]);
            params.topMargin = Theme.dip(this, crater[1]);
            box.addView(dot, params);
        }
        return box;
    }

    private View buildBlockSection() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0x00000000);
        blockSection = scroll;
        // 这一页只当"点哪都能开面板"的触屏入口，焦点不能停在 ScrollView 上：
        // 停在它上面时 Android 会在整页外面画一圈焦点高亮，像给电视框了个黄框。
        scroll.setFocusable(false);
        scroll.setFocusableInTouchMode(false);
        // 触屏设备(手机/平板)没有"确定"键: 点这一页任何位置都能进解锁面板
        scroll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPanel();
            }
        });

        LinearLayout page = Ui.column(this);
        page.setGravity(Gravity.CENTER);
        scroll.addView(page, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout card = Ui.column(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(Theme.card(0x14A78BFA, 0x08A78BFA, 0x47A78BFA,
                Theme.dip(this, 24f), Theme.dip(this, 1f)));
        card.setPadding(Theme.dip(this, 36f), Theme.dip(this, 28f),
                Theme.dip(this, 36f), Theme.dip(this, 22f));

        FrameLayout moon = new FrameLayout(this);
        moon.addView(buildMoon(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams moonParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 88f), Theme.dip(this, 88f));
        card.addView(moon, moonParams);

        titleView = Ui.strong(this, "电视看护", 41f, Theme.TEXT, Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = Ui.matchWidth();
        titleParams.topMargin = Theme.dip(this, 8f);
        card.addView(titleView, titleParams);

        reasonView = Ui.text(this, "", 16f, Theme.TEXT_SOFT, Gravity.CENTER);
        reasonView.setLineSpacing(Theme.dip(this, 5f), 1f);
        LinearLayout.LayoutParams reasonParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 470f), ViewGroup.LayoutParams.WRAP_CONTENT);
        reasonParams.topMargin = Theme.dip(this, 8f);
        card.addView(reasonView, reasonParams);

        // 倒计时块
        LinearLayout countdownBox = Ui.row(this);
        countdownBox.setGravity(Gravity.CENTER);
        countdownBox.setBackground(Theme.card(0x1AFF8E86, 0x10FF8E86, 0x47FF8E86,
                Theme.dip(this, 17f), Theme.dip(this, 1f)));
        countdownBox.setPadding(Theme.dip(this, 15f), Theme.dip(this, 8f),
                Theme.dip(this, 21f), Theme.dip(this, 8f));
        LinearLayout.LayoutParams countdownParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        countdownParams.topMargin = Theme.dip(this, 14f);
        card.addView(countdownBox, countdownParams);

        countdownNumView = Ui.strong(this, "05:00", 74f, Theme.CORAL, Gravity.CENTER);
        countdownNumView.setIncludeFontPadding(false);
        countdownBox.addView(countdownNumView);

        LinearLayout side = Ui.column(this);
        side.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams sideParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 210f), ViewGroup.LayoutParams.WRAP_CONTENT);
        sideParams.leftMargin = Theme.dip(this, 15f);
        countdownBox.addView(side, sideParams);

        countdownSideView = Ui.text(this, "后自动关机", 13f, Theme.TEXT_CORAL, Gravity.START);
        side.addView(countdownSideView);
        countdownHintView = Ui.text(this, "家长可以现在解锁，多看 30 分钟",
                12f, Theme.DIM, Gravity.START);
        countdownHintView.setSingleLine(true);
        LinearLayout.LayoutParams hintParams = Ui.wrap();
        hintParams.topMargin = Theme.dip(this, 3f);
        side.addView(countdownHintView, hintParams);

        Button unlock = Ui.candyButton(this, "家长解锁", null,
                0x14FFFFFF, 0x0DFFFFFF, 0x447FA0E0, Theme.TEXT, 14f);
        unlock.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams unlockParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        unlockParams.topMargin = Theme.dip(this, 16f);
        unlock.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPanel();
            }
        });
        // 家长入口是次要动作: 焦点时换成柠檬色, 一眼能看出压在哪
        unlockIdle = unlock.getBackground();
        unlockFocused = Theme.candy(0xFFFFE08C, Theme.LEMON, Theme.CARD_EDGE,
                Theme.dip(this, 20f), Theme.dip(this, 6f));
        unlock.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus ? unlockFocused : unlockIdle);
                ((Button) v).setTextColor(hasFocus ? Theme.INK : Theme.TEXT);
                v.animate().scaleX(hasFocus ? 1.04f : 1f)
                        .scaleY(hasFocus ? 1.04f : 1f).setDuration(140L).start();
            }
        });
        card.addView(unlock, unlockParams);
        unlockButton = unlock;
        unlockButton.setVisibility(View.GONE);

        long remaining = DailyUsage.remainingMs(this);
        String footText = String.format(Locale.getDefault(), "%s 今天还可以看 %s",
                Prefs.childName(this),
                remaining < 0 ? "不限" : Formats.duration(remaining));
        TextView foot = Ui.text(this, footText + "  ·  每天 0 点重置  ·  按「确定」也能解锁",
                11.5f, Theme.DIM, Gravity.CENTER);
        foot.setSingleLine(true);
        LinearLayout.LayoutParams footParams = Ui.matchWidth();
        footParams.topMargin = Theme.dip(this, 12f);
        card.addView(foot, footParams);

        page.addView(card, new LinearLayout.LayoutParams(
                Theme.dip(this, 590f), ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private View buildUnlockSection() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0x00000000);
        unlockSection = scroll;
        unlockSection.setVisibility(View.GONE);

        LinearLayout page = Ui.column(this);
        page.setGravity(Gravity.CENTER);
        scroll.addView(page, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout card = Ui.column(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(Theme.card(0x14FFFFFF, 0x08FFFFFF, 0x4A7FD1FF,
                Theme.dip(this, 22f), Theme.dip(this, 1f)));
        card.setPadding(Theme.dip(this, 30f), Theme.dip(this, 20f),
                Theme.dip(this, 30f), Theme.dip(this, 18f));

        LinearLayout tagRow = Ui.row(this);
        tagRow.setGravity(Gravity.CENTER_VERTICAL);
        tagRow.addView(new GlyphView(this, GlyphView.LOCK, Theme.SKY),
                new LinearLayout.LayoutParams(Theme.dip(this, 12f), Theme.dip(this, 12f)));
        stepTagView = Ui.text(this, "家长解锁 · 第一步", 12f, Theme.DIM, Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tagParams = Ui.wrap();
        tagParams.leftMargin = Theme.dip(this, 5f);
        tagRow.addView(stepTagView, tagParams);
        card.addView(tagRow);

        questionView = Ui.strong(this, "37 × 6 = ?", 39f, Theme.TEXT, Gravity.CENTER);
        LinearLayout.LayoutParams questionParams = Ui.matchWidth();
        questionParams.topMargin = Theme.dip(this, 8f);
        card.addView(questionView, questionParams);

        inputView = Ui.strong(this, "—", 32f, 0x33FFFFFF, Gravity.CENTER);
        inputView.setBackground(Theme.card(0xCC000000, 0xCC000000, 0x1FFFFFFF,
                Theme.dip(this, 12f), Theme.dip(this, 1f)));
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 310f), Theme.dip(this, 52f));
        inputParams.topMargin = Theme.dip(this, 8f);
        card.addView(inputView, inputParams);

        messageView = Ui.text(this, "", 12f, Theme.DIM, Gravity.CENTER);
        LinearLayout.LayoutParams messageParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 310f), ViewGroup.LayoutParams.WRAP_CONTENT);
        messageParams.topMargin = Theme.dip(this, 7f);
        messageParams.bottomMargin = Theme.dip(this, 9f);
        card.addView(messageView, messageParams);

        GridLayout keys = new GridLayout(this);
        keys.setColumnCount(3);
        keys.setRowCount(4);
        keypad = keys;
        LinearLayout.LayoutParams keysParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        keysParams.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(keys, keysParams);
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

        TextView note = Ui.text(this,
                "同一道题累计答错 3 次，面板会自动关闭 · 返回键也可以关",
                10.5f, Theme.DIM, Gravity.CENTER);
        LinearLayout.LayoutParams noteParams = Ui.matchWidth();
        noteParams.topMargin = Theme.dip(this, 8f);
        card.addView(note, noteParams);

        page.addView(card, new LinearLayout.LayoutParams(
                Theme.dip(this, 470f), ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private Button keyButton(String label, final Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 21f));
        button.setTextColor(Theme.TEXT);
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);
        button.setIncludeFontPadding(false);

        float radius = Theme.dip(this, 9f);
        Drawable idle = Theme.card(Theme.CARD_TOP, Theme.CARD_BOTTOM, Theme.CARD_EDGE,
                radius, Theme.dip(this, 1f));
        Drawable focused = Theme.card(0xFFFFE08C, Theme.LEMON, Theme.LEMON,
                radius, Theme.dip(this, 1f));
        Drawable okIdle = Theme.card(0x263FD06A, 0x1A3FD06A, 0x663FD06A,
                radius, Theme.dip(this, 1f));
        Drawable okFocused = Theme.card(0xFF7CF0A1, Theme.MINT, Theme.MINT,
                radius, Theme.dip(this, 1f));

        final boolean isOk = "确定".equals(label);
        final Drawable normal = isOk ? okIdle : idle;
        final Drawable hot = isOk ? okFocused : focused;
        button.setBackground(normal);
        if (isOk) {
            button.setTextColor(Theme.TEXT_MINT);
        }
        button.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                v.setBackground(hasFocus ? hot : normal);
                button.setTextColor(hasFocus ? Theme.INK
                        : (isOk ? Theme.TEXT_MINT : Theme.TEXT));
            }
        });

        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = Theme.dip(this, 85f);
        params.height = Theme.dip(this, 50f);
        int margin = Theme.dip(this, 4f);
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
