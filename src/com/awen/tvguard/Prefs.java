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

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(Config.PREFS_NAME, Context.MODE_PRIVATE);
    }
}
