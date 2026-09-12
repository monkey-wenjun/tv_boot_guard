package com.awen.tvguard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * 常驻前台服务: 电视处于唤醒态时累计开机时长, 到达阈值后逐级尝试关机。
 *
 * 计时只累计电视真正亮屏的时间 —— 一旦进入待机就复位, 下次唤醒重新计满阈值。
 * 进程若在待机时被挂起, tick 会出现超长间隔, 同样按"刚唤醒"处理, 避免把
 * 待机时间算进去。
 */
public class GuardService extends Service {
    static final String EXTRA_RESET_TIMER = "reset_timer";
    static final String EXTRA_SHUTDOWN_NOW = "shutdown_now";

    private static final int NOTIFICATION_ID = 1001;
    private static final String CHANNEL_ID = "tv_guard";
    /** 每次关机尝试之间的间隔, 留给系统响应时间 */
    private static final long SHUTDOWN_RETRY_MS = 10000L;
    private static final int MAX_SHUTDOWN_ATTEMPTS = 3;
    /** 每隔这么多个 tick 重新登记一次持久化任务(5 秒 × 60 = 5 分钟) */
    private static final int REARM_JOB_EVERY_TICKS = 60;
    /** 待机超过这么多个 tick(2 × 5 秒)再亮屏, 才算"从待机唤醒" */
    private static final int WAKE_MIN_STANDBY_TICKS = 2;
    /** 心跳超过这么久没更新, 就认为上次计时被系统回收打断了 */
    private static final long HEARTBEAT_STALE_MS = 90_000L;
    /** 单次 tick 允许计入的最大时长, 超过说明进程被挂起过 */
    private static final long MAX_TICK_GAP_MS = Config.TICK_INTERVAL_MS * 3;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            rearmJobsIfDue();
            checkTimer();
            handler.postDelayed(this, Config.TICK_INTERVAL_MS);
        }
    };

    /** 本轮计时起点(相对开机时间), 0 表示没在计时 */
    private long countingSince = 0;
    private long lastTickAt = 0;
    private int tickCount = 0;
    private int standbyTicks = 0;
    private boolean shuttingDown = false;

    public static void start(Context context) {
        startService(context, new Intent(context, GuardService.class));
    }

    /** 给界面按钮用的指令入口。 */
    static void sendCommand(Context context, String extraKey) {
        startService(context, new Intent(context, GuardService.class).putExtra(extraKey, true));
    }

    private static void startService(Context context, Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        startForeground(NOTIFICATION_ID, buildNotification("正在启动"));
        lastTickAt = SystemClock.elapsedRealtime();
        BootJobScheduler.ensureAll(this);
        restoreTimerIfFresh();
        handler.post(tick);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            if (intent.getBooleanExtra(EXTRA_RESET_TIMER, false)) {
                resetTimer("手动重新计时");
            }
            if (intent.getBooleanExtra(EXTRA_SHUTDOWN_NOW, false)) {
                beginShutdown();
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void checkTimer() {
        long now = SystemClock.elapsedRealtime();
        long delta = now - lastTickAt;
        lastTickAt = now;

        if (shuttingDown) {
            return;
        }
        Prefs.setLastTickElapsed(this, now);
        if (!isInteractive()) {
            standbyTicks++;
            resetTimer("电视待机, 计时复位");
            return;
        }

        // 自动关机走的是待机而不是断电, 用户再按电源键时不会有开机广播。
        // 这类"从待机唤醒"必须自己识别, 否则哔哩哔哩不会回到前台。
        boolean resumedFromStandby =
                standbyTicks >= WAKE_MIN_STANDBY_TICKS || delta > MAX_TICK_GAP_MS;
        standbyTicks = 0;
        if (resumedFromStandby) {
            Log.i(Config.TAG, "电视从待机唤醒, 重新计时并拉起哔哩哔哩");
            resetTimer("计时复位");
            BilibiliLauncher.launchDelayed(this);
            return;
        }

        if (countingSince == 0) {
            startCounting(now);
        }
        long awakeMs = now - countingSince;
        long limitMs = Prefs.limitMinutes(this) * 60_000L;
        publishStatus(awakeMs, limitMs);
        if (awakeMs >= limitMs) {
            Log.i(Config.TAG, "已开机 " + awakeMs / 60_000 + " 分钟, 达到阈值, 执行关机");
            beginShutdown();
        }
    }

    /**
     * 开机用的持久化任务是一次性的, 执行完就被系统回收。服务活着的时候定期补登记,
     * 保证下次开机它一定在册 —— 否则只能等 15 分钟的看门狗, 开机自启会迟到。
     */
    private void rearmJobsIfDue() {
        tickCount++;
        if (tickCount % REARM_JOB_EVERY_TICKS == 0) {
            BootJobScheduler.ensureAll(this);
        }
    }

    private void startCounting(long now) {
        countingSince = now;
        Prefs.setCountStartedElapsed(this, now);
        Log.i(Config.TAG, "开始计时, 阈值 " + Prefs.limitMinutes(this) + " 分钟");
        scheduleDeadlineAlarm();
    }

    private void resetTimer(String reason) {
        if (countingSince != 0) {
            Log.i(Config.TAG, reason);
        }
        countingSince = 0;
        Prefs.setCountStartedElapsed(this, 0);
        cancelDeadlineAlarm();
    }

    /**
     * 服务被系统回收后重启时, 把没结束的计时接回来。
     * 用心跳判断: 上次心跳太旧说明中间电视待机过(或被中断), 那就重新开始计。
     */
    private void restoreTimerIfFresh() {
        long startedAt = Prefs.countStartedElapsed(this);
        if (startedAt <= 0) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - Prefs.lastTickElapsed(this) > HEARTBEAT_STALE_MS) {
            Log.i(Config.TAG, "上次计时被中断, 重新开始");
            Prefs.setCountStartedElapsed(this, 0);
            return;
        }
        countingSince = startedAt;
        Log.i(Config.TAG, "接回上次计时, 已计入 " + (now - startedAt) / 1000 + " 秒");
        scheduleDeadlineAlarm();
    }

    /** 关机闹钟: 即使进程被杀, 系统也会在到点时把应用拉起来执行关机。 */
    private void scheduleDeadlineAlarm() {
        AlarmManager alarmManager = getSystemService(AlarmManager.class);
        if (alarmManager == null) {
            return;
        }
        long triggerAt = countingSince + Prefs.limitMinutes(this) * 60_000L;
        alarmManager.setExact(AlarmManager.ELAPSED_REALTIME, triggerAt, buildAlarmIntent());
    }

    private void cancelDeadlineAlarm() {
        AlarmManager alarmManager = getSystemService(AlarmManager.class);
        if (alarmManager != null) {
            alarmManager.cancel(buildAlarmIntent());
        }
    }

    private PendingIntent buildAlarmIntent() {
        return PendingIntent.getBroadcast(this, 0,
                new Intent(this, GuardAlarmReceiver.class), PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void beginShutdown() {
        if (shuttingDown) {
            return;
        }
        shuttingDown = true;
        attemptShutdown(1);
    }

    private void attemptShutdown(final int attempt) {
        Log.i(Config.TAG, "关机尝试 " + attempt + "/" + MAX_SHUTDOWN_ATTEMPTS);
        applyShutdownMethod(attempt);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isInteractive()) {
                    Log.i(Config.TAG, "电视已关闭, 关机成功 (第 " + attempt + " 次尝试)");
                    publishStatus("已关机, 等待下次开机");
                    return;
                }
                if (attempt >= MAX_SHUTDOWN_ATTEMPTS) {
                    Log.w(Config.TAG, "三种方式都没能关掉电视, 稍后重新计时");
                    resetTimer("重新计时");
                    shuttingDown = false;
                    return;
                }
                attemptShutdown(attempt + 1);
            }
        }, SHUTDOWN_RETRY_MS);
    }

    private void applyShutdownMethod(int attempt) {
        switch (attempt) {
            case 1:
                Shutdowner.sendVidaaShutdownBroadcast(this);
                break;
            case 2:
                Shutdowner.startHisenseScreenOff(this);
                break;
            default:
                Shutdowner.execSystemCommands();
                break;
        }
    }

    private void publishStatus(long awakeMs, long limitMs) {
        String text = "已开机 " + formatDuration(awakeMs) + " / 阈值 " + formatDuration(limitMs);
        Prefs.setStatus(this, text);
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, buildNotification(text));
        }
    }

    private void publishStatus(String text) {
        Prefs.setStatus(this, text);
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, buildNotification(text));
        }
    }

    private static String formatDuration(long millis) {
        long totalSeconds = millis / 1000;
        return String.format(java.util.Locale.getDefault(), "%d分%02d秒",
                totalSeconds / 60, totalSeconds % 60);
    }

    private boolean isInteractive() {
        PowerManager powerManager = getSystemService(PowerManager.class);
        return powerManager != null && powerManager.isInteractive();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "电视看护", NotificationManager.IMPORTANCE_LOW);
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification(String text) {
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setContentTitle("电视看护")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_lock_power_off)
                .setOngoing(true)
                .build();
    }
}
