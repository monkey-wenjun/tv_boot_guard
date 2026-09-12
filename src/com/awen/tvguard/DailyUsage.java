package com.awen.tvguard;

import android.content.Context;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 每日累计用量。
 *
 * 单次计时管的是"一次亮屏最多看多久", 这里管的是"一天加起来最多看多久":
 * 累计值存在 SharedPreferences 里, 待机、进程被杀都不清零, 只有本地日期跨天
 * (零点)时才归零。
 */
final class DailyUsage {
    /** 上限设为 0 表示不限量 */
    static final int DISABLED = 0;

    private DailyUsage() {
    }

    static int limitMinutes(Context context) {
        return Prefs.dailyLimitMinutes(context);
    }

    static void setLimitMinutes(Context context, int minutes) {
        Prefs.setDailyLimitMinutes(context, Math.max(0, minutes));
    }

    /** 今天已经看了多久(毫秒), 跨天自动清零。 */
    static long usedMs(Context context) {
        rolloverIfNeeded(context);
        return Prefs.dailyUsedMs(context);
    }

    /** 累加今日用量。 */
    static void addMs(Context context, long millis) {
        if (millis <= 0L) {
            return;
        }
        rolloverIfNeeded(context);
        Prefs.setDailyUsedMs(context, Prefs.dailyUsedMs(context) + millis);
    }

    static void reset(Context context) {
        Prefs.setDailyDate(context, today());
        Prefs.setDailyUsedMs(context, 0L);
    }

    static boolean isExhausted(Context context) {
        int limit = limitMinutes(context);
        return limit > DISABLED && usedMs(context) >= limit * 60_000L;
    }

    /** 距离今日上限还剩多久, 不限量时返回 -1。 */
    static long remainingMs(Context context) {
        int limit = limitMinutes(context);
        if (limit <= DISABLED) {
            return -1L;
        }
        return Math.max(0L, limit * 60_000L - usedMs(context));
    }

    static String limitText(Context context) {
        int limit = limitMinutes(context);
        return limit <= DISABLED ? "不限" : Formats.duration(limit * 60_000L);
    }

    private static void rolloverIfNeeded(Context context) {
        String today = today();
        if (!today.equals(Prefs.dailyDate(context))) {
            Prefs.setDailyDate(context, today);
            Prefs.setDailyUsedMs(context, 0L);
        }
    }

    private static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }
}
