package com.awen.tvguard;

/**
 * 全局常量。
 *
 * 目标机: 海信 VIDAA 电视 (Android 11, 192.168.1.168)。
 * 关机入口是从系统 APK 的 manifest 里挖出来的, 改动前请先用 adb 验证。
 */
final class Config {
    static final String TAG = "TvGuard";

    /** 哔哩哔哩电视版(云视听小电视) */
    static final String BILIBILI_PACKAGE = "com.xiaodianshi.tv.yst";
    static final String BILIBILI_ACTIVITY = "com.xiaodianshi.tv.yst.ui.main.MainActivity";

    /** VIDAA 中间件关机广播, 宿主 TVServices 持有 android.permission.SHUTDOWN */
    static final String ACTION_VIDAA_SHUTDOWN = "com.jamdeo.intent.CAN_TV_API_SHUTDOWN";
    static final String VIDAA_MIDDLEWARE_PACKAGE = "com.jamdeo.tv.service";

    /** 海信系统设置里的息屏 Activity, exported 且不要求权限 */
    static final String ACTION_HISENSE_SCREEN_OFF = "com.hisense.action.SCREEN_SHUTDOWN";

    static final String PREFS_NAME = "tv_guard";
    static final String KEY_LIMIT_MINUTES = "limit_minutes";
    static final String KEY_STATUS = "status";
    static final String KEY_BOOT_SESSION = "boot_session";

    static final int DEFAULT_LIMIT_MINUTES = 15;

    static final long TICK_INTERVAL_MS = 5000L;

    private Config() {
    }
}
