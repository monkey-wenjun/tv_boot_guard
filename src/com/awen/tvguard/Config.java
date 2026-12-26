package com.awen.tvguard;

/**
 * 全局常量。
 *
 * 目标机: 海信 VIDAA 电视 (Android 11, 192.168.1.168)。
 * 关机入口是从系统 APK 的 manifest 里挖出来的, 改动前请先用 adb 验证。
 */
final class Config {
    static final String TAG = "TvGuard";
    static final String PACKAGE_NAME = "com.awen.tvguard";

    /** 哔哩哔哩电视版(云视听小电视) */
    static final String BILIBILI_PACKAGE = "com.xiaodianshi.tv.yst";
    static final String BILIBILI_ACTIVITY = "com.xiaodianshi.tv.yst.ui.main.MainActivity";
    /**
     * 手机上那个哔哩哔哩。看护装到手机/平板上试流程时用它兜底(电视上没这个包,
     * 走上面的电视版)。
     */
    static final String BILIBILI_PHONE_PACKAGE = "tv.danmaku.bili";

    /**
     * 夸克网盘 TV 版: 家里也用它放片, 机主 2026-12-20 要求它也计时长、也显示右上角
     * 那个倒计时角标(原来是"只有进哔哩哔哩才走表", 孩子在夸克里看就完全不设防)。
     * 2026-12-26 机主又要求把它纳入认字门禁(开夸克也要先认今天的字)。
     */
    static final String QUARK_PACKAGE = "com.quark.yun.tv";

    /** 腾讯视频 TV 版(云视听极光): 2026-12-26 机主把它纳入认字门禁(只认字, 暂不计时)。 */
    static final String TENCENT_PACKAGE = "com.ktcp.video";

    /** VIDAA 中间件关机广播, 宿主 TVServices 持有 android.permission.SHUTDOWN */
    static final String ACTION_VIDAA_SHUTDOWN = "com.jamdeo.intent.CAN_TV_API_SHUTDOWN";
    static final String VIDAA_MIDDLEWARE_PACKAGE = "com.jamdeo.tv.service";

    /** 海信系统设置里的息屏 Activity, exported 且不要求权限 */
    static final String ACTION_HISENSE_SCREEN_OFF = "com.hisense.action.SCREEN_SHUTDOWN";

    /** 机主指定的系统主页: 2026-12-19 起换成 Aerial(app.orchard.tv, tvOS 风国产电视桌面) */
    static final String HOME_LAUNCHER_PACKAGE = "app.orchard.tv";
    static final String HOME_LAUNCHER_ACTIVITY = "app.orchard.tv.MainActivity";

    /** 上一任桌面 CleanYourTV: Aerial 没装/起不来时的第一兜底 */
    static final String ALT_LAUNCHER_PACKAGE = "com.gathin.tvhome";
    static final String ALT_LAUNCHER_ACTIVITY = "com.gathin.tvhome.MainActivity";

    /** VIDAA 桌面: CleanYourTV 没装时的兜底 */
    static final String VIDAA_LAUNCHER_PACKAGE = "com.jamdeo.tv.vod";
    static final String VIDAA_LAUNCHER_ACTIVITY = "com.ju.main.launcher.LauncherActivity";

    static final String PREFS_NAME = "tv_guard";
    static final String KEY_LIMIT_MINUTES = "limit_minutes";
    static final String KEY_STATUS = "status";
    static final String KEY_BOOT_SESSION = "boot_session";
    static final String KEY_COUNT_STARTED_ELAPSED = "count_started_elapsed";
    static final String KEY_LAST_TICK_ELAPSED = "last_tick_elapsed";
    static final String KEY_DAILY_LIMIT_MINUTES = "daily_limit_minutes";
    static final String KEY_DAILY_USED_MS = "daily_used_ms";
    static final String KEY_DAILY_DATE = "daily_date";
    static final String KEY_COOLDOWN_MINUTES = "cooldown_minutes";
    static final String KEY_COOLDOWN_UNTIL_WALL = "cooldown_until_wall";
    /** 到点提示页上的关机倒计时(秒) */
    static final String KEY_BLOCK_COUNTDOWN_SECONDS = "block_countdown_seconds";
    /** 家长解锁用的密码(纯数字) */
    static final String KEY_PARENT_PASSWORD = "parent_password";
    /** 解锁之后放行多久(分钟), 这段时间看护不再拦、也不计时 */
    static final String KEY_PARENT_PASS_MINUTES = "parent_pass_minutes";
    /** 家长放行到什么时候(墙钟毫秒), 0 表示没放行 */
    static final String KEY_PARENT_PASS_UNTIL_WALL = "parent_pass_until_wall";
    static final String KEY_STUDY_LEARNED_DATE = "study_learned_date";
    static final String KEY_STUDY_CUSTOM_DATE = "study_custom_date";
    static final String KEY_STUDY_CUSTOM_WORD = "study_custom_word";
    /**
     * 这一"轮"认字页还没过: 每次进入系统(开机/待机唤醒/手动打开)重新置 true,
     * 孩子按了"我学会啦"才置 false。见 {@link StudyWords#gatePending}。
     */
    static final String KEY_STUDY_GATE_PENDING = "study_gate_pending";
    /** 认字页是哪个被门禁的 App 触发的 (认完后回到它, 不再一律去哔哩哔哩) */
    static final String KEY_GATE_RETURN_PACKAGE = "gate_return_package";
    /**
     * 开机问答(早饭/刷牙/上学时间三题)还没过: 和认字页一样, 每次进入系统重新置 true,
     * 三题都答"是"才置 false。见 {@link HabitQuizActivity} 与 {@link StudyWords#armGate}。
     */
    static final String KEY_HABIT_PENDING = "habit_pending";
    /** 这三题答了什么(给家长看, 也会带进状态上报) */
    static final String KEY_HABIT_ANSWERS = "habit_answers";
    /** 禁看时段: 上学(默认工作日 08:00–16:00) / 睡觉(默认每天 20:00–24:00), 存分钟 */
    static final String KEY_SCHOOL_START_MINUTES = "school_start_minutes";
    static final String KEY_SCHOOL_END_MINUTES = "school_end_minutes";
    static final String KEY_SCHOOL_WEEKDAYS_ONLY = "school_weekdays_only";
    static final String KEY_NIGHT_START_MINUTES = "night_start_minutes";
    static final String KEY_NIGHT_END_MINUTES = "night_end_minutes";
    /** 服务端告诉我们的"今天"(yyyy-MM-dd) 以及收到的墙钟时刻 */
    static final String KEY_STUDY_SERVER_DATE = "study_server_date";
    static final String KEY_STUDY_SERVER_DATE_AT = "study_server_date_at";
    /** 服务端日期多久以内算新鲜, 超过就退回用本机日期(防云端断连后卡住) */
    static final long STUDY_SERVER_DATE_FRESH_MS = 24 * 60 * 60 * 1000L;
    /**
     * 服务端字库轮换的锚点(整库 + 起始日期 + 起始下标)。
     *
     * 有了它电视能自己算出"任意一天"该是哪个字, 不用等下一次云端同步 ——
     * 电视关一夜再开时, 服务端日期还是昨天的, 只靠每日下发的话会先摆错一个字
     * 再改回来(2026-09-14 早上实测: 先"午"后"一")。
     */
    static final String KEY_STUDY_LIB_START = "study_library_start";
    static final String KEY_STUDY_LIB_OFFSET = "study_library_offset";
    static final String KEY_STUDY_LIB_WORDS = "study_library_words";
    static final String KEY_STUDY_WAIT_SECONDS = "study_wait_seconds";
    static final String KEY_CLOUD_URL = "cloud_url";
    static final String KEY_CLOUD_TOKEN = "cloud_token";
    static final String KEY_CLOUD_VERSION = "cloud_version";

