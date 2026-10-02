package com.awen.tvguard;

import android.content.Context;

import java.util.Calendar;

/**
 * 禁看时段（机主 2026-10-02 定的两条）:
 *
 *   · **上学**: 早上 8 点以后不许看, 要上学 —— 默认周一到周五 08:00–16:00
 *     （放学回家后再按额度看）;
 *   · **睡觉**: 晚上 20 点以后不许看 —— 默认每天 20:00–24:00。
 *
 * 时段都能从手机改:
 *   POST /config?token=...&school_start=8&school_end=16&school_weekdays=1&night_start=20&night_end=24
 * `start >= end` 表示把这条关掉; 小时取 0..24。
 *
 * 家长解锁(parent pass, 提示页答数学题+密码)在这两条之上: 家长自己要看不拦(见 PlayGate)。
 */
final class QuietHours {
    private QuietHours() {
    }

    /** 现在是不是上学时段禁看 */
    static boolean blockedSchool(Context context) {
        int start = Prefs.schoolStartHour(context);
        int end = Prefs.schoolEndHour(context);
        if (!valid(start, end)) {
            return false;
        }
        Calendar now = Calendar.getInstance();
        if (Prefs.schoolWeekdaysOnly(context)) {
            int day = now.get(Calendar.DAY_OF_WEEK);
            if (day == Calendar.SATURDAY || day == Calendar.SUNDAY) {
                return false;
            }
        }
        return inWindow(now, start, end);
    }

    /** 现在是不是晚上该睡觉了 */
    static boolean blockedNight(Context context) {
        int start = Prefs.nightStartHour(context);
        int end = Prefs.nightEndHour(context);
        if (!valid(start, end)) {
            return false;
        }
        return inWindow(Calendar.getInstance(), start, end);
    }

    static boolean blocked(Context context) {
        return blockedSchool(context) || blockedNight(context);
    }

    /** 给提示页用的话; 都不在禁看时段返回 null */
    static String blockReason(Context context) {
        if (blockedSchool(context)) {
            return schoolMessage(context);
        }
        if (blockedNight(context)) {
            return nightMessage(context);
        }
        return null;
    }

    static String schoolMessage(Context context) {
        return "现在该上学啦\n\n（" + schoolText(context) + " 不能看电视）\n\n放学回来再看吧";
    }

    static String nightMessage(Context context) {
        return "该睡觉啦\n\n（" + nightText(context) + " 不能看电视）\n\n明天再看吧";
    }

    static String schoolText(Context context) {
        int start = Prefs.schoolStartHour(context);
        int end = Prefs.schoolEndHour(context);
        if (!valid(start, end)) {
            return "不限";
        }
        return (Prefs.schoolWeekdaysOnly(context) ? "周一到周五 " : "每天 ")
                + two(start) + ":00–" + two(end) + ":00";
    }

    static String nightText(Context context) {
        int start = Prefs.nightStartHour(context);
        int end = Prefs.nightEndHour(context);
        if (!valid(start, end)) {
            return "不限";
        }
        return "每天 " + two(start) + ":00–" + two(end) + ":00";
    }

    /** 状态上报用: "上学 08-16 工作日 / 睡觉 20-24" */
    static String describe(Context context) {
        return "上学 " + schoolText(context) + " / 睡觉 " + nightText(context);
    }

    private static boolean valid(int start, int end) {
        return start >= 0 && end <= 24 && start < end;
    }

    private static boolean inWindow(Calendar now, int start, int end) {
        int hour = now.get(Calendar.HOUR_OF_DAY);
        return hour >= start && hour < end;
    }

    private static String two(int hour) {
        return hour < 10 ? "0" + hour : String.valueOf(hour);
    }
}
