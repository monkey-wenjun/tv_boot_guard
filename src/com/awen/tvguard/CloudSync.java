package com.awen.tvguard;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;

/**
 * 云端配置同步。
 *
 * 家长在手机上改 -> 阿里云上的 tvguard-server(server/) -> 电视定时来拉。这样
 * 不用和电视在同一个局域网也能改设置。
 *
 * 电视这边只做两件事:
 *   1. 每 {@link #INTERVAL_MS} 拉一次 /api/config, 版本号变了就应用 —— 用的还是
 *      {@link ConfigApply}, 和局域网接口同一套规则;
 *   2. 顺手 POST /api/state 上报状态, 家长在手机上就能看到电视现在什么情况。
 *
 * 地址和口令由局域网接口写入(RemoteConfigServer 的 cloud= / cloud_token=),
 * 留空 = 不用云端, 只走局域网。
 */
final class CloudSync {
    private static final long INTERVAL_MS = 60_000L;
    private static final int TIMEOUT_MS = 8000;

    private static long lastSyncElapsed = 0L;
    private static volatile String lastError = "";

    private CloudSync() {
    }

    /** 最近一次同步失败的原因(空 = 正常), 会显示在手机端。 */
    static String lastError() {
        return lastError;
    }

    /** 服务 tick 里调用, 到点才真正发请求(不占主线程)。 */
    static void syncIfDue(Context context) {
        if (Prefs.cloudUrl(context).isEmpty() || Prefs.cloudToken(context).isEmpty()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastSyncElapsed < INTERVAL_MS) {
            return;
        }
        lastSyncElapsed = now;
        final Context app = context.getApplicationContext();
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    sync(app);
                } catch (Exception e) {
                    lastError = e.getClass().getSimpleName();
                    Log.w(Config.TAG, "云端同步失败", e);
                }
            }
        }, "tvguard-cloud");
        thread.setDaemon(true);
        thread.start();
    }

    private static void sync(Context context) throws Exception {
        String base = Prefs.cloudUrl(context);
        String token = Prefs.cloudToken(context);

        Map<String, String> config = request(context, base, token, "/api/config", "GET", null);
        if (config != null && "1".equals(config.get("ok"))) {
            int version = parseInt(config.get("version"));
            if (version != Prefs.cloudVersion(context)) {
                boolean sessionChanged = ConfigApply.apply(context, config);
                Prefs.setCloudVersion(context, version);
                Log.i(Config.TAG, "云端配置已更新到版本 " + version
                        + "(单次 " + Prefs.limitMinutes(context)
                        + " 分钟, 每日 " + DailyUsage.limitMinutes(context)
                        + " 分钟, 间隔 " + Prefs.cooldownMinutes(context)
                        + " 分钟, 今天的字 " + StudyWords.today(context) + ")");
                GuardService.onLimitsChanged(context, sessionChanged);
            }
            lastError = "";
        }

        // 顺手把状态报上去
        Map<String, String> state = StatusText.build(context);
        // 状态的回执里带着字库轮换的锚点(整库 + 起始日期 + 起始下标), 见到就存:
        // 这条每分钟都走一次, 所以不用等配置版本变化那一次拉取
        ConfigApply.applyRotation(context,
                request(context, base, token, "/api/state", "POST", state));
    }

    /**
     * 取一条云端数据（认字页的造句用）。没配服务器地址/令牌时返回 null。
     * 走 POST 表单：request() 会往 URL 尾巴上挂 ?format=text，GET 带参数会挂坏。
     */
    static Map<String, String> fetch(Context context, String path, Map<String, String> params) {
        String base = Prefs.cloudUrl(context);
        String token = Prefs.cloudToken(context);
        if (base == null || base.isEmpty() || token == null || token.isEmpty()) {
            return null;
        }
        try {
            return request(context, base, token, path, "POST", params);
        } catch (Exception e) {
            Log.w(Config.TAG, "取 " + path + " 失败: " + e);
            return null;
        }
    }

    private static Map<String, String> request(Context context, String base, String token,
            String path, String method, Map<String, String> body) throws Exception {
        String url = base;
        if (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        // 令牌只走请求头: URL 里的 query 会被 nginx 之类的前置代理记进访问日志
        url = url + path + "?format=text";
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setRequestMethod(method);
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("X-TvGuard-Token", token);
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type",
                        "application/x-www-form-urlencoded; charset=utf-8");
                StringBuilder form = new StringBuilder();
                for (Map.Entry<String, String> entry : body.entrySet()) {
                    if (form.length() > 0) {
                        form.append('&');
                    }
                    form.append(URLEncoder.encode(entry.getKey(), "UTF-8")).append('=')
                            .append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(),
                                    "UTF-8"));
                }
                OutputStream out = connection.getOutputStream();
                out.write(form.toString().getBytes("UTF-8"));
                out.flush();
                out.close();
            }
            int code = connection.getResponseCode();
            InputStream input = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            Map<String, String> result = new HashMap<>();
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
            return result;
        } finally {
            connection.disconnect();
        }
    }

    private static int parseInt(String value) {
        try {
            return value == null ? -1 : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
