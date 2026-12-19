package com.awen.tvguard;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

/**
 * 电视系统的"开机/唤醒首屏"设置 —— 看护现在**要求它不是自己**。
 *
 * 这台海信 ROM 把"上次遥控器用的应用"记在 system 设置
 * {@code settings_startup_source_custom_pkg_key} 里, 待机唤醒(STR resume)后 0.1 秒
 * 就照着它冷启动那个应用:
 *   AppSwitchManager: needStartLauncherForStr for startUpSource :2304
 *   AppSwitchManager: startAppActivity pkgName:com.xiaodianshi.tv.yst
 *
 * 以前为了躲"哔哩哔哩在断网窗口里被冷启动 → 卡在加载失败页", 我们把它指到看护,
 * 让看护等网络就绪再拉哔哩哔哩。代价就是机主 2026-12-19 说的那句:
 * "电视开机停留在启动界面" —— 每次开机/唤醒都先撞看护页, 大人用电视也被拦。
 * 现在看护不再自启, 这一项应该指向桌面({@link Config#HOME_LAUNCHER_PACKAGE});
 * 断网窗口那条改成由 {@link GuardService#trackNetwork} 兜: 服务一旦发现哔哩哔哩是
 * 在没网的时候起来的, 网络通了就重启它一次。
 *
 * 注意: 普通应用**写不进**这个键 —— AOSP 的 SettingsProvider 只放行
 * Settings.System.PUBLIC_SETTINGS 里的键, 其余对 targetSdk > 22 的应用直接抛
 * IllegalArgumentException。所以这里只做核对与提示, 真正改的是 adb 或 199 巡检:
 *   adb shell settings put system settings_startup_source_custom_pkg_key com.gathin.tvhome
 */
final class StartupSource {
    private static final String KEY = "settings_startup_source_custom_pkg_key";
    /** 周期性核对: ROM 会按"最近用过的应用"自己改写它 */
    private static final long CHECK_INTERVAL_MS = 5 * 60 * 1000L;

    private static long lastCheckElapsed = 0L;
    private static boolean warned = false;

    private StartupSource() {
    }

    /** 这个键现在的值(取不到返回空串)。 */
    static String current(Context context) {
        try {
            String value = Settings.System.getString(context.getContentResolver(), KEY);
            return value == null || "null".equals(value) ? "" : value;
        } catch (Exception e) {
            Log.w(Config.TAG, "读取唤醒启动项失败", e);
            return "";
        }
    }

    /** 开机/唤醒还会先把看护拉起来吗(= 这一项仍指着我们)。 */
    static boolean stillPointsAtUs(Context context) {
        return Config.PACKAGE_NAME.equals(current(context));
    }

    /** 给状态页看的一句话。 */
    static String describe(Context context) {
        String value = current(context);
        if (value.isEmpty()) {
            return "系统默认";
        }
        if (Config.HOME_LAUNCHER_PACKAGE.equals(value)) {
            return "电视桌面 ✓";
        }
        if (Config.PACKAGE_NAME.equals(value)) {
            return "还是看护(该改回桌面)";
        }
        return value;
    }

    /** 状态页那行的颜色: 是我们期望的就绿, 还指着看护就红。 */
    static int tintColor(Context context) {
        String value = current(context);
        if (Config.PACKAGE_NAME.equals(value)) {
            return Theme.CORAL;
        }
        return Theme.MINT;
    }

    /** 服务 tick 里定期核对, 还指着看护时给出提示。 */
    static void checkIfDue(Context context) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastCheckElapsed < CHECK_INTERVAL_MS) {
            return;
        }
        lastCheckElapsed = now;
        check(context);
    }

    /** 核对一次; 还指着看护就提醒(每次进程只提醒一次, 免得刷屏)。 */
    static boolean check(Context context) {
        if (!stillPointsAtUs(context)) {
            warned = false;
            return true;
        }
        if (!warned) {
            warned = true;
            Log.w(Config.TAG, "唤醒启动项还指着看护, 电视开机/唤醒会先撞看护页。改回桌面: "
                    + "adb shell settings put system " + KEY + " "
                    + Config.HOME_LAUNCHER_PACKAGE);
        }
        return false;
    }
}
