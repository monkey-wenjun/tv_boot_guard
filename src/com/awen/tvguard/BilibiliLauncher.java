package com.awen.tvguard;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * 把哔哩哔哩拉到前台, 并且保证它是在"网络就绪之后"才启动的那个进程。
 *
 * 为什么必须卡网络: 哔哩哔哩启动时只读一次网络状态并缓存下来。电视从待机唤醒
 * 时网卡会先断 5~6 秒再重连(实测 09:34:52 唤醒, 09:34:58.2 才恢复), 而 ROM 在
 * 唤醒后 1 秒就把它拉起来了, 于是它停在"加载失败, 按OK键重试或检查网络连接",
 * 之后网络回来了也不会自己刷新。实测重新投递 MAIN intent 没用(singleTask 只走
 * onNewIntent, 只重跑 splash), 只有换进程才行。
 *
 * 所以策略是:
 *   1. 网络没就绪先等(最长 {@link #NETWORK_WAIT_MS}), 等不到也照拉, 不能把电视
 *      一直晾在桌面上;
 *   2. 拉起之后网络才就绪 → 说明当初是"没网启动", 重启一次进程;
 *   3. 唤醒场景直接走重启 —— ROM 必定赶在网络上把哔哩哔哩拉起来。
 *
 * 重启手段: 先把桌面叫到前台让哔哩哔哩变成后台进程, 再用
 * {@link ActivityManager#killBackgroundProcesses} 杀掉(这个 API 只杀得掉后台
 * 进程), 最后重新拉起。屏幕上会闪一下桌面, 但这是普通应用唯一能让另一个应用
 * "重新读一次网络"的办法。
 */
final class BilibiliLauncher {
    /** 轮询间隔 */
    private static final long TICK_MS = 2000L;
    /**
     * 网络"稳定就绪"要连续观察这么久。ROM 恢复时会先配一次网卡、再清掉重配,
     * 中间有一瞬间 NET_CAPABILITY_VALIDATED 会亮(实测早 3.5 秒), 只查一次会被骗。
     */
    private static final long NETWORK_SETTLE_MS = 3000L;
    /** 最多等多久网络 */
    private static final long NETWORK_WAIT_MS = 120_000L;
    /** 整个流程的总时限, 兜底防止一直在后台转 */
    private static final long OVERALL_LIMIT_MS = 300_000L;
    /** 叫起桌面之后, 等它真正切到前台 */
    private static final long HOME_SETTLE_MS = 700L;
    /** 进程被杀之后再拉起的间隔 */
    private static final long RELAUNCH_DELAY_MS = 800L;
    /** 重启之后要等它冷启动完, 这段时间别急着判定前台 */
    private static final long AFTER_RESTART_SETTLE_MS = 8000L;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    /** 是否已有流程在跑(开机广播和持久化任务可能几乎同时到达) */
    private static boolean running = false;
    /** 别在关机的提示页还挂在前面时把哔哩哔哩又抢到前台 */
    private static boolean canceled = false;
    /** 唤醒/补偿场景: 即使它已经在前台, 也要重启一次 */
    private static boolean restartMode = false;
    private static boolean launched = false;
    private static boolean launchedOnline = false;
    /** 认字页已经叫起来过没有(开机时没人会主动显示它) */
    private static boolean gateShown = false;
    private static long startedAtElapsed = 0L;
    private static long onlineSinceElapsed = 0L;
    /** 这台设备上该拉起的包名(电视版/手机版), 查一次记着 */
    private static String resolvedPackage = null;

    private BilibiliLauncher() {
    }

    /**
     * 这台设备上该拉起的哔哩哔哩: 电视版(云视听小电视)优先; 电视上没装、但手机上
     * 那个哔哩哔哩装着(看护被装到手机/平板上试流程时), 就用手机版兜底。
     * 两个都没装就返回电视版包名, 调用方会打"找不到哔哩哔哩"。
     */
    static synchronized String targetPackage(Context context) {
        if (resolvedPackage == null) {
            if (isInstalled(context, Config.BILIBILI_PACKAGE)) {
                resolvedPackage = Config.BILIBILI_PACKAGE;
            } else if (isInstalled(context, Config.BILIBILI_PHONE_PACKAGE)) {
                resolvedPackage = Config.BILIBILI_PHONE_PACKAGE;
                Log.i(Config.TAG, "没装电视版哔哩哔哩, 用 " + Config.BILIBILI_PHONE_PACKAGE);
            } else {
                return Config.BILIBILI_PACKAGE;
            }
        }
        return resolvedPackage;
    }

    private static boolean isInstalled(Context context, String packageName) {
        try {
            context.getPackageManager().getPackageInfo(packageName, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 开机场景: 等网络就绪后把哔哩哔哩拉起来。 */
    static void launchDelayed(Context context) {
        start(context.getApplicationContext(), false);
    }

    /** 唤醒/网络恢复场景: 等网络就绪后重启哔哩哔哩进程。 */
    static void restartDelayed(Context context) {
        start(context.getApplicationContext(), true);
    }

    private static synchronized void start(final Context context, boolean restart) {
        canceled = false;
        if (running) {
            if (restart && !restartMode) {
                restartMode = true;
                launched = false;
                launchedOnline = false;
                Log.i(Config.TAG, "已有流程在跑, 升级为重启模式");
            } else {
                Log.i(Config.TAG, "已有拉起流程在进行, 忽略本次请求");
            }
            return;
        }
        running = true;
        restartMode = restart;
        launched = false;
        launchedOnline = false;
        gateShown = false;
        onlineSinceElapsed = 0L;
        startedAtElapsed = SystemClock.elapsedRealtime();
        Log.i(Config.TAG, (restart ? "准备重启" : "准备拉起") + "哔哩哔哩, 当前网络: "
                + NetStatus.describe(context));
        schedule(context, 0L);
    }

    private static void schedule(final Context context, long delayMs) {
        MAIN_HANDLER.postDelayed(new Runnable() {
            @Override
            public void run() {
                step(context);
            }
        }, delayMs);
    }

    /** 关机流程开始时调用: 停掉还没跑完的重试, 别把提示页顶掉。 */
    static synchronized void cancel() {
        canceled = true;
        running = false;
    }

    private static void step(Context context) {
        if (canceled) {
            Log.i(Config.TAG, "拉起流程已取消");
            return;
        }
        if (StudyWords.gatePending(context)) {
            // 这一轮的字还没认(每天第一个字, 或者这次开机/唤醒还没按过按钮):
            // 先把认字页摆到前面, 认完才给看
            if (!gateShown) {
                gateShown = true;
                Log.i(Config.TAG, "今天的字(" + StudyWords.today(context) + ")这一轮还没过, 先显示认字页");
                Intent gate = new Intent(context, MainActivity.class);
                gate.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                try {
                    context.startActivity(gate);
                } catch (Exception e) {
                    Log.w(Config.TAG, "显示认字页失败", e);
                }
            }
            schedule(context, TICK_MS);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        // 放行期间家长就是要看, 额度由 PlayGate 统一判(它第一条就认放行), 这里别再拦
        if (Prefs.parentPassLeftMs(context) <= 0L && DailyUsage.isExhausted(context)) {
            Log.i(Config.TAG, "今日额度已用完, 不拉起哔哩哔哩");
            finish();
            return;
        }
        boolean online = NetStatus.isOnline(context);
        if (online) {
            if (onlineSinceElapsed == 0L) {
                onlineSinceElapsed = now;
            }
        } else {
            onlineSinceElapsed = 0L;
        }
        boolean networkStable = onlineSinceElapsed != 0L
                && now - onlineSinceElapsed >= NETWORK_SETTLE_MS;
        boolean networkReady = networkStable || now - startedAtElapsed >= NETWORK_WAIT_MS;
        boolean foreground = ForegroundApp.isForeground(context, targetPackage(context));

        if (!networkReady) {
            Log.i(Config.TAG, "网络还没稳定就绪(" + NetStatus.describe(context) + "), 再等等");
            schedule(context, TICK_MS);
            return;
        }

        if (!launched) {
            // 重启模式一律先回桌面再杀进程: killBackgroundProcesses 只杀得掉后台
            // 进程, 而它可能正卡在最前面(那种情况靠 onNewIntent 是救不回来的)
            if (restartMode) {
                restartProcess(context);
                schedule(context, AFTER_RESTART_SETTLE_MS);
            } else {
                launchNow(context);
                schedule(context, TICK_MS);
            }
            launched = true;
            launchedOnline = networkStable;
            return;
        }

        // 当初是"没网启动"的兜底拉起, 现在网络来了, 换进程重来一次
        if (!launchedOnline && networkStable) {
            Log.i(Config.TAG, "网络已就绪, 重启之前无网启动的哔哩哔哩");
            restartProcess(context);
            launchedOnline = true;
            schedule(context, AFTER_RESTART_SETTLE_MS);
            return;
        }

        if (foreground && launchedOnline) {
            Log.i(Config.TAG, "哔哩哔哩已在前台且网络就绪, 收工");
            finish();
            return;
        }
        if (now - startedAtElapsed >= OVERALL_LIMIT_MS) {
            Log.w(Config.TAG, "拉起流程超时, 收工");
            finish();
            return;
        }
        schedule(context, TICK_MS);
    }

    private static void finish() {
        running = false;
        restartMode = false;
    }

    /**
     * 观看中拉回专用: 回桌面 -> 杀进程 -> 重新冷启动。
     *
     * 为什么不用简单的"把已有任务带到前台": 热的 task-to-front 从这个 ROM 上
     * 以应用身份发起会被静默丢弃(startActivity 正常返回, 前台不变; 同一条命令
     * 换 shell 身份执行就成功, 实测)。所以只能走这条已经验证过的杀进程重拉的路,
     * 和待机唤醒后的重启是同一套。
     */
    static void relaunchForPullBack(Context context) {
        restartProcess(context.getApplicationContext());
    }

    /** 是否还有一次拉起/重启流程在跑 —— 它自己的轮询会把哔哩哔哩带回前台。 */
    static synchronized boolean isRunning() {
        return running;
    }

    /** 先把桌面叫到前台, 杀掉后台进程, 再重新拉起。 */
    private static void restartProcess(final Context context) {
        Log.i(Config.TAG, "重启哔哩哔哩进程(回桌面 -> 杀后台进程 -> 重新拉起)");
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(home);
        } catch (Exception e) {
            Log.w(Config.TAG, "回到桌面失败", e);
        }
        MAIN_HANDLER.postDelayed(new Runnable() {
            @Override
            public void run() {
                ActivityManager manager =
                        (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                if (manager == null) {
                    return;
                }
                try {
                    manager.killBackgroundProcesses(targetPackage(context));
                    Log.i(Config.TAG, "已杀掉哔哩哔哩后台进程");
                } catch (Exception e) {
                    Log.w(Config.TAG, "杀掉哔哩哔哩进程失败", e);
                }
            }
        }, HOME_SETTLE_MS);
        MAIN_HANDLER.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (canceled) {
                    return;
                }
                launchNow(context);
            }
        }, HOME_SETTLE_MS + RELAUNCH_DELAY_MS);
    }

    static void launchNow(Context context) {
        Intent intent = buildLaunchIntent(context);
        if (intent == null) {
            String packageName = targetPackage(context);
            Log.w(Config.TAG, "找不到哔哩哔哩(" + packageName + "), 跳过自启");
            Prefs.setStatus(context, "没找到哔哩哔哩（" + packageName + " 没装）");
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
        String packageName = targetPackage(context);
        PackageManager packageManager = context.getPackageManager();
        Intent intent = packageManager.getLaunchIntentForPackage(packageName);
        if (intent != null) {
            return intent;
        }
        // 有些固件把 Launcher 入口藏在 LEANBACK 分类下, 这里显式兜一次
        // (这条只对电视版有意义: 手机版没有这个 Activity)
        if (!Config.BILIBILI_PACKAGE.equals(packageName)) {
            return null;
        }
        Intent explicit = new Intent(Intent.ACTION_MAIN);
        explicit.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        explicit.setComponent(new ComponentName(packageName, Config.BILIBILI_ACTIVITY));
        return packageManager.resolveActivity(explicit, 0) != null ? explicit : null;
    }
}