    static final int DEFAULT_LIMIT_MINUTES = 15;
    /** 每天累计最多看多久, 0 表示不限 */
    static final int DEFAULT_DAILY_LIMIT_MINUTES = 30;
    /** 两次观看之间至少间隔多久(分钟), 0 表示不限制 */
    static final int DEFAULT_COOLDOWN_MINUTES = 30;
    /** 认字页"我学会啦"按钮要等多少秒才能点(家长可改, 0 = 不用等) */
    static final int DEFAULT_STUDY_WAIT_SECONDS = 60;
    /** 到点后先倒计时这么久再关机(机主定的 5 分钟, 家长可以在这个时间里解锁) */
    static final int DEFAULT_BLOCK_COUNTDOWN_SECONDS = 5 * 60;
    /** 家长解锁的默认密码, 可以在手机上改(见 RemoteConfigServer / 调试 intent) */
    static final String DEFAULT_PARENT_PASSWORD = "2468";
    /** 解锁后放行多久(分钟) */
    static final int DEFAULT_PARENT_PASS_MINUTES = 30;
    /** 上学时段: 工作日 08:30–16:00 不许看(机主 2026-10-20: 改成 8 点半) */
    static final int DEFAULT_SCHOOL_START_MINUTES = 8 * 60 + 30;
    static final int DEFAULT_SCHOOL_END_MINUTES = 16 * 60;
    static final boolean DEFAULT_SCHOOL_WEEKDAYS_ONLY = true;
    /** 睡觉时段: 每天 20:00–24:00 不许看(机主: 晚上 20 点以后不许看) */
    static final int DEFAULT_NIGHT_START_MINUTES = 20 * 60;
    static final int DEFAULT_NIGHT_END_MINUTES = 24 * 60;

    /**
     * 屏幕提醒里默认叫的名字。真名不进仓库：家长在手机/云端配置里填自己的，
     * 没填就显示这个中性默认值（见 Prefs.childName）。
     */
    static final String DEFAULT_WATCHER_NAME = "小宇";
    /** 老名字，留着只是兼容旧代码里的引用 */
    static final String WATCHER_NAME = DEFAULT_WATCHER_NAME;

    /**
     * 识字配图（AI 生成，按字缓存）。文件名是字的 Unicode 码点，比如 虫 U+866B -> 866b.jpg。
     * 没有图的字直接 404，认字页就不显示那块 —— 不挡认字流程。
     */
    static final String PICTURE_BASE = "https://file.awen.me/tvguard/pictures/";
    /**
     * 配图版本：换图时改这里，电视的本地缓存键跟着变，不用清应用数据。
     */
    static final String PICTURE_VERSION = "v2";

    /** 手机 App 通过局域网改设置的端口 */
    static final int REMOTE_PORT = 8799;
    /** 简易口令, 免得同一局域网里别的设备随手就能改 */
    static final String REMOTE_TOKEN = "awen-tv-guard";

    /**
     * targetSdk 固定为 28 (见 AndroidManifest.xml)。
     *
     * Android 10 起禁止应用从后台启动界面, 判定依据是调用方自己的 targetSdk:
     * 只有 targetSdk >= 29 才会被拦。海信这个 ROM 每次开机都会把
     * SYSTEM_ALERT_WINDOW 这个豁免权限重置成 ignore, 靠权限走不通, 所以只能
     * 用 targetSdk 28 这条豁免路径, 否则开机拉不起哔哩哔哩。
     */
    static final int BACKGROUND_START_EXEMPT_TARGET_SDK = 28;

    static final long TICK_INTERVAL_MS = 5000L;

    private Config() {
    }
}
