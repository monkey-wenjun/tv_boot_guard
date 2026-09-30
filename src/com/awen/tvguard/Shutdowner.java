package com.awen.tvguard;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 电视关机的三种手段。
 *
 * 普通应用拿不到 android.permission.SHUTDOWN (protectionLevel 为
 * signature|privileged), 所以只能借系统应用留出的公开入口:
 *   1. VIDAA 中间件广播 —— 不换画面, 能成最好;
 *   2. shell 命令 (svc power shutdown / reboot -p) —— 2026-09-30 实测这台 ROM 上
 *      真正把电视关掉的是它之后(第 1 招只判"还亮着"); 排在息屏页前面, 是因为
 *      息屏页会把画面清成一张黑页, 小孩看到的是"提示页没了"而不是"正在关机";
 *   3. 海信息屏 Activity —— 兜底, 只灭屏。
 */
final class Shutdowner {
    private Shutdowner() {
    }

    /** 第 1 招: 通知 VIDAA 中间件关机。 */
    static void sendVidaaShutdownBroadcast(Context context) {
        Intent intent = new Intent(Config.ACTION_VIDAA_SHUTDOWN);
        intent.setPackage(Config.VIDAA_MIDDLEWARE_PACKAGE);
        context.sendBroadcast(intent);
        Log.i(Config.TAG, "已发送 VIDAA 关机广播: " + Config.ACTION_VIDAA_SHUTDOWN);
    }

    /** 第 2 招: 拉起海信的息屏界面。 */
    static void startHisenseScreenOff(Context context) {
        Intent intent = new Intent(Config.ACTION_HISENSE_SCREEN_OFF);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
            Log.i(Config.TAG, "已拉起海信息屏界面");
        } catch (Exception e) {
            Log.w(Config.TAG, "拉起海信息屏界面失败", e);
        }
    }

    /** 第 3 招: 直接调系统命令。 */
    static void execSystemCommands() {
        execSilently("svc power shutdown");
        execSilently("reboot -p");
    }

    private static void execSilently(String command) {
        try {
            Runtime.getRuntime().exec(new String[]{"sh", "-c", command});
            Log.i(Config.TAG, "已执行命令: " + command);
        } catch (Exception e) {
            Log.w(Config.TAG, "命令执行失败: " + command, e);
        }
    }
}
