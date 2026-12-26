package com.awen.tvguard;

import android.content.Context;
import android.content.SharedPreferences;

/** SharedPreferences 读写封装, 避免各处重复拼 key。 */
final class Prefs {
    private Prefs() {
    }

    static int limitMinutes(Context context) {
        return prefs(context).getInt(Config.KEY_LIMIT_MINUTES, Config.DEFAULT_LIMIT_MINUTES);
    }

    static void setLimitMinutes(Context context, int minutes) {
        prefs(context).edit().putInt(Config.KEY_LIMIT_MINUTES, minutes).apply();
    }

    static String status(Context context) {
        return prefs(context).getString(Config.KEY_STATUS, "暂无状态");
    }

    static void setStatus(Context context, String status) {
        prefs(context).edit().putString(Config.KEY_STATUS, status).apply();
    }

    /** 本次开机的标识, 用来判断开机广播/持久化任务是不是已经处理过了。 */
    static long bootSession(Context context) {
        return prefs(context).getLong(Config.KEY_BOOT_SESSION, 0L);
    }

    static void setBootSession(Context context, long bootSession) {
        prefs(context).edit().putLong(Config.KEY_BOOT_SESSION, bootSession).apply();
    }

    /** 本轮计时的起点(相对开机时间)。进程被杀后靠它把计时接回来。 */
    static long countStartedElapsed(Context context) {
        return prefs(context).getLong(Config.KEY_COUNT_STARTED_ELAPSED, 0L);
    }

    static void setCountStartedElapsed(Context context, long elapsed) {
        prefs(context).edit().putLong(Config.KEY_COUNT_STARTED_ELAPSED, elapsed).apply();
    }

    /** 心跳: 最近一次服务还活着的时刻。 */
    static long lastTickElapsed(Context context) {
        return prefs(context).getLong(Config.KEY_LAST_TICK_ELAPSED, 0L);
    }

    static void setLastTickElapsed(Context context, long elapsed) {
        prefs(context).edit().putLong(Config.KEY_LAST_TICK_ELAPSED, elapsed).apply();
    }

    /** 每日累计上限(分钟), 0 表示不限 */
    static int dailyLimitMinutes(Context context) {
        return prefs(context).getInt(Config.KEY_DAILY_LIMIT_MINUTES,
                Config.DEFAULT_DAILY_LIMIT_MINUTES);
    }

    static void setDailyLimitMinutes(Context context, int minutes) {
        prefs(context).edit().putInt(Config.KEY_DAILY_LIMIT_MINUTES, minutes).apply();
    }

    /** 今日已累计的亮屏时长(毫秒), 跨天由 DailyUsage 负责清零 */
    static long dailyUsedMs(Context context) {
        return prefs(context).getLong(Config.KEY_DAILY_USED_MS, 0L);
    }

    static void setDailyUsedMs(Context context, long millis) {
        prefs(context).edit().putLong(Config.KEY_DAILY_USED_MS, millis).apply();
    }

    /** 累计值所属的本地日期(yyyy-MM-dd) */
    static String dailyDate(Context context) {
        return prefs(context).getString(Config.KEY_DAILY_DATE, "");
    }

    static void setDailyDate(Context context, String date) {
        prefs(context).edit().putString(Config.KEY_DAILY_DATE, date).apply();
    }

    /** 两次观看之间的最小间隔(分钟), 0 表示不限制 */
    static int cooldownMinutes(Context context) {
        return prefs(context).getInt(Config.KEY_COOLDOWN_MINUTES, Config.DEFAULT_COOLDOWN_MINUTES);
    }

    static void setCooldownMinutes(Context context, int minutes) {
        prefs(context).edit().putInt(Config.KEY_COOLDOWN_MINUTES, minutes).apply();
    }

    /** 这次休息到什么时候(墙钟毫秒), 0 表示不在休息 */
    static long cooldownUntilWall(Context context) {
        return prefs(context).getLong(Config.KEY_COOLDOWN_UNTIL_WALL, 0L);
    }

