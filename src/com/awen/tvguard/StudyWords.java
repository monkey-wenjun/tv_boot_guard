package com.awen.tvguard;

import android.content.Context;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 每天认一个字: 认完了才给看电视。
 *
 * - 字表是幼儿园大班常见的识字范围(数字/身体/家人/自然/方位/动物/动作/日常物品…);
 * - 每天固定一个字。云端配了字库时按**服务端那套轮换**(服务端把整库和锚点一起
 *   下发, 见 {@link #serverRotationWord})算, 服务端没配才退回本机这张表;
 *   "今天"以服务端日期为准(电视关机一夜没同步时按两者里较晚的那天, 见
 *   {@link #todayKey}), 跨天自动换新字, 一轮走完之前不会重复;
 * - **当天认过一次就免**(机主 2026-10-24 改的, 原来是"每次进入系统都先过一遍认字页,
 *   不管什么时候开机第一屏都是今天的字"): 认过之后再开机/唤醒不再重问同一个字, 直接
 *   放行; 当天没认过时, 每次进入系统仍把认字页顶到第一屏。所以认字页有两层状态:
 *   {@link #learnedToday} 记"这个字今天认过没有"(跨天失效), {@link #gatePending} 记
 *   "这一轮过没过" —— 没认过才 arm, 孩子按了按钮才 clear。
 */
final class StudyWords {
    /** 大班识字范围的常用字(重复的会在初始化时去掉) */
    private static final String LIST =
            "一二三四五六七八九十百千万"
            + "人口手足目耳鼻头心牙舌力毛皮"
            + "爸妈爷奶哥姐弟妹儿女子父母家"
            + "日月水火山石田土天云风雨雪电"
            + "上下左右前后里外中大小多少高"
            + "长短远近早晚白黑红黄蓝绿灰紫"
            + "猫狗鸟鱼虫马牛羊鸡鸭兔象虎熊"
            + "走跑跳飞看听说读写画玩吃喝睡"
            + "起坐站拿放开去回问答学习"
            + "书包本笔纸门窗户桌椅床衣帽鞋"
            + "车船机路桥树花草叶果米饭菜汤"
            + "好是不我你他有在和都能"
            + "星光沙河海春夏秋冬东南西北"
            + "午今明昨年月时分秒点半";

    private static final char[] WORDS = buildWords();
    /** 每天换个字的步长(质数), 与总数互质所以能走遍全表 */
    private static final long STEP = 7919L;

    private StudyWords() {
    }

    private static char[] buildWords() {
        Set<Character> unique = new LinkedHashSet<>();
        for (int i = 0; i < LIST.length(); i++) {
            char c = LIST.charAt(i);
            if (c > ' ') {
                unique.add(c);
            }
        }
        char[] words = new char[unique.size()];
        int index = 0;
        for (Character c : unique) {
            words[index++] = c;
        }
        return words;
    }

    static int count() {
        return WORDS.length;
    }

    /**
     * 今天的字。家长在手机上指定过就用指定的, 否则按日期随机。
     * 同一天电视和手机看到的是同一个字, 跨天自动换。
     */
    static String today(Context context) {
        String custom = customToday(context);
        if (!custom.isEmpty()) {
            return custom;
        }
        // 云端字库轮换: 有了服务端的锚点就照服务端那套算, 电视关一夜再开也能
        // 直接算出今天该是哪个字, 不会先摆一个别处的字、等同步回来再改
        String fromServer = serverRotationWord(context);
        if (fromServer != null) {
            return fromServer;
        }
        long day = epochDayOf(todayKey(context));
        int index = (int) Math.floorMod(day * STEP, WORDS.length);
        return String.valueOf(WORDS[index]);
    }

    /** 家长今天指定过字吗(空字符串表示没有, 走系统随机) */
    static String customToday(Context context) {
        if (!todayKey(context).equals(Prefs.studyCustomDate(context))) {
            return "";
        }
        return Prefs.studyCustomWord(context);
    }

    /** 家长在手机上指定今天的字; 传空字符串表示取消指定, 回到系统随机。 */
    static void setToday(Context context, String word) {
        String cleaned = word == null ? "" : word.trim().replaceAll("\\s+", "");
        if (cleaned.length() > 2) {
            cleaned = cleaned.substring(0, 2);
        }
        // 没变化就别动: 云端每次改别的设置都会把字再带一遍, 不跳过的话
        // 孩子认完的字会被反复清零
        if (cleaned.isEmpty()) {
            if (Prefs.studyCustomDate(context).isEmpty()) {
                return;
            }
        } else if (todayKey(context).equals(Prefs.studyCustomDate(context))
                && cleaned.equals(Prefs.studyCustomWord(context))) {
            return;
        }
        Prefs.setStudyCustom(context, cleaned.isEmpty() ? "" : todayKey(context), cleaned);
        // 换了新字, 今天得重新认一遍
        Prefs.setStudyLearnedDate(context, "");
    }

    /** 今天认过了没有 */
    static boolean learnedToday(Context context) {
        return todayKey(context).equals(Prefs.studyLearnedDate(context));
    }

    static void markLearned(Context context) {
        Prefs.setStudyLearnedDate(context, todayKey(context));
    }

    /**
     * 现在还要不要先过认字页。
     *
     * 当天这个字还没认过 -> 一定要过; 认过之后这一整天都放行, 后面的开机/唤醒不再重问
     * (机主 2026-10-24: "这个'家'字早上已经认过了", 原来每次进入都 re-arm, 早上认完
     * 下午开机还问同一个字)。
     */
    static boolean gatePending(Context context) {
        return !learnedToday(context) || Prefs.studyGatePending(context);
    }

    /**
     * 重新武装认字页: 每次"进入系统"(冷启动、待机唤醒、手动打开看护)都调一次。
     *
     * 当天的字已经认过就把这一轮直接标成过了, 不再拦。
     */
    static void armGate(Context context) {
        Prefs.setStudyGatePending(context, !learnedToday(context));
        // 认字页前面还有开机问答(早饭/刷牙/上学时间), 一起重新武装: 没认过的日子仍是
        // "先答题 -> 再认字 -> 才放行"(见 HabitQuizActivity, 按各自时间点裁题)
        Prefs.setHabitPending(context, true);
    }

    /** 孩子按了"我学会啦，也会写了": 这一轮不再拦。 */
    static void clearGate(Context context) {
        Prefs.setStudyGatePending(context, false);
    }

    /**
     * "今天"是哪一天: 优先用服务端同步来的日期(服务端时钟可信, 电视自己的
     * 时钟可能断电丢时间或时区不对), 云端断连超过一天就退回本机日期。
     * 认字/指定的字都以这个日期为键, 保证"换字"和"要重新认"永远一致。
     *
     * 但服务端日期只可能"落后"(电视关机一夜没同步, 收到的还是昨天的日期),
     * 所以取两者里较晚的那天 —— 否则跨天后的第一次开机仍按昨天的日期取字,
     * 等下一次同步回来才改成今天的字(2026-09-14 早上实测: 先"午"后"一")。
     */
    private static String todayKey(Context context) {
        String server = Prefs.studyServerDate(context);
        String local = localTodayKey();
        boolean serverFresh = !server.isEmpty()
                && System.currentTimeMillis() - Prefs.studyServerDateAt(context)
                        < Config.STUDY_SERVER_DATE_FRESH_MS;
        // yyyy-MM-dd 定长, 按字典序比就是按日期先后比
        return serverFresh && server.compareTo(local) > 0 ? server : local;
    }

    /**
     * 按服务端下发的字库轮换算某一天的字。
     *
     * 服务端 words.go 的 libraryIndex 是: 从 word_start 那天起每天前进一格,
     * 再加一个 word_offset 起点。这里照搬同一套算法(日期用 {@link #todayKey}),
     * 所以算出来的字和服务端下发的永远一致 —— 也就不会出现"先摆一个字、一会儿
     * 又变成另一个字"。字库还没下发过(没配云端)时返回 null, 走本机的随机表。
     */
    private static String serverRotationWord(Context context) {
        String words = Prefs.studyLibraryWords(context);
        String start = Prefs.studyLibraryStart(context);
        if (words.isEmpty() || start.isEmpty()) {
            return null;
        }
        long startDay = epochDayOf(start);
        if (startDay <= 0) {
            return null;
        }
        long day = epochDayOf(todayKey(context));
        if (day <= 0) {
            return null;
        }
        long index = Math.floorMod(Prefs.studyLibraryOffset(context) + (day - startDay),
                words.length());
        return String.valueOf(words.charAt((int) index));
    }

    /** yyyy-MM-dd -> 天数序号, 解析失败返回 -1。 */
    private static long epochDayOf(String date) {
        if (date == null || date.length() != 10) {
            return -1L;
        }
        try {
            return java.time.LocalDate.parse(date).toEpochDay();
        } catch (Exception e) {
            return -1L;
        }
    }

    /** 本机时区的当天日期串(yyyy-MM-dd)。 */
    private static String localTodayKey() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }
}
