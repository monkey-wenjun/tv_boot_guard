package com.awen.tvguard;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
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
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * 电视上的页面, 两种形态:
 *
 * 1. **认字页**(首选): 每天一个字, 认会了、也会写了, 孩子自己按一下遥控器上的
 *    "我学会啦" 才给看哔哩哔哩。字表见 {@link StudyWords}。认字期间不算看电视时长。
 * 2. **状态页**: 时间还剩多少、今天用的额度等, 只能看不能改 —— 改时间只能由家长
 *    手机上的 App(com.awen.tvguard.remote)通过局域网接口改。
 *
 * 这个界面同时是"唤醒首屏": ROM 从待机唤醒时按 system 设置
 * settings_startup_source_custom_pkg_key 拉起的就是它。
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
    /** 称呼：孩子的名字 + 小朋友（Config.WATCHER_NAME），没配名字就只有"小朋友" */
    private static String who() {
        String name = Config.WATCHER_NAME == null ? "" : Config.WATCHER_NAME.trim();
        return name.isEmpty() ? "小朋友" : name + "小朋友";
    }

    /** 最后一句固定鼓励（全文一样，服务端只合成一次，之后永远本地缓存） */
    private static String encourage() {
        // 名字只在开头那句引导里喊一次，后面都叫"小朋友"
        return "小朋友，你认识这个字了吗？试着自己写一写，认一认才能解锁今天的电视额度哦";
    }
    /** 笔顺动画 */
    private StrokeOrderView gateStrokeView;
    private Button speakButton;
    /** 读音。电视上不一定有中文语音包, 没有就把按钮标出来 */
    private TextToSpeech tts;
    private boolean ttsReady;
    private boolean ttsChinese;
    private TextView gateHintView;
    private TextView gateFooter;
    private TextView reminderView;
    private TextView limitsView;
    private TextView detailView;
    private Button learnedButton;
    /** 这次界面是 ROM 在待机唤醒时拉起来的(那一刻网络必然还没恢复) */
    private boolean launchedByResume;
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
        // ROM 每次从待机恢复都会先 reset 网卡, 所以"界面一起来就没网"基本就是
        // 被唤醒拉起来的。这时要等网络真正连通再拉哔哩哔哩, 否则它会卡在错误页。
        launchedByResume = !NetStatus.isOnline(this);
        setContentView(buildContentView());
        GuardService.start(this);
        BootJobScheduler.ensureAll(this);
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
                // 家长入口: 死死按住确定键 5 秒 -> 放行去 VIDAA 桌面。
                // 看护现在是默认 HOME, 没有这个口子家长也没法回到系统桌面。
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

    /** 家长入口: 显式拉起 VIDAA 桌面(不是 CATEGORY_HOME 让系统选, 否则又回到看护页)。 */
    private void openVidaaDesktop() {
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
     * 开机、待机唤醒这两条真·进入由 BootStartup / GuardService 显式武装, 不靠这里。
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
        // 待机唤醒由 ROM 按"唤醒首屏"设置拉起; 冷启动是 BootStartup 带
        // boot_launch 拉起 —— 两种场景都要等网络就绪后去开哔哩哔哩,
        // 否则画面停在只读的状态页上, 孩子没有任何能按的东西
        boolean bootLaunch = getIntent().getBooleanExtra(BootStartup.EXTRA_BOOT_LAUNCH, false);
        if (launchedByResume || bootLaunch) {
            Log.i(Config.TAG, "看护被拉起(" + NetStatus.describe(this)
                    + (bootLaunch ? ", 冷启动" : "") + "), 等网络就绪后拉起哔哩哔哩");
            BilibiliLauncher.launchDelayed(this);
        }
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
        gateTitleView.setText("今天要认的字");
        gateHintView.setText(StudyWords.learnedToday(this)
                ? "今天已经认过啦，再读一遍就能看"
                : "先认一认, 再写一写");
        gateHintView.setVisibility(View.VISIBLE);
        gateWordView.setText(word);
        // 两个字的话字号小一点, 免得顶出屏幕
        gateWordView.setTextSize(Theme.sp(this, word.length() > 1 ? 66f : 88f));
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
            gateStrokeNamesView.setText("");
            gateStrokeView.setVisibility(View.GONE);
            if (speakButton != null) {
                speakButton.setVisibility(View.GONE);
            }
            return;
        }
        gateStrokeView.setVisibility(View.VISIBLE);
        gatePinyinView.setText(data.pinyin + "　" + HanziData.toneName(data.tone));
        StringBuilder names = new StringBuilder();
        names.append("共 ").append(data.strokeCount()).append(" 画：");
        StringBuilder spoken = new StringBuilder();
        for (int i = 0; i < data.strokeNames.length; i++) {
            if (i > 0) {
                names.append(' ');
                spoken.append('，');   // 用逗号：TTS 会在每个笔画后停一下，小孩跟得上
            }
            names.append(data.strokeNames[i]);
            spoken.append(data.strokeNames[i]);
        }
        gateStrokeNamesView.setText(names.toString());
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
                        gateSentenceView.setText(spannable);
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
                speakButton.setEnabled(true);
                speakButton.setText("🔊 听读音");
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
        if (waitRemaining > 0 || broadcastPlaying) {
            learnedButton.setEnabled(false);
            learnedButton.setFocusable(false);
            learnedButton.setText(waitRemaining > 0
                    ? "我学会啦（还要等 " + waitRemaining + " 秒）"
                    : "我学会啦（等笔画念完）");
            // 等待中: 灰板 + 亮字(以前是灰字蓝底, 看不清)
            learnedButton.setBackground(candyButton(Theme.CARD, Theme.CARD_EDGE, Theme.NIGHT));
            learnedButton.setTextColor(Theme.TEXT);
            learnedButton.setTypeface(null, Typeface.NORMAL);
        } else {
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

    /** 软糖按钮底: 圆角和下沿厚度都跟着版面缩放, 不再写死 28f 像素 */
    private Drawable candyButton(int fromColor, int toColor, int edgeColor) {
        return Theme.candy(fromColor, toColor, edgeColor, Theme.px(this, 28), Theme.px(this, 6));
    }

    /** 今天额度用完 / 还在休息间隔里: 用同一个版面显示原因 */
    private void showBlocked(String text) {
        if (gateSection == null) {
            return;
        }
        gateTitleView.setText("现在还不能看");
        gateHintView.setVisibility(View.GONE);
        learnedButton.setVisibility(View.GONE);
        gateWordView.setTextSize(text.length() > 16 ? Theme.sp(this, 44f) : Theme.sp(this, 56f));
        gateWordView.setText(text);
        gateSection.setVisibility(View.VISIBLE);
        statusSection.setVisibility(View.GONE);
        showingBlocked = true;
        abortBroadcast();     // 提示页上不许还念着上一个字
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
        BilibiliLauncher.launchDelayed(this);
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
            NoticeActivity.show(this, "电视看护\n\n这是一条测试提示",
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
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Theme.px(this, 80), Theme.px(this, 48),
                Theme.px(this, 80), Theme.px(this, 48));
        root.setBackgroundColor(Theme.NIGHT);

        root.addView(buildGateSection());
        root.addView(buildStatusSection());
        // 默认都藏起来, 由 handleStartFlow() 决定显示哪个
        gateSection.setVisibility(View.GONE);
        statusSection.setVisibility(View.GONE);
        return root;
    }

    /** 认字页: 左边笔顺动画, 右边大字 + 拼音/声调 + 笔画名, 下面一个按钮 */
    private View buildGateSection() {
        gateSection = new LinearLayout(this);
        gateSection.setOrientation(LinearLayout.VERTICAL);
        gateSection.setGravity(Gravity.CENTER_HORIZONTAL);
        gateSection.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        gateTitleView = buildText("今天要认的字", Theme.sp(this, 26f), Theme.SKY, Gravity.CENTER);
        gateSection.addView(gateTitleView);

        // 一行: [笔顺动画] [大字 / 拼音 / 笔画名 / 听读音]
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = Theme.px(this, 20);
        row.setLayoutParams(rowParams);

        gateStrokeView = new StrokeOrderView(this);
        int panel = Theme.px(this, 170);
        gateStrokeView.setLayoutParams(new LinearLayout.LayoutParams(panel, panel));
        // 每开始写一笔就念一下笔名（横/撇/竖…）—— 音频走服务端 TTS，
        // 按"名字"缓存，二十来个笔名只合成一次，以后都是本地文件复用
        gateStrokeView.setListener(new StrokeOrderView.Listener() {
            @Override
            public void onStrokeStart(int index, String name) {
                speakStrokeName(name);
            }

            @Override
            public void onFinished() {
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
        row.addView(gateStrokeView);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setPadding(Theme.px(this, 40), 0, 0, 0);
        // 右列给固定宽度：父行是 WRAP_CONTENT，weight 在这种父容器里分不到宽度，
        // 结果拼音/笔画名被挤成两行；固定 640dp 才稳
        row.addView(column, new LinearLayout.LayoutParams(
                Theme.px(this, 640), ViewGroup.LayoutParams.WRAP_CONTENT));

        gateWordView = buildText("", Theme.sp(this, 84f), Theme.TEXT, Gravity.CENTER);
        // 让字按字体自然比例渲染：去掉额外行距、限定单行，别被布局压扁
        gateWordView.setIncludeFontPadding(false);
        gateWordView.setSingleLine(true);
        column.addView(gateWordView);

        gatePinyinView = buildText("", Theme.sp(this, 24f), Theme.SKY, Gravity.CENTER);
        gatePinyinView.setPadding(0, Theme.px(this, 8), 0, Theme.px(this, 8));
        column.addView(gatePinyinView);

        gateStrokeNamesView = buildText("", Theme.sp(this, 18f), Theme.TEXT_SOFT, Gravity.CENTER);
        column.addView(gateStrokeNamesView);

        gateSentenceView = buildText("", Theme.sp(this, 22f), Theme.LEMON, Gravity.CENTER);
        gateSentenceView.setPadding(0, Theme.px(this, 10), 0, 0);

        speakButton = new Button(this);
        speakButton.setText("🔊 听读音");
        speakButton.setTextSize(Theme.sp(this, 18f));
        speakButton.setTextColor(Theme.TEXT);
        speakButton.setBackground(candyButton(Theme.CARD, Theme.CARD_EDGE, Theme.NIGHT));
        speakButton.setAllCaps(false);
        speakButton.setFocusable(true);
        speakButton.setEnabled(true);   // 读音走服务端，不依赖系统语音包
        speakButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                speakWord();
            }
        });
        LinearLayout.LayoutParams speakParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        speakParams.topMargin = Theme.px(this, 8);
        speakButton.setLayoutParams(speakParams);
        column.addView(speakButton);

        // 笔顺 + 大字这块包进一块大圆角卡片, 底下垫 NIGHT 让卡片在深色页面上有厚度
        LinearLayout gateCard = new LinearLayout(this);
        gateCard.setOrientation(LinearLayout.VERTICAL);
        gateCard.setGravity(Gravity.CENTER_HORIZONTAL);
        gateCard.setBackground(Theme.card(Theme.CARD, Theme.NIGHT, Theme.CARD_EDGE,
                Theme.px(this, 40), Theme.px(this, 2)));
        gateCard.setPadding(Theme.px(this, 32), Theme.px(this, 24),
                Theme.px(this, 32), Theme.px(this, 24));
        gateCard.addView(row);
        gateSection.addView(gateCard);

        // 例句单独占一整行（不塞在右边那一列里，否则长句子会被截断）
        gateSection.addView(gateSentenceView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        gateHintView = buildText("先认一认, 再写一写", Theme.sp(this, 20f), Theme.TEXT_SOFT, Gravity.CENTER);
        gateHintView.setPadding(0, Theme.px(this, 10), 0, 0);
        gateSection.addView(gateHintView);

        learnedButton = new Button(this);
        learnedButton.setText("我学会啦，去闯关");
        learnedButton.setTextSize(Theme.sp(this, 28f));
        learnedButton.setTextColor(Theme.TEXT);
        learnedButton.setBackground(candyButton(Theme.MINT_DEEP, Theme.MINT, Theme.CARD_EDGE));
        learnedButton.setAllCaps(false);
        learnedButton.setFocusable(true);
        learnedButton.setPadding(Theme.px(this, 48), Theme.px(this, 24),
                Theme.px(this, 48), Theme.px(this, 24));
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
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonParams.topMargin = Theme.px(this, 14);
        // 按钮 + 指读那只站成一排: 吉祥物的图底和页面同为 NIGHT, 贴上去不会露出方框
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        actions.setLayoutParams(buttonParams);
        actions.addView(learnedButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        actions.addView(Mascot.newView(this, Mascot.READ, Theme.px(this, 150)));
        gateSection.addView(actions);

        gateFooter = buildText("", Theme.sp(this, 22f), Theme.DIM, Gravity.CENTER);
        gateFooter.setPadding(0, Theme.px(this, 12), 0, 0);
        gateSection.addView(gateFooter);
        return gateSection;
    }

    /** 状态页(只读) */
    private View buildStatusSection() {
        statusSection = new LinearLayout(this);
        statusSection.setOrientation(LinearLayout.VERTICAL);
        statusSection.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        statusSection.addView(buildText("电视看护", Theme.sp(this, 22f), Theme.SKY, Gravity.START));

        reminderView = buildText("", Theme.sp(this, 46f), Theme.TEXT, Gravity.START);
        statusSection.addView(reminderView);

        limitsView = buildText("", Theme.sp(this, 24f), Theme.TEXT_SOFT, Gravity.START);
        statusSection.addView(limitsView);

        detailView = buildText("", Theme.sp(this, 20f), Theme.DIM, Gravity.START);
        statusSection.addView(detailView);

        statusSection.addView(buildText("", Theme.sp(this, 12f), Theme.DIM, Gravity.START));
        statusSection.addView(buildText("时间只能由家长手机上的「电视看护」修改", Theme.sp(this, 20f), Theme.DIM,
                Gravity.START));

        // 探头那只趴在右下角: 图底和页面同为 NIGHT, 直接贴不露方框
        LinearLayout statusMascot = new LinearLayout(this);
        statusMascot.setOrientation(LinearLayout.HORIZONTAL);
        statusMascot.setGravity(Gravity.END | Gravity.BOTTOM);
        statusMascot.addView(Mascot.newView(this, Mascot.PEAK, Theme.px(this, 130)));
        statusSection.addView(statusMascot, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return statusSection;
    }

    private TextView buildText(String text, float sizeSp, int color, int gravity) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setGravity(gravity);
        view.setPadding(0, Theme.px(this, 10), 0, Theme.px(this, 10));
        // 只读: 不给焦点, 遥控器怎么按都动不了
        view.setFocusable(false);
        view.setClickable(false);
        return view;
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
                Config.WATCHER_NAME, remainingText);
        reminderView.setText(headline);
        reminderView.setTextColor(remainingColor(remaining));
        gateFooter.setText(String.format(Locale.getDefault(),
                "认完这个字就能看 · %s · 单次 %s",
                remainingText, Formats.duration(Prefs.limitMinutes(this) * 60_000L)));

        limitsView.setText(String.format(Locale.getDefault(),
                "单次 %s · 每日 %s · 今日已用 %s",
                Formats.duration(Prefs.limitMinutes(this) * 60_000L),
                DailyUsage.limitText(this),
                Formats.duration(DailyUsage.usedMs(this))));

        PowerManager powerManager = getSystemService(PowerManager.class);
        boolean isInteractive = powerManager != null && powerManager.isInteractive();
        String state = launchedByResume ? "正在等待网络并启动哔哩哔哩…" : Prefs.status(this);
        detailView.setText(String.format(Locale.getDefault(),
                "屏幕: %s\n状态: %s\n今天的字: %s（认完: %s）\n唤醒启动项: %s（每天 0 点自动重置）",
                isInteractive ? "亮屏" : "待机",
                state,
                StudyWords.today(this),
                StudyWords.learnedToday(this) ? "是" : "还没有",
                StartupSource.isUs(this) ? "电视看护 ✓" : "不是看护"));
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
