package com.awen.tvguard;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * 开机启动的统一入口, 开机广播和持久化任务都汇到这里。
 *
 * 为什么要判断"开机会话": 海信 ROM 的自启动管理会主动禁用第三方应用的
 * BOOT_COMPLETED 接收器(实测 disabledComponents 里出现过
 * com.awen.tvguard.BootReceiver), 所以改用 JobScheduler 的持久化任务兜底。
 * 那个任务每 15 分钟醒一次, 必须靠"开机会话"去重, 否则会反复拉起哔哩哔哩。
 */
final class BootStartup {
    private BootStartup() {
    }

    static void handle(Context context) {
        GuardService.start(context);
        ensureBootReceiverEnabled(context);

        long bootSession = currentBootSession();
        if (bootSession == Prefs.bootSession(context)) {
            return;
        }
        Prefs.setBootSession(context, bootSession);
        Log.i(Config.TAG, "检测到新的一次开机, 拉起哔哩哔哩");
        BilibiliLauncher.launchDelayed(context);
    }

    /**
     * 把被 ROM 禁用的开机接收器重新打开。
     * 海信的自启动管理会禁用第三方的 BOOT_COMPLETED 接收器, 应用改自己的组件
     * 不需要权限, 所以每次开机都顺手修一次 —— 能修好就多一条开机通道。
     */
    private static void ensureBootReceiverEnabled(Context context) {
        ComponentName receiver = new ComponentName(context, BootReceiver.class);
        PackageManager packageManager = context.getPackageManager();
        if (packageManager.getComponentEnabledSetting(receiver)
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            return;
        }
        try {
            packageManager.setComponentEnabledSetting(receiver,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
            Log.i(Config.TAG, "已重新启用开机接收器");
        } catch (Exception e) {
            Log.w(Config.TAG, "重新启用开机接收器失败", e);
        }
    }

    /** 用"当前墙钟 - 开机以来毫秒数"近似表示本次开机时刻, 每次重启都会变。 */
    private static long currentBootSession() {
        return System.currentTimeMillis() - SystemClock.elapsedRealtime();
    }
}