    static void setCooldownUntilWall(Context context, long wallMillis) {
        prefs(context).edit().putLong(Config.KEY_COOLDOWN_UNTIL_WALL, wallMillis).apply();
    }

    /** 到点提示页的关机倒计时(秒), 家长可改(默认 5 分钟) */
    static int blockCountdownSeconds(Context context) {
        return prefs(context).getInt(Config.KEY_BLOCK_COUNTDOWN_SECONDS,
                Config.DEFAULT_BLOCK_COUNTDOWN_SECONDS);
    }

    static void setBlockCountdownSeconds(Context context, int seconds) {
        prefs(context).edit().putInt(Config.KEY_BLOCK_COUNTDOWN_SECONDS, seconds).apply();
    }

    /** 家长解锁密码(纯数字) */
    static String parentPassword(Context context) {
        String password = prefs(context).getString(Config.KEY_PARENT_PASSWORD,
                Config.DEFAULT_PARENT_PASSWORD);
        return password == null ? "" : password.trim();
    }

    static void setParentPassword(Context context, String password) {
        prefs(context).edit().putString(Config.KEY_PARENT_PASSWORD, password).apply();
    }

    /** 解锁一次放行多少分钟 */
    static int parentPassMinutes(Context context) {
        return prefs(context).getInt(Config.KEY_PARENT_PASS_MINUTES,
                Config.DEFAULT_PARENT_PASS_MINUTES);
    }

    static void setParentPassMinutes(Context context, int minutes) {
        prefs(context).edit().putInt(Config.KEY_PARENT_PASS_MINUTES, minutes).apply();
    }

    /** 家长放行到什么时候(墙钟毫秒), 0 表示没放行 */
    static long parentPassUntilWall(Context context) {
        return prefs(context).getLong(Config.KEY_PARENT_PASS_UNTIL_WALL, 0L);
    }

    static void setParentPassUntilWall(Context context, long wallMillis) {
        prefs(context).edit().putLong(Config.KEY_PARENT_PASS_UNTIL_WALL, wallMillis).apply();
    }

    /** 家长放行还剩多久(毫秒), 0 表示没在放行 */
    static long parentPassLeftMs(Context context) {
        long until = parentPassUntilWall(context);
        if (until <= 0L) {
            return 0L;
        }
        return Math.max(0L, until - System.currentTimeMillis());
    }

    /** 最近一次"认完字"的日期(yyyy-MM-dd), 当天不再拦 */
    static String studyLearnedDate(Context context) {
        return prefs(context).getString(Config.KEY_STUDY_LEARNED_DATE, "");
    }

    static void setStudyLearnedDate(Context context, String date) {
        prefs(context).edit().putString(Config.KEY_STUDY_LEARNED_DATE, date).apply();
    }

    /** 这一轮认字页是不是还没过(每次开机/唤醒重新武装) */
    static boolean studyGatePending(Context context) {
        return prefs(context).getBoolean(Config.KEY_STUDY_GATE_PENDING, false);
    }

    static void setStudyGatePending(Context context, boolean pending) {
        prefs(context).edit().putBoolean(Config.KEY_STUDY_GATE_PENDING, pending).apply();
    }

    /** 触发认字页的包名(认完后回到这个 App) */
    static String gateReturnPackage(Context context) {
        return prefs(context).getString(Config.KEY_GATE_RETURN_PACKAGE, "");
    }

    static void setGateReturnPackage(Context context, String packageName) {
        prefs(context).edit()
                .putString(Config.KEY_GATE_RETURN_PACKAGE, packageName == null ? "" : packageName)
                .apply();
    }

    /** 开机问答(早饭/刷牙/上学时间)还没过 */
    static boolean habitPending(Context context) {
        return prefs(context).getBoolean(Config.KEY_HABIT_PENDING, false);
    }

    static void setHabitPending(Context context, boolean pending) {
        prefs(context).edit().putBoolean(Config.KEY_HABIT_PENDING, pending).apply();
    }

