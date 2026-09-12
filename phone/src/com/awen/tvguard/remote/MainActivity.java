package com.awen.tvguard.remote;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 家长端。两条路:
 *
 *  1. **云端**(推荐, 在外面也能改): 写阿里云上的 tvguard-server, 电视定时来拉。
 *     需要「云端地址」+「家长口令」(服务器 /etc/tvguard.env 里的 ADMIN token)。
 *  2. **局域网**(在家、图快): 直接连电视 8799 端口, 需要电视开着。
 *
 * 填了云端就优先走云端; 保存时如果同时填了电视地址, 也会顺手直连写一次,
 * 这样在家改完立刻生效, 不用等电视下一次拉取。
 */
public class MainActivity extends Activity {
    private static final String PREFS = "tvguard_remote";
    private static final int LAN_PORT = 8799;
    private static final String LAN_TOKEN = "awen-tv-guard";
    private static final String DEFAULT_CLOUD = "https://tvguard.awen.me";
    private static final String DEFAULT_LAN_HOST = "192.168.1.128";

    private static final int BACKGROUND_COLOR = 0xFF0D1117;
    private static final int PANEL_COLOR = 0xFF161B22;
    private static final int TITLE_COLOR = 0xFF58A6FF;
    private static final int TEXT_COLOR = 0xFFF0F6FC;
    private static final int DIM_COLOR = 0xFF8B949E;
    private static final int OK_COLOR = 0xFF3FB950;
    private static final int ERROR_COLOR = 0xFFF85149;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private EditText cloudView;
    private EditText cloudTokenView;
    private EditText hostView;
    private EditText sessionView;
    private EditText dailyView;
    private EditText cooldownView;
    private EditText wordView;
    private EditText studyWaitView;
    private TextView resultView;
    /** 最近一次拿到的云端配置 + 电视状态, 两个接口的响应合并着显示 */
    private final Map<String, String> lastKnown = new HashMap<>();
    private boolean lastWasCloud;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setBackgroundDrawable(new ColorDrawable(BACKGROUND_COLOR));
        setContentView(buildContentView());
        restoreFields();
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadStatus();
    }

    @Override
    protected void onPause() {
        saveFields();
        super.onPause();
    }

    // ------------------------------------------------------------------ 界面

    private View buildContentView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BACKGROUND_COLOR);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(56, 48, 56, 56);
        scroll.addView(root);

        root.addView(buildText("电视看护 · 家长端", 30f, TITLE_COLOR));
        root.addView(buildText("云端写入 → 电视每分钟拉一次; 在家也会顺手直连一次, 立刻生效",
                15f, DIM_COLOR));

        cloudView = buildInput(root, "云端地址", DEFAULT_CLOUD, InputType.TYPE_CLASS_TEXT,
                "阿里云上的 tvguard-server, 例如 https://tvguard.awen.me");
        cloudTokenView = buildInput(root, "家长口令（ADMIN token）", "", InputType.TYPE_CLASS_TEXT,
                "服务器 /etc/tvguard.env 里的 TVGUARD_ADMIN_TOKEN, 只保存在本机");
        hostView = buildInput(root, "电视地址（可选, 在家直连用）", DEFAULT_LAN_HOST,
                InputType.TYPE_CLASS_TEXT, "电视现用 Wi-Fi 固定 IP 192.168.1.128 (插回网线则是有线 .162)");

        sessionView = buildInput(root, "单次上限（分钟）", "15", InputType.TYPE_CLASS_NUMBER,
                "一次看多久, 到点先提示再待机（正在播的那一集会让看完）");
        dailyView = buildInput(root, "每日上限（分钟）", "30", InputType.TYPE_CLASS_NUMBER,
                "一天累计, 0 = 不限, 每天 0 点自动清零");
        cooldownView = buildInput(root, "两次之间的间隔（分钟）", "30", InputType.TYPE_CLASS_NUMBER,
                "一轮看完后要等多久, 0 = 不限制");
        wordView = buildInput(root, "今天的字（留空 = 系统随机）", "", InputType.TYPE_CLASS_TEXT,
                "认完这个字才给看电视; 换字会让孩子重新认一遍");
        studyWaitView = buildInput(root, "认字页等待秒数", "60", InputType.TYPE_CLASS_NUMBER,
                "「我学会啦」按钮要等这么久才能点, 0 = 不用等");

        root.addView(buildRow(
                buildButton("读取", new Runnable() {
                    @Override
                    public void run() {
                        loadStatus();
                    }
                }),
                buildButton("保存", new Runnable() {
                    @Override
                    public void run() {
                        save();
                    }
                }),
                buildButton("今日清零", new Runnable() {
                    @Override
                    public void run() {
                        resetToday();
                    }
                })));

        resultView = buildText("", 19f, TEXT_COLOR);
        root.addView(resultView);
        return scroll;
    }

    private TextView buildText(String text, float sizeSp, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setPadding(0, 12, 0, 12);
        return view;
    }

    private EditText buildInput(LinearLayout parent, String label, String value, int inputType,
            String help) {
        parent.addView(buildText(label, 19f, TEXT_COLOR));
        EditText view = new EditText(this);
        view.setText(value);
        view.setTextSize(21f);
        view.setTextColor(TEXT_COLOR);
        view.setHintTextColor(DIM_COLOR);
        view.setBackgroundColor(PANEL_COLOR);
        view.setInputType(inputType);
        view.setPadding(28, 26, 28, 26);
        parent.addView(view);
        parent.addView(buildText(help, 14f, DIM_COLOR));
        return view;
    }

    private Button buildButton(String label, final Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(18f);
        button.setTextColor(TITLE_COLOR);
        button.setBackgroundColor(PANEL_COLOR);
        button.setAllCaps(false);
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                action.run();
            }
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.rightMargin = 16;
        params.topMargin = 20;
        button.setLayoutParams(params);
        return button;
    }

    private LinearLayout buildRow(View... children) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.START);
        for (View child : children) {
            row.addView(child);
        }
        return row;
    }

    // ------------------------------------------------------------------ 本地字段

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private void restoreFields() {
        cloudView.setText(prefs().getString("cloud", DEFAULT_CLOUD));
        cloudTokenView.setText(prefs().getString("cloud_token", ""));
        hostView.setText(prefs().getString("host", DEFAULT_LAN_HOST));
        sessionView.setText(prefs().getString("session", "15"));
        dailyView.setText(prefs().getString("daily", "30"));
        cooldownView.setText(prefs().getString("cooldown", "30"));
        wordView.setText(prefs().getString("word", ""));
        studyWaitView.setText(prefs().getString("study_wait", "60"));
    }

    private void saveFields() {
        prefs().edit()
                .putString("cloud", text(cloudView))
                .putString("cloud_token", text(cloudTokenView))
                .putString("host", text(hostView))
                .putString("session", text(sessionView))
                .putString("daily", text(dailyView))
                .putString("cooldown", text(cooldownView))
                .putString("word", text(wordView))
                .putString("study_wait", text(studyWaitView))
                .apply();
    }

    private String text(EditText view) {
        return view.getText().toString().trim();
    }

    private boolean cloudReady() {
        return !text(cloudView).isEmpty() && !text(cloudTokenView).isEmpty();
    }

    // ------------------------------------------------------------------ 动作

    private void loadStatus() {
        saveFields();
        if (cloudReady()) {
            // 配置在 /api/config, 电视的运行状态(剩余时间/屏幕/今天的字)在 /api/state
            send(true, "GET", "/api/config", null, true);
            send(true, "GET", "/api/state", null, false);
        } else if (!text(hostView).isEmpty()) {
            send(false, "GET", "/status", null, true);
        } else {
            showResult("填「云端地址 + 家长口令」，或者填「电视地址」直连", ERROR_COLOR);
        }
    }

    private void save() {
        saveFields();
        String session = text(sessionView);
        String daily = text(dailyView);
        String cooldown = text(cooldownView);
        String studyWait = text(studyWaitView);
        if (session.isEmpty() || daily.isEmpty() || cooldown.isEmpty()) {
            showResult("单次、每日、间隔三项都要填", ERROR_COLOR);
            return;
        }
        String body;
        try {
            body = "session=" + session + "&daily=" + daily + "&cooldown=" + cooldown
                    + "&word=" + URLEncoder.encode(text(wordView), "UTF-8")
                    + (studyWait.isEmpty() ? "" : "&study_wait=" + studyWait);
        } catch (Exception e) {
            showResult("参数编码失败: " + e.getMessage(), ERROR_COLOR);
            return;
        }
        if (cloudReady()) {
            send(true, "POST", "/api/config", body, true);
            send(true, "GET", "/api/state", null, false);
        } else if (!text(hostView).isEmpty()) {
            send(false, "POST", "/config", body, true);
            return;
        } else {
            showResult("填「云端地址 + 家长口令」，或者填「电视地址」直连", ERROR_COLOR);
            return;
        }
        // 在家的话顺手直连写一次, 立刻生效(失败不影响云端结果)
        if (!text(hostView).isEmpty()) {
            send(false, "POST", "/config", body, false);
        }
    }

    private void resetToday() {
        saveFields();
        if (cloudReady()) {
            send(true, "POST", "/api/config", "reset_today=" + System.currentTimeMillis(), true);
        }
        if (!text(hostView).isEmpty()) {
            send(false, "POST", "/today/reset", null, !cloudReady());
        }
    }

    // ------------------------------------------------------------------ 网络

    /**
     * @param cloud   true = 云端, false = 局域网直连
     * @param show    true = 结果刷到界面上
     */
    private void send(final boolean cloud, final String method, final String path,
            final String body, final boolean show) {
        final String base = cloud ? text(cloudView) : "http://" + text(hostView) + ":" + LAN_PORT;
        final String token = cloud ? text(cloudTokenView) : LAN_TOKEN;
        if (base.isEmpty()) {
            if (show) {
                showResult("地址为空", ERROR_COLOR);
            }
            return;
        }
        if (show) {
            showResult("正在" + ("GET".equals(method) ? "读取" : "写入")
                    + (cloud ? "云端 " : "电视 ") + base + " …", DIM_COLOR);
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Map<String, String> result = doRequest(base, token, method, path, body, cloud);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        applyResponse(result, show, cloud);
                    }
                });
            }
        }, "tvguard-remote").start();
    }

    private Map<String, String> doRequest(String base, String token, String method, String path,
            String body, boolean cloud) {
        Map<String, String> result = new HashMap<>();
        HttpURLConnection connection = null;
        try {
            String url = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
            // 局域网接口(电视上的 8799)只认 ?token=; 云端接口令牌走请求头,
            // 免得被 nginx 之类的访问日志记下来
            url = url + path + "?format=text" + (cloud ? "" : "&token=" + URLEncoder.encode(token, "UTF-8"));
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setRequestMethod(method);
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(6000);
            connection.setRequestProperty("X-TvGuard-Token", token);
            if (body != null && "POST".equals(method)) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type",
                        "application/x-www-form-urlencoded; charset=utf-8");
                OutputStream out = connection.getOutputStream();
                out.write(body.getBytes("UTF-8"));
                out.flush();
                out.close();
            }
            int code = connection.getResponseCode();
            InputStream input = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (input != null) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(input, "UTF-8"));
                String line;
                while ((line = reader.readLine()) != null) {
                    int equals = line.indexOf('=');
                    if (equals > 0) {
                        result.put(line.substring(0, equals), line.substring(equals + 1));
                    }
                }
            }
            result.put("http", String.valueOf(code));
        } catch (Exception e) {
            result.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
        return result;
    }

    private void applyResponse(Map<String, String> response, boolean show, boolean cloud) {
        String error = response.get("error");
        if (error != null) {
            if (!show) {
                return;
            }
            showResult("连不上" + (cloud ? "云端" : "电视") + "（" + error + "）\n"
                    + (cloud ? "检查云端地址和口令(服务器 /etc/tvguard.env)"
                             : "电视要开着, 手机和电视要在同一网络"), ERROR_COLOR);
            return;
        }
        if (!"1".equals(response.get("ok"))) {
            if (!show) {
                return;
            }
            showResult("被拒绝: " + response.get("error")
                    + (cloud ? "（口令不对?）" : ""), ERROR_COLOR);
            return;
        }
        lastKnown.putAll(response);
        lastWasCloud = cloud;
        // 只有响应里带了这些字段才回填输入框(状态接口不带)
        fillIfPresent(response, "session", sessionView);
        fillIfPresent(response, "daily", dailyView);
        fillIfPresent(response, "cooldown", cooldownView);
        String customWord = response.get("custom_word");
        if (customWord != null) {
            wordView.setText(customWord);
        } else if (response.containsKey("word")) {
            wordView.setText(response.get("word"));
        }
        fillIfPresent(response, "study_wait", studyWaitView);
        saveFields();
        if (show) {
            renderResult(cloud);
        }
    }

    private void renderResult(boolean cloud) {
        Map<String, String> response = lastKnown;
        long remaining = parseLong(response.get("remaining_ms"));
        long used = parseLong(response.get("used_ms"));
        long cooldownLeft = parseLong(response.get("cooldown_left_ms"));
        String character = response.get("character");
        if (character == null) {
            character = response.get("word");
        }
        boolean hasTvState = response.get("screen") != null;
        StringBuilder sb = new StringBuilder();
        sb.append(cloud ? "云端已同步 ✓\n" : "电视已同步 ✓\n");
        sb.append(response.get("name")).append(" 今天还可以看 ")
                .append(remaining < 0 ? "不限" : duration(remaining))
                .append(hasTvState ? "" : "（电视还没上报过状态）").append('\n');
        sb.append("单次 ").append(response.get("session")).append(" 分钟 · 每日 ")
                .append(response.get("daily")).append(" 分钟 · 间隔 ")
                .append(response.get("cooldown")).append(" 分钟")
                .append(cooldownLeft > 0 ? "（正在休息 " + duration(cooldownLeft) + "）" : "")
                .append('\n');
        if (character != null && !character.isEmpty()) {
            sb.append("今天的字: ").append(character)
                    .append("（").append("1".equals(response.get("learned_today")) ? "已认" : "还没认")
                    .append("）\n");
        }
        if (hasTvState) {
            sb.append("今日已用 ").append(duration(used))
                    .append(" · 电视: ").append(response.get("screen")).append('\n');
        }
        String status = response.get("status");
        if (status != null && !status.isEmpty()) {
            sb.append("电视当前: ").append(status).append('\n');
        }
        String cloudError = response.get("cloud_error");
        if (cloudError != null && !cloudError.isEmpty()) {
            sb.append("\n⚠️ 电视同步云端出错: ").append(cloudError);
        }
        showResult(sb.toString(), OK_COLOR);
    }

    private static void fillIfPresent(Map<String, String> response, String key, EditText view) {
        String value = response.get(key);
        if (value != null && !value.isEmpty()) {
            view.setText(value);
        }
    }

    private void showResult(final String text, final int color) {
        resultView.setText(text);
        resultView.setTextColor(color);
    }

    private static long parseLong(String value) {
        try {
            return value == null ? 0L : Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static String duration(long millis) {
        if (millis < 0) {
            return "不限";
        }
        long seconds = millis / 1000L;
        return String.format(Locale.getDefault(), "%d分%02d秒", seconds / 60L, seconds % 60L);
    }
}
