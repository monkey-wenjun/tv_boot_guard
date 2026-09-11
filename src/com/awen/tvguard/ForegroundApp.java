package com.awen.tvguard;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;

/**
 * 判断某个应用当前是否在前台。
 *
 * 用的是 UsageStatsManager 而不是 ActivityManager.getRunningTasks —— 后者需要
 * 系统签名权限。UsageStats 需要用户在"有权查看使用情况的应用"里授权, 本项目
 * 安装时用 appops 直接授予:
 *   adb shell appops set com.awen.tvguard GET_USAGE_STATS allow
 * 没授权时查询结果为空, 这里返回 false, 调用方会退化成"盲目重试"。
 */
final class ForegroundApp {
    /** 只看最近这段时间的事件, 够判断当前前台是谁 */
    private static final long LOOKBACK_MS = 60000L;

    private ForegroundApp() {
    }

    static boolean isForeground(Context context, String packageName) {
        UsageStatsManager manager =
                (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
        if (manager == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        UsageEvents events = manager.queryEvents(now - LOOKBACK_MS, now);
        if (events == null) {
            return false;
        }
        UsageEvents.Event event = new UsageEvents.Event();
        String latestForeground = null;
        while (events.hasNextEvent()) {
            events.getNextEvent(event);
            if (event.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                latestForeground = event.getPackageName();
            }
        }
        return packageName.equals(latestForeground);
    }
}
