package com.awen.tvguard;

import android.app.Notification;
import android.app.ActivityManager;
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
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * 常驻前台服务: 电视处于唤醒态时累计开机时长, 到达阈值后**停在提示页**(不再关机)。
 *
 * 计时只累计电视真正亮屏的时间 —— 一旦进入待机就复位, 下次唤醒重新计满阈值。
 * 进程若在待机时被挂起, tick 会出现超长间隔, 同样按"刚唤醒"处理, 避免把
 * 待机时间算进去。
 *
 * 2026-10-02 起, 到点不再是"倒计时 10 秒 -> 逐级关机", 而是把提示页一直挂在
 * 前台(见 {@link #beginHold}); 家长从手机把额度/间隔放开, 或者电视待机再唤醒,
 * 才会解除挂起。只有家长显式的关机指令还走关机(见 {@link #beginShutdown})。
 */
public class GuardService extends Service {
    static final String EXTRA_RESET_TIMER = "reset_timer";
    static final String EXTRA_SHUTDOWN_NOW = "shutdown_now";
    static final String EXTRA_REARM_ALARM = "rearm_alarm";
    static final String EXTRA_RESTART_BILIBILI = "restart_bilibili";
    /** 现在不能看(额度用完/还在休息): 停在提示页, **不关机**(见 beginHold)。 */
    static final String EXTRA_HOLD_BLOCKED = "hold_blocked";
    /** 家长在提示页上答对数学题 + 输入对密码: 解锁放行(见 parentUnlock)。 */
    static final String EXTRA_PARENT_UNLOCK = "parent_unlock";

    /**
     * 提示页上写什么 + 要不要开始休息间隔。
     *
     * 前三个 2026-10-02 起不再关机, 只把提示页挂住(机主: "到点了别自动关机,
     * 我自己想用都用不了, 直接停那个页面好了"); 只有 MANUAL(家长显式关机)还关。
     */
    private static final int BLOCK_SESSION = 1;
    private static final int BLOCK_DAILY = 2;
    private static final int BLOCK_COOLDOWN = 3;
    private static final int SHUTDOWN_MANUAL = 4;
    /** 上学时段(默认工作日 8-16) / 睡觉时段(默认每天 20-24) */
    private static final int BLOCK_SCHOOL = 5;
    private static final int BLOCK_NIGHT = 6;

    private static final int NOTIFICATION_ID = 1001;
    private static final String CHANNEL_ID = "tv_guard";
    /** 每次关机尝试之间的间隔, 留给系统响应时间 */
    private static final long SHUTDOWN_RETRY_MS = 10000L;
    /** 关机前的倒计时秒数, 提示页上每秒刷新一次 */
    private static final int SHUTDOWN_COUNTDOWN_SECONDS = 10;
    /** 家长解锁面板最多能把关机倒计时暂停多久(免得小孩开着面板一直耗) */
    private static final long MAX_UNLOCK_PANEL_PAUSE_MS = 5 * 60_000L;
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
    /** 右上角计时角标的刷新间隔 */
    private static final long TIMER_REFRESH_MS = 1000L;
    /** 角标底板: 半透明深夜蓝, 只给字垫一层底, 不挡后面的画面(吉祥物的纯色底另抠掉) */
    private static final int TIMER_BADGE_BG = 0x660B1026;
    /** 角标字号、圆角、描边粗细、吉祥物高度, 想调就改这几个数 */
    private static final float TIMER_BADGE_TEXT_SP = 12f;
    private static final int TIMER_BADGE_RADIUS_DP = 13;
    private static final int TIMER_BADGE_STROKE_DP = 2;
    private static final int TIMER_BADGE_MASCOT_DP = 22;
    /** 角标离屏幕右上角的距离 */
    private static final int TIMER_BADGE_INSET_X_DP = 32;
    private static final int TIMER_BADGE_INSET_Y_DP = 8;
    /** 剩余多少毫秒以内算"快没了" / "见底" */
    private static final long TIMER_RUNNING_OUT_MS = 5 * 60_000L;
    private static final long TIMER_EXHAUSTED_MS = 60_000L;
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

    /** 提示页连续顶不回前台这么多次(5 秒一次)就改走"回桌面杀掉播放器" */
    private static final int HOLD_RESORT_AFTER_TICKS = 3;
    /** 回桌面后等多久再动手: 桌面切换动画 + ROM 的前台判定都要时间 */
    private static final long HOLD_HOME_SETTLE_MS = 1200L;
    /** 杀掉播放器后等多久再挂提示页 */
    private static final long HOLD_NOTICE_DELAY_MS = 800L;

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
    /** 到点了: 提示页挂在前台, 不关机, 也不再计时(见 beginHold) */
    private boolean held = false;
    /** 挂起的原因, 决定提示页文字(倒计时结束后关机时还要用) */
    private int holdReason = 0;
    /** 这一轮倒计时页面上给不给家长解锁(到点挂起给, 家长自己按的关机不给) */
    private boolean countdownAllowsUnlock = false;
    /** 最近一次观察到断网的墙钟时刻, 0 表示当前有网 */
    private long offlineSinceWall = 0;
    /** 关机提示页上正在显示的话(不含倒计时) */
    private String currentNotice = null;
    /** 倒计时还剩几秒, 每秒往提示页上刷一次, 顺便把它顶回前台 */
    private int countdownLeft = 0;
    private final Runnable countdownStep = new Runnable() {
        @Override
        public void run() {
            if (shuttingDown) {
                return;
            }
            if (!held) {
                return;
            }
            // 家长正在解锁面板上答题/输密码: 先把倒计时停住, 免得输到一半关机;
            // 但最多停 MAX_UNLOCK_PANEL_PAUSE_MS, 之后照常走完关机
            if (NoticeActivity.isUnlockPanelOpen()
                    && SystemClock.elapsedRealtime() - NoticeActivity.unlockPanelOpenedAt()
                    < MAX_UNLOCK_PANEL_PAUSE_MS) {
                handler.postDelayed(this, COUNTDOWN_STEP_MS);
                return;
            }
            countdownLeft--;
            if (countdownLeft <= 0) {
                shutdownAfterCountdown();
                return;
            }
            showCountdownNotice();
            handler.postDelayed(this, COUNTDOWN_STEP_MS);
        }
    };
    /** 右上角计时角标: 在放视频的时候显示"还能看 M:SS" */
    private WindowManager timerWindowManager;
    /** 角标容器(吉祥物小脸 + 那行字), 真正挂到 WindowManager 上的是它 */
    private View timerBadge;
    private TextView timerBadgeText;
    /** 角标底板, 剩余时间变了要跟着换描边颜色 */
    private GradientDrawable timerBadgePlate;
    private boolean timerBadgeWanted = false;
    /** 最近一次挂角标有没有被系统拒掉(状态页据此说明角标为什么不见) */
    private boolean badgeAttachFailing = false;
    /** 角标每秒刷一次, 和 5 秒的 tick 解耦, 倒计时才走得准 */
    private final Runnable timerRefresh = new Runnable() {
        @Override
        public void run() {
            if (timerBadge == null || timerBadgeText == null) {
                return;
            }
            timerBadgeText.setText(timerText());
            applyTimerBadgeTier();
            handler.postDelayed(this, TIMER_REFRESH_MS);
        }
    };
    /** 观看会话进行中: 期间跑去看别的就持续往回拉, 直到待机/关机/手动结束 */
    private boolean watchingSession = false;
    /** 提示页连续顶不回前台的次数 / 对应的前台包 / 兜底流程正在跑 */
    private int holdStruggleTicks = 0;
    private String holdStrugglePackage = null;
    private boolean holdResortRunning = false;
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
            if (intent.getBooleanExtra(EXTRA_HOLD_BLOCKED, false)) {
                // 唤醒时不允许看(今日用完 / 还没到间隔): 停在提示页, 不关机
                beginHold(currentBlockReason());
            }
            if (intent.getBooleanExtra(EXTRA_PARENT_UNLOCK, false)) {
                // 提示页上答对数学题 + 输对家长密码
                parentUnlock();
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

        if (shuttingDown) {
            return;
        }
        if (held) {
            checkHold();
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
                if (parentPassActive()) {
                    // 家长解锁放行期间不抢画面
                    bootPageShown = true;
                } else {
                    Log.i(Config.TAG, "冷启动兜底: 把看护页面顶到前台(当前前台 "
                            + bootForeground + ")");
                    MainActivity.bringUp(this);
                }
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
                beginHold(currentBlockReason());
                return;
            }
            // 唤醒时 ROM 会在网卡重连之前 1 秒就把哔哩哔哩拉起来, 那一次必定
            // 拿到"没网", 所以要等网络就绪后重启它, 而不是简单拉到前台。
            // 认字页还没过的话, BilibiliLauncher 会先把今天的字摆到前面, 认完才拉。
            Log.i(Config.TAG, "电视从待机唤醒, 重新计时并准备拉起哔哩哔哩(今天要认的字: "
                    + StudyWords.today(this) + ")");
            if (parentPassActive()) {
                // 家长放行期间: 唤醒后停在原来的画面上(比如他切过去的信号源), 不抢
                Log.i(Config.TAG, "家长放行中, 待机唤醒不抢画面");
                publishStatus("家长放行中");
                return;
            }
            BilibiliLauncher.restartDelayed(this);
            return;
        }

        // 认字页摆着的时候: 这段时间不算看电视, 也不触发关机。
        // 每次进入系统都会重新武装(见上), 所以"当天认过"也要再按一次按钮才放行。
        if (StudyWords.gatePending(this)) {
            if (countingSince != 0) {
                resetTimer("在认字, 暂停计时");
            }
            publishStatus("正在认字: " + StudyWords.today(this));
            if (parentPassActive()) {
                // 家长解锁放行期间: 认字页不摆也不拉回(他可能自己切了信号源/别的应用)。
                // 放行结束后 gatePending 仍是 true, 下一轮自然会把认字页摆回来。
                return;
            }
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
            // 例外: 家长解锁放行期间不拉回 —— 他切信号源/用别的应用是正常操作。
            boolean parentPass = parentPassActive();
            if (!parentPass && watchingSession && !shuttingDown && now >= nextPullBackAtElapsed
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
            } else if ((!watchingSession || parentPass) && countingSince != 0) {
                resetTimer("离开哔哩哔哩, 暂停计时");
            }
            publishStatus("未在哔哩哔哩, 不计时");
            return;
        }

        // 每日累计: 只算真正亮屏的时间。单次 tick 超过阈值说明进程被挂起过, 按上限截断
        DailyUsage.addMs(this, Math.min(delta, MAX_TICK_GAP_MS));
        // 家长解锁放行期间 PlayGate 判"不拦"(见 PlayGate.blockReason 的第一条), 这里必须
        // 跟着放开: 否则 checkHold 因 PlayGate 解除挂起、这一拍又 beginHold, 提示页每 5 秒
        // 重建一次, 按键全落在正在被拆掉的窗口上(2026-10-24 遥控失灵就是这么来的)。
        if (!parentPassActive()
                && (DailyUsage.isExhausted(this) || QuietHours.blocked(this))) {
            Log.i(Config.TAG, "现在不能看了(今日累计 "
                    + Formats.duration(DailyUsage.usedMs(this)) + " / 禁看时段: "
                    + QuietHours.describe(this) + ")");
            beginHold(currentBlockReason());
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

        // 到点就停在这一页, 不管这一集播没播完(不再关机)
        // 放行期间家长要的就是"继续看", 这一支也别把提示页摆上去(同上面额度那支的理由)
        if (awakeMs >= limitMs && !parentPassActive()) {
            Log.i(Config.TAG, "已开机 " + awakeMs / 60_000 + " 分钟, 达到阈值");
            beginHold(BLOCK_SESSION);
        }
    }

    /**
     * 家长解锁放行(数学题 + 密码, 默认 30 分钟)期间: 看护不抢画面。
     *
     * 2026-10-10 机主反馈"切信号源切回去又给我拉回来了": 原来放行只让 {@link PlayGate}
     * 放行(不弹提示页/不倒计时), 拉回逻辑(认字页那支 + 哔哩哔哩那支)和冷启动/唤醒
     * 兜底都没看放行状态, 家长自己解锁后切到 HDMI/直播信号源照样被拽回来。
     */
    private boolean parentPassActive() {
        return Prefs.parentPassLeftMs(this) > 0L;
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

    /**
     * 到点了: **不关机**, 只把提示页挂在前台停住(机主 2026-10-02 的要求)。
     *
     * 以前这里会倒计时 10 秒再逐级关机, 结果是"家长自己想看会儿也看不成" ——
     * 尤其当日额度用完时唤醒也关, 电视开了就灭, 根本用不了。现在改成:
     *   · 提示页一直挂着(NoticeActivity 不再 5 分钟自动消失), 孩子点不进哔哩哔哩;
     *   · 期间不计时, 也不闹;
     *   · 家长在手机上把额度/间隔放开(PlayGate 放行) 或等过零点 -> 自动解除,
     *     照常把哔哩哔哩拉起来;
     *   · 电视待机 -> 也解除(下次唤醒重新判一遍, 该拦还是拦)。
     */
    private void beginHold(int reason) {
        if (held) {
            return;
        }
        held = true;
        holdReason = reason;
        holdStruggleTicks = 0;
        holdStrugglePackage = null;
        holdResortRunning = false;
        watchingSession = false;
        // 拉起流程要是还在跑, 会把提示页顶掉, 先取消
        BilibiliLauncher.cancel();
        if (reason == BLOCK_SESSION) {
            // 这一轮看完了: 照旧开始计时"休息间隔", 下次唤醒先看间隔够不够
            PlayGate.startCooldown(this);
        }
        currentNotice = buildNotice(reason);
        // 先给 5 分钟(可配)倒计时, 家长在这个窗口里可以答题+密码解锁; 到点还是关机
        countdownLeft = Math.max(30, Prefs.blockCountdownSeconds(this));
        countdownAllowsUnlock = true;
        Log.i(Config.TAG, "到点了, 停在提示页倒计时 " + countdownLeft + " 秒后关机: "
                + oneLine(currentNotice));
        publishStatus(oneLine(currentNotice) + " · " + countdownLeft + " 秒后关机");
        showHoldNotice(true);
        handler.removeCallbacks(countdownStep);
        handler.postDelayed(countdownStep, COUNTDOWN_STEP_MS);
    }

    /** 把提示页顶到前台; first 只是决定要不要打日志(挂住期间会反复顶) */
    private void showHoldNotice(boolean first) {
        setTimerBadgeVisible(false);
        String tail = countdownLeft > 0
                ? Formats.duration(countdownLeft * 1000L) + " 后关机" : "正在关机…";
        NoticeActivity.show(this, currentNotice, tail, true);
        if (first) {
            Log.i(Config.TAG, "提示页已停住, 家长可答题+密码解锁, 或放开额度");
        }
    }

    /**
     * 挂住期间的 tick(5 秒一次): 提示页掉出去就顶回来; 能看了/待机了才解除。
     *
     * "掉出去"包括孩子按主页键跑到桌面、或者自己点开哔哩哔哩 —— 都不许, 顶回来。
     * 家长要自己看的时候走手机 App 放开额度, 那样下一轮 tick 就直接放行。
     */
    private void checkHold() {
        if (!isInteractive()) {
            releaseHold("电视待机");
            return;
        }
        if (canReleaseHold()) {
            releaseHold("额度/间隔已放开");
            // 和"从待机唤醒"同一条路: 等网络就绪再把哔哩哔哩拉起来
            BilibiliLauncher.launchDelayed(this);
            return;
        }
        String foreground = ForegroundApp.currentPackage(this);
        // 前台读不到(GET_USAGE_STATS 没授权)时不要瞎顶: 那种情况下一直顶会变成每 5 秒
        // 一次 startActivity。真跑掉了也有 46 上的巡检守护兜底拉回看护页。
        if (foreground != null && !foreground.isEmpty()
                && !Config.PACKAGE_NAME.equals(foreground)) {
            holdStruggleTicks = foreground.equals(holdStrugglePackage)
                    ? holdStruggleTicks + 1 : 1;
            holdStrugglePackage = foreground;
            if (holdStruggleTicks >= HOLD_RESORT_AFTER_TICKS && !holdResortRunning
                    && foreground.equals(BilibiliLauncher.targetPackage(this))) {
                Log.i(Config.TAG, "提示页连续 " + holdStruggleTicks + " 次顶不回来(现在是 "
                        + foreground + "), 改走回桌面杀掉播放器再挂");
                forceHoldNotice(foreground);
            } else {
                Log.i(Config.TAG, "提示页掉出前台(现在是 " + foreground + "), 顶回来");
                showHoldNotice(false);
            }
        } else {
            holdStruggleTicks = 0;
            holdStrugglePackage = null;
        }
    }

    /**
     * 提示页怎么都顶不上来时的兜底: 回桌面 -> 杀掉播放器 -> 再挂提示页。
     *
     * 提示页起不来的已知根因是 SYSTEM_ALERT_WINDOW 这个 appop 被 ROM 开机复位,
     * 这时看护自己 startActivity 会被系统按 "Abort background activity starts" 丢掉
     * (startActivity 正常返回, 前台不变; 见 tools/tv-boot-check.sh 的说明, 它负责把
     * 授权补回来)。热任务的 task-to-front 在这台机器上同样不可靠
     * (见 {@link BilibiliLauncher#relaunchForPullBack}), 冷启动才稳。
     *
     * 不管哪种原因, 这三步都能把"孩子继续看下去"止住: 播放器被挤回后台才杀得掉,
     * 杀完就算提示页还是挂不上, 画面也停了。(2026-10-29 实测: 提示页 17 次没顶起来,
     * 孩子超看, 之后电视还被 300 秒关机倒计时自己关了。)
     */
    private void forceHoldNotice(final String playerPackage) {
        holdResortRunning = true;
        holdStruggleTicks = 0;
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(home);
        } catch (Exception e) {
            Log.w(Config.TAG, "回桌面失败", e);
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                ActivityManager manager =
                        (ActivityManager) getSystemService(ACTIVITY_SERVICE);
                if (manager != null) {
                    try {
                        // 只有回到桌面之后才杀得掉: 这 API 杀不了前台进程
                        manager.killBackgroundProcesses(playerPackage);
                        Log.i(Config.TAG, "已杀掉 " + playerPackage + " 的后台进程");
                    } catch (Exception e) {
                        Log.w(Config.TAG, "杀掉 " + playerPackage + " 失败", e);
                    }
                }
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        holdResortRunning = false;
                        showHoldNotice(false);
                    }
                }, HOLD_NOTICE_DELAY_MS);
            }
        }, HOLD_HOME_SETTLE_MS);
    }

    /**
     * 挂住的提示页能不能解除。
     *
     * 禁看时段 / 当日用完这两种由 PlayGate 说了算; "这一轮看完了"要多看一眼 ——
     * 休息间隔设成 0 分钟时 PlayGate 一直判"能看", 只看它的话提示页刚挂上就被放开,
     * 变成每看完一轮闪一下又接着看(2026-10-04 发现)。所以:
     *   · 设了休息间隔 -> 家长把这次休息清掉就算放行(手机清间隔/放开额度走这条);
     *   · 没设休息间隔 -> 只有单次额度真的被放开(改额度会重新计时)才放行,
     *     否则照常停页, 等家长解锁 / 待机 / 倒计时关机。
     */
    private boolean canReleaseHold() {
        if (PlayGate.blockReason(this) != null) {
            return false;
        }
        if (holdReason != BLOCK_SESSION || Prefs.cooldownMinutes(this) > 0) {
            return true;
        }
        long limitMs = Prefs.limitMinutes(this) * 60_000L;
        return countingSince == 0 || SystemClock.elapsedRealtime() - countingSince < limitMs;
    }

    /** 倒计时走完: 该关的还是要关(提示页上"正在关机…", 然后逐级尝试)。 */
    private void shutdownAfterCountdown() {
        held = false;
        shuttingDown = true;
        watchingSession = false;
        BilibiliLauncher.cancel();
        Log.i(Config.TAG, "倒计时结束, 开始关机");
        publishStatus("正在关机…");
        attemptShutdown(1);
    }

    /**
     * 家长解锁: 提示页上先答对一道随机数学题, 再输对家长密码。
     *
     * 解锁后放行 Prefs.parentPassMinutes() 分钟: 期间不计时、不拦(PlayGate 放行),
     * 到点自动恢复原来的额度策略。这次不算"看完了", 所以不动休息间隔。
     */
    private void parentUnlock() {
        long minutes = Math.max(1, Prefs.parentPassMinutes(this));
        handler.removeCallbacks(countdownStep);
        Prefs.setParentPassUntilWall(this, System.currentTimeMillis() + minutes * 60_000L);
        Log.i(Config.TAG, "家长解锁: 放行 " + minutes + " 分钟");
        releaseHold("家长解锁");
        shuttingDown = false;
        publishStatus("家长放行中, 还剩 " + Formats.duration(minutes * 60_000L));
        BilibiliLauncher.launchDelayed(this);
    }

    /** 解除"停在提示页": 收掉页面, 计时归零 */
    private void releaseHold(String reason) {
        if (!held) {
            return;
        }
        held = false;
        currentNotice = null;
        holdStruggleTicks = 0;
        holdStrugglePackage = null;
        NoticeActivity.hide();
        resetTimer(reason);
        Log.i(Config.TAG, "解除\"停在提示页\": " + reason);
    }

    /** 家长显式关机(手机/调试指令): 这一条还是真关, 倒计时后逐级尝试。 */
    private void beginShutdown(int reason) {
        if (shuttingDown) {
            return;
        }
        shuttingDown = true;
        watchingSession = false;
        // 拉起流程要是还在跑, 会把提示页顶掉, 先取消
        BilibiliLauncher.cancel();
        if (reason == BLOCK_SESSION) {
            // 这一轮看完了: 开始计时"休息间隔", 下次唤醒先看间隔够不够
            PlayGate.startCooldown(this);
        }
        final String notice = buildNotice(reason);
        currentNotice = notice;
        Log.i(Config.TAG, "提示小孩: " + oneLine(notice));
        publishStatus(oneLine(notice));
        // 先倒计时再关机, 免得小孩只看到屏幕一黑
        countdownLeft = SHUTDOWN_COUNTDOWN_SECONDS;
        countdownAllowsUnlock = false;
        showCountdownNotice();
        handler.postDelayed(countdownStep, COUNTDOWN_STEP_MS);
    }

    /** 提示页文字 = 关机原因 + 剩余秒数, 每秒刷一次 */
    private void showCountdownNotice() {
        NoticeActivity.show(this, currentNotice,
                Formats.duration(countdownLeft * 1000L) + " 后关机", countdownAllowsUnlock);
    }

    /** 现在该挂哪一页(问原因): 禁看时段优先, 其次今日额度, 最后休息间隔 */
    private int currentBlockReason() {
        if (QuietHours.blockedSchool(this)) {
            return BLOCK_SCHOOL;
        }
        if (QuietHours.blockedNight(this)) {
            return BLOCK_NIGHT;
        }
        if (DailyUsage.isExhausted(this)) {
            return BLOCK_DAILY;
        }
        return BLOCK_COOLDOWN;
    }

    private String buildNotice(int reason) {
        if (reason == BLOCK_SCHOOL) {
            return QuietHours.schoolMessage(this);
        }
        if (reason == BLOCK_NIGHT) {
            return QuietHours.nightMessage(this);
        }
        if (reason == BLOCK_DAILY) {
            return "今天的时间已经用完啦\n\n明天再来吧\n（每天 0 点自动重置）";
        }
        if (reason == BLOCK_COOLDOWN) {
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
        // 倒计时走完后别再挂着"10 秒后关机"不动: 提示页改成"正在关机…"并一直顶在
        // 前面, 直到屏幕真的黑掉(否则中间会露出海信那张空白息屏页, 看着像"清空了")
        NoticeActivity.show(this, currentNotice, "正在关机…", false);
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
                // 第一招最干净: 中间件广播直接进待机, 不换画面
                Shutdowner.sendVidaaShutdownBroadcast(this);
                break;
            case 2:
                // 第二招是硬关机命令(svc power shutdown / reboot -p)。原来排在最后,
                // 但 2026-09-30 实测这台 ROM 上真正让电视待机的就是它, 而排在它前面的
                // 海信息屏会把画面清成一张黑页 —— 小孩看到的是"提示页没了"而不是关机。
                // 所以把命令提前, 息屏页降级成最后一招。
                Shutdowner.execSystemCommands();
                break;
            default:
                // 兜底: 海信自己的息屏页(只灭屏, 且会盖住提示页)
                Shutdowner.startHisenseScreenOff(this);
                break;
        }
    }

    private void publishStatus(long awakeMs, long limitMs) {
        String text = "本次 " + Formats.duration(awakeMs) + "/" + Formats.duration(limitMs)
                + " · 今日 " + Formats.duration(DailyUsage.usedMs(this))
                + "/" + DailyUsage.limitText(this);
        if (badgeAttachFailing) {
            // 角标挂不出来时状态页要说清楚为什么, 不然只看到"倒计时不见了"没法定位
            text = text + " · 角标挂不出来(悬浮窗权限被系统复位, 需手机补授权)";
        }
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
        setTimerBadgeVisible(countingSince != 0 && !shuttingDown && !held);
    }

    private void setTimerBadgeVisible(boolean visible) {
        // 状态没变就不动 WindowManager; 但"该显示而上一次没挂上"(appop 被复位过)
        // 会在下一次 tick 重试, 否则角标会一直不出现
        if (visible == timerBadgeWanted && (!visible || timerBadgeAttached())) {
            return;
        }
        timerBadgeWanted = visible;
        if (visible) {
            addTimerBadge();
        } else {
            removeTimerBadge();
        }
    }

    /**
     * 角标还在不在屏幕上。
     *
     * 这台 ROM 会把 SYSTEM_ALERT_WINDOW 复位成 ignore, 一复位, 系统会**悄悄把已经挂着的
     * 悬浮窗摘掉**; 只看 timerBadge != null 就会以为它还在, 永远不再重挂。
     */
    private boolean timerBadgeAttached() {
        return timerBadge != null && timerBadge.isAttachedToWindow();
    }

    private void addTimerBadge() {
        if (timerBadgeAttached()) {
            return;
        }
        if (timerBadge != null) {
            // 手里还攥着一个已经被系统摘掉的旧容器, 先清干净再挂新的
            removeTimerBadge();
        }
        WindowManager manager = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (manager == null) {
            return;
        }

        LinearLayout badge = new LinearLayout(this);
        badge.setOrientation(LinearLayout.HORIZONTAL);
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.addView(Mascot.cutoutView(this, Mascot.PEAK, dp(TIMER_BADGE_MASCOT_DP)));

        TextView text = new TextView(this);
        text.setText(timerText());
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, TIMER_BADGE_TEXT_SP);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        // 视频画面深浅不定, 加一圈阴影 + 半透明底, 保证看得清
        text.setShadowLayer(3f, 0f, 0f, 0xFF000000);
        badge.addView(text, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        GradientDrawable background = new GradientDrawable();
        background.setColor(TIMER_BADGE_BG);
        background.setCornerRadius(dp(TIMER_BADGE_RADIUS_DP));
        badge.setBackground(background);
        badge.setPadding(dp(5), dp(3), dp(11), dp(3));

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
        params.x = dp(TIMER_BADGE_INSET_X_DP);
        params.y = dp(TIMER_BADGE_INSET_Y_DP);
        try {
            manager.addView(badge, params);
        } catch (Exception e) {
            // 多半是 SYSTEM_ALERT_WINDOW 又被 ROM 复位了, 下个 tick 接着试
            badgeAttachFailing = true;
            Log.w(Config.TAG, "右上角计时角标挂不出来(SYSTEM_ALERT_WINDOW?)", e);
            return;
        }
        badgeAttachFailing = false;
        timerWindowManager = manager;
        timerBadge = badge;
        timerBadgeText = text;
        timerBadgePlate = background;
        applyTimerBadgeTier();
        handler.removeCallbacks(timerRefresh);
        handler.postDelayed(timerRefresh, TIMER_REFRESH_MS);
        Log.i(Config.TAG, "右上角计时角标已显示");
    }

    /** 剩余时间给角标上色: 充裕绿 / 快没了黄 / 见底珊瑚, 字和描边一起变。 */
    private void applyTimerBadgeTier() {
        int tierColor = timerTierColor();
        if (timerBadgeText != null) {
            timerBadgeText.setTextColor(tierColor);
        }
        if (timerBadgePlate != null) {
            timerBadgePlate.setStroke(dp(TIMER_BADGE_STROKE_DP), tierColor);
        }
    }

    private int timerTierColor() {
        long remaining = remainingWatchMs();
        if (remaining < 0) {
            return Theme.PLENTY;
        }
        if (remaining <= TIMER_EXHAUSTED_MS) {
            return Theme.EXHAUSTED;
        }
        if (remaining <= TIMER_RUNNING_OUT_MS) {
            return Theme.RUNNING_OUT;
        }
        return Theme.PLENTY;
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
        timerBadgeText = null;
        timerBadgePlate = null;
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
        return String.format(Locale.getDefault(), "还能看 %d:%02d",
                seconds / 60L, seconds % 60L);
    }

    /** 还能看多久(毫秒): 单次和今日取先到的; 两边都不限量时返回 -1 */
    private long remainingWatchMs() {
        // 放行期间今日额度早算成 0, 角标会写成"还能看 0:00" —— 看着像坏了, 其实在放行。
        // 放行期间上面两处 beginHold 都跳过, 唯一到点的是放行时间本身
        long pass = Prefs.parentPassLeftMs(this);
        if (pass > 0L) {
            return pass;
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
