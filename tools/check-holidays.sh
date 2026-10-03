#!/usr/bin/env bash
# 节假日判断自检: 纯 Java 跑 Holidays, 不碰 Android SDK。
#
#   tools/check-holidays.sh
#
# 覆盖: 表读得进来 / 法定节假日不上学 / 调休补课日(周末)要上学 / 普通工作日上学 /
# 普通周末不上学 / "每天"模式(weekdays_only=0) 除节假日都上学; 有 APK 时再确认
# assets/holidays.txt 真打进了包里。
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JAVA_HOME="${JAVA_HOME_17:-$HOME/.local/share/mise/installs/java/17.0.2}"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

cat > "$WORK_DIR/SelfTest.java" <<'JAVA'
package com.awen.tvguard;

import java.io.FileInputStream;
import java.util.Calendar;

public final class SelfTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Holidays.load(new FileInputStream(args[0]));
        check(Holidays.size() > 60, "表条数 " + Holidays.size());
        check(Holidays.isOff("2026-10-05"), "2026-10-05 国庆放假");
        check(Holidays.isWork("2026-10-10"), "2026-10-10 调休补课");
        check(!Holidays.isOff("2026-10-12"), "2026-10-12 普通周一");
        check(dayOfWeek("2026-10-05") == Calendar.MONDAY, "2026-10-05 确实是周一");
        check(dayOfWeek("2026-10-10") == Calendar.SATURDAY, "2026-10-10 确实是周六");

        check(!Holidays.isSchoolDay("2026-10-05", true, Calendar.MONDAY),
                "放假的周一不上学");
        check(Holidays.isSchoolDay("2026-10-10", true, Calendar.SATURDAY),
                "补课的周六要上学");
        check(Holidays.isSchoolDay("2026-10-12", true, Calendar.MONDAY),
                "普通周一上学");
        check(!Holidays.isSchoolDay("2026-10-11", true, Calendar.SUNDAY),
                "普通周日不上学");
        check(Holidays.isSchoolDay("2026-10-11", false, Calendar.SUNDAY),
                "每天模式周日也上学");
        check(!Holidays.isSchoolDay("2026-10-05", false, Calendar.MONDAY),
                "每天模式节假日仍不上学");
        System.out.println("OK " + checks + " 项");
    }

    private static int dayOfWeek(String date) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(Integer.parseInt(date.substring(0, 4)),
                Integer.parseInt(date.substring(5, 7)) - 1,
                Integer.parseInt(date.substring(8, 10)));
        return c.get(Calendar.DAY_OF_WEEK);
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError("不通过: " + what);
        }
        checks++;
    }
}
JAVA

mkdir -p "$WORK_DIR/classes"
"$JAVA_HOME/bin/javac" -nowarn -d "$WORK_DIR/classes" \
    "$PROJECT_DIR/src/com/awen/tvguard/Holidays.java" \
    "$WORK_DIR/SelfTest.java"
"$JAVA_HOME/bin/java" -cp "$WORK_DIR/classes" com.awen.tvguard.SelfTest \
    "$PROJECT_DIR/assets/holidays.txt"

apk="$(ls -1 "$PROJECT_DIR"/build/tv_boot_guard_*.apk 2>/dev/null | tail -1 || true)"
if [ -n "$apk" ] && command -v unzip >/dev/null; then
    unzip -l "$apk" | grep -q 'assets/holidays.txt' \
        || { echo "APK 里没有 assets/holidays.txt: $apk" >&2; exit 1; }
    echo "APK 内含节假日表: $(basename "$apk")"
fi
