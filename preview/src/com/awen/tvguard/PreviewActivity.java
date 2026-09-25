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
    private Button speakButton;

    private int index;
    private TextToSpeech tts;
    private boolean ttsReady;
    private boolean ttsChinese;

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
        root.addView(strokeView);

        wordView = text("", 96, 0xFFE6EDF3);
        wordView.setPadding(0, dp(10), 0, 0);
        root.addView(wordView);

        pinyinView = text("", 30, 0xFF58A6FF);
        root.addView(pinyinView);

        namesView = text("", 16, 0xFF9FB3C8);
        namesView.setGravity(Gravity.CENTER);
        root.addView(namesView);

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
                speak();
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
        String word = String.valueOf(SAMPLE.charAt(index));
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
        for (int i = 0; i < data.strokeNames.length; i++) {
            names.append(i == 0 ? "" : " ").append(data.strokeNames[i]);
        }
        namesView.setText(names.toString());
        Log.i(Config.TAG, "预览: " + word + " " + data.pinyin + " / " + data.strokeCount() + " 画");
        speak();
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
                if (ttsReady && ttsChinese) {
                    speakButton.setEnabled(true);
                    speakButton.setText("🔊 听读音");
                } else {
                    speakButton.setEnabled(false);
                    speakButton.setText("本机没有中文语音包");
                }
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
