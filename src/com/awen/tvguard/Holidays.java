package com.awen.tvguard;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Calendar;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 法定节假日表（打包在 assets/holidays.txt，和手机 ROM 里那份同一份数据）:
 *
 * <pre>YYYY-MM-DD off|work 名称</pre>
 *
 * `off` = 放假（不上学）；`work` = 调休补课（哪怕周末也要上学）。表里没有的日期
 * 按普通周几算。机主 2026-10-03: "上学要判断是不是节假日, 不提醒节假日" ——
 * 上学禁看时段和开机问答都走这里的 {@link #isSchoolDay}。
 *
 * 这一层故意不碰 Android API（Context/AssetManager），好让
 * {@code tools/check-holidays.sh} 直接用 JDK 跑判断逻辑。
 */
final class Holidays {
    private static final Set<String> OFF = new HashSet<>();
    private static final Set<String> WORK = new HashSet<>();

    private Holidays() {
    }

    /** 读一份表，覆盖已有内容；空行 / 注释 / 格式不对的行直接跳过。 */
    static synchronized void load(InputStream in) throws IOException {
        Set<String> off = new HashSet<>();
        Set<String> work = new HashSet<>();
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        String line;
        while ((line = reader.readLine()) != null) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length < 2 || !parts[0].matches("\\d{4}-\\d{2}-\\d{2}")) {
                continue;
            }
            if ("off".equals(parts[1])) {
                off.add(parts[0]);
            } else if ("work".equals(parts[1])) {
                work.add(parts[0]);
            }
        }
        OFF.clear();
        OFF.addAll(off);
        WORK.clear();
        WORK.addAll(work);
    }

    static synchronized int size() {
        return OFF.size() + WORK.size();
    }

    static synchronized boolean isOff(String date) {
        return OFF.contains(date);
    }

    static synchronized boolean isWork(String date) {
        return WORK.contains(date);
    }

    /**
     * 这一天算不算上学日。
     *
     * @param weekdaysOnly 家长配的"上学时段只在周一到周五生效"
     * @param dayOfWeek    {@link Calendar#get(int)} 拿到的星期（SUNDAY..SATURDAY）
     */
    static boolean isSchoolDay(String date, boolean weekdaysOnly, int dayOfWeek) {
        if (isOff(date)) {
            return false;
        }
        if (isWork(date)) {
            return true;
        }
        return !weekdaysOnly || (dayOfWeek != Calendar.SATURDAY && dayOfWeek != Calendar.SUNDAY);
    }

    /** Calendar -> "YYYY-MM-DD"（本地时区）。 */
    static String dateKey(Calendar when) {
        return String.format(Locale.US, "%04d-%02d-%02d",
                when.get(Calendar.YEAR), when.get(Calendar.MONTH) + 1,
                when.get(Calendar.DAY_OF_MONTH));
    }
}
