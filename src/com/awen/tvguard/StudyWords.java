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
 * - 每天固定一个字, 用"当天日期"算下标, 所以同一天电视和手机看到的是同一个字,
 *   跨天自动换新字, 一轮走完之前不会重复;
 * - **每次进入系统都要先过认字页**(家长要的是"当天不管什么时候开机/唤醒, 第一屏
 *   都是今天的字"), 不是"当天认过一次就免了"。所以认字页有两层状态:
 *   {@link #learnedToday} 记"这个字今天认过没有", {@link #gatePending} 记"这一轮
 *   过没过" —— 每次进入都 arm 一次, 孩子按了按钮才 clear。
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
        long day = localEpochDay();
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
     * 当天这个字还没认过 -> 一定要过; 认过之后, 只要这一轮又"进入"过系统
     * (开机/唤醒/手动打开) 也要再过一遍, 孩子按了按钮才放行。
     */
    static boolean gatePending(Context context) {
        return !learnedToday(context) || Prefs.studyGatePending(context);
    }

    /** 重新武装认字页: 每次"进入系统"(冷启动、待机唤醒、手动打开看护)都调一次。 */
    static void armGate(Context context) {
        Prefs.setStudyGatePending(context, true);
    }

    /** 孩子按了"我学会啦，也会写了": 这一轮不再拦。 */
    static void clearGate(Context context) {
        Prefs.setStudyGatePending(context, false);
    }

    /**
     * "今天"是哪一天: 优先用服务端同步来的日期(服务端时钟可信, 电视自己的
     * 时钟可能断电丢时间或时区不对), 云端断连超过一天就退回本机日期。
     * 认字/指定的字都以这个日期为键, 保证"换字"和"要重新认"永远一致。
     */
    private static String todayKey(Context context) {
        String server = Prefs.studyServerDate(context);
        if (!server.isEmpty()
                && System.currentTimeMillis() - Prefs.studyServerDateAt(context)
                        < Config.STUDY_SERVER_DATE_FRESH_MS) {
            return server;
        }
        return localTodayKey();
    }

    /** 本机时区的当天日期串(yyyy-MM-dd)。 */
    private static String localTodayKey() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    /** 本机时区的天数序号(时区感知 —— 用 UTC 毫秒算的话, 早上 8 点前还算"昨天")。 */
    private static long localEpochDay() {
        return java.time.LocalDate.now().toEpochDay();
    }
}
