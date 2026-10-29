package com.awen.tvguard;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.Drawable;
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
 * 两道维度来回换：
 *   ① 听音选字（童声念这个字 → 在 4 个字里挑）
 *   ② 看字选拼音（大字 → 在 4 个拼音里挑，专考声调）
 *   ③ 再听音选字（换一批干扰字，防"看着像就蒙"）
 *
 * 遥控器只用 左右 + OK：4 个选项横向排，选中高亮，OK 判定。
 * 3 题里**首次就答对 ≥ 2 题**才算过 → 回传 RESULT_OK 放行；否则换一批题重来。
 */
public class StudyQuizActivity extends Activity {

    public static final String EXTRA_WORD = "word";

    private static final int TOTAL = 3;
    private static final int PASS = 2;
    /** 干扰字池：常用字，够凑 4 选 1 */
    private static final String POOL =
            "一二三四五六七八九十百千万人口手足目耳鼻头心牙舌力毛皮日月水火山石田土天云风雨雪电"
                    + "上下左右前后里外中大小多少高长短远近早晚白黑红黄蓝绿灰紫猫狗鸟鱼虫马牛羊鸡鸭兔"
                    + "走跑跳飞看听说读写画玩吃喝睡起坐站拿放开去回答学习书笔纸门窗桌椅床衣帽鞋";

    /** 选项卡片圆角 / 描边的版面基准数（实际像素走 Theme.px，小屏不至于变成药丸） */
    private static final float CARD_RADIUS = 28f;
    /** 顶部欢呼吉祥物的高（版面基准数） */
    private static final float CHEER_TOP_HEIGHT = 100f;
    /** 通关那一刻的大欢呼 */
    private static final float CHEER_RESULT_HEIGHT = 160f;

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

    private TextView progressView;
    private TextView promptView;
    private TextView feedbackView;
    private LinearLayout optionsRow;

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

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(Theme.NIGHT);
        root.setPadding(Theme.px(this, 80), Theme.px(this, 70), Theme.px(this, 80), Theme.px(this, 60));

        // 欢呼吉祥物常驻版面顶部（PNG 缺失时它自己 GONE + height=0，下面不会多出空洞）
        root.addView(Mascot.newView(this, Mascot.CHEER, Theme.px(this, CHEER_TOP_HEIGHT)));

        root.addView(text("认字闯关", 28, Theme.SKY, Gravity.CENTER));
        // 进度 + ★☆ 计分行：星星是"得了几颗星"的信息，只能留文本，颜色统一柠檬黄
        progressView = text("", 26, Theme.LEMON, Gravity.CENTER);
        progressView.setPadding(0, Theme.px(this, 30), 0, Theme.px(this, 20));
        root.addView(progressView);
        promptView = text("", 40, Theme.TEXT, Gravity.CENTER);
        promptView.setPadding(0, Theme.px(this, 20), 0, Theme.px(this, 40));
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

    // ── 出题 ──────────────────────────────────────────────────────────

    private void startRound() {
        index = 0;
        stars = 0;
        showQuestion();
    }

    private void showQuestion() {
        answered = false;
        feedbackView.setText("");
        progressView.setText("第 " + (index + 1) + " 题 / 共 " + TOTAL + " 题　" + starText());
        optionsRow.removeAllViews();

        List<String> options;
        String correct;
        if (index == 1 && data != null && !data.pinyin.isEmpty()) {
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
            options = new ArrayList<>();
            options.add(word);
            while (options.size() < 4) {
                char c = POOL.charAt(random.nextInt(POOL.length()));
                if (!options.contains(String.valueOf(c))) {
                    options.add(String.valueOf(c));
                }
            }
        }
        Collections.shuffle(options, random);
        for (final String option : options) {
            optionsRow.addView(optionButton(option, option.equals(correct)));
        }
        // 先让第一个选项拿到焦点，遥控器一按左右就能换
        if (optionsRow.getChildCount() > 0) {
            optionsRow.getChildAt(0).requestFocus();
        }
    }

