package com.awen.tvguard;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Map;

/**
 * 给家长手机 App 用的小接口。
 *
 * 电视上的界面只能看不能改, 改时间必须从手机来, 所以这里开一个极小的 TCP 服务:
 *
 *   GET  /status?token=xxx                 读当前设置和剩余时间
 *   POST /config?token=xxx&session=15&daily=30&cooldown=30
 *   POST /today/reset?token=xxx            把今日累计清零
 *
 * 返回是 key=value 的纯文本(每行一条), 不引第三方库也不写 JSON 解析:
 *   ok=1
 *   name=小宇
 *   session=15
 *   daily=30
 *   cooldown=30
 *   used_ms=558772
 *   remaining_ms=1241228
 *   cooldown_left_ms=0
 *   screen=亮屏
 *   status=本次 4分38秒/15分00秒
 *
 * 只在看护服务活着的时候监听(前台服务, 电视亮着就在)。
 */
final class RemoteConfigServer {
    private static RemoteConfigServer instance;

    private volatile boolean running = false;
    private ServerSocket serverSocket;
    private Thread acceptThread;

    private RemoteConfigServer() {
    }

    static synchronized RemoteConfigServer get() {
        if (instance == null) {
            instance = new RemoteConfigServer();
        }
        return instance;
    }

    synchronized void start(final Context context) {
        if (running) {
            return;
        }
        running = true;
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop(context.getApplicationContext());
            }
        }, "tvguard-remote");
        acceptThread.setDaemon(true);
        acceptThread.start();
        Log.i(Config.TAG, "手机配置接口已启动, 端口 " + Config.REMOTE_PORT);
    }

    synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (Exception ignored) {
            }
            serverSocket = null;
        }
    }

    private void acceptLoop(Context context) {
        try {
            ServerSocket server = new ServerSocket(Config.REMOTE_PORT);
            serverSocket = server;
            while (running) {
                Socket client = server.accept();
                try {
                    handle(context, client);
                } catch (Exception e) {
                    Log.w(Config.TAG, "处理手机请求失败", e);
                } finally {
                    try {
                        client.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception e) {
            if (running) {
                Log.w(Config.TAG, "手机配置接口停止", e);
            }
        }
    }

    private void handle(Context context, Socket client) throws Exception {
        client.setSoTimeout(5000);
        InputStream input = client.getInputStream();
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, "UTF-8"));
        String requestLine = reader.readLine();
        if (requestLine == null) {
            return;
        }
        String[] parts = requestLine.split(" ");
        String method = parts.length > 0 ? parts[0] : "";
        String target = parts.length > 1 ? parts[1] : "/";

        int contentLength = 0;
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0 && "content-length".equalsIgnoreCase(line.substring(0, colon).trim())) {
                try {
                    contentLength = Integer.parseInt(line.substring(colon + 1).trim());
                } catch (NumberFormatException ignored) {
                }
            }
        }
        StringBuilder body = new StringBuilder();
        if (contentLength > 0) {
            char[] buffer = new char[Math.min(contentLength, 4096)];
            int read = reader.read(buffer, 0, buffer.length);
            if (read > 0) {
                body.append(buffer, 0, read);
            }
        }

        int question = target.indexOf('?');
        String path = question < 0 ? target : target.substring(0, question);
        Map<String, String> params = parseParams(question < 0 ? "" : target.substring(question + 1));
        if (body.length() > 0) {
            params.putAll(parseParams(body.toString()));
        }

        String response = route(context, method, path, params);
        byte[] bytes = response.getBytes("UTF-8");
        OutputStream output = client.getOutputStream();
        output.write(("HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n").getBytes("UTF-8"));
        output.write(bytes);
        output.flush();
    }

    private String route(Context context, String method, String path, Map<String, String> params) {
        if (!Config.REMOTE_TOKEN.equals(params.get("token"))) {
            Log.w(Config.TAG, "手机配置接口: 口令不对, 已拒绝");
            return "ok=0\nerror=token\n";
        }
        if ("/status".equals(path)) {
            return status(context);
        }
        if ("/config".equals(path) && "POST".equalsIgnoreCase(method)) {
            return config(context, params);
        }
        if ("/today/reset".equals(path) && "POST".equalsIgnoreCase(method)) {
            DailyUsage.reset(context);
            GuardService.onLimitsChanged(context, false);
            Log.i(Config.TAG, "手机把今日累计清零了");
            return status(context);
        }
        return "ok=0\nerror=not_found\n";
    }

    private String config(Context context, Map<String, String> params) {
        boolean sessionChanged = ConfigApply.apply(context, params);

        // 顺带可以配云端地址/口令(留空字符串表示关掉云端)
        String cloud = params.get("cloud");
        String cloudToken = params.get("cloud_token");
        if (cloud != null || cloudToken != null) {
            Prefs.setCloud(context,
                    cloud == null ? Prefs.cloudUrl(context) : cloud,
                    cloudToken == null ? Prefs.cloudToken(context) : cloudToken);
            Log.i(Config.TAG, "云端配置地址: "
                    + (Prefs.cloudUrl(context).isEmpty() ? "(未启用)" : Prefs.cloudUrl(context)));
        }

        Log.i(Config.TAG, "手机改了设置: 单次 " + Prefs.limitMinutes(context)
                + " 分钟, 每日 " + DailyUsage.limitMinutes(context) + " 分钟, 间隔 "
                + Prefs.cooldownMinutes(context) + " 分钟, 今天的字 "
                + StudyWords.today(context)
                + (StudyWords.customToday(context).isEmpty() ? "(随机)" : "(指定)"));
        GuardService.onLimitsChanged(context, sessionChanged);
        return status(context);
    }

    private String status(Context context) {
        return StatusText.toText(context);
    }

    private static Integer parseInt(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Map<String, String> parseParams(String query) {
        Map<String, String> params = new HashMap<>();
        if (query == null || query.isEmpty()) {
            return params;
        }
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int equals = pair.indexOf('=');
            String key = equals < 0 ? pair : pair.substring(0, equals);
            String value = equals < 0 ? "" : pair.substring(equals + 1);
            try {
                params.put(URLDecoder.decode(key, "UTF-8"), URLDecoder.decode(value, "UTF-8"));
            } catch (Exception e) {
                params.put(key, value);
            }
        }
        return params;
    }
}
