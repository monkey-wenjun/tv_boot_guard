package com.awen.tvguard;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.util.Log;

/**
 * 把被 ROM 禁用的组件重新打开。
 *
 * 2026-12-19 起看护不再开机自启动(机主定: "电视开机停留在启动界面"不行), 所以
 * BootReceiver 整个删掉了; 但海信这台 ROM 的自启动管理**照样会禁用普通组件** ——
 * 实测它连 GuardAlarmReceiver 一起禁, 而组件被禁用时闹钟发出的显式广播会被系统
 * 直接丢弃, "进程被杀后到点照样关机"那条兜底就静默失效。所以每次服务醒来都核对
 * 一遍: 应用改自己的组件不需要权限。
 */
final class Receivers {

    private Receivers() {
    }

    static void heal(Context context) {
        PackageManager packageManager = context.getPackageManager();
        ComponentName alarm = new ComponentName(context, GuardAlarmReceiver.class);
        if (packageManager.getComponentEnabledSetting(alarm)
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            return;
        }
        try {
            packageManager.setComponentEnabledSetting(alarm,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
            Log.i(Config.TAG, "已重新启用接收器: " + alarm.getShortClassName());
        } catch (Exception e) {
            Log.w(Config.TAG, "重新启用接收器失败: " + alarm.getShortClassName(), e);
        }
    }
}
