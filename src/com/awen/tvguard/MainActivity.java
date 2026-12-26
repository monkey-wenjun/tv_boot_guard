package com.awen.tvguard;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * 电视上的页面, 两种形态:
 *
 * 1. **认字页**(首选): 每天一个字, 认会了、也会写了, 孩子自己按一下遥控器上的
 *    "我学会啦" 才给看哔哩哔哩。字表见 {@link StudyWords}。认字期间不算看电视时长。
 * 2. **状态页**: 时间还剩多少、今天用的额度等, 只能看不能改 —— 改时间只能由家长
 *    手机上的 App(com.awen.tvguard.remote)通过局域网接口改。
 *
 * 这个界面**不再**是"唤醒首屏": 2026-12-19 起看护不做开机/唤醒自启动, 电视开机只进
 * 桌面(CleanYourTV)。要看得动画, 由孩子自己打开这个 App 走认字, 或者直接点开
 * 哔哩哔哩 —— 后者会被 {@link AdSkipService} 的窗口事件把看护服务叫回来照常管。
 */
public class MainActivity extends Activity {
    /**
     * 界面刷新间隔。不要太短: 每秒改一次文字会让辅助功能事件流一直不静止,
     * uiautomator 之类的工具会拿不到 idle 状态。
     */
    private static final long REFRESH_INTERVAL_MS = 3000L;
    /** 剩余时间不多了就变黄、用完变红 */
    private static final long RUNNING_OUT_MS = 5 * 60_000L;
    /** 家长入口: 在认字页按住确定键这么久, 放行去 VIDAA 桌面 */
    private static final long PARENT_EXIT_HOLD_MS = 5000L;
    /** 看护服务自己把认字页顶回来时带的标记: 这种 intent 不算"重新进入系统" */
    private static final String EXTRA_BRING_UP = "bring_up";

