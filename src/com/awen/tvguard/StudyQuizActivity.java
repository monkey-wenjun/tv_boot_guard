package com.awen.tvguard;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * 认字闯关：认完、写完，再考三题，看看"到底认不认识"。
 *
 * 三道题各考一个方向，不重复：
 *   ① 听音选字（童声念这个字 → 在 4 个字里挑）
 *   ② 看字选拼音（大字 → 在 4 个拼音里挑，专考声调）
 *   ③ 看拼音选字（给拼音 → 在 4 个字里挑，反向认读）
 *
 * ①③ 的干扰项优先从"孩子已经认过的字"里挑（Prefs.learnedWords），
 * 历史不够时用最近这些天的轮换字补（StudyWords.recentWords），
 * 不拿一堆从没见过的字来凑数。
 *
 * 遥控器只用 左右 + OK：4 个选项横向排，选中高亮，OK 判定。
 * 3 题里**首次就答对 ≥ 2 题**才算过 → 回传 RESULT_OK 放行；否则换一批题重来。
 *
 * 版面: 2026-12 按 design/index.html 重做（顶栏 / 三步进度 / 大选项方块 / 通关星星）。
 */
public class StudyQuizActivity extends Activity {

    public static final String EXTRA_WORD = "word";

    private static final int TOTAL = 3;
    private static final int PASS = 2;
    /** 汉字答题方块的边长(设计稿 322px / 2) */
    private static final int OPTION_DP = 161;
    /** 拼音卡最宽做到多少 dp(再宽就不像一个选项了) */
    private static final int OPTION_WIDE_MAX_DP = 262;
    /** 干扰字池：常用字，够凑 4 选 1 */
    private static final String POOL =
            "一二三四五六七八九十百千万人口手足目耳鼻头心牙舌力毛皮日月水火山石田土天云风雨雪电"
                    + "上下左右前后里外中大小多少高长短远近早晚白黑红黄蓝绿灰紫猫狗鸟鱼虫马牛羊鸡鸭兔"
                    + "走跑跳飞看听说读写画玩吃喝睡起坐站拿放开去回答学习书笔纸门窗桌椅床衣帽鞋";

    private static final String[] PROMPT_LISTEN = {"听一听，哪个是它？", "再听一遍，哪个是它？"};
    private static final String PROMPT_PINYIN = "这个字怎么念？";
    private static final String SAY_PICK = "，选一选哪个是";
    private static final String SAY_PICK_AGAIN = "，再选一选哪个是";
    private static final String SAY_RIGHT = "答对啦，真棒！";
    private static final String SAY_WRONG = "再想想，别急。";
    private static final String SAY_PASS = "太厉害了，今天的电视解锁啦！";
    private static final String SAY_RETRY = "再来一次吧。";

    private String word;
    private HanziData data;
    private final Random random = new Random();

    private LinearLayout questRow;
    private TextView progressView;
    private TextView promptView;
    private TextView feedbackView;
    private LinearLayout optionsRow;
    private LinearLayout soundButton;
    private LinearLayout starsRow;
    private TextView starsView;

    private LinearLayout quizBody;
    private LinearLayout passSection;
    private TextView passStarsView;
    private TextView passTitleView;
    private TextView passSubView;
    private LinearLayout passNextChip;
    private TextView footerHint;

