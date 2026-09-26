package com.awen.tvguard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.Locale;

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
    static final String EXTRA_REARM_ALARM = "rearm_alarm";
    static final String EXTRA_RESTART_BILIBILI = "restart_bilibili";
    static final String EXTRA_SHUTDOWN_BLOCKED = "shutdown_blocked";

    /** 关机原因, 决定提示页上写什么 */
    private static final int SHUTDOWN_SESSION = 1;
    private static final int SHUTDOWN_DAILY = 2;
    private static final int SHUTDOWN_COOLDOWN = 3;
    private static final int SHUTDOWN_MANUAL = 4;

    private static final int NOTIFICATION_ID = 1001;
    private static final String CHANNEL_ID = "tv_guard";
    /** 每次关机尝试之间的间隔, 留给系统响应时间 */
    private static final long SHUTDOWN_RETRY_MS = 10000L;
    /** 关机前的倒计时秒数, 提示页上每秒刷新一次 */
    private static final int SHUTDOWN_COUNTDOWN_SECONDS = 10;
    private static final long COUNTDOWN_STEP_MS = 1000L;
    private static final int MAX_SHUTDOWN_ATTEMPTS = 3;
    /** 每隔这么多个 tick 重新登记一次持久化任务(5 秒 × 60 = 5 分钟) */
    private static final int REARM_JOB_EVERY_TICKS = 60;
    /** 待机超过这么多个 tick(2 × 5 秒)再亮屏, 才算"从待机唤醒" */
    private static final int WAKE_MIN_STANDBY_TICKS = 2;
    /** 心跳超过这么久没更新, 就认为上次计时被系统回收打断了 */
    private static final long HEARTBEAT_STALE_MS = 90_000L;
    /** 单次 tick 允许计入的最大时长, 超过说明进程被挂起过 */
    private static final long MAX_TICK_GAP_MS = Config.TICK_INTERVAL_MS * 3;
    /** 没声音连续这么久, 就认为这一集播完了 */
    private static final long SILENCE_GRACE_MS = 20_000L;
    /** 右上角计时角标的刷新间隔 */
    private static final long TIMER_REFRESH_MS = 1000L;
    /** 角标底板颜色: 只要一点点黑底, 主要靠文字阴影在视频画面上站住 */
    private static final int TIMER_BADGE_BG = 0x33000000;
    /** 角标字号与圆角, 想再大/再圆就改这两个数 */
    private static final float TIMER_BADGE_TEXT_SP = 16f;
    private static final int TIMER_BADGE_RADIUS_DP = 12;
    /** 等一集最多等这么久, 免得一直看下去 */
    private static final long EPISODE_GRACE_MAX_MS = 20 * 60_000L;
    /**
     * 发现跑掉后隔这么久才往回拉。桌面自己的切换动画要时间, 立刻 startActivity
     * 会和它撞车被系统合并掉(实测拉回广播发了、哔哩哔哩却没到前台)。
     */
    private static final long PULL_BACK_DELAY_MS = 800L;
    /** 拉回后冷却多久才允许再拉: 重启哔哩哔哩(回桌面->杀进程->冷启动)要十几秒 */
    private static final long PULL_BACK_COOLDOWN_MS = 25_000L;
    /** 冷启动后盯多久看护页面(覆盖 ROM 开机流程和网络就绪的时间) */
    private static final long BOOT_PAGE_WATCH_MS = 180_000L;
    /**
     * 拉回之后, 哔哩哔哩要在前台站住这么久才算"真的回来了"。
     *
     * 冷启动那十几秒里前台还挂在桌面上, 只要瞄到一眼就解除冷却, 就会变成
     * "刚拉起来又被杀掉"的循环(实测: 每 5 秒一次, 哔哩哔哩永远起不来)。
     */
    private static final long PULL_BACK_STABLE_MS = 20_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            rearmJobsIfDue();
            checkTimer();
            updateTimerBadge();
            handler.postDelayed(this, Config.TICK_INTERVAL_MS);
        }
    };

    /** 本轮计时起点(相对开机时间), 0 表示没在计时 */
    private long countingSince = 0;
    private long lastTickAt = 0;
    private int tickCount = 0;
    private int standbyTicks = 0;
    private boolean shuttingDown = false;
    /** 最近一次观察到断网的墙钟时刻, 0 表示当前有网 */
    private long offlineSinceWall = 0;
    /** 关机提示页上正在显示的话(不含倒计时) */
    private String currentNotice = null;
    /** 倒计时还剩几秒, 每秒往提示页上刷一次, 顺便把它顶回前台 */
    private int countdownLeft = 0;
    private final Runnable countdownStep = new Runnable() {
        @Override
        public void run() {
            if (!shuttingDown) {
                return;
            }
            countdownLeft--;
            if (countdownLeft <= 0) {
                attemptShutdown(1);
                return;
            }
            showCountdownNotice();
            handler.postDelayed(this, COUNTDOWN_STEP_MS);
        }
    };
    /** 右上角计时角标: 在放视频的时候显示"还能看 M:SS" */
    private WindowManager timerWindowManager;
    private TextView timerBadge;
    private boolean timerBadgeWanted = false;
    /** 角标每秒刷一次, 和 5 秒的 tick 解耦, 倒计时才走得准 */
    private final Runnable timerRefresh = new Runnable() {
        @Override
        public void run() {
            if (timerBadge == null) {
                return;
            }
            timerBadge.setText(timerText());
            handler.postDelayed(this, TIMER_REFRESH_MS);
        }
    };
    /** 正在播视频(有声音) */
    private boolean playbackActive = false;
    /** 连续没声音的起点, 0 表示现在有声音 */
    private long silentSince = 0;
    /** 到点了但在等这一集播完 */
    private boolean waitingEpisodeEnd = false;
    private long waitingSince = 0;
    private int waitingReason = 0;
    /** 观看会话进行中: 期间跑去看别的就持续往回拉, 直到待机/关机/手动结束 */
    private boolean watchingSession = false;
    /** 拉回动作已安排未执行(防抖, 别每个 tick 都发一次 startActivity) */
    private boolean pullBackPosted = false;
    /** 距上次拉回不足这个间隔就不再拉: 重启哔哩哔哩本身要十几秒, 期间 tick 看到的还是桌面 */
    private long nextPullBackAtElapsed = 0L;
    /** 哔哩哔哩这次连续待在前台的起点, 0 表示此刻不在前台 */
    private long bilibiliForegroundSince = 0L;
    /** 冷启动兜底的截止时刻(0 = 没有在兜底) */
    private static long bootPageWatchUntil = 0L;
    /** 这次开机看护页面到底露过面没有 */
    private static boolean bootPageShown = false;

    public static void start(Context context) {
        startService(context, new Intent(context, GuardService.class));
    }

    /**
     * 冷启动兜底: 开机后的一段时间里反复把看护页面顶到前台。
     *
     * 为什么要反复顶: 冷启动时(完全断电后再开机, 不是待机唤醒)这台 ROM 会把
     * 看护自己发起的 startActivity 静默吞掉 —— 日志里连
     * "Abort background activity starts" 都不打, 电视就停在 VIDAA 桌面上。
     * 待机唤醒走的是 ROM 自己的"唤醒首屏"设置, 不受影响, 所以只有冷启动要兜底。
     */
    static void watchBootPage(Context context) {
        start(context);
        bootPageWatchUntil = SystemClock.elapsedRealtime() + BOOT_PAGE_WATCH_MS;
        bootPageShown = false;
        Log.i(Config.TAG, "冷启动兜底: 接下来 " + BOOT_PAGE_WATCH_MS / 1000
                + " 秒盯着把看护页面顶到前台");
    }

    /** 给界面按钮用的指令入口。 */
    static void sendCommand(Context context, String extraKey) {
        startService(context, new Intent(context, GuardService.class).putExtra(extraKey, true));
    }

    /**
     * 家长手机改了额度之后走的入口。
     * 单次额度变了要重新计时(否则从 30 分调到 5 分时会立刻关机), 只改每日额度则
     * 只重新登记关机闹钟。
     */
    static void onLimitsChanged(Context context, boolean sessionChanged) {
        sendCommand(context, sessionChanged ? EXTRA_RESET_TIMER : EXTRA_REARM_ALARM);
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
        // 唤醒时 ROM 要拉起的应用必须是看护, 否则哔哩哔哩又会在断网窗口里被冷启动
        StartupSource.check(this);
        RemoteConfigServer.get().start(this);
        if (!NetStatus.isOnline(this)) {
            // 服务起来时就没网: 从现在开始算断网窗口, 后面网络通了要检查哔哩哔哩
            offlineSinceWall = System.currentTimeMillis();
            Log.i(Config.TAG, "服务启动时网络未就绪(" + NetStatus.describe(this) + ")");
        }
        handler.post(tick);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            if (intent.getBooleanExtra(EXTRA_RESET_TIMER, false)) {
                resetTimer("手动重新计时");
            }
            if (intent.getBooleanExtra(EXTRA_SHUTDOWN_NOW, false)) {
                beginShutdown(SHUTDOWN_MANUAL);
            }
            if (intent.getBooleanExtra(EXTRA_SHUTDOWN_BLOCKED, false)) {
                // 唤醒时不允许看(今日用完 / 还没到间隔), 提示一句再待机
                beginShutdown(DailyUsage.isExhausted(this) ? SHUTDOWN_DAILY : SHUTDOWN_COOLDOWN);
            }
            if (intent.getBooleanExtra(EXTRA_REARM_ALARM, false) && countingSince != 0) {
                // 改了额度, 重新登记关机闹钟
                scheduleDeadlineAlarm();
            }
            if (intent.getBooleanExtra(EXTRA_RESTART_BILIBILI, false)) {
                // 调试用: 手动走一遍"等网络 -> 重启哔哩哔哩"
                Log.i(Config.TAG, "收到手动重启哔哩哔哩指令");
                BilibiliLauncher.restartDelayed(this);
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        removeTimerBadge();
        handler.removeCallbacksAndMessages(null);
        RemoteConfigServer.get().stop();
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

        trackNetwork();
        trackPlayback();

        if (shuttingDown) {
            return;
        }
        Prefs.setLastTickElapsed(this, now);
        if (!isInteractive()) {
            standbyTicks++;
            watchingSession = false;
            resetTimer("电视待机, 计时复位");
            return;
        }

        // 冷启动兜底: ROM 会把开机时看护自己发起的 startActivity 静默吞掉, 电视就
        // 停在 VIDAA 桌面。开机后的一段时间里反复顶一次, 每次结果都写进日志。
        if (!bootPageShown) {
            String bootForeground = ForegroundApp.currentPackage(this);
            if (bootPageWatchUntil == 0L) {
                bootPageShown = true;                 // 不是冷启动场景, 不兜底
            } else if (Config.PACKAGE_NAME.equals(bootForeground)) {
                bootPageShown = true;
                Log.i(Config.TAG, "看护页面已在前台, 冷启动兜底结束");
            } else if (bilibiliPackage().equals(bootForeground)) {
                bootPageShown = true;
                Log.i(Config.TAG, "哔哩哔哩已经起来了, 冷启动兜底结束");
            } else if (now < bootPageWatchUntil) {
                Log.i(Config.TAG, "冷启动兜底: 把看护页面顶到前台(当前前台 "
                        + bootForeground + ")");
                MainActivity.bringUp(this);
            } else {
                bootPageShown = true;
                Log.w(Config.TAG, "冷启动兜底超时: 看护页面始终没能到前台(前台 "
                        + bootForeground + ")");
            }
        }

        // 自动关机走的是待机而不是断电, 用户再按电源键时不会有开机广播。
        // 这类"从待机唤醒"必须自己识别, 否则哔哩哔哩不会回到前台。
        boolean resumedFromStandby =
                standbyTicks >= WAKE_MIN_STANDBY_TICKS || delta > MAX_TICK_GAP_MS;
        standbyTicks = 0;
        if (resumedFromStandby) {
            resetTimer("计时复位");
            watchingSession = false;
            // 每次从待机唤醒都算"重新进入系统": 认字页要再摆一遍(当天认过也要)
            StudyWords.armGate(this);
            String block = PlayGate.blockReason(this);
            if (block != null) {
                Log.i(Config.TAG, "电视从待机唤醒, 但现在不能看: " + oneLine(block));
                beginShutdown(DailyUsage.isExhausted(this) ? SHUTDOWN_DAILY : SHUTDOWN_COOLDOWN);
                return;
            }
            // 唤醒时 ROM 会在网卡重连之前 1 秒就把哔哩哔哩拉起来, 那一次必定
            // 拿到"没网", 所以要等网络就绪后重启它, 而不是简单拉到前台。
            // 认字页还没过的话, BilibiliLauncher 会先把今天的字摆到前面, 认完才拉。
            Log.i(Config.TAG, "电视从待机唤醒, 重新计时并准备拉起哔哩哔哩(今天要认的字: "
                    + StudyWords.today(this) + ")");
            BilibiliLauncher.restartDelayed(this);
            return;
        }

        // 到点了但在等这一集播完: 停在这里, 不再计时也不再算新的一轮
        if (waitingEpisodeEnd) {
            continueWaitingForEpisode(now);
            return;
        }

        // 认字页摆着的时候: 这段时间不算看电视, 也不触发关机。
        // 每次进入系统都会重新武装(见上), 所以"当天认过"也要再按一次按钮才放行。
        if (StudyWords.gatePending(this)) {
            if (countingSince != 0) {
                resetTimer("在认字, 暂停计时");
            }
            publishStatus("正在认字: " + StudyWords.today(this));
            // 认字页可能被主页键顶掉(应用拦不住系统级 HOME), 跑去看别的就拉回来
            String foreground = ForegroundApp.currentPackage(this);
            if (!Config.PACKAGE_NAME.equals(foreground)
                    && !bilibiliPackage().equals(foreground)) {
                Log.i(Config.TAG, "还没认字就跑去看别的(" + foreground + "), 拉回认字页");
                pullBackSoon(new Runnable() {
                    @Override
                    public void run() {
                        MainActivity.bringUp(GuardService.this);
                    }
                });
            } else if (bilibiliPackage().equals(foreground)) {
                Log.i(Config.TAG, "还没认今天的字, 把认字页叫到前面");
                pullBackSoon(new Runnable() {
                    @Override
                    public void run() {
                        MainActivity.bringUp(GuardService.this);
                    }
                });
            }
            return;
        }

        // 只有真正进到哔哩哔哩里才计时: 看护自己的页面、VIDAA 桌面、设置界面都不算
        if (!ForegroundApp.isForeground(this, bilibiliPackage())) {
            bilibiliForegroundSince = 0L;
            // 观看中按主页键之类跑掉了(应用拦不住系统级 HOME): 持续往回拉,
            // 不能拉一次就放弃、任由孩子在桌面/设置里逛。会话时间照走——
            // 逛的每一秒都计入本轮额度, 这是"按主页键没用"的代价。
            if (watchingSession && !shuttingDown && now >= nextPullBackAtElapsed
                    && !BilibiliLauncher.isRunning()) {
                String foreground = ForegroundApp.currentPackage(this);
                if (foreground != null && !Config.PACKAGE_NAME.equals(foreground)) {
                    Log.i(Config.TAG, "观看中跑去看别的(" + foreground + "), 拉回哔哩哔哩");
                    nextPullBackAtElapsed = now + PULL_BACK_COOLDOWN_MS;
                    pullBackSoon(new Runnable() {
                        @Override
                        public void run() {
                            BilibiliLauncher.relaunchForPullBack(GuardService.this);
                        }
                    });
                }
            } else if (!watchingSession && countingSince != 0) {
                resetTimer("离开哔哩哔哩, 暂停计时");
            }
            publishStatus("未在哔哩哔哩, 不计时");
            return;
        }

        // 每日累计: 只算真正亮屏的时间。单次 tick 超过阈值说明进程被挂起过, 按上限截断
        DailyUsage.addMs(this, Math.min(delta, MAX_TICK_GAP_MS));
        if (DailyUsage.isExhausted(this)) {
            Log.i(Config.TAG, "今日累计 " + Formats.duration(DailyUsage.usedMs(this))
                    + " 达到上限");
            if (shouldWaitForEpisode()) {
                startWaitingForEpisode(now, SHUTDOWN_DAILY);
            } else {
                beginShutdown(SHUTDOWN_DAILY);
            }
            return;
        }

        if (countingSince == 0) {
            startCounting(now);
        }
        watchingSession = true;
        if (bilibiliForegroundSince == 0L) {
            bilibiliForegroundSince = now;
        }
        // 站得住才解除冷却, 否则冷启动期间的一两次"回到前台"会让拉回循环起来
        if (now - bilibiliForegroundSince >= PULL_BACK_STABLE_MS) {
            nextPullBackAtElapsed = 0L;
        }
        long awakeMs = now - countingSince;
        long limitMs = Prefs.limitMinutes(this) * 60_000L;
        publishStatus(awakeMs, limitMs);

        // 到点了但孩子正在看: 让他把这一集看完再提醒, 不然中途掐掉体验很差
        if (awakeMs >= limitMs) {
            Log.i(Config.TAG, "已开机 " + awakeMs / 60_000 + " 分钟, 达到阈值");
            if (shouldWaitForEpisode()) {
                startWaitingForEpisode(now, SHUTDOWN_SESSION);
            } else {
                beginShutdown(SHUTDOWN_SESSION);
            }
        }
    }

    /**
     * 还在播就等它播完: 判断依据是"哔哩哔哩正在前台 + 有音频在播"。
     * 音频是 {@link AudioManager#isMusicActive()}, 拿不到具体剧集信息, 但足够区分
     * "正在看" 和 "这一集已经结束/停了"。
     */
    private boolean shouldWaitForEpisode() {
        return playbackActive
                && ForegroundApp.isForeground(this, bilibiliPackage());
    }

    /** 每 tick 看一次有没有音频在播(哔哩哔哩播视频时会占住媒体流)。 */
    private void trackPlayback() {
        AudioManager audioManager = getSystemService(AudioManager.class);
        boolean active = audioManager != null && audioManager.isMusicActive();
        long now = SystemClock.elapsedRealtime();
        if (active) {
            if (!playbackActive) {
                Log.i(Config.TAG, "检测到哔哩哔哩开始播放");
            }
            playbackActive = true;
            silentSince = 0L;
            return;
        }
        if (playbackActive) {
            Log.i(Config.TAG, "音频停了, 开始记静音时间");
        }
        playbackActive = false;
        if (silentSince == 0L) {
            silentSince = now;
        }
    }

    private void startWaitingForEpisode(long now, int reason) {
        waitingEpisodeEnd = true;
        waitingSince = now;
        waitingReason = reason;
        Log.i(Config.TAG, "这一集还在播, 等播完再提醒");
        publishStatus("到点了, 等这一集播完就关机");
        // 等的过程里进程要是被 ROM 收掉, 闹钟得把服务拉回来
        AlarmManager alarmManager = getSystemService(AlarmManager.class);
        if (alarmManager != null) {
            alarmManager.setExact(AlarmManager.ELAPSED_REALTIME,
                    now + 60_000L, buildAlarmIntent());
        }
    }

    private void continueWaitingForEpisode(long now) {
        long silentFor = silentSince == 0 ? 0L : now - silentSince;
        boolean episodeFinished = !playbackActive && silentFor >= SILENCE_GRACE_MS;
        boolean graceOver = now - waitingSince >= EPISODE_GRACE_MAX_MS;
        if (!episodeFinished && !graceOver) {
            publishStatus("到点了, 等这一集播完就关机");
            AlarmManager alarmManager = getSystemService(AlarmManager.class);
            if (alarmManager != null) {
                alarmManager.setExact(AlarmManager.ELAPSED_REALTIME,
                        now + 60_000L, buildAlarmIntent());
            }
            return;
        }
        Log.i(Config.TAG, episodeFinished
                ? "这一集播完了(静音 " + silentFor / 1000 + " 秒), 开始提醒并关机"
                : "等太久了, 直接提醒并关机");
        waitingEpisodeEnd = false;
        beginShutdown(waitingReason == 0 ? SHUTDOWN_SESSION : waitingReason);
    }

    /**
     * 等桌面彻底落地再把目标应用拉回前台。
     *
     * 立刻 startActivity 会和桌面自己的切换撞车被系统合并掉(实测日志里有
     * "已拉起哔哩哔哩"但前台仍是桌面); 顺便防抖, 连续几个 tick 都检测到跑掉
     * 也只安排一次。
     */
    private void pullBackSoon(Runnable action) {
        if (pullBackPosted) {
            return;
        }
        pullBackPosted = true;
        final Runnable target = action;
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                pullBackPosted = false;
                target.run();
            }
        }, PULL_BACK_DELAY_MS);
    }

    private static String oneLine(String text) {
        return text.replace('\n', ' ');
    }

    /**
     * 盯着网络状态。
     *
     * 如果哔哩哔哩是在断网那几秒里被起来的(待机唤醒时 ROM 就是这么干的), 它会把
     * "没网"缓存下来不再自查, 停在网络错误页。所以网络一生效就换进程重启它一次。
     */
    private void trackNetwork() {
        boolean online = NetStatus.isOnline(this);
        if (!online) {
            if (offlineSinceWall == 0) {
                offlineSinceWall = System.currentTimeMillis();
                Log.i(Config.TAG, "网络断开(" + NetStatus.describe(this) + ")");
            }
            return;
        }
        if (offlineSinceWall == 0) {
            return;
        }
        long offlineAt = offlineSinceWall;
        offlineSinceWall = 0;
        long recoveredAt = System.currentTimeMillis();
        Log.i(Config.TAG, "网络恢复(" + NetStatus.describe(this) + "), 断了 "
                + (recoveredAt - offlineAt) / 1000 + " 秒");
        if (DailyUsage.isExhausted(this)) {
            return;
        }
        // 只在"断网窗口内起来"的哔哩哔哩才需要救: 早了(在断网前就在前台)不用管,
        // 晚了(网络恢复后我们才拉起来的)说明它是带着网启动的, 也不用管。
        // 前面留一个 tick 的宽容: 我们察觉断网本身就会晚几秒。
        long foregroundAt = ForegroundApp.lastForegroundWall(this, bilibiliPackage());
        boolean startedOffline = foregroundAt >= offlineAt - Config.TICK_INTERVAL_MS
                && foregroundAt <= recoveredAt;
        if (startedOffline) {
            Log.i(Config.TAG, "哔哩哔哩是在断网期间起来的, 重启它一次");
            BilibiliLauncher.restartDelayed(this);
        }
    }

    /**
     * 开机用的持久化任务是一次性的, 执行完就被系统回收。服务活着的时候定期补登记,
     * 保证下次开机它一定在册 —— 否则只能等 15 分钟的看门狗, 开机自启会迟到。
     */
    private void rearmJobsIfDue() {
        tickCount++;
        StartupSource.checkIfDue(this);
        CloudSync.syncIfDue(this);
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
        long heartbeatAge = now - Prefs.lastTickElapsed(this);
        // 负数说明期间重启过(elapsedRealtime 归零重算), 同样按"断了"处理
        if (heartbeatAge < 0 || heartbeatAge > HEARTBEAT_STALE_MS) {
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
        // 每日额度可能比本次单次额度更早到, 两个都登记上, 取先到的那个
        long dailyRemaining = DailyUsage.remainingMs(this);
        if (dailyRemaining >= 0) {
            triggerAt = Math.min(triggerAt, SystemClock.elapsedRealtime() + dailyRemaining);
        }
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

    private void beginShutdown(int reason) {
        if (shuttingDown) {
            return;
        }
        shuttingDown = true;
        watchingSession = false;
        // 拉起流程要是还在跑, 会把提示页顶掉, 先取消
        BilibiliLauncher.cancel();
        if (reason == SHUTDOWN_SESSION) {
            // 这一轮看完了: 开始计时"休息间隔", 下次唤醒先看间隔够不够
            PlayGate.startCooldown(this);
        }
        final String notice = buildNotice(reason);
        currentNotice = notice;
        Log.i(Config.TAG, "提示小孩: " + oneLine(notice));
        publishStatus(oneLine(notice));
        // 先倒计时再关机, 免得小孩只看到屏幕一黑
        countdownLeft = SHUTDOWN_COUNTDOWN_SECONDS;
        showCountdownNotice();
        handler.postDelayed(countdownStep, COUNTDOWN_STEP_MS);
    }

    /** 提示页文字 = 关机原因 + 剩余秒数, 每秒刷一次 */
    private void showCountdownNotice() {
        NoticeActivity.show(this, currentNotice, countdownLeft + " 秒后关机");
    }

    private String buildNotice(int reason) {
        if (reason == SHUTDOWN_DAILY) {
            return "今天的时间已经用完啦\n\n明天再来吧\n（每天 0 点自动重置）";
        }
        if (reason == SHUTDOWN_COOLDOWN) {
            return "休息一下\n\n还要等 " + Formats.duration(PlayGate.cooldownRemainingMs(this))
                    + " 才能再看";
        }
        if (reason == SHUTDOWN_MANUAL) {
            return "电视看护\n\n正在关机";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("这一轮看够 ").append(Prefs.limitMinutes(this)).append(" 分钟啦\n\n");
        int cooldown = Prefs.cooldownMinutes(this);
        if (cooldown > 0) {
            sb.append("休息 ").append(cooldown).append(" 分钟再来吧\n\n");
        }
        long remaining = DailyUsage.remainingMs(this);
        if (remaining >= 0) {
            sb.append("今天还可以看 ").append(Formats.duration(remaining));
        }
        return sb.toString();
    }

    private void attemptShutdown(final int attempt) {
        Log.i(Config.TAG, "关机尝试 " + attempt + "/" + MAX_SHUTDOWN_ATTEMPTS);
        applyShutdownMethod(attempt);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                boolean interactive = isInteractive();
                Log.i(Config.TAG, "第 " + attempt + " 次关机尝试后 isInteractive=" + interactive);
                if (!interactive) {
                    Log.i(Config.TAG, "电视已关闭, 关机成功 (第 " + attempt + " 次尝试)");
                    publishStatus("已关机, 等待下次开机");
                    return;
                }
            if (attempt >= MAX_SHUTDOWN_ATTEMPTS) {
                Log.w(Config.TAG, "三种方式都没能关掉电视, 稍后重新计时");
                currentNotice = null;
                NoticeActivity.hide();
                resetTimer("重新计时");
                watchingSession = false;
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
        String text = "本次 " + Formats.duration(awakeMs) + "/" + Formats.duration(limitMs)
                + " · 今日 " + Formats.duration(DailyUsage.usedMs(this))
                + "/" + DailyUsage.limitText(this);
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

    private boolean isInteractive() {
        PowerManager powerManager = getSystemService(PowerManager.class);
        return powerManager != null && powerManager.isInteractive();
    }

    /**
     * 右上角计时角标: 孩子在看的时候显示还能看多久。
     *
     * 只在"计时正在走"的时候挂出来 —— 认字页、桌面、设置界面都不显示;
     * 开关由 5 秒的 tick 决定, 秒数由角标自己的 1 秒定时器刷。
     */
    private void updateTimerBadge() {
        setTimerBadgeVisible(countingSince != 0 && !shuttingDown);
    }

    private void setTimerBadgeVisible(boolean visible) {
        // 状态没变就不动 WindowManager; 但"该显示而上一次没挂上"(appop 被复位过)
        // 会在下一次 tick 重试, 否则角标会一直不出现
        if (visible == timerBadgeWanted && (!visible || timerBadge != null)) {
            return;
        }
        timerBadgeWanted = visible;
        if (visible) {
            addTimerBadge();
        } else {
            removeTimerBadge();
        }
    }

    private void addTimerBadge() {
        if (timerBadge != null) {
            return;
        }
        WindowManager manager = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (manager == null) {
            return;
        }
        TextView badge = new TextView(this);
        badge.setText(timerText());
        badge.setTextColor(0xFFF0F6FC);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, TIMER_BADGE_TEXT_SP);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        // 视频画面深浅不定, 加一圈阴影 + 半透明底, 保证看得清
        badge.setShadowLayer(4f, 0f, 0f, 0xFF000000);
        GradientDrawable background = new GradientDrawable();
        background.setColor(TIMER_BADGE_BG);
        background.setCornerRadius(dp(TIMER_BADGE_RADIUS_DP));
        badge.setBackground(background);
        badge.setPadding(dp(12), dp(5), dp(12), dp(5));

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.RIGHT;
        params.x = dp(32);
        params.y = dp(24);
        try {
            manager.addView(badge, params);
        } catch (Exception e) {
            // 多半是 SYSTEM_ALERT_WINDOW 又被 ROM 复位了, 看门狗会补回来
            Log.w(Config.TAG, "右上角计时角标挂不出来(SYSTEM_ALERT_WINDOW?)", e);
            return;
        }
        timerWindowManager = manager;
        timerBadge = badge;
        handler.removeCallbacks(timerRefresh);
        handler.postDelayed(timerRefresh, TIMER_REFRESH_MS);
        Log.i(Config.TAG, "右上角计时角标已显示");
    }

    private void removeTimerBadge() {
        handler.removeCallbacks(timerRefresh);
        if (timerBadge == null) {
            return;
        }
        if (timerWindowManager != null) {
            try {
                timerWindowManager.removeView(timerBadge);
            } catch (Exception e) {
                Log.w(Config.TAG, "计时角标移除失败", e);
            }
        }
        timerBadge = null;
        timerWindowManager = null;
        Log.i(Config.TAG, "右上角计时角标已隐藏");
    }

    /** 角标文案: 单次额度和今日额度里先到的那个 */
    private String timerText() {
        long remaining = remainingWatchMs();
        if (remaining < 0) {
            return "不限时长";
        }
        long seconds = (remaining + 999L) / 1000L;   // 向上取整, 别一进来就少一秒
        String label = waitingEpisodeEnd ? "最多再看" : "还能看";
        return String.format(Locale.getDefault(), "%s %d:%02d", label,
                seconds / 60L, seconds % 60L);
    }

    /** 还能看多久(毫秒): 单次和今日取先到的; 两边都不限量时返回 -1 */
    private long remainingWatchMs() {
        // 额度已经用完、但这一集还在播: 到点后最多再等 EPISODE_GRACE_MAX_MS 就强制关机,
        // 角标就数这一段 —— 否则会一直停在「看完这一集就关」不动
        if (waitingEpisodeEnd) {
            return Math.max(0L, EPISODE_GRACE_MAX_MS
                    - (SystemClock.elapsedRealtime() - waitingSince));
        }
        long session = -1L;
        if (countingSince != 0) {
            session = Prefs.limitMinutes(this) * 60_000L
                    - (SystemClock.elapsedRealtime() - countingSince);
        }
        long daily = DailyUsage.remainingMs(this);
        if (session < 0) {
            return daily;
        }
        if (daily < 0) {
            return session;
        }
        return Math.min(session, daily);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** 这台设备上该拉起的哔哩哔哩: 电视版优先, 手机上没装电视版就用手机版兜底 */
    private String bilibiliPackage() {
        return BilibiliLauncher.targetPackage(this);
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
