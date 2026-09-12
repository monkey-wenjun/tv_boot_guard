package com.awen.tvguard;

import android.content.Context;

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
        return sessionChanged;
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
