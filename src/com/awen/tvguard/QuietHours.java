package com.awen.tvguard;

import android.content.Context;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.util.Calendar;

/**
 * 禁看时段（机主 2026-10-02 定的两条）:
 *
 *   · **上学**: 上学以后不许看 —— 默认周一到周五 08:30–16:00
 *     （放学回家后再按额度看）;
 *   · **睡觉**: 晚上 20 点以后不许看 —— 默认每天 20:00–24:00。
 *
 * 时段都能从手机改(起止支持 "16" 和 "16:30" 两种写法, 见 {@link ConfigApply#parseMinutes}):
 *   POST /config?token=...&school_start=8:30&school_end=16&school_weekdays=1&night_start=20&night_end=24
 * `start >= end` 表示把这条关掉; 时刻取 0..1440 分钟。
 *
 * 上学那条还要看节假日表(assets/holidays.txt, 机主 2026-10-03): 法定节假日当天
 * 不算上学日, 既不拦也不弹"该上学啦"; 调休补课的日子(表里 work)周末也算上学日。
 *
 * 家长解锁(parent pass, 提示页答数学题+密码)在这两条之上: 家长自己要看不拦(见 PlayGate)。
 */
final class QuietHours {
    /** 一天多少分钟, 也是时段的上界(24:00) */
    static final int MINUTES_IN_DAY = 24 * 60;

    /** assets/holidays.txt 只读一次(读不到也只试一次, 退回按周几判断) */
    private static volatile boolean holidaysLoaded;

    private QuietHours() {
    }

    /** 现在是不是上学时段禁看 */
    static boolean blockedSchool(Context context) {
        int start = Prefs.schoolStartMinutes(context);
        int end = Prefs.schoolEndMinutes(context);
        if (!valid(start, end)) {
            return false;
        }
        if (!isSchoolDay(context)) {
            return false;
        }
        return inWindow(Calendar.getInstance(), start, end);
    }

    /** 今天要不要上学: 周末、法定节假日都不上; 调休补课的日子(哪怕周末)要上 */
    static boolean isSchoolDay(Context context) {
        ensureHolidays(context);
        Calendar now = Calendar.getInstance();
        return Holidays.isSchoolDay(Holidays.dateKey(now),
                Prefs.schoolWeekdaysOnly(context), now.get(Calendar.DAY_OF_WEEK));
    }

    /** 现在是不是晚上该睡觉了 */
    static boolean blockedNight(Context context) {
        int start = Prefs.nightStartMinutes(context);
        int end = Prefs.nightEndMinutes(context);
        if (!valid(start, end)) {
            return false;
        }
        return inWindow(Calendar.getInstance(), start, end);
    }

    static boolean blocked(Context context) {
        return blockedSchool(context) || blockedNight(context);
    }

    /** 上学时段到底有没有开(关掉时"该上学"那套判断都该当没有) */
    static boolean schoolWindowOn(Context context) {
        return valid(Prefs.schoolStartMinutes(context), Prefs.schoolEndMinutes(context));
    }

    /** 现在是不是落在上学时段里(时段关着就永远 false) */
    static boolean inSchoolWindowNow(Context context) {
        return schoolWindowOn(context)
                && inWindow(Calendar.getInstance(), Prefs.schoolStartMinutes(context),
                        Prefs.schoolEndMinutes(context));
    }

    /**
     * 早饭这点是不是已经过了。截止时刻跟着上学开始时间走(默认 08:30),
     * 上学时段被关掉(start 超出 0..1440)时退回默认值, 免得把"问早饭"一起关掉。
     */
    static boolean breakfastTimePassed(Context context) {
        int cutoff = Prefs.schoolStartMinutes(context);
        if (cutoff <= 0 || cutoff >= MINUTES_IN_DAY) {
            cutoff = Config.DEFAULT_SCHOOL_START_MINUTES;
        }
        Calendar now = Calendar.getInstance();
        return now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE) >= cutoff;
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
        int start = Prefs.schoolStartMinutes(context);
        int end = Prefs.schoolEndMinutes(context);
        if (!valid(start, end)) {
            return "不限";
        }
        return (Prefs.schoolWeekdaysOnly(context) ? "周一到周五 " : "每天 ")
                + clock(start) + "–" + clock(end);
    }

    static String nightText(Context context) {
        int start = Prefs.nightStartMinutes(context);
        int end = Prefs.nightEndMinutes(context);
        if (!valid(start, end)) {
            return "不限";
        }
        return "每天 " + clock(start) + "–" + clock(end);
    }

    /** 状态上报用: "上学 08:30-16:00 工作日 / 睡觉 20:00-24:00" */
    static String describe(Context context) {
        String school = schoolText(context);
        if (schoolWindowOn(context) && !isSchoolDay(context)) {
            school += "(今天不上学)";
        }
        return "上学 " + school + " / 睡觉 " + nightText(context);
    }

    private static void ensureHolidays(Context context) {
        if (holidaysLoaded) {
            return;
        }
        synchronized (QuietHours.class) {
            if (holidaysLoaded) {
                return;
            }
            InputStream in = null;
            try {
                in = context.getAssets().open("holidays.txt");
                Holidays.load(in);
                Log.i(Config.TAG, "节假日表已加载: " + Holidays.size() + " 条");
            } catch (Exception e) {
                Log.w(Config.TAG, "节假日表读不到, 按普通周几判断", e);
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                }
            }
            holidaysLoaded = true;
        }
    }

    private static boolean valid(int start, int end) {
        return start >= 0 && end <= MINUTES_IN_DAY && start < end;
    }

    private static boolean inWindow(Calendar now, int start, int end) {
        int minuteOfDay = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        return minuteOfDay >= start && minuteOfDay < end;
    }

    /** "510" → "08:30", "1440" → "24:00" */
    private static String clock(int minutes) {
        int hour = minutes / 60;
        int minute = minutes % 60;
        return (hour < 10 ? "0" + hour : String.valueOf(hour))
                + ":" + (minute < 10 ? "0" + minute : String.valueOf(minute));
    }
}
