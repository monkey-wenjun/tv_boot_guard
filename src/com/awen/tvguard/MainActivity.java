package com.awen.tvguard;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 状态页: 显示当前计时状态, 并允许用遥控器调整关机时间。
 * 界面用代码拼, 不依赖任何资源文件, 方便用 SDK 命令行直接打包。
 */
public class MainActivity extends Activity {
    /**
     * 界面刷新间隔。不要太短: 每秒改一次文字会让辅助功能事件流一直不静止,
     * uiautomator 之类的工具会拿不到 idle 状态。
     */
    private static final long REFRESH_INTERVAL_MS = 3000L;
    /** 常用档位, 遥控器上一个方向键就能选到 */
    private static final int[] PRESET_MINUTES = {5, 10, 15, 20, 30, 45, 60};
    private static final int MIN_LIMIT_MINUTES = 1;
    private static final int MAX_LIMIT_MINUTES = 600;
    private static final int SELECTED_COLOR = 0xFF66BB6A;
    private static final int NORMAL_COLOR = 0xFFBDBDBD;
    private static final int ROW_SPACING = 12;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            refreshStatusText();
            handler.postDelayed(this, REFRESH_INTERVAL_MS);
        }
    };
    private final List<Button> presetButtons = new ArrayList<>();

    private TextView limitView;
    private TextView statusView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applyLimitFromIntent();
        setContentView(buildContentView());
        GuardService.start(this);
        BootJobScheduler.ensureScheduled(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresh);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    private void applyLimitFromIntent() {
        int minutes = getIntent().getIntExtra("limit_minutes", 0);
        if (minutes > 0) {
            setLimitMinutes(minutes);
        }
    }

    private View buildContentView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(72, 48, 72, 48);

        root.addView(buildText("关机时间（分钟）", 20f));
        root.addView(buildPresetRow());
        root.addView(buildFineTuneRow());

        limitView = buildText("", 20f);
        root.addView(limitView);

        root.addView(buildActionRow());

        statusView = buildText("", 20f);
        root.addView(statusView);
        return root;
    }

    private View buildPresetRow() {
        LinearLayout row = buildRow();
        for (final int minutes : PRESET_MINUTES) {
            Button button = buildButton(minutes + " 分", new Runnable() {
                @Override
                public void run() {
                    setLimitMinutes(minutes);
                }
            });
            presetButtons.add(button);
            row.addView(button);
        }
        return row;
    }

    private View buildFineTuneRow() {
        LinearLayout row = buildRow();
        row.addView(buildButton("- 1 分钟", adjustBy(-1)));
        row.addView(buildButton("+ 1 分钟", adjustBy(1)));
        row.addView(buildButton("+ 5 分钟", adjustBy(5)));
        return row;
    }

    private View buildActionRow() {
        LinearLayout row = buildRow();
        row.addView(buildButton("重新计时", new Runnable() {
            @Override
            public void run() {
                GuardService.sendCommand(MainActivity.this, GuardService.EXTRA_RESET_TIMER);
            }
        }));
        row.addView(buildButton("立即测试关机", new Runnable() {
            @Override
            public void run() {
                GuardService.sendCommand(MainActivity.this, GuardService.EXTRA_SHUTDOWN_NOW);
            }
        }));
        row.addView(buildButton("打开哔哩哔哩", new Runnable() {
            @Override
            public void run() {
                BilibiliLauncher.launchNow(MainActivity.this);
            }
        }));
        return row;
    }

    private Runnable adjustBy(final int deltaMinutes) {
        return new Runnable() {
            @Override
            public void run() {
                setLimitMinutes(Prefs.limitMinutes(MainActivity.this) + deltaMinutes);
            }
        };
    }

    /**
     * 修改关机阈值并立即重新计时。
     * 重新计时是刻意的: 否则把 30 分钟调到 5 分钟时, 已经计过的时间会立刻触发关机。
     */
    private void setLimitMinutes(int minutes) {
        int clamped = Math.max(MIN_LIMIT_MINUTES, Math.min(MAX_LIMIT_MINUTES, minutes));
        Prefs.setLimitMinutes(this, clamped);
        GuardService.sendCommand(this, GuardService.EXTRA_RESET_TIMER);
        refreshStatusText();
    }

    private void refreshStatusText() {
        if (limitView == null || statusView == null) {
            return;
        }
        int limitMinutes = Prefs.limitMinutes(this);
        PowerManager powerManager = getSystemService(PowerManager.class);
        boolean isInteractive = powerManager != null && powerManager.isInteractive();
        limitView.setText(String.format(Locale.getDefault(),
                "当前设置: %d 分钟（改动后自动重新计时）", limitMinutes));
        statusView.setText(String.format(Locale.getDefault(),
                "屏幕: %s\n状态: %s",
                isInteractive ? "亮屏" : "待机",
                Prefs.status(this)));
        highlightCurrentLimit(limitMinutes);
    }

    private void highlightCurrentLimit(int limitMinutes) {
        for (int index = 0; index < presetButtons.size(); index++) {
            boolean isSelected = PRESET_MINUTES[index] == limitMinutes;
            presetButtons.get(index).setTextColor(isSelected ? SELECTED_COLOR : NORMAL_COLOR);
        }
    }

    private LinearLayout buildRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, ROW_SPACING, 0, ROW_SPACING);
        return row;
    }

    private TextView buildText(String text, float sizeSp) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(sizeSp);
        view.setPadding(0, ROW_SPACING, 0, ROW_SPACING);
        return view;
    }

    private Button buildButton(String label, final Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(17f);
        button.setFocusable(true);
        button.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                action.run();
            }
        });
        return button;
    }
}
