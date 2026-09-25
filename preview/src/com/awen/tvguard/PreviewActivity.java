package com.awen.tvguard;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * 认字页预览（手机上看效果用）。
 *
 * 用的是电视上同一套 HanziData + StrokeOrderView，只是排成竖屏：
 * 上面笔顺动画，下面大字 + 拼音声调 + 笔画名，底部换字/听读音。
 */
public class PreviewActivity extends Activity {

    /** 拿来翻着看的几个字（覆盖简单/复杂、上下结构/独体字） */
    private static final String SAMPLE = "好永十国火飞上人大小日月中田耳目手足";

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
    /** 称呼：孩子的名字 + 小朋友，没配名字就只有"小朋友" */
    private static String who() {
        String name = Config.WATCHER_NAME == null ? "" : Config.WATCHER_NAME.trim();
        return name.isEmpty() ? "小朋友" : name + "小朋友";
    }

    /** 最后一句固定鼓励 */
    private static String encourage() {
        return who() + "，你认识这个字了吗？试着自己写一写，认一认才能解锁今天的电视额度哦";
    }

    private float scale;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scale = getResources().getDisplayMetrics().density;
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF0D1117));
        setContentView(buildUi());
        initTts();
        show(0);
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(0xFF0D1117);
        root.setPadding(dp(20), dp(28), dp(20), dp(20));

        TextView title = text("今天要认的字（预览）", 18, 0xFF8AA0B4);
        root.addView(title);

        strokeView = new StrokeOrderView(this);
        int side = Math.min(getResources().getDisplayMetrics().widthPixels - dp(60), dp(300));
        LinearLayout.LayoutParams panelParams = new LinearLayout.LayoutParams(side, side);
        panelParams.topMargin = dp(18);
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
        });
        root.addView(strokeView);

        wordView = text("", 96, 0xFFE6EDF3);
        wordView.setPadding(0, dp(10), 0, 0);
        root.addView(wordView);

        pinyinView = text("", 30, 0xFF58A6FF);
        root.addView(pinyinView);

        namesView = text("", 16, 0xFF9FB3C8);
        namesView.setGravity(Gravity.CENTER);
        root.addView(namesView);

        sentenceView = text("", 18, 0xFFFFD166);
        sentenceView.setPadding(0, dp(8), 0, 0);
        root.addView(sentenceView);

        speakButton = new Button(this);
        speakButton.setText("🔊 听读音");
        speakButton.setAllCaps(false);
        speakButton.setTextSize(16);
        speakButton.setEnabled(false);
        speakButton.setBackground(gradient());
        LinearLayout.LayoutParams speakParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        speakParams.topMargin = dp(10);
        speakButton.setLayoutParams(speakParams);
        speakButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                show(index);   // 重来一遍：字 → 例句 → 再写 3 遍
            }
        });
        root.addView(speakButton);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, dp(16), 0, 0);
        row.addView(button("← 上一个", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                show(index - 1);
            }
        }));
        row.addView(button("下一个 →", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                show(index + 1);
            }
        }));
        root.addView(row);

        root.addView(text("电视上是横屏：左边笔顺动画，右边大字 + 拼音 + 笔画名；\n"
                + "再往下是「我学会啦，也会写了」按钮，认完才给看哔哩哔哩。", 13, 0xFF7D8590));
        return root;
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
                + "，" + word + "。接下来跟我一起学习它的笔画吧。";
        strokePrompt = "它的笔画是，" + spoken + "。";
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
                            android.text.SpannableString sp = new android.text.SpannableString("例句　" + sentence);
                            int at = sentence.indexOf(word);
                            if (at >= 0) {
                                sp.setSpan(new android.text.style.ForegroundColorSpan(0xFFFF7B72),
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
                                                HanziVoice.play(PreviewActivity.this, word, sentenceText, new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        // 例句念完 → 引导语 → 笔画列表 → 鼓励 → 才开始写
                                                        playSequence(new String[]{introPrompt, strokePrompt, encourage()},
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

    private TextView text(String content, float sizeSp, int color) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private Button button(String label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(16);
        button.setBackground(gradient());
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = dp(6);
        params.rightMargin = dp(6);
        button.setLayoutParams(params);
        return button;
    }

    private GradientDrawable gradient() {
        GradientDrawable drawable = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF2B3038, 0xFF454C56});
        drawable.setCornerRadius(24f);
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * scale);
    }
}