    private Button optionButton(final String label, final boolean correct) {
        final Button button = new Button(this);
        button.setText(label);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, label.length() > 2 ? 34 : 68));
        button.setMinWidth(Theme.px(this, 300));
        button.setAllCaps(false);
        button.setTextColor(Theme.TEXT);
        button.setBackground(optionCard(false));
        button.setFocusable(true);
        button.setPadding(Theme.px(this, 40), Theme.px(this, 20), Theme.px(this, 40), Theme.px(this, 20));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = Theme.px(this, 44);
        params.rightMargin = Theme.px(this, 44);
        button.setLayoutParams(params);
        // 遥控器焦点反馈：选中时整块变亮色软糖 + 前面加 ▶（自定义背景会把 focus 效果盖掉，
        // 所以自己画；不这么做孩子根本看不出选到哪了）
        button.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View view, boolean focused) {
                if (button.getTag() != null) {
                    return;   // 已经判过对错（绿/红）的按钮不再改外观
                }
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
                if (answered) {
                    return;
                }
                if (correct) {
                    answered = true;
                    stars++;
                    button.setTag("marked");
                    button.setBackground(judgedCard(Theme.MINT));
                    button.setTextColor(Theme.NIGHT);
                    feedbackView.setTextColor(Theme.MINT);
                    feedbackView.setText("答对啦 ★");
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
                    button.setBackground(judgedCard(Theme.CORAL));
                    button.setTextColor(Theme.NIGHT);
                    feedbackView.setTextColor(Theme.CORAL);
                    feedbackView.setText("再想想～");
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
        progressView.setText("闯关结束　" + starText());
        if (stars >= PASS) {
            feedbackView.setTextColor(Theme.MINT);
            feedbackView.setText("通过啦！去看电视吧");
            speak(SAY_PASS);
            optionsRow.removeAllViews();
            // 选项已经清空，把欢呼吉祥物摆在这个位置；没有 PNG 时它是 GONE，
            // 这一行就跟原来一样留空，不会多出半个空洞
            optionsRow.addView(Mascot.newView(this, Mascot.CHEER, Theme.px(this, CHEER_RESULT_HEIGHT)));
            setResult(RESULT_OK, new Intent().putExtra("stars", stars));
            optionsRow.postDelayed(new Runnable() {
                @Override
                public void run() {
                    finish();
                }
            }, 2500);
        } else {
            feedbackView.setTextColor(Theme.LEMON);
            feedbackView.setText("差一点点，换一批题再来");
            speak(SAY_RETRY);
            optionsRow.removeAllViews();
            optionsRow.postDelayed(new Runnable() {
                @Override
                public void run() {
                    startRound();
                }
            }, 2500);
        }
    }

    // ── 小工具 ────────────────────────────────────────────────────────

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

    /** size 是电视上定稿的字号(sp)，本机按 uiScale 折一下，手机上不会一个大字顶掉半屏 */
    private TextView text(String content, float sizeSp, int color, int gravity) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, sizeSp));
        view.setTextColor(color);
        view.setGravity(gravity);
        return view;
    }

    /**
     * 选项卡片底。未聚焦是夜空里的暗卡片 + 亮色描边，聚焦是「天蓝→葡萄紫」的软糖（下沿
     * 露出一条深色当厚度）—— 孩子坐得远，聚焦态必须一眼分得出，否则按 OK 前不知道选到哪。
     */
    private Drawable optionCard(boolean focused) {
        float radius = Theme.px(this, CARD_RADIUS);
        if (focused) {
            return Theme.candy(Theme.SKY, Theme.GRAPE, Theme.CARD_EDGE, radius, Theme.px(this, 8f));
        }
        return Theme.card(Theme.CARD, Theme.CARD, Theme.CARD_EDGE, radius, Theme.px(this, 3f));
    }

    /** 判完对错（对/错）的卡片：整块实心糖果色，和聚焦态的渐变明显区分 */
    private Drawable judgedCard(int color) {
        return Theme.card(color, color, Theme.CARD_EDGE,
                Theme.px(this, CARD_RADIUS), Theme.px(this, 4f));
    }
}
