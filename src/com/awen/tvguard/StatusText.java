package com.awen.tvguard;

import android.content.Context;
import android.os.PowerManager;

import java.util.LinkedHashMap;
import java.util.Map;

/** 电视当前状态, 局域网接口和云端上报共用同一份。 */
final class StatusText {
    private StatusText() {
    }

    static Map<String, String> build(Context context) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("name", Prefs.childName(context));
        map.put("session", String.valueOf(Prefs.limitMinutes(context)));
        map.put("daily", String.valueOf(DailyUsage.limitMinutes(context)));
        map.put("cooldown", String.valueOf(Prefs.cooldownMinutes(context)));
        map.put("used_ms", String.valueOf(DailyUsage.usedMs(context)));
        map.put("remaining_ms", String.valueOf(DailyUsage.remainingMs(context)));
        map.put("cooldown_left_ms", String.valueOf(PlayGate.cooldownRemainingMs(context)));
        map.put("character", StudyWords.today(context));
        map.put("custom_word", StudyWords.customToday(context));
        map.put("learned_today", StudyWords.learnedToday(context) ? "1" : "0");
        map.put("gate_pending", StudyWords.gatePending(context) ? "1" : "0");
        map.put("habit_pending", Prefs.habitPending(context) ? "1" : "0");
        map.put("habit", Prefs.habitAnswers(context));
        map.put("quiet_hours", QuietHours.describe(context));
        map.put("quiet_now", QuietHours.blocked(context)
                ? (QuietHours.blockedSchool(context) ? "上学" : "睡觉") : "");
        PowerManager powerManager = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        boolean interactive = powerManager != null && powerManager.isInteractive();
        map.put("screen", interactive ? "亮屏" : "待机");
        map.put("status", Prefs.status(context));
        String error = CloudSync.lastError();
        map.put("cloud_error", error == null ? "" : error);
        // 云端配置有没有写进这台电视(不带上口令本身)：排"字都不念"时先看这一行
        boolean cloudOn = !Prefs.cloudUrl(context).isEmpty()
                && !Prefs.cloudToken(context).isEmpty();
        map.put("cloud", cloudOn ? "已配置" : "没配");
        map.put("voice", HanziVoice.statusText(context)
                + "（缓存 " + HanziVoice.cachedCount(context) + " 条）");
        return map;
    }

    /** 拼成 key=value 纯文本(局域网接口和云端 text 格式都是这个)。 */
    static String toText(Context context) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : build(context).entrySet()) {
            sb.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
        }
        return "ok=1\n" + sb;
    }
}