    /** 开机问答答了什么, 形如 "早饭=是 刷牙=没有" */
    static String habitAnswers(Context context) {
        String value = prefs(context).getString(Config.KEY_HABIT_ANSWERS, "");
        return value == null ? "" : value;
    }

    static void setHabitAnswers(Context context, String answers) {
        prefs(context).edit().putString(Config.KEY_HABIT_ANSWERS, answers).apply();
    }

    /** 上学禁看时段: 起止时刻(一天里的分钟数 0..1440), start >= end 表示关掉 */
    static int schoolStartMinutes(Context context) {
        return prefs(context).getInt(Config.KEY_SCHOOL_START_MINUTES,
                Config.DEFAULT_SCHOOL_START_MINUTES);
    }

    static void setSchoolStartMinutes(Context context, int minutes) {
        prefs(context).edit().putInt(Config.KEY_SCHOOL_START_MINUTES, minutes).apply();
    }

    static int schoolEndMinutes(Context context) {
        return prefs(context).getInt(Config.KEY_SCHOOL_END_MINUTES,
                Config.DEFAULT_SCHOOL_END_MINUTES);
    }

    static void setSchoolEndMinutes(Context context, int minutes) {
        prefs(context).edit().putInt(Config.KEY_SCHOOL_END_MINUTES, minutes).apply();
    }

    /** 上学时段只在周一到周五生效 */
    static boolean schoolWeekdaysOnly(Context context) {
        return prefs(context).getBoolean(Config.KEY_SCHOOL_WEEKDAYS_ONLY,
                Config.DEFAULT_SCHOOL_WEEKDAYS_ONLY);
    }

    static void setSchoolWeekdaysOnly(Context context, boolean weekdaysOnly) {
        prefs(context).edit().putBoolean(Config.KEY_SCHOOL_WEEKDAYS_ONLY, weekdaysOnly).apply();
    }

    /** 睡觉禁看时段: 起止时刻(一天里的分钟数 0..1440), start >= end 表示关掉 */
    static int nightStartMinutes(Context context) {
        return prefs(context).getInt(Config.KEY_NIGHT_START_MINUTES,
                Config.DEFAULT_NIGHT_START_MINUTES);
    }

    static void setNightStartMinutes(Context context, int minutes) {
        prefs(context).edit().putInt(Config.KEY_NIGHT_START_MINUTES, minutes).apply();
    }

    static int nightEndMinutes(Context context) {
        return prefs(context).getInt(Config.KEY_NIGHT_END_MINUTES,
                Config.DEFAULT_NIGHT_END_MINUTES);
    }

    static void setNightEndMinutes(Context context, int minutes) {
        prefs(context).edit().putInt(Config.KEY_NIGHT_END_MINUTES, minutes).apply();
    }

    /** 家长在手机上指定的字 + 它属于哪一天(0/空 = 没指定, 用系统随机) */
    static String studyCustomDate(Context context) {
        return prefs(context).getString(Config.KEY_STUDY_CUSTOM_DATE, "");
    }

    static String studyCustomWord(Context context) {
        return prefs(context).getString(Config.KEY_STUDY_CUSTOM_WORD, "");
    }

    static void setStudyCustom(Context context, String date, String word) {
        prefs(context).edit()
                .putString(Config.KEY_STUDY_CUSTOM_DATE, date)
                .putString(Config.KEY_STUDY_CUSTOM_WORD, word)
                .apply();
    }

    /** 服务端同步下来的"今天"(yyyy-MM-dd), 空 = 没有云端对时 */
    static String studyServerDate(Context context) {
        return prefs(context).getString(Config.KEY_STUDY_SERVER_DATE, "");
    }

    static long studyServerDateAt(Context context) {
        return prefs(context).getLong(Config.KEY_STUDY_SERVER_DATE_AT, 0L);
    }

    static void setStudyServerDate(Context context, String date) {
        prefs(context).edit()
                .putString(Config.KEY_STUDY_SERVER_DATE, date)
                .putLong(Config.KEY_STUDY_SERVER_DATE_AT, System.currentTimeMillis())
                .apply();
    }

