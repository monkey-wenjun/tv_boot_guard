package com.awen.tvguard;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

/**
 * 让 ROM 在待机唤醒(STR resume)时拉起的是看护, 而不是哔哩哔哩。
 *
 * 唤醒日志里 ROM 是这么干的:
 *   AppSwitchManager: needStartLauncherForStr for startUpSource :2304
 *   AppSwitchManager: startAppActivity pkgName:com.xiaodianshi.tv.yst
 * 这个 "startUpSource" 存在 system 设置 `settings_startup_source_custom_pkg_key`
 * 里 —— 遥控器上用哪个应用, 它就记哪个。
 *
 * 如果它是哔哩哔哩, ROM 会在恢复后 0.1 秒就把它冷启动, 而这时网卡根本没连上
 * (ROM 每次恢复都执行 native_reset_ethernet_interface, 实测 4 秒后才恢复),
 * 哔哩哔哩就卡在「加载失败，按OK键重试或检查网络连接」。
 *
 * 改成看护之后: 唤醒 -> ROM 拉起看护 -> 看护等网络真正连通 -> 再拉起哔哩哔哩,
 * 哔哩哔哩永远碰不到那个断网窗口。
 *
 * 注意: 普通应用**写不进**这个键 —— AOSP 的 SettingsProvider 只放行
 * Settings.System.PUBLIC_SETTINGS 里的键, 其余对 targetSdk > 22 的应用直接抛
 * IllegalArgumentException。所以只能靠 adb 或电视自己的设置界面设一次:
 *   adb shell settings put system settings_startup_source_custom_pkg_key com.awen.tvguard
 * 这里只做核对与提示。
 */
final class StartupSource {
    private static final String KEY = "settings_startup_source_custom_pkg_key";
    /** 周期性核对: ROM 可能在别处把它改回去 */
    private static final long CHECK_INTERVAL_MS = 5 * 60 * 1000L;

    private static long lastCheckElapsed = 0L;
    private static boolean warned = false;

    private StartupSource() {
    }

    /** 唤醒时 ROM 要拉起的应用是不是我们。 */
    static boolean isUs(Context context) {
        try {
            String current = Settings.System.getString(context.getContentResolver(), KEY);
            return Config.PACKAGE_NAME.equals(current);
        } catch (Exception e) {
            Log.w(Config.TAG, "读取唤醒启动项失败", e);
            return false;
        }
    }

    /** 服务 tick 里定期核对, 被 ROM 改回去时给出提示。 */
    static void checkIfDue(Context context) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastCheckElapsed < CHECK_INTERVAL_MS) {
            return;
        }
        lastCheckElapsed = now;
        check(context);
    }

    /** 核对一次; 不对就提醒(每次进程只提醒一次, 免得刷屏)。 */
    static boolean check(Context context) {
        if (isUs(context)) {
            warned = false;
            return true;
        }
        if (!warned) {
            warned = true;
            Log.w(Config.TAG, "唤醒时 ROM 拉起的不是看护, 哔哩哔哩可能又会在断网窗口里"
                    + "被冷启动。用 adb 设一次即可: settings put system " + KEY + " "
                    + Config.PACKAGE_NAME);
        }
        return false;
    }
}