    /** 认字页那个大字格的宽度(dp)：笔画密的字靠 {@link Ui#fitText} 缩字号装进去 */
    private static final int GATE_WORD_BOX_DP = 190;
    /** 确定键按下的时刻, 0 = 没按着 */
    private long okDownAtElapsed = 0L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            refreshStatusText();
            handler.postDelayed(this, REFRESH_INTERVAL_MS);
        }
    };

    private LinearLayout gateSection;
    private LinearLayout statusSection;
    private TextView gateTitleView;
    private TextView gateWordView;
    /** 拼音 + 声调（hǎo　第三声） */
    private TextView gatePinyinView;
    /** 笔画名序列（共 6 画：撇点 撇 横 横撇 竖钩 横） */
    private TextView gateStrokeNamesView;
    /** 用这个字造的句子（大模型生成，服务端缓存） */
    private TextView gateSentenceView;
    /** 例句之后念的引导语：「小宇小朋友，今天我们要认的字是 X，跟着我念三遍…」 */
    private String introPrompt = "";
    /** 接着念的笔画列表：「它的笔画是，撇点，撇，横…」（逗号分隔，念得慢） */
    private String strokePrompt = "";
    /** 造句之后那句过渡：「接下来跟我一起学习下X字的笔画」 */
    private String strokeIntroPrompt = "";
    /** 称呼：孩子的名字 + 小朋友（家长可配，默认"小宇"） */
    private String who() {
        String name = Prefs.childName(this).trim();
        return name.isEmpty() ? "小朋友" : name + "小朋友";
    }

    /** 最后一句固定鼓励（全文一样，服务端只合成一次，之后永远本地缓存） */
    private static String encourage() {
        // 名字只在开头那句引导里喊一次，后面都叫"小朋友"
        return "小朋友，你认识这个字了吗？试着自己写一写，认一认才能解锁今天的电视额度哦";
    }
    /** 笔顺动画 */
    private StrokeOrderView gateStrokeView;
    private LinearLayout speakButton;
    private TextView speakLabel;
    /** 字卡右边的 AI 配图（没有图就 GONE） */
    private ImageView wordPicture;
    /** 读音。电视上不一定有中文语音包, 没有就把按钮标出来 */
    private TextToSpeech tts;
    private boolean ttsReady;
    private boolean ttsChinese;
    private TextView gateHintView;
    private TextView gateFooter;
    private TextView reminderView;
    private Button learnedButton;

    /* ── 2026-12 新版面新增的控件 ───────────────────────────────── */

    /** 认字页顶栏右边的「今天还可以看 X」 */
    private LinearLayout gateRemainingChip;
    private TextView gateRemainingText;
    /** 左边米字格 + 笔顺 */
    private LinearLayout gateStrokeCard;
    private LinearLayout gateStudyMain;
    private LinearLayout gateActions;
    private LinearLayout gateJourney;
    private MiGridView miGrid;
    /** 「3 / 5 画 · 正在写「竖」」 */
    private TextView strokeCountView;
    private int strokeTotal;
    /** 笔顺名的小药丸（当前这一笔高亮） */
    private FlowView strokeChipsRow;
    private final java.util.List<TextView> strokeChipViews = new java.util.ArrayList<>();
    /** 底部行动条上的「还要等 N 秒」 */
    private LinearLayout gateWaitChip;
    private TextView gateWaitText;
    /** 「不能看」那一页单独一块（不跟认字卡混在一起） */
    private LinearLayout blockedSection;
    private TextView blockedBodyView;
    private TextView blockedHintView;
    /** 状态页的三张指标卡 + 明细行 */
    private TextView metricSessionView;
    private TextView metricDailyView;
    private TextView metricUsedView;
    private View usageBarFill;
    private TextView rowScreenView;
    private TextView rowWordView;
    private TextView rowStartupView;
    private TextView rowQuietView;
    private TextView rowCooldownView;
    private TextView rowVoiceView;
    /** 声调小药丸 / 状态页的「很充裕」胶囊 */
    private TextView gateToneView;
    private LinearLayout statusToneChip;
    private TextView statusToneText;

    /** 当前显示的是"不能看"的提示(而不是认字页/状态页) */
    private boolean showingBlocked;
    /** "我学会啦"按钮还要等多少秒才能点 */
    private int waitRemaining = 0;
    /**
     * 认字页这段播报（引导语 → 例句 → 写三遍笔画 → 最后那句鼓励）还在念。
     *
     * 按钮只等秒数是不够的：一句造句就能把播报拖到倒计时之后（机主 2026-10-24 报的
     * "笔画还没念完按钮就能点了"）。所以念完才放, 念不完有 broadcastWatchdog 兜底。
     */
    private boolean broadcastPlaying;
    /** onPause 把播报收掉了：回到这一页要重新念一遍, 别留下半拉字 + 没人管的按钮 */
    private boolean broadcastAborted;
    /** 播报兜底时限里给音频留的余量：四段语音 + 下载/取造句的超时, 远够用 */
    private static final long BROADCAST_AUDIO_SLACK_MS = 120_000L;
    /** 认字页还没露出来时被压下来的那段引导语(等页面真显示再念) */
    private boolean gateIntroPending = false;
    private String gateIntroWord;
    private String gateIntroSentence;
    /** 开机问答已经拉起来了(别重复拉: onCreate 和 onResume 都会走 handleStartFlow) */
    private boolean habitQuizLaunched = false;
    private final Runnable broadcastWatchdog = new Runnable() {
        @Override
        public void run() {
            Log.w(Config.TAG, "没等到播报的结束回调, 到点放行按钮");
            finishBroadcast();
        }
    };
    private final Runnable waitTick = new Runnable() {
        @Override
        public void run() {
            if (gateSection == null || gateSection.getVisibility() != View.VISIBLE
                    || showingBlocked) {
                return;
            }
            if (waitRemaining > 0) {
                waitRemaining--;
            }
            updateLearnedButton();
            if (waitRemaining > 0) {
                handler.postDelayed(this, 1000L);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 连窗口背景一起刷成深色, 免得启动瞬间闪白底
        getWindow().setBackgroundDrawable(new ColorDrawable(Theme.NIGHT));
        applyDebugLimitFromIntent();
        applyDebugCommands();
        armGateIfEntered();
        setContentView(buildContentView());
        GuardService.start(this);
        KeepAliveJob.ensure(this);
        handleStartFlow();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresh);
        resumeWaitCountdown();
        resumeBroadcast();
    }

    /**
     * 拿到焦点时把压着的认字引导语补念掉。
     *
     * 开机流程里认字页是先建在后头的(前面压着开机问答), 那段引导语必须等这一页
     * 真到前台再念 —— 否则声音会从答题页上冒出来(机主 2026-10-02 报的)。
     */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && gateIntroPending) {
            gateIntroPending = false;
            Log.i(Config.TAG, "看护页回到前台, 补念认字引导语: " + gateIntroWord);
            playIntroNow(gateIntroWord, gateIntroSentence);
        }
    }

    /**
     * onPause 里把倒计时停了, 回到前台得接着走 —— 否则认字页被 HOME 键顶掉一次,
     * 再回来按钮就永远停在"还要等 N 秒"上(这个坑手机上实测到了)。
     */
    private void resumeWaitCountdown() {
        if (waitRemaining <= 0 || showingBlocked || gateSection == null
                || gateSection.getVisibility() != View.VISIBLE) {
            return;
        }
        handler.removeCallbacks(waitTick);
        handler.postDelayed(waitTick, 1000L);
    }

    /**
     * 看护页面"锁键"：只放行确定键, 其它键(返回/菜单/方向/音量…)一律吞掉。
     *
     * 为什么: 小孩在认字页按一下返回就退回桌面, 门槛等于没有。HOME 键是系统级
     * 的, 应用拦不住, 但至少"返回"和各种误触都进不来; 进了哔哩哔哩之后本应用
     * 不在前台, 遥控器自然恢复正常。
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (pageLocked()) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                // 家长入口: 死死按住确定键 5 秒 -> 放行去 CleanYourTV 桌面。
                // 看护自己不是 HOME 了, 这个口子仍然保留, 家长不用先解锁。
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    if (okDownAtElapsed == 0L) {
                        okDownAtElapsed = SystemClock.elapsedRealtime();
                    }
                } else if (event.getAction() == KeyEvent.ACTION_UP) {
                    long held = okDownAtElapsed == 0L
                            ? 0L : SystemClock.elapsedRealtime() - okDownAtElapsed;
                    okDownAtElapsed = 0L;
                    if (held >= PARENT_EXIT_HOLD_MS) {
                        Log.i(Config.TAG, "长按确定键 " + held / 1000 + " 秒: 家长入口, 打开 VIDAA 桌面");
                        openVidaaDesktop();
                        return true;
                    }
                }
                return super.dispatchKeyEvent(event);
            }
            // 关机/待机键必须放行: 家长要能随时关电视(而且按键事件是系统先看到的)
            if (code == KeyEvent.KEYCODE_POWER || code == KeyEvent.KEYCODE_SLEEP
                    || code == KeyEvent.KEYCODE_WAKEUP || code == KeyEvent.KEYCODE_SOFT_SLEEP) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    Log.i(Config.TAG, "认字页放行按键: " + KeyEvent.keyCodeToString(code));
                }
                return super.dispatchKeyEvent(event);
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                Log.i(Config.TAG, "认字页拦下按键: " + KeyEvent.keyCodeToString(code));
            }
            return true;   // 吞掉
        }
        return super.dispatchKeyEvent(event);
    }

    /** 家长入口: 显式拉起 CleanYourTV 桌面(不是 CATEGORY_HOME 让系统选, 否则又回到看护页)。 */
    private void openVidaaDesktop() {
        Desktop.goHome(this);
    }

    @Override
    public void onBackPressed() {
        if (pageLocked()) {
            Log.i(Config.TAG, "认字页拦下返回键");
            return;
        }
        super.onBackPressed();
    }

    /**
     * 看护页面显示期间一律锁键。
     *
     * dispatchKeyEvent 只有本界面在前台时才会收到事件, 所以直接返回 true 即可 ——
     * 认字页/状态页都是只读的, 唯一需要的操作就是那个"我学会啦"按钮。
     */
    private boolean pageLocked() {
        return true;
    }

    /** 认字页需要被顶到前面时(家长刚换了字/开机时没人显示它), 由服务调用。 */
    static void bringUp(android.content.Context context) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        // 标记成"自己人顶回来的": 服务为了把人抓回认字页会反复发这个 intent,
        // 每次都算一次"重新进入"的话, 孩子刚按完按钮 0.8 秒后认字页又会被顶回来
        // (实测踩到: 按完"我学会啦"→ 页面上去了 → 下一拍又回到认字页, 倒计时重来)。
        intent.putExtra(EXTRA_BRING_UP, true);
        try {
            context.startActivity(intent);
        } catch (Exception e) {
            Log.w(Config.TAG, "打开认字页失败", e);
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        handler.removeCallbacks(waitTick);
        abortBroadcast();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
        }
        super.onDestroy();
    }

    /**
     * launchMode 是 singleTask, 界面已经开着时再发 intent 只会走这里(不会走
     * onCreate), 所以指令要在这里再解析一次。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyDebugLimitFromIntent();
        applyDebugCommands();
        armGateIfEntered();
        handleStartFlow();
        refreshStatusText();
    }

    /**
     * 这一次是不是"重新进入系统"(冷启动、待机唤醒被 ROM 拉起、家长从桌面点开)?
     *
     * 是的话就把认字页重新武装一遍 —— 家长要的是当天不管什么时候开机/唤醒, 第一屏
     * 都是今天的字, 不是"当天认过一次就免了"。
     *
     * 但只有"真的从桌面点开"(MAIN + LAUNCHER)才算:
     *   - 看护服务/看门狗为了把人抓回来发的 {@code am start}(带 {@link #EXTRA_BRING_UP},
     *     而且没有 LAUNCHER 分类)不算 —— 否则小孩刚按完按钮、哔哩哔哩刚起来, 0.8 秒后
     *     认字页又被顶回来(实测 11:04:51 按完, 11:05 又变成"还没认字");
     *   - ROM/桌面自己的各种 startActivity(回桌面、切换应用)也不算。
     * 看护不再开机/唤醒自启, 所以"重新进入系统"只剩这一条路: 孩子(或家长)自己在
     * 桌面上把看护点开。没点开就不武装、不拦 —— 开机停在桌面上什么都不发生。
     */
    private void armGateIfEntered() {
        Intent intent = getIntent();
        if (intent == null || intent.getBooleanExtra(EXTRA_BRING_UP, false)) {
            return;
        }
        if (!intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            return;
        }
        Log.i(Config.TAG, "从桌面打开看护: 重新武装开机问答和认字页");
        StudyWords.armGate(this);
    }

    /**
     * 起来之后该干嘛:
     *   今日额度用完 / 还没到间隔 -> 提示 + 待机;
     *   这一轮还没答开机问答(早饭/刷牙/上学时间) -> 先答题;
     *   这一轮还没认字 -> 停在认字页等孩子按按钮;
     *   都通过 -> 拉起哔哩哔哩。
     */
    private void handleStartFlow() {
        String block = PlayGate.blockReason(this);
        if (block != null) {
            showBlocked(block);
            // 超额/还在休息间隔: 提示页挂住倒计时(默认 5 分钟), 到点关机; 这中间家长
            // 可以答题+密码解锁
            Log.i(Config.TAG, "现在不能看: " + block.replace('\n', ' ')
                    + ", 停在提示页倒计时 " + Prefs.blockCountdownSeconds(this) + " 秒");
            GuardService.sendCommand(this, GuardService.EXTRA_HOLD_BLOCKED);
            return;
        }
        // 机主定的顺序: 开机先问生活题, 答完(都答"是")再进认字页
        if (Prefs.habitPending(this)) {
            if (HabitQuizActivity.questionsFor(this).length == 0) {
                // 三道按各自的时间点裁完一道不剩(下午开机就是这样), 别弹一张空题页拦人
                Prefs.setHabitPending(this, false);
                Log.i(Config.TAG, "开机问答: 现在没有该问的题, 直接进认字页");
            } else {
                showHabitQuiz();
                return;
            }
        }
        habitQuizLaunched = false;      // 这一轮问答已经过了, 下次进入系统还要能重新拉
        // 每次进入都先看今天的字: 开机、待机唤醒、家长重新打开, 都是这一页
        if (StudyWords.gatePending(this)) {
            showGate();
            return;
        }
        hideGate();
        // 走到这儿说明开机问答和认字都过了(或今天本来就认完): 是孩子自己打开看护来到
        // 这一页的, 不是看护自己冒出来的 —— 放行, 把哔哩哔哩叫起来。
        // (2026-12-19 去掉"被 ROM 唤醒/冷启动拉起就自动开哔哩哔哩"那条: 看护不再
        //  开机自启动, 没人打开它的时候它不该自己去拉应用)
        Log.i(Config.TAG, "这一轮已通过, 拉起哔哩哔哩(" + NetStatus.describe(this) + ")");
        BilibiliLauncher.launchDelayed(this);
    }

    private void showGate() {
        if (gateSection == null) {
            return;
        }
        String word = StudyWords.today(this);
        // 已经摆着同一个字就别重来: 服务/ROM 会把认字页反复顶到前台(每次都走
        // onNewIntent -> handleStartFlow), 每次都重置倒计时的话按钮永远等不到头
        // (手机上实测: 每 5 秒被顶一次, 倒计时一直在 60 秒)。
        boolean alreadyShowing = !showingBlocked
                && gateSection.getVisibility() == View.VISIBLE
                && word.equals(String.valueOf(gateWordView.getText()));
        gateHintView.setText(StudyWords.learnedToday(this)
                ? "今天已经认过啦，再读一遍就能看"
                : "笔顺会一笔一笔写出来，跟着念笔名");
        gateHintView.setVisibility(View.VISIBLE);
        gateWordView.setText(word);
        // 按格子真实宽度缩字号: 熊/鹰这类宽字在电视字体里会顶出边界被切半边
        // (机主 2026-12-19 反馈), 写死 128sp 只对手简单的字合适。
        Ui.fitText(this, gateWordView, word, word.length() > 1 ? 96f : 128f,
                Theme.dip(this, GATE_WORD_BOX_DP), Theme.dip(this, 230f), 88f);
        showGateChrome(true);
        if (!alreadyShowing) {
            showHanziData(word);
        }
        learnedButton.setVisibility(View.VISIBLE);
        gateSection.setVisibility(View.VISIBLE);
        statusSection.setVisibility(View.GONE);
        // 认字页露出来了: 之前因为"开机问答还没答完"压下来的那段声音现在补上
        if (gateIntroPending) {
            gateIntroPending = false;
            Log.i(Config.TAG, "认字页露出来了, 补念引导语");
            playIntroNow(gateIntroWord, gateIntroSentence);
        }
        if (!alreadyShowing) {
            startWaitCountdown();
            Log.i(Config.TAG, "今天要认的字: " + word + ", 认完才开哔哩哔哩");
        }
        showingBlocked = false;
    }

    /**
     * 把关照这个字的笔顺数据摆上去: 拼音 + 声调、笔画名、笔顺动画、读音。
     * 数据是按需从 assets/hanzi/&lt;码点&gt;.json 读的（一个字 2~3KB），家长自己导入的
     * 生僻字可能没有数据 —— 那就只显示大字，不显示笔顺, 不给小孩添乱。
     */
    private void showHanziData(String word) {
        // 换字了: 上一个字的读音和动画先收掉, 否则两个字的声音会叠在一起
        abortBroadcast();
        HanziData data = HanziData.load(this, word);
        gateStrokeView.setData(data);
        if (data == null || data.strokeCount() == 0) {
            gatePinyinView.setText("");
            gateToneView.setVisibility(View.GONE);
            strokeChipsRow.removeAllViews();
            strokeChipViews.clear();
            gateStrokeCard.setVisibility(View.GONE);
            strokeCountView.setText("这个字没有笔顺数据");
            strokeCountView.setTextColor(Theme.DIM);
            gateSentenceView.setText("");
            gateSentenceView.setVisibility(View.GONE);
            if (wordPicture != null) {
                wordPicture.setVisibility(View.GONE);
            }
            if (speakButton != null) {
                speakButton.setVisibility(View.GONE);
            }
            return;
        }
        gateStrokeCard.setVisibility(View.VISIBLE);
        if (speakButton != null) {
            speakButton.setVisibility(View.VISIBLE);
        }
        gatePinyinView.setText(data.pinyin);
        gateToneView.setVisibility(View.VISIBLE);
        gateToneView.setText(HanziData.toneName(data.tone));
        strokeCountView.setTextColor(Theme.TEXT_SOFT);
        strokeCountView.setText("共 " + data.strokeCount() + " 画");
        buildStrokeChips(data);
        loadWordPicture(word);
        // 依次念：引导语 → 造句引子 + 例句 → 鼓励，然后直接开始写（边写边念笔名）
        introPrompt = who() + "，今天我们要认的字是" + word + "，跟着我念三遍，" + word + "，" + word
                + "，" + word + "。";
        strokeIntroPrompt = "接下来跟我一起学习下" + word + "字的笔画";
        loadSentence(word);
        Log.i(Config.TAG, "认字数据: " + word + " " + data.pinyin + " "
                + HanziData.toneName(data.tone) + " / " + data.strokeCount() + " 画");
        initTts();
    }

    /**
     * 让服务端用这个字造一句（大模型生成的，服务端按字缓存），回来时把句子里的
     * 那个字高亮。服务端没配大模型就保持空白，不挡认字流程。
     */
    private void loadSentence(final String word) {
        if (gateSentenceView == null) {
            return;
        }
        gateSentenceView.setText("");
        gateSentenceView.setVisibility(View.GONE);
        new Thread(new Runnable() {
            @Override
            public void run() {
                final java.util.HashMap<String, String> params = new java.util.HashMap<>();
                params.put("w", word);
                java.util.Map<String, String> result =
                        CloudSync.fetch(MainActivity.this, "/api/sentence", params);
                final String sentence = result == null ? null : result.get("sentence");
                if (sentence == null || sentence.isEmpty()) {
                    Log.i(Config.TAG, "没拿到造句（服务端没配大模型？），仍然开始写");
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            // 没有造句也别留个空框：给一句静态的提示，版面不塌
                            gateSentenceView.setText("读一读，写一写，记住这个字");
                            gateSentenceView.setTextColor(Theme.DIM);
                            gateSentenceView.setVisibility(View.VISIBLE);
                            playIntro(word, "");
                        }
                    });
                    return;
                }
                Log.i(Config.TAG, "造句: " + word + " → " + sentence);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        android.text.SpannableString spannable =
                                new android.text.SpannableString("例句：" + sentence);
                        int at = sentence.indexOf(word);
                        if (at >= 0) {
                            spannable.setSpan(new android.text.style.ForegroundColorSpan(Theme.CORAL),
                                    at + 3, at + 3 + word.length(),
                                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        }
                        gateSentenceView.setTextColor(Theme.TEXT_LEMON);
                        gateSentenceView.setText(spannable);
                        gateSentenceView.setVisibility(View.VISIBLE);
                        playIntro(word, sentence);
                    }
                });
            }
        }, "hanzi-sentence").start();
    }

    /**
     * 认字的顺序：**先读字 → 再读例句 → 最后开始写（边写边念笔名）**。
     * 音频拿不到也照常开始写，不能因为网络把认字页卡住。
     */
    private void playIntro(final String word, final String sentence) {
        // 认字页还没露出来就先别念: 开机时是先答三道题, 那会儿 MainActivity 已经在
        // 后面建好了, 声音会从答题页上冒出来(机主 2026-10-02: "我在第一页怎么认字
        // 的声音就出来了")。压着, 等 showGate() 真把认字页摆出来再补念。
        if (Prefs.habitPending(this) || gateSection == null
                || gateSection.getVisibility() != View.VISIBLE || !hasWindowFocus()) {
            gateIntroPending = true;
            gateIntroWord = word;
            gateIntroSentence = sentence;
            Log.i(Config.TAG, "认字页还没轮到/不在前台, 先不念：" + word);
            return;
        }
        playIntroNow(word, sentence);
    }

    private void playIntroNow(final String word, final String sentence) {
        // 不再单独念一遍字：引导语里已经说了"今天要认的字是X，跟着我念三遍…"
        final String spoken = sentence == null ? "" : sentence;
        // 例句前面加一句引子，合成成一段（缓存键就是这段文本）
        final String sentPrompt = spoken.isEmpty()
                ? "" : "接下来跟我一起学用" + word + "造句子吧：" + spoken + "。";
        startBroadcast();
        playSequence(new String[]{introPrompt, sentPrompt, strokeIntroPrompt}, 0,
                new Runnable() {
                    @Override
                    public void run() {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (gateStrokeView == null || !gateStrokeView.hasStrokes()) {
                                    // 没有笔顺数据的字（家长自己导入的生僻字）不会写、
                                    // 也就永远不会报 onFinished，播报到此为止
                                    finishBroadcast();
                                    return;
                                }
                                gateStrokeView.start();
                            }
                        });
                    }
                });
    }

    /**
     * 一段一段接着念。每一段都在**后台线程**里起播：HanziVoice 要下载音频，
     * 而它的完成回调是 post 到主线程的，直接在回调里播下一段会
     * NetworkOnMainThreadException 被吞掉（"没念"的老毛病）。
     */
    private void playSequence(final String[] parts, final int index, final Runnable onDone) {
        if (parts == null || index >= parts.length) {
            if (onDone != null) {
                onDone.run();
            }
            return;
        }
        final String part = parts[index];
        if (part == null || part.isEmpty()) {
            playSequence(parts, index + 1, onDone);
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (!broadcastPlaying) {
                    // 起播前这一页已经被收掉了（ onPause 就在这一瞬）：别再放声音
                    return;
                }
                HanziVoice.play(MainActivity.this, part, null, new Runnable() {
                    @Override
                    public void run() {
                        playSequence(parts, index + 1, onDone);
                    }
                });
            }
        }, "hanzi-seq").start();
    }

    /**
     * 读音用系统 TTS。电视上不一定装了中文语音包，所以先探一下：
     * 没有就把按钮改成提示，别让孩子按了没反应。
     */
    private void initTts() {
        if (tts != null) {
            return;
        }
        tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
            @Override
            public void onInit(int status) {
                ttsReady = status == TextToSpeech.SUCCESS;
                if (ttsReady) {
                    int result = tts.setLanguage(Locale.CHINA);
                    ttsChinese = result != TextToSpeech.LANG_MISSING_DATA
                            && result != TextToSpeech.LANG_NOT_SUPPORTED;
                }
                Log.i(Config.TAG, "TTS 可用=" + ttsReady + ", 中文=" + ttsChinese);
                if (speakButton == null) {
                    return;
                }
                // 读音以服务端合成的豆包语音为主（童声），系统 TTS 只是兜底 ——
                // 所以电视没有中文语音包也照样能按，不再把按钮禁掉
                if (speakButton != null) {
                    speakButton.setEnabled(true);
                }
                if (speakLabel != null) {
                    speakLabel.setText("听读音");
                }
            }
        });
    }

    /**
     * 念笔名（横/撇/竖/横折钩…）。走服务端 TTS，服务端按文本缓存、电视本地也缓存，
     * 二十来个笔名合成一次就够了，之后每次都是读本地文件。
     */
    private void speakStrokeName(final String name) {
        if (name == null || name.isEmpty()) {
            return;
        }
        // "字 → 例句"还在念（introPlaying）时不念笔名：否则会 stop() 掉正在播的字，
        // 例句就永远接不上（1.7 的日志就是这么抓到的：间隔只有 0.13 秒）
        if (HanziVoice.introPlaying()) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                HanziVoice.play(MainActivity.this, name, null);
            }
        }, "stroke-name").start();
    }

    private void speakWord() {
        final String word = String.valueOf(gateWordView.getText());
        if (word.isEmpty()) {
            return;
        }
        final String spoken = currentSentence();
        // 按 🔊 就是"重来一遍"：字 → 例句 → 重新开始写
        Log.i(Config.TAG, "重读一遍: " + word + (spoken.isEmpty() ? "" : " / " + spoken));
        playIntro(word, spoken);
    }

    /** 认字页起来后按钮锁 N 秒: 让孩子先认真看/写一会, 时间到才能点确认 */
    private void startWaitCountdown() {
        handler.removeCallbacks(waitTick);
        waitRemaining = Prefs.studyWaitSeconds(this);
        updateLearnedButton();
        if (waitRemaining > 0) {
            Log.i(Config.TAG, "认字页倒计时 " + waitRemaining + " 秒, 到点才能确认");
            handler.postDelayed(waitTick, 1000L);
        }
    }

    /** 开始一段播报: 先把按钮按住, 到 finishBroadcast() 才放 */
    private void startBroadcast() {
        handler.removeCallbacks(broadcastWatchdog);
        broadcastAborted = false;
        if (!broadcastPlaying) {
            broadcastPlaying = true;
            updateLearnedButton();
        }
        long budget = BROADCAST_AUDIO_SLACK_MS
                + (gateStrokeView == null ? 0L : gateStrokeView.fullRunMs());
        handler.postDelayed(broadcastWatchdog, budget);
        Log.i(Config.TAG, "开始播报, 最迟 " + budget / 1000L + " 秒后放行按钮");
    }

    /** 播报念完了: 按钮交回倒计时管 */
    private void finishBroadcast() {
        handler.removeCallbacks(broadcastWatchdog);
        if (!broadcastPlaying) {
            return;
        }
        broadcastPlaying = false;
        updateLearnedButton();
    }

    /**
     * 把这一页的声音和笔顺动画一起收掉。
     *
     * 不收的话: 认字页被答题页盖住, "横、撇、竖"还在一笔一笔往下念（机主报的第二条）。
     * 收掉时播报还没念完就记一笔, 回到这一页重新念 —— 否则动画停在半拉字上、
     * 结束回调永远不来, 按钮就只能等兜底那条超时了。
     */
    private void abortBroadcast() {
        handler.removeCallbacks(broadcastWatchdog);
        boolean gateUp = gateSection != null && gateSection.getVisibility() == View.VISIBLE;
        broadcastAborted = gateUp && broadcastPlaying;
        broadcastPlaying = false;
        if (gateStrokeView != null) {
            gateStrokeView.stop();
        }
        HanziVoice.stopFor(this);
        updateLearnedButton();
    }

    /** 被收掉的播报, 回到认字页重新念一遍（见 abortBroadcast） */
    private void resumeBroadcast() {
        if (!broadcastAborted) {
            return;
        }
        broadcastAborted = false;
        if (gateIntroPending || showingBlocked || gateSection == null
                || gateSection.getVisibility() != View.VISIBLE || gateWordView == null) {
            return;
        }
        String word = String.valueOf(gateWordView.getText());
        if (word.isEmpty()) {
            return;
        }
        Log.i(Config.TAG, "回到认字页, 重念一遍: " + word);
        playIntro(word, currentSentence());
    }

    /** 界面上那条例句（没有就空串） */
    private String currentSentence() {
        if (gateSentenceView == null) {
            return "";
        }
        String sentence = String.valueOf(gateSentenceView.getText());
        return sentence.startsWith("例句") ? sentence.substring("例句：".length()) : "";
    }

    private void updateLearnedButton() {
        if (learnedButton == null) {
            return;
        }
        if (gateWaitChip != null) {
            boolean waiting = waitRemaining > 0 || broadcastPlaying;
            gateWaitChip.setVisibility(waiting ? View.VISIBLE : View.GONE);
            if (waiting && gateWaitText != null) {
                gateWaitText.setText(waitRemaining > 0
                        ? "还要等 " + waitRemaining + " 秒"
                        : "等笔画念完");
            }
        }
        if (waitRemaining > 0 || broadcastPlaying) {
            learnedButton.setEnabled(false);
            learnedButton.setFocusable(false);
            learnedButton.setText("我学会啦，去闯关");
            // 等待中: 灰板 + 亮字(以前是灰字蓝底, 看不清)
            learnedButton.setBackground(candyButton(Theme.CARD, Theme.CARD_EDGE, Theme.NIGHT));
            learnedButton.setTextColor(Theme.DIM);
            learnedButton.setAlpha(0.75f);
            learnedButton.setTypeface(null, Typeface.NORMAL);
        } else {
            learnedButton.setAlpha(1f);
            learnedButton.setEnabled(true);
            learnedButton.setFocusable(true);
            learnedButton.setText("我学会啦，去闯关");
            // 可以点了: 绿色软糖(下沿露一条深色当厚度) + 白字
            learnedButton.setBackground(candyButton(Theme.MINT_DEEP, Theme.MINT, Theme.CARD_EDGE));
            learnedButton.setTextColor(Theme.TEXT);
            learnedButton.setTypeface(null, Typeface.BOLD);
            learnedButton.requestFocus();
        }
    }

    /** 笔顺名的药丸行：第几画 + 名字，当前这一笔高亮 */
    private void buildStrokeChips(HanziData data) {
        strokeChipsRow.removeAllViews();
        strokeChipViews.clear();
        strokeTotal = data.strokeCount();
        int total = data.strokeNames.length;
        // 笔画越多字越小: 14 画的「熊」按 12sp 排会占满两行还挤掉例句
        float chipSp = total <= 8 ? 12f : total <= 12 ? 10.5f : 9.5f;
        int chipPadH = Theme.dip(this, total <= 12 ? 9f : 6f);
        int chipPadV = Theme.dip(this, total <= 12 ? 4f : 3f);
        for (int i = 0; i < data.strokeNames.length; i++) {
            TextView chip = Ui.text(this, (i + 1) + " " + data.strokeNames[i],
                    chipSp, Theme.TEXT_SOFT, Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setPadding(chipPadH, chipPadV, chipPadH, chipPadV);
            chip.setBackground(strokeChipBg(false));
            LinearLayout.LayoutParams params = Ui.wrap();
            params.rightMargin = Theme.dip(this, 5f);
            strokeChipsRow.addView(chip, params);
            strokeChipViews.add(chip);
        }
        updateStrokeProgress(-1, null);
    }

    private Drawable strokeChipBg(boolean current) {
        float radius = Theme.dip(this, 7f);
        if (current) {
            return Theme.card(0x3D7FD1FF, 0x2A7FD1FF, 0x8C7FD1FF, radius, Theme.dip(this, 1.5f));
        }
        return Theme.card(0x0DFFFFFF, 0x0DFFFFFF, 0x2B7FA0E0, radius, Theme.dip(this, 1f));
    }

    /** 笔顺动画报到第几笔：更新「第 3 画 · 正在写「竖」」和高亮的药丸 */
    private void updateStrokeProgress(int index, String name) {
        if (strokeCountView != null) {
            if (index < 0) {
                strokeCountView.setText("共 " + strokeTotal + " 画");
            } else {
                strokeCountView.setText("第 " + (index + 1) + " 画 · 正在写「" + name + "」");
            }
        }
        for (int i = 0; i < strokeChipViews.size(); i++) {
            boolean current = i == index;
            TextView chip = strokeChipViews.get(i);
            chip.setBackground(strokeChipBg(current));
            chip.setTextColor(current ? 0xFFE2F5FF : Theme.TEXT_SOFT);
        }
    }

    /** 软糖按钮底: 圆角和下沿厚度都跟着版面缩放, 不再写死 28f 像素 */
    private Drawable candyButton(int fromColor, int toColor, int edgeColor) {
        return Theme.candy(fromColor, toColor, edgeColor, Theme.dip(this, 28), Theme.dip(this, 6));
    }

    /**
     * 右边那张识字配图：按字的码点去 file.awen.me 取，取到就显示、取不到就保持隐藏。
     * 本地按字缓存，同一个字只下一次。
     */
    private void loadWordPicture(final String word) {
        if (wordPicture == null || word == null || word.isEmpty()) {
            return;
        }
        wordPicture.setVisibility(View.GONE);
        wordPicture.setImageDrawable(null);
        final String code = String.format(Locale.US, "%04x", (int) word.charAt(0));
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Bitmap bitmap = fetchWordPicture(word, code);
                if (bitmap == null) {
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (gateWordView == null
                                || !word.equals(String.valueOf(gateWordView.getText()))
                                || wordPicture == null) {
                            return;
                        }
                        wordPicture.setImageBitmap(bitmap);
                        wordPicture.setVisibility(View.VISIBLE);
                    }
                });
            }
        }, "word-picture").start();
    }

    private Bitmap fetchWordPicture(String word, String code) {
        File dir = new File(getCacheDir(), "pictures");
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        String name = code + "-" + Config.PICTURE_VERSION + ".jpg";
        File file = new File(dir, name);
        if (file.length() == 0) {
            try {
                URL url = new URL(Config.PICTURE_BASE + code + ".jpg?v="
                        + Config.PICTURE_VERSION);
                HttpURLConnection connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(6000);
                connection.setReadTimeout(8000);
                if (connection.getResponseCode() != 200) {
                    return null;
                }
                try (InputStream in = connection.getInputStream();
                     FileOutputStream out = new FileOutputStream(file)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        out.write(buffer, 0, read);
                    }
                }
            } catch (Throwable t) {
                Log.i(Config.TAG, "识字配图没有/取不到: " + word + " (" + t + ")");
                if (file.exists() && file.length() == 0) {
                    file.delete();
                }
                return null;
            }
        }
        return BitmapFactory.decodeFile(file.getAbsolutePath());
    }

    /** 今天额度用完 / 还在休息间隔里: 认字卡收起来, 单独一块显示原因 */
    private void showBlocked(String text) {
        if (gateSection == null) {
            return;
        }
        showGateChrome(false);
        blockedBodyView.setTextSize(Theme.sp(this, text.length() > 16 ? 21f : 28f));
        blockedBodyView.setText(text);
        gateSection.setVisibility(View.VISIBLE);
        statusSection.setVisibility(View.GONE);
        showingBlocked = true;
        abortBroadcast();     // 提示页上不许还念着上一个字
    }

    /**
     * 认字页三块（进度 / 笔顺 + 大字 / 底部按钮）的显隐。
     * 看护页被"现在还不能看"顶掉时整块收起，只留原因。
     */
    private void showGateChrome(boolean gate) {
        if (gateJourney != null) {
            gateJourney.setVisibility(gate ? View.VISIBLE : View.GONE);
        }
        if (gateStudyMain != null) {
            gateStudyMain.setVisibility(gate ? View.VISIBLE : View.GONE);
        }
        if (gateActions != null) {
            gateActions.setVisibility(gate ? View.VISIBLE : View.GONE);
        }
        if (blockedSection != null) {
            blockedSection.setVisibility(gate ? View.GONE : View.VISIBLE);
        }
    }

    private void hideGate() {
        if (gateSection == null) {
            return;
        }
        handler.removeCallbacks(waitTick);
        gateSection.setVisibility(View.GONE);
        statusSection.setVisibility(View.VISIBLE);
        showingBlocked = false;
        abortBroadcast();     // 这一页不在了, 它的声音也别留在状态页上
    }

    /** 孩子点了"我学会啦": 记下来, 然后才去开哔哩哔哩 */
    /** 认字闯关的请求码 */
    private static final int REQUEST_QUIZ = 1001;
    /** 开机问答(早饭/刷牙/上学时间)的请求码 */
    private static final int REQUEST_HABIT = 1002;

    /**
     * 把开机问答顶到前面(它自己要过三题)。
     *
     * 已经在答题(从别的入口又被拉起来)就不重复拉, 免得好不容易答到第二题被重置。
     */
    private void showHabitQuiz() {
        // 两个都要判: isRunning 只覆盖"已经建起来"的情况, onCreate/onResume 连着走两次
        // handleStartFlow 时第一个实例还没建好, 就会拉起第二个 —— 第二个盖在上面,
        // 第一个答完主页面往下走(念认字引导语), 声音就从答题页上冒出来了。
        if (habitQuizLaunched || HabitQuizActivity.isRunning()) {
            return;
        }
        habitQuizLaunched = true;
        Log.i(Config.TAG, "开机先问 " + HabitQuizActivity.questionsFor(this).length + " 道生活题");
        startActivityForResult(new Intent(this, HabitQuizActivity.class), REQUEST_HABIT);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_HABIT) {
            habitQuizLaunched = false;
            if (resultCode == RESULT_OK) {
                Log.i(Config.TAG, "开机问答过了(" + Prefs.habitAnswers(this) + "), 接着认字");
                handleStartFlow();
            } else {
                Log.i(Config.TAG, "开机问答没答完(或被打断), 还停在这上面");
            }
            return;
        }
        if (requestCode != REQUEST_QUIZ) {
            return;
        }
        if (resultCode == RESULT_OK) {
            int stars = data == null ? 0 : data.getIntExtra("stars", 0);
            Log.i(Config.TAG, "闯关通过（星星 " + stars + "），放行去看电视");
            onLearned();
        } else {
            Log.i(Config.TAG, "闯关没过（或被打断），留在认字页");
        }
    }

    private void onLearned() {
        StudyWords.markLearned(this);
        StudyWords.clearGate(this);
        Log.i(Config.TAG, "孩子认完了今天的字: " + StudyWords.today(this));
        hideGate();
        refreshStatusText();
        String target = Prefs.gateReturnPackage(this);
        Prefs.setGateReturnPackage(this, "");
        if (Config.QUARK_PACKAGE.equals(target) || Config.TENCENT_PACKAGE.equals(target)) {
            Log.i(Config.TAG, "认字通过, 回到 " + target);
            launchAppPackage(target);
        } else {
            BilibiliLauncher.launchDelayed(this);
        }
    }

    /** 认完字后回到触发门禁的 App(夸克/腾讯视频); 找不到入口就退回拉哔哩哔哩。 */
    private void launchAppPackage(String packageName) {
        Intent intent = getPackageManager().getLaunchIntentForPackage(packageName);
        if (intent == null) {
            Log.w(Config.TAG, "找不到 " + packageName + " 的启动入口, 改拉哔哩哔哩");
            BilibiliLauncher.launchDelayed(this);
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
            Log.i(Config.TAG, "已拉起 " + packageName);
        } catch (Exception e) {
            Log.w(Config.TAG, "拉起 " + packageName + " 失败, 改拉哔哩哔哩", e);
            BilibiliLauncher.launchDelayed(this);
        }
    }

    /**
     * 调试用: adb shell am start -n com.awen.tvguard/.MainActivity --ei limit_minutes 3
     * 界面上没有入口, 只能从 adb 改, 家长正常改时间走手机 App。
     */
    private void applyDebugLimitFromIntent() {
        int minutes = getIntent().getIntExtra("limit_minutes", 0);
        if (minutes > 0) {
            Prefs.setLimitMinutes(this, minutes);
            GuardService.sendCommand(this, GuardService.EXTRA_RESET_TIMER);
        }
    }

    /**
     * 调试/家长用(都是 adb 或家长自己在电视上敲):
     *   --ez restart_bilibili true   --ez show_notice true   --ez reset_study true
     *   --es parent_password 1234    改家长解锁密码
     *   --ei parent_pass_minutes 30  解锁后放行多久
     *   --ei block_countdown_seconds 300   到点后的关机倒计时
     */
    private void applyDebugCommands() {
        if (getIntent().getBooleanExtra(GuardService.EXTRA_RESTART_BILIBILI, false)) {
            GuardService.sendCommand(this, GuardService.EXTRA_RESTART_BILIBILI);
        }
        if (getIntent().getBooleanExtra(GuardService.EXTRA_SHUTDOWN_NOW, false)) {
            GuardService.sendCommand(this, GuardService.EXTRA_SHUTDOWN_NOW);
        }
        if (getIntent().getBooleanExtra("show_notice", false)) {
            NoticeActivity.show(this, "电视看护\n这是一条测试提示",
                    Formats.duration(Prefs.blockCountdownSeconds(this) * 1000L) + " 后关机",
                    true);
        }
        String password = getIntent().getStringExtra("parent_password");
        if (password != null && !password.trim().isEmpty()) {
            Prefs.setParentPassword(this, password.trim());
            Log.i(Config.TAG, "家长解锁密码已更新");
        }
        int passMinutes = getIntent().getIntExtra("parent_pass_minutes", 0);
        if (passMinutes > 0) {
            Prefs.setParentPassMinutes(this, passMinutes);
            Log.i(Config.TAG, "家长解锁放行时长已设为 " + passMinutes + " 分钟");
        }
        int countdownSeconds = getIntent().getIntExtra("block_countdown_seconds", 0);
        if (countdownSeconds >= 30) {
            Prefs.setBlockCountdownSeconds(this, countdownSeconds);
            Log.i(Config.TAG, "到点后的关机倒计时已设为 " + countdownSeconds + " 秒");
        }
        if (getIntent().getBooleanExtra("reset_study", false)) {
            // 让今天的字重新认一遍(调试/家长抽查用)
            Prefs.setStudyLearnedDate(this, "");
        }
        if (getIntent().getBooleanExtra("arm_habit", false)) {
            // 让"开机问答"再来一遍(调试/家长抽查用)
            Prefs.setHabitPending(this, true);
            handleStartFlow();
        }
    }

    private View buildContentView() {
        LinearLayout root = Ui.column(this);
        int padH = Theme.dip(this, 48f);
        root.setPadding(padH, Theme.dip(this, 27f), padH, Theme.dip(this, 26f));
        root.setBackground(Theme.screenBackground(this));

        root.addView(buildGateSection());
        root.addView(buildStatusSection());
        // 默认都藏起来, 由 handleStartFlow() 决定显示哪个
        gateSection.setVisibility(View.GONE);
        statusSection.setVisibility(View.GONE);
        return root;
    }

    // ── 认字页（设计稿 S3） ────────────────────────────────────────

    private View buildGateSection() {
        gateSection = Ui.column(this);
        gateSection.setGravity(Gravity.CENTER_HORIZONTAL);
        gateSection.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout bar = Ui.row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(Ui.brand(this, "今天的字"));
        bar.addView(Ui.flex(this));
        gateRemainingChip = Ui.chip(this, "今天还可以看 30:00", 1, GlyphView.CLOCK);
        gateRemainingText = Ui.chipLabel(gateRemainingChip);
        bar.addView(gateRemainingChip);
        gateSection.addView(bar);

        LinearLayout.LayoutParams journeyParams = Ui.matchWidth();
        journeyParams.topMargin = Theme.dip(this, 10f);
        gateJourney = Ui.journey(this, 0);
        gateSection.addView(gateJourney, journeyParams);

        LinearLayout study = Ui.row(this);
        gateStudyMain = study;
        LinearLayout.LayoutParams studyParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        studyParams.topMargin = Theme.dip(this, 12f);
        gateSection.addView(study, studyParams);
        study.addView(buildStrokeCard());
        study.addView(buildCharCard());

        // 底部行动条：我学会啦 + 倒计时 + 说明
        LinearLayout actions = Ui.row(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setBackground(Theme.card(0x10FFFFFF, 0x06FFFFFF, 0x2B7FA0E0,
                Theme.dip(this, 18f), Theme.dip(this, 1f)));
        actions.setPadding(Theme.dip(this, 14f), Theme.dip(this, 9f),
                Theme.dip(this, 16f), Theme.dip(this, 9f));
        LinearLayout.LayoutParams actionsParams = Ui.matchWidth();
        actionsParams.topMargin = Theme.dip(this, 12f);
        gateSection.addView(actions, actionsParams);
        gateActions = actions;

        learnedButton = new Button(this);
        learnedButton.setAllCaps(false);
        learnedButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 17f));
        learnedButton.setTextColor(Theme.TEXT);
        learnedButton.setText("我学会啦，去闯关");
        learnedButton.setIncludeFontPadding(false);
        learnedButton.setFocusable(true);
        learnedButton.setFocusableInTouchMode(true);
        learnedButton.setPadding(Theme.dip(this, 23f), Theme.dip(this, 11f),
                Theme.dip(this, 23f), Theme.dip(this, 11f));
        learnedButton.setBackground(candyButton(Theme.MINT_DEEP, Theme.MINT, Theme.CARD_EDGE));
        learnedButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                // 先闯关：认完、写完，再考三题（听音选字 / 看字选拼音），过了才放行
                Intent quiz = new Intent(MainActivity.this, StudyQuizActivity.class);
                quiz.putExtra(StudyQuizActivity.EXTRA_WORD, String.valueOf(gateWordView.getText()));
                try {
                    startActivityForResult(quiz, REQUEST_QUIZ);
                } catch (Throwable t) {
                    Log.w(Config.TAG, "打开闯关失败，直接放行", t);
                    onLearned();
                }
            }
        });
        actions.addView(learnedButton);

        gateWaitChip = Ui.chip(this, "还要等 39 秒", 2, GlyphView.CLOCK);
        gateWaitText = Ui.chipLabel(gateWaitChip);
        LinearLayout.LayoutParams waitParams = Ui.wrap();
        waitParams.leftMargin = Theme.dip(this, 12f);
        actions.addView(gateWaitChip, waitParams);

        gateFooter = Ui.text(this, "", 11.5f, Theme.DIM, Gravity.END);
        LinearLayout.LayoutParams footerParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        footerParams.leftMargin = Theme.dip(this, 12f);
        actions.addView(gateFooter, footerParams);

        gateSection.addView(buildBlockedSection());
        return gateSection;
    }

    /** 左边：米字格 + 笔顺动画 + 「第 3 画」 + 重播按钮 */
    private View buildStrokeCard() {
        LinearLayout card = Ui.column(this);
        card.setGravity(Gravity.CENTER);
        card.setBackground(Theme.softCard(this, Theme.dip(this, 20f)));
        card.setPadding(Theme.dip(this, 14f), Theme.dip(this, 14f),
                Theme.dip(this, 14f), Theme.dip(this, 12f));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                Theme.dip(this, 280f), ViewGroup.LayoutParams.MATCH_PARENT);
        params.rightMargin = Theme.dip(this, 14f);
        card.setLayoutParams(params);
        gateStrokeCard = card;

        android.widget.FrameLayout gridFrame = new android.widget.FrameLayout(this);
        LinearLayout.LayoutParams gridParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 210f), Theme.dip(this, 210f));
        gridParams.topMargin = Theme.dip(this, 2f);
        card.addView(gridFrame, gridParams);

        miGrid = new MiGridView(this);
        gridFrame.addView(miGrid, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        gateStrokeView = new StrokeOrderView(this);
        gridFrame.addView(gateStrokeView, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // 每开始写一笔就念一下笔名（横/撇/竖…）—— 音频走服务端 TTS，
        // 按"名字"缓存，二十来个笔名只合成一次，以后都是本地文件复用
        gateStrokeView.setListener(new StrokeOrderView.Listener() {
            @Override
            public void onStrokeStart(int index, String name) {
                Log.i(Config.TAG, "笔顺: 第 " + (index + 1) + " 画 " + name);
                updateStrokeProgress(index, name);
                speakStrokeName(name);
            }

            @Override
            public void onFinished() {
                updateStrokeProgress(-1, null);
                // 三遍写完了才念最后那句（"你认识这个字了吗…解锁今天的电视额度哦"）；
                // 那句念完（或根本没配音）才算播报结束, 按钮才交给倒计时
                playSequence(new String[]{encourage()}, 0, new Runnable() {
                    @Override
                    public void run() {
                        finishBroadcast();
                    }
                });
            }
        });

        strokeCountView = Ui.text(this, "共 5 画", 12f, Theme.TEXT_SOFT, Gravity.CENTER);
        LinearLayout.LayoutParams countParams = Ui.wrap();
        countParams.topMargin = Theme.dip(this, 6f);
        card.addView(strokeCountView, countParams);

        LinearLayout replay = pill("再看一遍笔顺", GlyphView.PLAY, Theme.TEXT_SKY);
        replay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (gateStrokeView != null && gateStrokeView.hasStrokes()) {
                    gateStrokeView.start();
                }
            }
        });
        LinearLayout.LayoutParams replayParams = Ui.wrap();
        replayParams.topMargin = Theme.dip(this, 8f);
        card.addView(replay, replayParams);
        return card;
    }

    /** 右边：大字 + 拼音/声调 + 听读音 + 笔顺名 + 例句 */
    private View buildCharCard() {
        LinearLayout card = Ui.column(this);
        card.setBackground(Theme.softCard(this, Theme.dip(this, 20f)));
        card.setPadding(Theme.dip(this, 14f), Theme.dip(this, 10f),
                Theme.dip(this, 18f), Theme.dip(this, 12f));
        card.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        LinearLayout charRow = Ui.row(this);
        charRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams charRowParams = Ui.matchWidth();
        card.addView(charRow, charRowParams);

        gateWordView = Ui.text(this, "", 128f, Theme.TEXT, Gravity.CENTER);
        // 让字按字体自然比例渲染：去掉额外行距、限定单行，别被布局压扁
        gateWordView.setIncludeFontPadding(false);
        gateWordView.setSingleLine(true);
        LinearLayout.LayoutParams wordParams = new LinearLayout.LayoutParams(
                Theme.dip(this, GATE_WORD_BOX_DP), ViewGroup.LayoutParams.WRAP_CONTENT);
        charRow.addView(gateWordView, wordParams);

        LinearLayout meta = Ui.column(this);
        meta.setGravity(Gravity.START);
        LinearLayout.LayoutParams metaParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaParams.leftMargin = Theme.dip(this, 14f);
        charRow.addView(meta, metaParams);

        LinearLayout pinyinRow = Ui.row(this);
        pinyinRow.setGravity(Gravity.CENTER_VERTICAL);
        gatePinyinView = Ui.strong(this, "", 26f, Theme.SKY, Gravity.CENTER_VERTICAL);
        pinyinRow.addView(gatePinyinView);

        gateToneView = Ui.strong(this, "", 11f, Theme.INK, Gravity.CENTER);
        gateToneView.setSingleLine(true);
        gateToneView.setBackground(Theme.card(Theme.LEMON, Theme.LEMON, 0,
                Theme.dip(this, 12f), 0));
        gateToneView.setPadding(Theme.dip(this, 7f), Theme.dip(this, 3f),
                Theme.dip(this, 7f), Theme.dip(this, 3f));
        LinearLayout.LayoutParams toneParams = Ui.wrap();
        toneParams.leftMargin = Theme.dip(this, 7f);
        pinyinRow.addView(gateToneView, toneParams);
        meta.addView(pinyinRow);

        LinearLayout speakPill = pill("听读音", GlyphView.SPEAKER, Theme.TEXT_SKY);
        speakPill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                speakWord();
            }
        });
        LinearLayout.LayoutParams speakParams = Ui.wrap();
        speakParams.topMargin = Theme.dip(this, 8f);
        meta.addView(speakPill, speakParams);
        speakButton = speakPill;
        speakLabel = (TextView) speakPill.getChildAt(speakPill.getChildCount() - 1);

        // 右边的 AI 配图：浅色圆角卡片，图到之前先不占位
        wordPicture = new ImageView(this);
        wordPicture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        wordPicture.setClipToOutline(true);
        wordPicture.setBackground(Theme.card(0xFFFBF6EA, 0xFFF1E8D6, 0x33FFFFFF,
                Theme.dip(this, 16f), 0));
        wordPicture.setVisibility(View.GONE);
        LinearLayout.LayoutParams pictureParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 148f), Theme.dip(this, 148f));
        pictureParams.leftMargin = Theme.dip(this, 14f);
        charRow.addView(wordPicture, pictureParams);

        TextView strokeLabel = Ui.text(this, "笔顺", 12f, Theme.DIM, Gravity.START);
        LinearLayout.LayoutParams strokeLabelParams = Ui.matchWidth();
        strokeLabelParams.topMargin = Theme.dip(this, 6f);
        card.addView(strokeLabel, strokeLabelParams);

        // 笔画名: 一行装不下自己换行(熊 14 画会顶出卡片, 遥控器又滚不动)
        strokeChipsRow = new FlowView(this);
        LinearLayout.LayoutParams chipsParams = Ui.matchWidth();
        chipsParams.topMargin = Theme.dip(this, 5f);
        card.addView(strokeChipsRow, chipsParams);

        card.addView(Ui.flex(this));

        gateSentenceView = Ui.text(this, "", 16f, Theme.TEXT_LEMON, Gravity.CENTER_VERTICAL);
        gateSentenceView.setBackground(Theme.card(0x14FFD166, 0x0CFFD166, 0x33FFD166,
                Theme.dip(this, 12f), Theme.dip(this, 1f)));
        gateSentenceView.setPadding(Theme.dip(this, 12f), Theme.dip(this, 7f),
                Theme.dip(this, 12f), Theme.dip(this, 7f));
        LinearLayout.LayoutParams sentenceParams = Ui.matchWidth();
        sentenceParams.topMargin = Theme.dip(this, 8f);
        gateSentenceView.setVisibility(View.GONE);
        card.addView(gateSentenceView, sentenceParams);

        gateHintView = Ui.text(this, "先认一认, 再写一写", 11f, Theme.DIM, Gravity.START);
        LinearLayout.LayoutParams hintParams = Ui.matchWidth();
        hintParams.topMargin = Theme.dip(this, 6f);
        card.addView(gateHintView, hintParams);
        return card;
    }

    /** 「不能看」那一页：原因单独成块，不跟认字卡混着显示 */
    private View buildBlockedSection() {
        blockedSection = Ui.column(this);
        blockedSection.setGravity(Gravity.CENTER);
        blockedSection.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        blockedSection.setVisibility(View.GONE);

        gateTitleView = Ui.eyebrow(this, "现在还不能看");
        blockedSection.addView(gateTitleView);

        blockedBodyView = Ui.strong(this, "", 26f, Theme.TEXT, Gravity.CENTER);
        blockedBodyView.setLineSpacing(Theme.dip(this, 8f), 1f);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 620f), ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyParams.topMargin = Theme.dip(this, 12f);
        blockedSection.addView(blockedBodyView, bodyParams);

        blockedHintView = Ui.text(this, "家长可以在手机上解锁，或者等倒计时结束自动关机",
                11.5f, Theme.DIM, Gravity.CENTER);
        LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 620f), ViewGroup.LayoutParams.WRAP_CONTENT);
        hintParams.topMargin = Theme.dip(this, 10f);
        blockedSection.addView(blockedHintView, hintParams);
        return blockedSection;
    }

    /** 小胶囊按钮：图标 + 文字，能用遥控器聚焦 */
    private LinearLayout pill(String label, int glyphKind, int color) {
        LinearLayout pill = Ui.row(this);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setFocusable(true);
        pill.setFocusableInTouchMode(true);
        pill.setClickable(true);
        pill.setPadding(Theme.dip(this, 12f), Theme.dip(this, 6f),
                Theme.dip(this, 13f), Theme.dip(this, 6f));

        float radius = Theme.dip(this, 13f);
        Drawable idle = Theme.card(0x0DFFFFFF, 0x0DFFFFFF, 0x2B7FA0E0, radius,
                Theme.dip(this, 1f));
        Drawable hot = Theme.card(0x339ADCFF, 0x1F9ADCFF, Theme.LEMON, radius,
                Theme.dip(this, 2f));
        Ui.attachFocus(pill, idle, hot, true);

        GlyphView glyph = new GlyphView(this, glyphKind, color);
        LinearLayout.LayoutParams glyphParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 11f), Theme.dip(this, 11f));
        glyphParams.rightMargin = Theme.dip(this, 5f);
        pill.addView(glyph, glyphParams);
        pill.addView(Ui.text(this, label, 12.5f, color, Gravity.CENTER_VERTICAL));
        return pill;
    }

    // ── 状态页（设计稿 S10） ──────────────────────────────────────

    private View buildStatusSection() {
        statusSection = Ui.column(this);
        statusSection.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        statusSection.addView(Ui.topbar(this, "电视看护"));

        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.BOTTOM);
        LinearLayout.LayoutParams headParams = Ui.matchWidth();
        headParams.topMargin = Theme.dip(this, 12f);
        statusSection.addView(head, headParams);

        reminderView = Ui.strong(this, "", 30f, Theme.TEXT, Gravity.START);
        head.addView(reminderView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusToneChip = Ui.chip(this, "很充裕", 1, GlyphView.CHECK);
        statusToneText = Ui.chipLabel(statusToneChip);
        head.addView(statusToneChip);

        LinearLayout metrics = Ui.row(this);
        LinearLayout.LayoutParams metricsParams = Ui.matchWidth();
        metricsParams.topMargin = Theme.dip(this, 12f);
        statusSection.addView(metrics, metricsParams);

        metrics.addView(metricCard("单次上限", Theme.MINT, metricSessionView = valueView(Theme.MINT),
                false), metricParams(0));
        metrics.addView(metricCard("每日上限", Theme.LEMON, metricDailyView = valueView(Theme.LEMON),
                false), metricParams(1));

        metricUsedView = valueView(Theme.SKY);
        LinearLayout usedCard = metricCard("今日已用", Theme.SKY, metricUsedView, true);
        metrics.addView(usedCard, metricParams(2));

        LinearLayout rows = Ui.column(this);
        rows.setBackground(Theme.card(0x08FFFFFF, 0x04FFFFFF, 0x2B7FA0E0,
                Theme.dip(this, 16f), Theme.dip(this, 1f)));
        rows.setPadding(Theme.dip(this, 18f), Theme.dip(this, 4f),
                Theme.dip(this, 18f), Theme.dip(this, 4f));
        LinearLayout.LayoutParams rowsParams = Ui.matchWidth();
        rowsParams.topMargin = Theme.dip(this, 12f);
        statusSection.addView(rows, rowsParams);

        rowScreenView = valueView(Theme.TEXT_SOFT);
        addStatusRow(rows, "屏幕", rowScreenView, true);
        rowWordView = valueView(Theme.TEXT_SOFT);
        addStatusRow(rows, "今天的字", rowWordView, true);
        rowStartupView = valueView(Theme.TEXT_SOFT);
        addStatusRow(rows, "唤醒启动项", rowStartupView, true);
        rowQuietView = valueView(Theme.TEXT_SOFT);
        addStatusRow(rows, "禁看时段", rowQuietView, true);
        rowCooldownView = valueView(Theme.TEXT_SOFT);
        addStatusRow(rows, "休息间隔", rowCooldownView, true);
        rowVoiceView = valueView(Theme.TEXT_SOFT);
        addStatusRow(rows, "读音", rowVoiceView, false);

        statusSection.addView(Ui.flex(this));

        LinearLayout foot = Ui.row(this);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.addView(Ui.text(this, "时间只能由家长手机上的「电视看护」修改",
                11f, Theme.DIM, Gravity.START));
        foot.addView(Ui.flex(this));
        foot.addView(Ui.text(this, "状态每 3 秒刷新 · 只读页面", 11f, Theme.DIM, Gravity.END));
        statusSection.addView(foot);
        return statusSection;
    }

    private LinearLayout.LayoutParams metricParams(int index) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (index > 0) {
            params.leftMargin = Theme.dip(this, 12f);
        }
        return params;
    }

    private TextView valueView(int color) {
        TextView view = Ui.strong(this, "—", 26f, color, Gravity.START);
        view.setIncludeFontPadding(false);
        return view;
    }

    private LinearLayout metricCard(String label, int tone, TextView value, boolean withBar) {
        LinearLayout card = Ui.column(this);
        card.setBackground(Theme.card(0x10FFFFFF, 0x06FFFFFF, 0x2B7FA0E0,
                Theme.dip(this, 16f), Theme.dip(this, 1f)));
        card.setPadding(Theme.dip(this, 16f), Theme.dip(this, 10f),
                Theme.dip(this, 16f), Theme.dip(this, 11f));

        LinearLayout title = Ui.row(this);
        title.setGravity(Gravity.CENTER_VERTICAL);
        GlyphView glyph = new GlyphView(this, withBar ? GlyphView.PLAY : GlyphView.CLOCK, tone);
        LinearLayout.LayoutParams glyphParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 10f), Theme.dip(this, 10f));
        glyphParams.rightMargin = Theme.dip(this, 4f);
        title.addView(glyph, glyphParams);
        title.addView(Ui.text(this, label, 11f, Theme.DIM, Gravity.CENTER_VERTICAL));
        card.addView(title);

        LinearLayout.LayoutParams valueParams = Ui.wrap();
        valueParams.topMargin = Theme.dip(this, 3f);
        card.addView(value, valueParams);

        if (withBar) {
            LinearLayout barRow = Ui.row(this);
            barRow.setBackground(Theme.card(0x1AFFFFFF, 0x1AFFFFFF, 0,
                    Theme.dip(this, 4f), 0));
            LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dip(this, 4f));
            barParams.topMargin = Theme.dip(this, 6f);
            card.addView(barRow, barParams);

            usageBarFill = new View(this);
            usageBarFill.setBackground(Theme.card(Theme.MINT, Theme.LEMON, 0,
                    Theme.dip(this, 4f), 0));
            barRow.addView(usageBarFill, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 0.5f));
            View rest = new View(this);
            barRow.addView(rest, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 0.5f));
        }
        return card;
    }

    private void addStatusRow(LinearLayout parent, String label, TextView value, boolean divider) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Theme.dip(this, 6f), 0, Theme.dip(this, 6f));
        row.addView(Ui.text(this, label, 12f, Theme.DIM, Gravity.START));
        row.addView(Ui.flex(this));
        row.addView(value);
        parent.addView(row);
        if (divider) {
            View line = new View(this);
            line.setBackgroundColor(Theme.LINE);
            parent.addView(line, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dip(this, 1f)));
        }
    }

    private void refreshStatusText() {
        if (reminderView == null || gateFooter == null) {
            return;
        }
        // 冷却/额度状态会变, 变了就切页面(比如休息结束, 该认字了)
        boolean blockedNow = PlayGate.blockReason(this) != null;
        if (blockedNow != showingBlocked) {
            handleStartFlow();
        } else if (!blockedNow && StudyWords.gatePending(this)
                && gateSection.getVisibility() != View.VISIBLE) {
            // 别处把认字页重新武装了(典型是待机唤醒: 服务先察觉到, 页面比它早起来一步),
            // 这里跟着切过去, 否则会停在"状态页"上不动
            Log.i(Config.TAG, "认字页重新武装, 跟着切过去");
            handleStartFlow();
        }
        // 家长在手机上换了字: 页面上跟着换
        if (!showingBlocked && gateSection != null
                && gateSection.getVisibility() == View.VISIBLE
                && StudyWords.gatePending(this)
                && !String.valueOf(gateWordView.getText()).equals(StudyWords.today(this))) {
            showGate();
        }

        long remaining = DailyUsage.remainingMs(this);
        String remainingText = remaining < 0
                ? "今天不限时"
                : "今天还可以看 " + Formats.duration(remaining);
        String headline = String.format(Locale.getDefault(), "%s %s",
                Prefs.childName(this), remainingText);
        reminderView.setText(headline);
        reminderView.setTextColor(remainingColor(remaining));

        if (gateRemainingText != null) {
            gateRemainingText.setText(remainingText);
        }
        gateFooter.setText(String.format(Locale.getDefault(),
                "认完这个字就能看 · 单次 %s",
                Formats.duration(Prefs.limitMinutes(this) * 60_000L)));

        // ── 状态页的指标卡 / 明细 ──
        long session = Prefs.limitMinutes(this) * 60_000L;
        long daily = DailyUsage.limitMinutes(this) * 60_000L;
        long used = DailyUsage.usedMs(this);
        if (metricSessionView != null) {
            metricSessionView.setText(Prefs.limitMinutes(this) <= 0
                    ? "不限" : Prefs.limitMinutes(this) + " 分钟");
        }
        if (metricDailyView != null) {
            metricDailyView.setText(DailyUsage.limitMinutes(this) <= 0
                    ? "不限" : DailyUsage.limitMinutes(this) + " 分钟");
        }
        if (metricUsedView != null) {
            metricUsedView.setText(clockText(used));
        }
        if (usageBarFill != null) {
            float ratio = daily <= 0 ? 0f : Math.min(1f, used / (float) daily);
            LinearLayout.LayoutParams fillParams =
                    (LinearLayout.LayoutParams) usageBarFill.getLayoutParams();
            fillParams.weight = Math.max(0.002f, ratio);
            usageBarFill.setLayoutParams(fillParams);
            LinearLayout barRow = (LinearLayout) usageBarFill.getParent();
            if (barRow != null && barRow.getChildCount() > 1) {
                View rest = barRow.getChildAt(1);
                LinearLayout.LayoutParams restParams =
                        (LinearLayout.LayoutParams) rest.getLayoutParams();
                restParams.weight = Math.max(0.002f, 1f - ratio);
                rest.setLayoutParams(restParams);
            }
        }

        if (statusToneText != null) {
            String tone;
            int color;
            int bg;
            int edge;
            if (remaining < 0) {
                tone = "不限时";
                color = Theme.TEXT_MINT;
                bg = 0x1A3FD06A;
                edge = 0x573FD06A;
            } else if (remaining <= 0) {
                tone = "用完了";
                color = Theme.TEXT_CORAL;
                bg = 0x1AFF8E86;
                edge = 0x57FF8E86;
            } else if (remaining <= RUNNING_OUT_MS) {
                tone = "快用完了";
                color = Theme.TEXT_LEMON;
                bg = 0x1AFFD166;
                edge = 0x57FFD166;
            } else {
                tone = "很充裕";
                color = Theme.TEXT_MINT;
                bg = 0x1A3FD06A;
                edge = 0x573FD06A;
            }
            statusToneText.setText(tone);
            statusToneText.setTextColor(color);
            statusToneChip.setBackground(Theme.card(bg, bg, edge,
                    Theme.dip(this, 30f), Theme.dip(this, 1f)));
        }

        PowerManager powerManager = getSystemService(PowerManager.class);
        boolean isInteractive = powerManager != null && powerManager.isInteractive();
        if (rowScreenView != null) {
            rowScreenView.setText(isInteractive ? "亮屏" : "待机");
            rowScreenView.setTextColor(isInteractive ? Theme.MINT : Theme.DIM);
        }
        if (rowWordView != null) {
            rowWordView.setText(StudyWords.today(this)
                    + (StudyWords.learnedToday(this) ? " · 已认完" : " · 还没认"));
            rowWordView.setTextColor(StudyWords.learnedToday(this) ? Theme.MINT : Theme.TEXT_SOFT);
        }
        if (rowStartupView != null) {
            rowStartupView.setText(StartupSource.describe(this));
            rowStartupView.setTextColor(StartupSource.tintColor(this));
        }
        if (rowQuietView != null) {
            rowQuietView.setText("上学 " + QuietHours.schoolText(this)
                    + " · 睡觉 " + QuietHours.nightText(this));
        }
        if (rowCooldownView != null) {
            int cooldown = Prefs.cooldownMinutes(this);
            rowCooldownView.setText(cooldown <= 0 ? "不限" : "每轮看完休息 " + cooldown + " 分钟");
        }
        if (rowVoiceView != null) {
            String voice = HanziVoice.statusText(this);
            boolean ok = "正常".equals(voice);
            rowVoiceView.setText(voice + " · 缓存 " + HanziVoice.cachedCount(this) + " 条");
            rowVoiceView.setTextColor(ok ? Theme.TEXT_SOFT : Theme.CORAL);
        }
    }

    /** 状态页"今日已用"用 mm:ss（超过一小时就 h:mm:ss），比"17分30秒"短 */
    private static String clockText(long millis) {
        long total = Math.max(0L, millis) / 1000L;
        long hours = total / 3600L;
        long minutes = (total % 3600L) / 60L;
        long seconds = total % 60L;
        if (hours > 0) {
            return String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds);
    }

    private static int remainingColor(long remainingMs) {
        if (remainingMs < 0) {
            return Theme.PLENTY;
        }
        if (remainingMs <= 0) {
            return Theme.EXHAUSTED;
        }
        return remainingMs <= RUNNING_OUT_MS ? Theme.RUNNING_OUT : Theme.PLENTY;
    }
}
