package com.awen.tvguard;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;

import java.util.List;

/**
 * 判断某个应用当前是否在前台。
 *
 * 用的是 UsageStatsManager 而不是 ActivityManager.getRunningTasks —— 后者需要
 * 系统签名权限。UsageStats 需要用户在"有权查看使用情况的应用"里授权, 本项目
 * 安装时用 appops 直接授予:
 *   adb shell appops set com.awen.tvguard GET_USAGE_STATS allow
 *
 * 注意一个坑: MOVE_TO_FOREGROUND 只在"切换"时产生。如果哔哩哔哩一直在前台看,
 * 很久都不会有新事件 —— 按"最近 N 秒里有没有它的前台事件"去判断会误判成"不在
 * 前台"(踩过: 到点该等这一集播完时被判成没在看, 于是直接关机)。所以这里在内存
 * 里维护"当前前台是谁": 首次查一整天, 之后每个 tick 只增量查最近几秒。
 */
final class ForegroundApp {
    /** 首次查询往前翻多久 */
    private static final long INITIAL_LOOKBACK_MS = 24 * 60 * 60 * 1000L;
    /** 增量查询时往前重叠一点, 免得漏掉边界事件 */
    private static final long OVERLAP_MS = 5000L;
    /** 查历史用的窗口(给关机兜底判断"什么时候进的前台") */
    private static final long HISTORY_MS = 10 * 60 * 1000L;

    private static String currentPackage;
    private static long lastQueryWall = 0L;

    private ForegroundApp() {
    }

    static synchronized boolean isForeground(Context context, String packageName) {
        return packageName.equals(currentPackage(context));
    }

    /** 内存里维护的当前前台应用, 没有数据时返回 null。 */
    static synchronized String currentPackage(Context context) {
        UsageStatsManager manager =
                (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
        if (manager == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        long from = lastQueryWall == 0L ? now - INITIAL_LOOKBACK_MS : lastQueryWall - OVERLAP_MS;
        UsageEvents events = manager.queryEvents(from, now);
        if (events != null) {
            UsageEvents.Event event = new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(event);
                if (event.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    currentPackage = event.getPackageName();
                }
            }
        }
        lastQueryWall = now;
        if (currentPackage == null) {
            // 一整天都没有前台事件(极罕见), 退回按"最近使用时间"猜
            currentPackage = guessFromUsageStats(manager, now - INITIAL_LOOKBACK_MS, now);
        }
        return currentPackage;
    }

    private static String guessFromUsageStats(UsageStatsManager manager, long begin, long end) {
        List<UsageStats> stats = manager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, begin, end);
        if (stats == null) {
            return null;
        }
        String best = null;
        long bestTime = 0L;
        for (UsageStats stat : stats) {
            if (stat.getLastTimeUsed() > bestTime) {
                bestTime = stat.getLastTimeUsed();
                best = stat.getPackageName();
            }
        }
        return best;
    }

    /**
     * 某个包最近一次进入前台的时刻(墙钟毫秒), 0 表示这段时间里没进过前台。
     *
     * 用来判断"哔哩哔哩是不是在断网那几秒里被冷启动的" —— 是的话, 网络恢复后
     * 必须换进程重启它, 否则它会一直停在网络错误页。
     */
    static long lastForegroundWall(Context context, String packageName) {
        UsageStatsManager manager =
                (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
        if (manager == null) {
            return 0L;
        }
        long now = System.currentTimeMillis();
        UsageEvents events = manager.queryEvents(now - HISTORY_MS, now);
        if (events == null) {
            return 0L;
        }
        UsageEvents.Event event = new UsageEvents.Event();
        long latest = 0L;
        while (events.hasNextEvent()) {
            events.getNextEvent(event);
            if (event.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND
                    && packageName.equals(event.getPackageName())) {
                latest = Math.max(latest, event.getTimeStamp());
            }
        }
        return latest;
    }
}
