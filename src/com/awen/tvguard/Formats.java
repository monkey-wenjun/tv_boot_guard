package com.awen.tvguard;

import java.util.Locale;

/** 时长格式化, 界面、通知、日志共用。 */
final class Formats {
    private Formats() {
    }

    static String duration(long millis) {
        long totalSeconds = Math.max(0L, millis) / 1000L;
        return String.format(Locale.getDefault(), "%d分%02d秒",
                totalSeconds / 60L, totalSeconds % 60L);
    }
}
