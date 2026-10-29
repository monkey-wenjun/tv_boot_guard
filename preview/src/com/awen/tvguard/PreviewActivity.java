package com.awen.tvguard;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/**
 * 手机预览壳：电视不方便装东西，就把它渲染的界面搬到手机上看。
 *
 * 顶上菜单直接拉起电视端那三个纯 UI 的 Activity（{@link NoticeActivity} /
 * {@link StudyQuizActivity} / {@link HabitQuizActivity}，它们都不拉 GuardService）。
 * 认字页不放进来 —— 它在 MainActivity 里，而 MainActivity.onCreate 会起看护服务、
 * 会在手机上抢前台，所以这一块仍是抄本。
 *
 * 抄本的版面照 {@code MainActivity.buildGateSection()}：标题 → 大圆角卡片（笔顺动画 +
 * 大字/拼音/笔画名/听读音）→ 例句 → 提示 → 一行「按钮 + 指读吉祥物」。只有卡片里改成
 * 上下摆：电视那一行的右列固定 640dp，竖屏手机放不下。
 * 字号数值维持抄本原来的那套，这里只换配色、尺寸口径和版面结构。
 */
public class PreviewActivity extends Activity {

    /** 拿来翻着看的几个字（覆盖简单/复杂、上下结构/独体字） */
    private static final String SAMPLE = "好永十国火飞上人大小日月中田耳目手足";

    /** 卡片圆角 / 描边 / 内边距，全部取电视端 buildGateSection() 的数 */
    private static final float CARD_RADIUS = 40f;
    private static final float CARD_STROKE = 2f;
    private static final float CARD_PADDING_H = 32f;
    private static final float CARD_PADDING_V = 24f;
    /** 笔顺动画方块的高（电视端同一个数） */
    private static final float STROKE_PANEL = 170f;
    /** 指读吉祥物的高：和按钮站一排，图底与页面同为 NIGHT，贴上去不露方框 */
    private static final float MASCOT_HEIGHT = 150f;
    /** 软糖按钮：圆角 / 下沿厚度 */
    private static final float BUTTON_RADIUS = 28f;
    private static final float BUTTON_THICKNESS = 6f;

    private ScrollView scroller;
    private LinearLayout gateSection;
    private StrokeOrderView strokeView;
    private TextView wordView;
    private TextView pinyinView;
    private TextView namesView;
    private TextView sentenceView;
    private Button speakButton;

    private int index;
    private TextToSpeech tts;
    private boolean ttsReady;
    private boolean ttsChinese;
    /** 例句之后念的引导语 */
    private String introPrompt = "";
    /** 接着念的笔画列表（逗号分隔，念得慢） */
    private String strokePrompt = "";
    /** 造句之后那句过渡 */
    private String strokeIntroPrompt = "";
    /** 称呼：孩子的名字 + 小朋友，没配名字就只有"小朋友" */
    private static String who() {
        String name = Config.WATCHER_NAME == null ? "" : Config.WATCHER_NAME.trim();
        return name.isEmpty() ? "小朋友" : name + "小朋友";
    }

