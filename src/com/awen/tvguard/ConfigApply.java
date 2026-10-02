package com.awen.tvguard;

import android.content.Context;
import android.util.Log;

import java.util.Map;

/**
 * 把一组配置项(来自手机, 局域网接口或云端接口都一样)落到本地。
 *
 * 局域网接口和云端同步共用这段逻辑, 免得两边规则跑偏(比如字只取前两个字、
 * 额度范围校验)。
 */
final class ConfigApply {
    private ConfigApply() {
    }

    /** 返回 true 表示单次额度变了 —— 调用方要重新计时。 */
    static boolean apply(Context context, Map<String, String> params) {
        boolean sessionChanged = false;

        Integer session = parseInt(params.get("session"));
        if (session != null) {
            int value = clamp(session, 1, 600);
            if (value != Prefs.limitMinutes(context)) {
                Prefs.setLimitMinutes(context, value);
                sessionChanged = true;
            }
        }
        Integer daily = parseInt(params.get("daily"));
        if (daily != null) {
            DailyUsage.setLimitMinutes(context, clamp(daily, 0, 1440));
        }
        Integer cooldown = parseInt(params.get("cooldown"));
        if (cooldown != null) {
            int value = clamp(cooldown, 0, 1440);
            Prefs.setCooldownMinutes(context, value);
            if (value == 0) {
                // 家长把间隔关了, 正在休息的那次也一并取消
                Prefs.setCooldownUntilWall(context, 0L);
            }
        }
        String word = params.get("word");
        if (word != null) {
            StudyWords.setToday(context, word);
        }
        // 服务端日期对时: "今天"以服务端为准(见 StudyWords.todayKey)
        String studyDate = params.get("study_date");
        if (studyDate != null && studyDate.matches("\\d{4}-\\d{2}-\\d{2}")) {
            Prefs.setStudyServerDate(context, studyDate);
        }
        Integer studyWait = parseInt(params.get("study_wait"));
        if (studyWait != null) {
            Prefs.setStudyWaitSeconds(context, clamp(studyWait, 0, 600));
        }
        // 禁看时段: 上学(默认工作日 8-16) / 睡觉(默认每天 20-24)
        Integer schoolStart = parseInt(params.get("school_start"));
        if (schoolStart != null) {
            Prefs.setSchoolStartHour(context, clamp(schoolStart, 0, 24));
        }
        Integer schoolEnd = parseInt(params.get("school_end"));
        if (schoolEnd != null) {
            Prefs.setSchoolEndHour(context, clamp(schoolEnd, 0, 24));
        }
        Integer schoolWeekdays = parseInt(params.get("school_weekdays"));
        if (schoolWeekdays != null) {
            Prefs.setSchoolWeekdaysOnly(context, schoolWeekdays != 0);
        }
        Integer nightStart = parseInt(params.get("night_start"));
        if (nightStart != null) {
            Prefs.setNightStartHour(context, clamp(nightStart, 0, 24));
        }
        Integer nightEnd = parseInt(params.get("night_end"));
        if (nightEnd != null) {
            Prefs.setNightEndHour(context, clamp(nightEnd, 0, 24));
        }
        applyRotation(context, params);
        return sessionChanged;
    }

    /**
     * 字库轮换的锚点(整库 + 起始日期 + 起始下标): 电视靠它自己算出"今天该是哪个
     * 字", 关一夜再开也不用先摆一个错的字等同步(见 {@link StudyWords}).
     *
     * 配置拉取和状态上报的响应里都会带, 见到就更新 —— 状态上报每分钟一次, 所以
     * 家长换了字库之后最多一分钟电视就能自己算对。
     */
    static void applyRotation(Context context, Map<String, String> params) {
        if (params == null) {
            return;
        }
        String start = params.get("word_start");
        String words = params.get("words");
        if (start == null || words == null || start.isEmpty() || words.isEmpty()) {
            return;
        }
        Integer offset = parseInt(params.get("word_offset"));
        int value = offset == null ? 0 : offset;
        if (start.equals(Prefs.studyLibraryStart(context))
                && value == Prefs.studyLibraryOffset(context)
                && words.equals(Prefs.studyLibraryWords(context))) {
            return;
        }
        Prefs.setStudyLibrary(context, start, value, words);
        Log.i(Config.TAG, "字库锚点已更新: 从 " + start + " 起每天一个字(起点下标 "
                + value + ", 共 " + words.length() + " 字), 今天要认 "
                + StudyWords.today(context));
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

    private static int clamp(int value, int low, int high) {
        return Math.max(low, Math.min(high, value));
    }
}