    private int index;
    private int stars;
    private boolean answered;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        word = getIntent().getStringExtra(EXTRA_WORD);
        if (word == null || word.isEmpty()) {
            word = "一";
        }
        data = HanziData.load(this, word);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Theme.NIGHT));
        setContentView(buildUi());
        startRound();
    }

    @Override
    protected void onDestroy() {
        HanziVoice.stopFor(this);   // 只收自己起的声音（同 HabitQuizActivity）
        super.onDestroy();
    }

    // ── 版面 ──────────────────────────────────────────────────────

    private View buildUi() {
        LinearLayout root = Ui.column(this);
        root.setBackground(Theme.screenBackground(this));
        int padH = Theme.dip(this, 48f);
        root.setPadding(padH, Theme.dip(this, 27f), padH, Theme.dip(this, 26f));

        LinearLayout bar = Ui.row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(Ui.brand(this, "认字闯关"));
        bar.addView(Ui.flex(this));
        LinearLayout progressChip = Ui.chip(this, "第 1 题 / 共 3 题", 2, 0);
        progressView = Ui.chipLabel(progressChip);
        bar.addView(progressChip);
        root.addView(bar);

        LinearLayout.LayoutParams journeyParams = Ui.matchWidth();
        journeyParams.topMargin = Theme.dip(this, 10f);
        root.addView(Ui.journey(this, 1), journeyParams);

        // 答题区（题面/星级/选项/反馈）—— 通关时整块换成 celebration
        quizBody = Ui.column(this);
        quizBody.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(quizBody, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        quizBody.addView(Ui.flex(this));

        // 题面 + 播放键
        questRow = Ui.row(this);
        questRow.setGravity(Gravity.CENTER);
        promptView = Ui.strong(this, "", 31f, Theme.TEXT, Gravity.CENTER);
        promptView.setLineSpacing(Theme.dip(this, 6f), 1f);
        questRow.addView(promptView);

        soundButton = buildSoundButton();
        LinearLayout.LayoutParams soundParams = new LinearLayout.LayoutParams(
                Theme.dip(this, 54f), Theme.dip(this, 54f));
        soundParams.leftMargin = Theme.dip(this, 16f);
        questRow.addView(soundButton, soundParams);
        quizBody.addView(questRow);

        // 星级
        starsRow = Ui.row(this);
        starsRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams starsParams = Ui.wrap();
        starsParams.topMargin = Theme.dip(this, 10f);
        quizBody.addView(starsRow, starsParams);

        starsView = Ui.strong(this, "☆☆☆", 20f, Theme.LEMON, Gravity.CENTER);
        starsView.setLetterSpacing(0.12f);
        starsRow.addView(starsView);

        TextView starsHint = Ui.text(this, "答对两题就通关", 11f, Theme.DIM, Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams starsHintParams = Ui.wrap();
        starsHintParams.leftMargin = Theme.dip(this, 10f);
        starsRow.addView(starsHint, starsHintParams);

        optionsRow = Ui.row(this);
        optionsRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams optionsParams = Ui.wrap();
        optionsParams.topMargin = Theme.dip(this, 16f);
        quizBody.addView(optionsRow, optionsParams);

        feedbackView = Ui.strong(this, "", 17f, Theme.TEXT_MINT, Gravity.CENTER);
        feedbackView.setPadding(0, Theme.dip(this, 14f), 0, 0);
        quizBody.addView(feedbackView);
        quizBody.addView(Ui.flex(this));

        root.addView(buildPassSection());

        footerHint = Ui.text(this, "左右移动，按 OK 选这个字", 12f, Theme.DIM, Gravity.CENTER);
        root.addView(footerHint);
        return root;
    }

    /** 通关 / 重来：整块居中，只有星星、一句话、倒计时 */
    private View buildPassSection() {
        passSection = Ui.column(this);
        passSection.setGravity(Gravity.CENTER);
        passSection.setVisibility(View.GONE);
        passSection.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        passStarsView = Ui.strong(this, "★★★", 44f, Theme.LEMON, Gravity.CENTER);
        passStarsView.setLetterSpacing(0.10f);
        passSection.addView(passStarsView);

        passTitleView = Ui.strong(this, "", 44f, Theme.TEXT, Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = Ui.wrap();
        titleParams.topMargin = Theme.dip(this, 10f);
        passSection.addView(passTitleView, titleParams);

        passSubView = Ui.text(this, "", 17f, Theme.TEXT_MINT, Gravity.CENTER);
        LinearLayout.LayoutParams subParams = Ui.wrap();
        subParams.topMargin = Theme.dip(this, 6f);
        passSection.addView(passSubView, subParams);

        passNextChip = Ui.chip(this, "3 秒后开始播放，先坐好哦", 1, GlyphView.CLOCK);
        LinearLayout.LayoutParams nextParams = Ui.wrap();
        nextParams.topMargin = Theme.dip(this, 16f);
        passSection.addView(passNextChip, nextParams);
        return passSection;
    }

    /** 圆形的「再听一遍」：没有数字键的遥控器也能按 OK 重放 */
    private LinearLayout buildSoundButton() {
        LinearLayout button = Ui.row(this);
        button.setGravity(Gravity.CENTER);
        button.setFocusable(true);
        button.setClickable(true);

        float radius = Theme.dip(this, 27f);
        Drawable idle = Theme.card(0x1F7FD1FF, 0x0F7FD1FF, 0x737FD1FF, radius,
                Theme.dip(this, 1.5f));
        Drawable hot = Theme.card(0x3D7FD1FF, 0x267FD1FF, Theme.LEMON, radius,
                Theme.dip(this, 2.5f));
        Ui.attachFocus(button, idle, hot, true);

        button.addView(new GlyphView(this, GlyphView.SPEAKER, Theme.TEXT_SKY),
                new LinearLayout.LayoutParams(Theme.dip(this, 24f), Theme.dip(this, 24f)));
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                speakCurrentPrompt();
            }
        });
        return button;
    }

    private void speakCurrentPrompt() {
        if (index == 1 && data != null && !data.pinyin.isEmpty()) {
            speak("小朋友，" + PROMPT_PINYIN);
        } else {
            speak("小朋友" + (index == 0 ? SAY_PICK : SAY_PICK_AGAIN) + word + "字");
        }
    }

    // ── 出题 ──────────────────────────────────────────────────────

    private void startRound() {
        index = 0;
        stars = 0;
        showQuestion();
    }

    private void showQuestion() {
        answered = false;
        feedbackView.setText("");
        progressView.setText("第 " + (index + 1) + " 题 / 共 " + TOTAL + " 题");
        starsView.setText(starText());
        optionsRow.removeAllViews();
        soundButton.setVisibility(View.VISIBLE);

        List<String> options;
        String correct;
        if (index == 2 && data != null && !data.pinyin.isEmpty()) {
            // ③ 看拼音选字：给拼音挑汉字，和①的"听音选字"不是同一个方向，
            // 不再是"同一道题听两遍"（机主 2026-12-10 反馈）
            promptView.setText("「" + data.pinyin + "」是哪个字？");
            speak("看拼音，选出正确的字");
            correct = word;
            options = charOptions(word);
        } else if (index == 1 && data != null && !data.pinyin.isEmpty()) {
            // ② 看字选拼音：干扰项是同一个音节的其它声调
            promptView.setText("「" + word + "」　" + PROMPT_PINYIN);
            speak(who() + "，" + PROMPT_PINYIN);
            correct = data.pinyin;
            options = new ArrayList<>(toneVariants(correct));
            while (options.size() < 4) {
                options.add(correct);
            }
        } else {
            // ① ③ 听音选字：童声念这个字，在 4 个字里挑
            promptView.setText(PROMPT_LISTEN[index == 0 ? 0 : 1]);
            // 题面念出来（含孩子的名字）：听"千"→ 在 4 个字里挑出"千"
            speak(who() + (index == 0 ? SAY_PICK : SAY_PICK_AGAIN) + word + "字");
            correct = word;
            options = charOptions(word);
        }
        Collections.shuffle(options, random);
        for (final String option : options) {
            optionsRow.addView(optionButton(option, option.equals(correct)));
        }
        // 先让第一个选项拿到焦点，遥控器一按左右就能换
        if (optionsRow.getChildCount() > 0) {
            final View first = optionsRow.getChildAt(0);
            optionsRow.post(new Runnable() {
                @Override
                public void run() {
                    first.requestFocus();
                }
            });
        }
    }

    /**
     * 汉字选项：正确答案 + 3 个"已经认过的字"当干扰项。
     * 历史不够（刚开始用）才退回常用字池，不让孩子第一次就面对一堆没见过的字。
     */
    private List<String> charOptions(String correct) {
        List<String> out = new ArrayList<>();
        out.add(correct);
        List<String> pool = new ArrayList<>();
        for (String part : Prefs.learnedWords(this).split("\\s+")) {
            if (part.isEmpty()) {
                continue;
            }
            String c = part.substring(0, 1);
            if (!c.equals(correct) && !pool.contains(c)) {
                pool.add(c);
            }
        }
        // 本地历史不够（刚升级/刚开始用）就拿最近这些天认过的字补上
        if (pool.size() < 3) {
            for (String c : StudyWords.recentWords(this, 30)) {
                if (!c.equals(correct) && !pool.contains(c)) {
                    pool.add(c);
                }
            }
        }
        Collections.shuffle(pool, random);
        for (String c : pool) {
            if (out.size() >= 4) {
                break;
            }
            out.add(c);
        }
        while (out.size() < 4) {
            char c = POOL.charAt(random.nextInt(POOL.length()));
            String value = String.valueOf(c);
            if (!out.contains(value)) {
                out.add(value);
            }
        }
        return out;
    }

    /**
     * 拼音卡的宽度: 4 张卡加间距不能超出内容区, 所以把屏幕横向的空闲按四份算,
     * 上限 {@link #OPTION_WIDE_MAX_DP} dp; 屏太窄(手机预览)就退回方块宽度。
     */
    private int optionCardWidth(int squarePx) {
        int contentPx = getResources().getDisplayMetrics().widthPixels
                - 2 * Theme.dip(this, 48f) - 4 * 2 * Theme.dip(this, 8f);
        int per = contentPx / 4;
        return Math.max(squarePx, Math.min(Theme.dip(this, OPTION_WIDE_MAX_DP), per));
    }

    private Button optionButton(final String label, final boolean correct) {
        final Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(Theme.TEXT);
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(Theme.dip(this, 8f), Theme.dip(this, 8f),
                Theme.dip(this, 8f), Theme.dip(this, 8f));

        // 「看字选拼音」那一题的选项是 xióng / shěn 这种拼音: 原来只要超过两个字符
        // 就一律 17sp, 在方块里小得像注脚, 三米外根本看不清(机主 2026-12-19 反馈
        // "拼音的答题卡字体太小")。现在拼音卡改成横卡 + 字号按卡片实宽算;
        // 单个汉字仍是 161dp 大方块、101sp。
        final boolean wide = label.length() > 1;
        int side = Theme.dip(this, OPTION_DP);
        int width = wide ? optionCardWidth(side) : side;
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, side);
        params.leftMargin = Theme.dip(this, 8f);
        params.rightMargin = Theme.dip(this, 8f);
        button.setLayoutParams(params);

        int innerW = width - 2 * Theme.dip(this, 8f) - Theme.dip(this, 6f);
        int innerH = side - 2 * Theme.dip(this, 8f) - Theme.dip(this, 6f);
        Ui.fitText(this, button, label, wide ? 78f : 101f, innerW, innerH, wide ? 44f : 64f);

        final float radius = Theme.dip(this, 17f);
        final Drawable idle = Theme.card(Theme.CARD_TOP, Theme.CARD_BOTTOM, Theme.CARD_EDGE,
                radius, Theme.dip(this, 1.5f));
        GradientDrawable hot = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF9ADCFF, Theme.SKY});
        hot.setCornerRadius(radius);
        hot.setStroke(Theme.dip(this, 3f), Theme.LEMON);
        final Drawable focus = hot;

        button.setBackground(idle);
        // 遥控器焦点反馈：选中时整块变亮色软糖 + 前面加 ▶（自定义背景会把 focus 效果盖掉，
        // 所以自己画；不这么做孩子根本看不出选到哪了）
        button.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean focused) {
                if (button.getTag() != null) {
                    return;   // 已经判过对错（绿/红）的按钮不再改外观
                }
                button.setBackground(focused ? focus : idle);
                button.setTextColor(focused ? Theme.INK : Theme.TEXT);
                // 大字方块里加 ▶ 会把字挤没：焦点靠整块变亮来提示
                button.setText(label);
                button.animate().scaleX(focused ? 1.04f : 1f)
                        .scaleY(focused ? 1.04f : 1f).setDuration(140L).start();
            }
        });
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (answered) {
                    return;
                }
                if (correct) {
                    answered = true;
                    stars++;
                    button.setTag("marked");
                    button.setBackground(Ui.judgedCard(StudyQuizActivity.this, Theme.MINT, 17f));
                    button.setTextColor(Theme.INK);
                    button.setText(label);
                    feedbackView.setTextColor(Theme.MINT);
                    feedbackView.setText("答对啦 ★");
                    starsView.setText(starText());
                    speak(SAY_RIGHT);
                    optionsRow.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            next();
                        }
                    }, 1800);
                } else {
                    // 答错不判死：标红、给提示，可以继续选（这颗星就拿不到了）
                    button.setTag("marked");
                    button.setBackground(Ui.judgedCard(StudyQuizActivity.this, Theme.CORAL, 17f));
                    button.setTextColor(Theme.INK);
                    button.setText(label);
                    button.animate().translationX(Theme.dip(StudyQuizActivity.this, 5f))
                            .setDuration(60L)
                            .withEndAction(new Runnable() {
                                @Override
                                public void run() {
                                    button.animate().translationX(0f).setDuration(120L).start();
                                }
                            }).start();
                    feedbackView.setTextColor(Theme.TEXT_CORAL);
                    feedbackView.setText("再想想～不着急，慢慢选");
                    speak(SAY_WRONG);
                }
            }
        });
        return button;
    }

    private void next() {
        index++;
        if (index >= TOTAL) {
            finishRound();
        } else {
            showQuestion();
        }
    }

    private void finishRound() {
        progressView.setText("闯关结束");
        optionsRow.removeAllViews();
        quizBody.setVisibility(View.GONE);
        footerHint.setVisibility(View.GONE);
        passSection.setVisibility(View.VISIBLE);
        passStarsView.setText(stars >= PASS ? "★★★" : starText());
        passStarsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 44f));
        starsView.setText(starText());

        if (stars >= PASS) {
            passTitleView.setText("太厉害了！");
            passSubView.setText("今天的电视额度，解锁啦");
            passNextChip.setVisibility(View.VISIBLE);
            speak(SAY_PASS);
            setResult(RESULT_OK, new Intent().putExtra("stars", stars));
            passSection.postDelayed(new Runnable() {
                @Override
                public void run() {
                    finish();
                }
            }, 2500);
        } else {
            passStarsView.setText(starText());
            passTitleView.setText("差一点点");
            passSubView.setText("换一批题再来一次");
            passNextChip.setVisibility(View.GONE);
            speak(SAY_RETRY);
            passSection.postDelayed(new Runnable() {
                @Override
                public void run() {
                    quizBody.setVisibility(View.VISIBLE);
                    footerHint.setVisibility(View.VISIBLE);
                    passSection.setVisibility(View.GONE);
                    progressView.setText("第 1 题 / 共 " + TOTAL + " 题");
                    startRound();
                }
            }, 2500);
        }
    }

    // ── 小工具 ────────────────────────────────────────────────────

    /** 闯关页不再喊名字（开始那句引导已经喊过），统一叫"小朋友" */
    private static String who() {
        return "小朋友";
    }

    private String starText() {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < TOTAL; i++) {
            builder.append(i < stars ? "★" : "☆");
        }
        return builder.toString();
    }

    /** 把正确拼音的声调换成其它三个声调（qiān → qián/qiǎn/qiàn） */
    private List<String> toneVariants(String pinyin) {
        final String[] groups = {"āáǎàa", "ēéěèe", "īíǐìi", "ōóǒòo", "ūúǔùu", "ǖǘǚǜü"};
        List<String> out = new ArrayList<>();
        for (String group : groups) {
            for (int i = 0; i < group.length(); i++) {
                if (pinyin.indexOf(group.charAt(i)) >= 0) {
                    for (int j = 0; j < group.length(); j++) {
                        String variant = pinyin.replace(group.charAt(i), group.charAt(j));
                        if (!variant.equals(pinyin) && !out.contains(variant)) {
                            out.add(variant);
                        }
                    }
                    break;
                }
            }
        }
        Collections.shuffle(out, random);
        List<String> picked = new ArrayList<>();
        for (String variant : out) {
            if (picked.size() >= 3) {
                break;
            }
            picked.add(variant);
        }
        return picked;
    }

    /** 题目和反馈都用童声（走服务端缓存，同一句只合成一次） */
    private void speak(final String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Log.i(Config.TAG, "闯关语音: " + text);
        new Thread(new Runnable() {
            @Override
            public void run() {
                HanziVoice.play(StudyQuizActivity.this, text, null);
            }
        }, "quiz-voice").start();
    }
}
