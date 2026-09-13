package com.awen.tvguard;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.provider.Settings;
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
    /** 冷启动后把看护页面拉到前台的 intent 附加段(系统"唤醒首屏"设置只管
     *  待机唤醒, 冷启动会停在系统桌面, 只能由看护自己把自己叫起来) */
    static final String EXTRA_BOOT_LAUNCH = "boot_launch";

    private BootStartup() {
    }

    static void handle(Context context) {
        GuardService.start(context);
        ensureReceiversEnabled(context);

        long bootSession = currentBootSession(context);
        if (bootSession == Prefs.bootSession(context)) {
            return;
        }
        Prefs.setBootSession(context, bootSession);
        Log.i(Config.TAG, "检测到新的一次开机, 显示看护页面并拉起哔哩哔哩");
        // 每次开机都重新武装认字页: 冷启动的第一屏也要是"今天要认的字"
        StudyWords.armGate(context);
        Intent intent = new Intent(context, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra(EXTRA_BOOT_LAUNCH, true);
        try {
            context.startActivity(intent);
        } catch (Exception e) {
            Log.w(Config.TAG, "冷启动拉起看护页面失败", e);
        }
        // 这一次 startActivity 在冷启动时会被 ROM 吞掉(实测: 日志里连 Abort 都不打,
        // 电视停在桌面), 所以交给服务在接下来的几分钟里反复补顶。
        GuardService.watchBootPage(context);
        BilibiliLauncher.launchDelayed(context);
    }

    /**
     * 把被 ROM 禁用的广播接收器重新打开。
     * 海信的自启动管理会禁用第三方应用的接收器 —— 实测它既禁用 BootReceiver
     * (和系统投递 BOOT_COMPLETED 赛跑, 输了开机就迟到), 也禁用 GuardAlarmReceiver
     * (组件被禁用时闹钟的显式广播会被系统丢弃, 进程被杀后的兜底关机就静默失效)。
     * 应用改自己的组件不需要权限, 所以每次醒来都顺手全部修一次。
     */
    private static void ensureReceiversEnabled(Context context) {
        ComponentName[] receivers = {
                new ComponentName(context, BootReceiver.class),
                new ComponentName(context, GuardAlarmReceiver.class),
        };
        PackageManager packageManager = context.getPackageManager();
        for (ComponentName receiver : receivers) {
            if (packageManager.getComponentEnabledSetting(receiver)
                    == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                continue;
            }
            try {
                packageManager.setComponentEnabledSetting(receiver,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP);
                Log.i(Config.TAG, "已重新启用接收器: " + receiver.getShortClassName());
            } catch (Exception e) {
                Log.w(Config.TAG, "重新启用接收器失败: " + receiver.getShortClassName(), e);
            }
        }
    }

    /**
     * 本次开机的标识, 每次重启都会变。
     *
     * 优先用系统的 boot_count 计数器 —— 用墙钟推算开机时刻会被 NTP 校时带偏,
     * 实测因此误判过一次"新的一次开机"(同一次开机里重复拉起了哔哩哔哩)。
     * 取不到 boot_count 时才退回墙钟推算。
     */
    private static long currentBootSession(Context context) {
        int bootCount = Settings.Global.getInt(
                context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        if (bootCount >= 0) {
            return bootCount;
        }
        return System.currentTimeMillis() - SystemClock.elapsedRealtime();
    }
}