    /** 最后一句固定鼓励 */
    private static String encourage() {
        // 名字只在开头那句引导里喊一次，后面都叫"小朋友"
        return "小朋友，你认识这个字了吗？试着自己写一写，认一认才能解锁今天的电视额度哦";
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Theme.NIGHT));
        setContentView(buildUi());
        initTts();
        show(0);
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(Theme.NIGHT);
        root.setPadding(Theme.px(this, 20), Theme.px(this, 28), Theme.px(this, 20), Theme.px(this, 20));

        root.addView(buildMenu());
        root.addView(buildGateSection());

        // 手机上竖着排会超出屏幕，滚得动才够看到最后一行按钮 + 吉祥物
        scroller = new ScrollView(this);
        scroller.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroller;
    }

    // ── 菜单：拉起电视端真界面 ──────────────────────────────────────────

    private View buildMenu() {
        LinearLayout menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setGravity(Gravity.CENTER_HORIZONTAL);
        menu.setBackground(Theme.card(Theme.CARD, Theme.NIGHT, Theme.CARD_EDGE,
                Theme.px(this, CARD_RADIUS), Theme.px(this, CARD_STROKE)));
        menu.setPadding(Theme.px(this, CARD_PADDING_H), Theme.px(this, CARD_PADDING_V),
                Theme.px(this, CARD_PADDING_H), Theme.px(this, CARD_PADDING_V));

        menu.addView(text("电视端真界面", Theme.sp(this, 18f), Theme.SKY));

        LinearLayout first = new LinearLayout(this);
        first.setOrientation(LinearLayout.HORIZONTAL);
        first.setGravity(Gravity.CENTER);
        first.setPadding(0, Theme.px(this, 10), 0, 0);
        first.addView(button("到点提示页", Theme.MINT_DEEP, Theme.MINT, Theme.CARD_EDGE,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openNotice();
                    }
                }));
        first.addView(button("认字闯关", Theme.MINT_DEEP, Theme.MINT, Theme.CARD_EDGE,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openStudyQuiz();
                    }
                }));
        menu.addView(first);

        LinearLayout second = new LinearLayout(this);
        second.setOrientation(LinearLayout.HORIZONTAL);
        second.setGravity(Gravity.CENTER);
        second.setPadding(0, Theme.px(this, 8), 0, 0);
        second.addView(button("开机问答", Theme.MINT_DEEP, Theme.MINT, Theme.CARD_EDGE,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openHabitQuiz();
                    }
                }));
        second.addView(button("认字页预览（下面这块）", Theme.CARD, Theme.CARD_EDGE, Theme.NIGHT,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        scrollToGate();
                    }
                }));
        menu.addView(second);

        // 提示页和问答页都把 BACK 吞了（小孩退不出去），手机上只能从最近任务划掉
        menu.addView(text("提示页 / 开机问答不给返回键退出，从最近任务里划掉即可",
                Theme.sp(this, 13f), Theme.DIM));
        return menu;
    }

    private void openNotice() {
        // 三个 extra 照电视端 MainActivity 那条调试入口传：正文 / 倒计时那行 / 给不给解锁入口
        NoticeActivity.show(this, "电视看护\n\n这是一条测试提示",
                Formats.duration(Prefs.blockCountdownSeconds(this) * 1000L) + " 后关机", true);
    }

    private void openStudyQuiz() {
        Intent quiz = new Intent(this, StudyQuizActivity.class);
        // EXTRA_WORD 是必传的：不传会退回写死的"一"，看不出手上这个字的闯关版面
        quiz.putExtra(StudyQuizActivity.EXTRA_WORD, String.valueOf(wordView.getText()));
        startActivity(quiz);
    }

    private void openHabitQuiz() {
        // HabitQuizActivity 不读 extra：问哪几道由本机时间 + 上学时段自己算
        startActivity(new Intent(this, HabitQuizActivity.class));
    }

    private void scrollToGate() {
        if (scroller != null && gateSection != null) {
            scroller.smoothScrollTo(0, gateSection.getTop());
        }
    }

    // ── 认字页抄本（版面同 buildGateSection）────────────────────────────

    private View buildGateSection() {
        gateSection = new LinearLayout(this);
        gateSection.setOrientation(LinearLayout.VERTICAL);
        gateSection.setGravity(Gravity.CENTER_HORIZONTAL);

        gateSection.addView(text("今天要认的字（预览）", Theme.sp(this, 18f), Theme.SKY));

        // 卡片：笔顺动画 + 大字/拼音/笔画名/听读音 一起包进同一块大圆角底
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(Theme.card(Theme.CARD, Theme.NIGHT, Theme.CARD_EDGE,
                Theme.px(this, CARD_RADIUS), Theme.px(this, CARD_STROKE)));
        card.setPadding(Theme.px(this, CARD_PADDING_H), Theme.px(this, CARD_PADDING_V),
                Theme.px(this, CARD_PADDING_H), Theme.px(this, CARD_PADDING_V));

        strokeView = new StrokeOrderView(this);
        int panel = Theme.px(this, STROKE_PANEL);
        LinearLayout.LayoutParams panelParams = new LinearLayout.LayoutParams(panel, panel);
        strokeView.setLayoutParams(panelParams);
        // 和电视上一样：每写一笔念一次笔名（音频走服务端，按名字缓存）
        strokeView.setListener(new StrokeOrderView.Listener() {
            @Override
            public void onStrokeStart(int index, String name) {
                if (name == null || name.isEmpty() || HanziVoice.introPlaying()) {
                    return;
                }
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        HanziVoice.play(PreviewActivity.this, name, null);
                    }
                }, "stroke-name").start();
            }

            @Override
            public void onFinished() {
                // 三遍写完才念最后那句
                playSequence(new String[]{encourage()}, 0, null);
            }
        });
        card.addView(strokeView);

        wordView = text("", Theme.sp(this, 96f), Theme.TEXT);
        // 让字按字体自然比例渲染：去掉额外行距、限定单行，别被布局压扁
        wordView.setIncludeFontPadding(false);
        wordView.setSingleLine(true);
        wordView.setPadding(0, Theme.px(this, 10), 0, 0);
        card.addView(wordView);

        pinyinView = text("", Theme.sp(this, 30f), Theme.SKY);
        pinyinView.setPadding(0, Theme.px(this, 8), 0, Theme.px(this, 8));
        card.addView(pinyinView);

        namesView = text("", Theme.sp(this, 16f), Theme.TEXT_SOFT);
        namesView.setGravity(Gravity.CENTER);
        card.addView(namesView);

        speakButton = button("🔊 听读音", Theme.CARD, Theme.CARD_EDGE, Theme.NIGHT,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        show(index);   // 重来一遍：字 → 例句 → 再写 3 遍
                    }
                });
        LinearLayout.LayoutParams speakParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        speakParams.topMargin = Theme.px(this, 10);
        speakButton.setLayoutParams(speakParams);
        card.addView(speakButton);

        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = Theme.px(this, 18);
        gateSection.addView(card, cardParams);

        // 例句单独占一整行（塞在卡片里那一列会被截断）
        sentenceView = text("", Theme.sp(this, 18f), Theme.LEMON);
        sentenceView.setPadding(0, Theme.px(this, 8), 0, 0);
        gateSection.addView(sentenceView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        gateSection.addView(text("电视上是横屏：左边笔顺动画，右边大字 + 拼音 + 笔画名；\n"
                + "再往下是「我学会啦，也会写了」按钮，认完才给看哔哩哔哩。",
                Theme.sp(this, 13f), Theme.DIM));

        // 按钮 + 指读那只站成一排: 图底和页面同为 NIGHT, 贴上去不露方框
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsParams.topMargin = Theme.px(this, 14);
        actions.setLayoutParams(actionsParams);
        actions.addView(button("← 上一个", Theme.MINT_DEEP, Theme.MINT, Theme.CARD_EDGE,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        show(index - 1);
                    }
                }));
        actions.addView(button("下一个 →", Theme.MINT_DEEP, Theme.MINT, Theme.CARD_EDGE,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        show(index + 1);
                    }
                }));
        actions.addView(Mascot.newView(this, Mascot.READ, Theme.px(this, MASCOT_HEIGHT)));
        gateSection.addView(actions);
        return gateSection;
    }

    private void show(int next) {
        index = ((next % SAMPLE.length()) + SAMPLE.length()) % SAMPLE.length();
        final String word = String.valueOf(SAMPLE.charAt(index));
        wordView.setText(word);
        HanziData data = HanziData.load(this, word);
        strokeView.setData(data);
        if (data == null) {
            pinyinView.setText("");
            namesView.setText("这个字没有笔顺数据");
            return;
        }
        pinyinView.setText(data.pinyin + "　" + HanziData.toneName(data.tone));
        StringBuilder names = new StringBuilder("共 ").append(data.strokeCount()).append(" 画：");
        StringBuilder spoken = new StringBuilder();
        for (int i = 0; i < data.strokeNames.length; i++) {
            names.append(i == 0 ? "" : " ").append(data.strokeNames[i]);
            // 用逗号分隔：TTS 会在每个笔画后停顿，语速听着就慢下来了
            spoken.append(i == 0 ? "" : "，").append(data.strokeNames[i]);
        }
        introPrompt = who() + "，今天我们要认的字是" + word + "，跟着我念三遍，" + word + "，" + word
                + "，" + word + "。";
        strokeIntroPrompt = "接下来跟我一起学习下" + word + "字的笔画";
        namesView.setText(names.toString());
        Log.i(Config.TAG, "预览: " + word + " " + data.pinyin + " / " + data.strokeCount() + " 画");
        // 顺序同电视：先读字 → 再读例句 → 最后才开始写（边写边念笔名，3 遍后停）
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String sentence = HanziVoice.sentence(PreviewActivity.this, word);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (sentence != null && !sentence.isEmpty()) {
                            android.text.SpannableString sp = new android.text.SpannableString("例句：" + sentence);
                            int at = sentence.indexOf(word);
                            if (at >= 0) {
                                sp.setSpan(new android.text.style.ForegroundColorSpan(Theme.CORAL),
                                        at + 3, at + 3 + word.length(),
                                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                            }
                            sentenceView.setText(sp);
                        } else {
                            sentenceView.setText("");
                        }
                        // 必须放后台线程：play() 里要下载音频，在 UI 线程上会抛
                        // NetworkOnMainThreadException 被吞掉，结果只念字、不念例句
                        final String sentenceText = sentence == null ? "" : sentence;
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                // 不再单独念字：引导语里已经含"今天要认的字是X，跟着我念三遍…"
                                final String sentPrompt = sentenceText.isEmpty()
                                        ? "" : "接下来跟我一起学用" + word + "造句子吧：" + sentenceText + "。";
                                playSequence(new String[]{introPrompt, sentPrompt, strokeIntroPrompt},
                                        0, new Runnable() {
                                            @Override
                                            public void run() {
                                                runOnUiThread(new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        strokeView.start();
                                                    }
                                                });
                                            }
                                        });
                            }
                        }, "preview-play").start();
                    }
                });
            }
        }, "preview-intro").start();
    }

    /** 一段一段接着念（每段都在后台线程起播：HanziVoice 要下载音频） */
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
                HanziVoice.play(PreviewActivity.this, part, null, new Runnable() {
                    @Override
                    public void run() {
                        playSequence(parts, index + 1, onDone);
                    }
                });
            }
        }, "preview-seq").start();
    }

    private void initTts() {
        tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
            @Override
            public void onInit(int status) {
                ttsReady = status == TextToSpeech.SUCCESS;
                if (ttsReady) {
                    int result = tts.setLanguage(Locale.CHINA);
                    ttsChinese = result != TextToSpeech.LANG_MISSING_DATA
                            && result != TextToSpeech.LANG_NOT_SUPPORTED;
                }
                Log.i(Config.TAG, "预览 TTS 可用=" + ttsReady + ", 中文=" + ttsChinese);
                // 读音走服务端（童声），系统有没有语音包都不影响这个按钮
                speakButton.setEnabled(true);
                speakButton.setText("🔊 听读音（重来一遍）");
            }
        });
    }

    private void speak() {
        if (tts == null || !ttsReady || !ttsChinese) {
            return;
        }
        tts.speak(String.valueOf(wordView.getText()), TextToSpeech.QUEUE_FLUSH, null, "word");
    }

    @Override
    protected void onDestroy() {
        if (tts != null) {
            tts.shutdown();
            tts = null;
        }
        super.onDestroy();
    }

    /** sizeSp 由调用处走 {@code Theme.sp(this, 电视上的数)} 折好，这里只管落地 */
    private TextView text(String content, float sizeSp, int color) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        // 只读: 不给焦点, 遥控器怎么按都动不了
        view.setFocusable(false);
        view.setClickable(false);
        return view;
    }

    /**
     * 软糖按钮：{@code from}/{@code to} 是左→右渐变的两头，{@code edge} 是垫在下面露出的
     * 那条下沿。圆角和厚度一起走 Theme.px，小屏上不会变成药丸。
     */
    private Button button(String label, int fromColor, int toColor, int edgeColor,
                          View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.sp(this, 16f));
        button.setTextColor(Theme.TEXT);
        Drawable candy = Theme.candy(fromColor, toColor, edgeColor,
                Theme.px(this, BUTTON_RADIUS), Theme.px(this, BUTTON_THICKNESS));
        button.setBackground(candy);
        // 手机上触屏点，电视上遥控器【确定】走焦点，两边都要能按
        button.setFocusable(true);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = Theme.px(this, 6);
        params.rightMargin = Theme.px(this, 6);
        button.setLayoutParams(params);
        return button;
    }
}
