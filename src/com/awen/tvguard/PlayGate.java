package com.awen.tvguard;

import android.content.Context;

/**
 * "现在能不能看" 的判定: 电视这边到点/还没到间隔时间时, 谁都不许改, 只能看提示。
 *
 * 三条规则:
 *   1. 家长刚在提示页上解锁过(数学题 + 家长密码) -> 放行 N 分钟, 期间看护不管;
 *   2. 禁看时段: 上学(默认工作日 8-16) / 睡觉(默认每天 20-24) -> 不能看;
 *   3. 今日累计用完 -> 今天不能再看了;
 *   4. 上一次结束后的间隔时间(默认 30 分钟)没到 -> 还不能看;
 *   5. 都通过 -> 允许拉起哔哩哔哩。
 */
final class PlayGate {
    private PlayGate() {
    }

    /** 允许看返回 null, 否则返回要显示在电视上的提示文字。 */
    static String blockReason(Context context) {
        if (Prefs.parentPassLeftMs(context) > 0L) {
            return null;      // 家长自己解锁了, 这段时间谁都不拦
        }
        String quiet = QuietHours.blockReason(context);
        if (quiet != null) {
            return quiet;     // 该上学 / 该睡觉了, 这个时段不许看
        }
        if (DailyUsage.isExhausted(context)) {
            return "今天的时间已经用完啦\n\n明天再来吧\n（每天 0 点自动重置）";
        }
        long remaining = cooldownRemainingMs(context);
        if (remaining > 0) {
            return "休息一下\n\n还要等 " + Formats.duration(remaining) + " 才能再看";
        }
        return null;
    }

    static long cooldownRemainingMs(Context context) {
        long until = Prefs.cooldownUntilWall(context);
        if (until <= 0L) {
            return 0L;
        }
        return Math.max(0L, until - System.currentTimeMillis());
    }

    /** 一轮看完, 开始计时休息。间隔设为 0 时不生效。 */
    static void startCooldown(Context context) {
        int minutes = Prefs.cooldownMinutes(context);
        if (minutes <= 0) {
            Prefs.setCooldownUntilWall(context, 0L);
            return;
        }
        long until = System.currentTimeMillis() + minutes * 60_000L;
        Prefs.setCooldownUntilWall(context, until);
    }
}
