package com.awen.tvguard;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 回桌面。优先显式点名当前桌面(现在是 Aerial), 不能发裸的 CATEGORY_HOME 让系统挑。
 *
 * 这台电视上注册了 HOME 的至少有三家: 桌面、VIDAA 自带桌面(聚好看)、
 * 哔哩哔哩TV版(它自带桌面模式)。系统挑中哔哩哔哩时, 等于把它的桌面 Activity
 * 摆到前台, 它就顺势弹「把哔哩哔哩设为启动桌面」问孩子 —— 机主 2026-11-05
 * 反馈的"每次跳哔哩哔哩都让我去设置启动的桌面"就是这条路。
 *
 * 顺序: Aerial → CleanYourTV(上一任, 还在机上) → VIDAA 聚好看。
 */
final class Desktop {

    private Desktop() {
    }

    static void goHome(Context context) {
        if (start(context, Config.HOME_LAUNCHER_PACKAGE, Config.HOME_LAUNCHER_ACTIVITY)) {
            return;
        }
        if (start(context, Config.ALT_LAUNCHER_PACKAGE, Config.ALT_LAUNCHER_ACTIVITY)) {
            return;
        }
        start(context, Config.VIDAA_LAUNCHER_PACKAGE, Config.VIDAA_LAUNCHER_ACTIVITY);
    }

    private static boolean start(Context context, String pkg, String activity) {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_HOME);
        intent.setComponent(new ComponentName(pkg, activity));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            Log.w(Config.TAG, "打开桌面失败: " + pkg, e);
            return false;
        }
    }
}
