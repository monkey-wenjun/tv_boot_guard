package com.awen.tvguard;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * 开机后把哔哩哔哩电视版拉到前台。
 *
 * 刚开机时电视还在初始化, 立刻启动容易失败, 所以延迟
 * {@link Config#LAUNCH_DELAY_MS} 再启动。延迟任务挂在主线程 Handler 上,
 * 由同进程的常驻前台服务保证进程不会被回收。
 */
final class BilibiliLauncher {
    /**
     * 开机后分几次尝试拉起。电视启动过程中桌面会把前台抢回去, 只试一次通常会被顶掉,
     * 所以这里退避重试; 每次重试前先确认哔哩哔哩是不是已经在前台, 在前台就收手。
     * 实测只看前 60 秒不够(遇到过 4 次都被桌面抢走的情况), 因此把窗口拉到约 2 分半。
     */
    private static final long[] RETRY_DELAYS_MS = {
            8000L, 12000L, 18000L, 25000L, 30000L, 45000L,
    };

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    /** 防止重复进入拉起流程(开机广播和持久化任务可能几乎同时到达) */
    private static boolean launching = false;

    private BilibiliLauncher() {
    }

    static void launchDelayed(Context context) {
        if (launching) {
            Log.i(Config.TAG, "已有拉起流程在进行, 忽略本次请求");
            return;
        }
        launching = true;
        // 用匿名内部类而不是 lambda: 本项目以 android.jar 作为 bootclasspath,
        // 其中没有 java.lang.invoke.LambdaMetafactory, javac 无法编译 lambda。
        scheduleAttempt(context.getApplicationContext(), 0);
    }

    private static void scheduleAttempt(final Context context, final int attempt) {
        MAIN_HANDLER.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (ForegroundApp.isForeground(context, Config.BILIBILI_PACKAGE)) {
                    Log.i(Config.TAG, "哔哩哔哩已在前台, 停止重试");
                    launching = false;
                    return;
                }
                launchNow(context);
                if (attempt + 1 < RETRY_DELAYS_MS.length) {
                    scheduleAttempt(context, attempt + 1);
                } else {
                    launching = false;
                }
            }
        }, RETRY_DELAYS_MS[attempt]);
    }

    static void launchNow(Context context) {
        Intent intent = buildLaunchIntent(context);
        if (intent == null) {
            Log.w(Config.TAG, "找不到哔哩哔哩, 跳过自启");
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
            Log.i(Config.TAG, "已拉起哔哩哔哩");
        } catch (Exception e) {
            Log.e(Config.TAG, "拉起哔哩哔哩失败", e);
        }
    }

    private static Intent buildLaunchIntent(Context context) {
        PackageManager packageManager = context.getPackageManager();
        Intent intent = packageManager.getLaunchIntentForPackage(Config.BILIBILI_PACKAGE);
        if (intent != null) {
            return intent;
        }
        // 有些固件把 Launcher 入口藏在 LEANBACK 分类下, 这里显式兜一次
        Intent explicit = new Intent(Intent.ACTION_MAIN);
        explicit.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        explicit.setComponent(new ComponentName(Config.BILIBILI_PACKAGE, Config.BILIBILI_ACTIVITY));
        return packageManager.resolveActivity(explicit, 0) != null ? explicit : null;
    }
}