    /** 服务端字库轮换的锚点: 整库(单字连成一串) + 起始日期 + 起始下标 */
    static String studyLibraryWords(Context context) {
        return prefs(context).getString(Config.KEY_STUDY_LIB_WORDS, "");
    }

    static String studyLibraryStart(Context context) {
        return prefs(context).getString(Config.KEY_STUDY_LIB_START, "");
    }

    static int studyLibraryOffset(Context context) {
        return prefs(context).getInt(Config.KEY_STUDY_LIB_OFFSET, 0);
    }

    static void setStudyLibrary(Context context, String start, int offset, String words) {
        prefs(context).edit()
                .putString(Config.KEY_STUDY_LIB_START, start == null ? "" : start.trim())
                .putInt(Config.KEY_STUDY_LIB_OFFSET, offset)
                .putString(Config.KEY_STUDY_LIB_WORDS, words == null ? "" : words)
                .apply();
    }

    /** "我学会啦"要等多少秒才能点 */
    static int studyWaitSeconds(Context context) {
        return prefs(context).getInt(Config.KEY_STUDY_WAIT_SECONDS,
                Config.DEFAULT_STUDY_WAIT_SECONDS);
    }

    static void setStudyWaitSeconds(Context context, int seconds) {
        prefs(context).edit().putInt(Config.KEY_STUDY_WAIT_SECONDS, seconds).apply();
    }

    /** 云端配置服务的地址(空 = 不用云端) */
    /** 已经认过的字（空格分隔，最多留 80 个，新的在后） */
    static String learnedWords(Context context) {
        return prefs(context).getString("learned_words", "");
    }

    static void appendLearnedWord(Context context, String word) {
        if (word == null || word.trim().isEmpty()) {
            return;
        }
        String value = word.trim().length() > 1 ? word.trim().substring(0, 1) : word.trim();
        java.util.List<String> list = new java.util.ArrayList<>();
        for (String part : learnedWords(context).split("\\s+")) {
            if (!part.isEmpty() && !part.equals(value) && !list.contains(part)) {
                list.add(part);
            }
        }
        list.add(value);
        while (list.size() > 80) {
            list.remove(0);
        }
        StringBuilder sb = new StringBuilder();
        for (String part : list) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(part);
        }
        prefs(context).edit().putString("learned_words", sb.toString()).apply();
    }

    /** 孩子怎么称呼：家长在配置里填的优先，没填用 {@link Config#DEFAULT_WATCHER_NAME} */
    static String childName(Context context) {
        String name = prefs(context).getString("child_name", "");
        if (name == null || name.trim().isEmpty()) {
            return Config.DEFAULT_WATCHER_NAME;
        }
        return name.trim();
    }

    static void setChildName(Context context, String name) {
        prefs(context).edit().putString("child_name", name == null ? "" : name.trim()).apply();
    }

    static String cloudUrl(Context context) {
        return prefs(context).getString(Config.KEY_CLOUD_URL, "");
    }

    /** 电视这条设备的口令 */
    static String cloudToken(Context context) {
        return prefs(context).getString(Config.KEY_CLOUD_TOKEN, "");
    }

    static void setCloud(Context context, String url, String token) {
        prefs(context).edit()
                .putString(Config.KEY_CLOUD_URL, url == null ? "" : url.trim())
                .putString(Config.KEY_CLOUD_TOKEN, token == null ? "" : token.trim())
                .apply();
    }

    /** 已经应用过的云端配置版本, 用来判断要不要重新应用 */
    static int cloudVersion(Context context) {
        return prefs(context).getInt(Config.KEY_CLOUD_VERSION, -1);
    }

    static void setCloudVersion(Context context, int version) {
        prefs(context).edit().putInt(Config.KEY_CLOUD_VERSION, version).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(Config.PREFS_NAME, Context.MODE_PRIVATE);
    }
}
