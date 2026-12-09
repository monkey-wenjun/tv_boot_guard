#!/usr/bin/env bash
# 开机巡检 + 授权自愈: 电视醒着时, 把 ROM 开机时会重置/破坏的东西补回去,
# 再确认前台停在看护页或哔哩哔哩里。
#
# 为什么要这个脚本 (都是实测踩出来的, 详见 README「这台电视上的坑」):
#   - SYSTEM_ALERT_WINDOW 这个 appop 每次开机都被 ROM 复位成 ignore,
#     复位后看护自己拉界面会被系统静默丢弃 (Abort background activity
#     starts) —— 冷启动第一屏就停在 VIDAA 桌面, 按主页键也能绕过认字页。
#     必须每次开机后补回 allow。
#   - GET_USAGE_STATS 同理一并补, 用它判断哔哩哔哩是否在前台。
#   - 第三方无障碍服务(自动跳过 B 站启动广告)每次开机也被 ROM 从
#     enabled_accessibility_services 里清掉, 这里一并追加回来。
#   - 唤醒启动项 settings_startup_source_custom_pkg_key ROM 会按"遥控器最近
#     用过的应用"改写, 周期性地写回看护, 防止唤醒首屏变成别的应用。
#   - 看护进程被杀 / 电视停在系统桌面时, 把看护页拉回前台。
#
# 用法:
#   tv-boot-check.sh keepalive        # 没在跑就拉起常驻守护(补授权 + 抢回看护页)
#   tv-boot-check.sh keepalive-grant  # 同上, 但**只补授权/补服务, 不抢画面**(2026-10-29 起的默认推荐)
#   tv-boot-check.sh daemon           # 常驻循环本体(默认 10 秒一轮)
#   tv-boot-check.sh status           # 看守护在不在 + 电视当前状态 + 最近日志
#   tv-boot-check.sh once             # 前台跑一轮(手动排查用)
#
# 199 上的部署(cron 里只留 keepalive 这一条):
#
#   * * * * * /home/wenjun/tv-boot-check/tv-boot-check.sh keepalive-grant >/dev/null 2>&1
#
# 为什么是 keepalive-grant 而不是 keepalive: 机主 2026-10-10 要求"不要自动唤起",
# 把整条 cron 注释掉了 —— 结果 19 天里 ROM 每次开机复位的 SYSTEM_ALERT_WINDOW 没人补,
# 角标挂不出来、到点提示页也起不来(2026-10-29 孩子因此超看)。抢画面那半句去掉,
# 补授权这半句留着, 两头都不委屈。
#
# 为什么是常驻守护而不是每 2 分钟一条 cron (2026-09-15 改的):
#   冷启动时 ROM 要用几十秒才把 adbd 拉起来, 而看护在开机后 23~50 秒就试着
#   把认字页顶到前台了 —— 那时 appop 还是 ignore, 拉不起来; 看护自己只盯
#   180 秒(BOOT_PAGE_WATCH_MS)。cron 的粒度是 1 分钟, 而"adb 上线 -> 补授权"
#   落在看护窗口里纯看运气。守护每 10 秒补一次, 授权在 adb 上线后十几秒内
#   就恢复, 看护那次重试必然成功 —— 实测开机约 40 秒电视就自己进了认字页,
#   不用等人。顺带把"按主页键跑掉"的抓回延迟从最多 2 分钟压到十几秒。
#
# 判定逻辑(每一轮):
#   - 电视睡着/没开机(adb 连不上, 或屏幕没亮) -> 不管, 不替孩子开电视
#   - 补授权 (appops / 唤醒启动项, 幂等; 只有值真的变了才打日志)
#   - 看护进程死了 -> 走 JobScheduler 补起 GuardService(不抢画面)
#   - 前台不是看护也不是哔哩哔哩 -> 把看护页拉到前台
#   - 同一条日志 5 分钟内不重复打(守护 10 秒一轮, 否则会把日志刷爆)
set -u

TOOLS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=tv-common.sh
. "$TOOLS_DIR/tv-common.sh"

BASE_DIR="${TV_BOOT_CHECK_DIR:-$HOME/tv-boot-check}"
STATE_DIR="$BASE_DIR/state"
RUN_LOG="${TV_BOOT_CHECK_LOG:-$BASE_DIR/run.log}"
LOCK_FILE="$STATE_DIR/.lock"
PID_FILE="$STATE_DIR/pid"
POLL_SECONDS="${TV_BOOT_CHECK_POLL:-10}"
PROBE_TIMEOUT="${TV_BOOT_CHECK_PROBE_TIMEOUT:-15}"
REPEAT_LOG_SECONDS="${TV_BOOT_CHECK_REPEAT_LOG:-300}"
# 只补授权、不抢画面(2026-10-29 机主定, 用法 keepalive-grant / daemon-grant):
# 前台停在别的应用时不再把看护页顶回来 —— 大人用电视的时候被巡检抢走画面就是这么来的。
# 但授权和看护服务必须继续补: SYSTEM_ALERT_WINDOW 被 ROM 开机复位成 ignore 之后,
# 角标挂不出来, 到点提示页的 startActivity 也会被系统按"Abort background activity
# starts"丢掉, 孩子就直接越过管控继续看了(2026-10-29 实测踩过)。
GRANT_ONLY="${TV_BOOT_CHECK_GRANT_ONLY:-0}"

# 看护/哔哩哔哩的包名, 和 tv-auto-off.sh 用的是同一套
GUARD_PKG="com.awen.tvguard"
BILI_PKG="com.xiaodianshi.tv.yst"
# 电视切到 HDMI/直播信号源时, 前台就是这个 LiveTvActivity（实测 2026-10-03）。
# 大人自己切过去看电脑/直播是正常操作, 巡检不去抢（抢了就是"切过去又被拉回来"）。
LIVETV_PKG="com.jamdeo.tv.livetv"
STARTUP_KEY="settings_startup_source_custom_pkg_key"
# 自动跳过哔哩哔哩启动广告的无障碍服务
A11Y_SERVICE="$GUARD_PKG/$GUARD_PKG.AdSkipService"

mkdir -p "$STATE_DIR"

log() { printf '[%s] %s\n' "$(date '+%F %T')" "$*" >>"$RUN_LOG"; }

# 同一条消息 5 分钟内只打一次, 免得"电视停在 XX"这种每轮都成立的条件刷屏
LAST_MSG=""
LAST_MSG_AT=0
note() {
    local now
    now=$(date +%s)
    if [ "$1" = "$LAST_MSG" ] && [ $((now - LAST_MSG_AT)) -lt "$REPEAT_LOG_SECONDS" ]; then
        return 0
    fi
    LAST_MSG="$1"
    LAST_MSG_AT="$now"
    log "$1"
}

adb_do() { timeout "$PROBE_TIMEOUT" adb "$@" 2>/dev/null; }
tvsh() { timeout "$PROBE_TIMEOUT" adb -s "$1" shell "${@:2}" 2>/dev/null; }

# 用锁文件判断守护在不在 —— pgrep -f 会被调用方自己的命令行误伤
# (keepalive 的 ssh 命令行里就带着 "tv-boot-check.sh daemon" 这串字)
daemon_running() { ! flock -n "$LOCK_FILE" true 2>/dev/null; }

# 找电视: 先看已连上的候选, 再主动 connect 一次。整体带 timeout, 免得电视
# 睡着时 adb connect 卡住(那样循环就废了)。电视待机时 adbd 常常还在, 所以
# 后面还要单独判一次亮屏。
probe_serial() {
    local candidate
    local candidates=("${TV_SERIAL:-}" "$TV_ETH" "$TV_WIFI" "$TV_WIFI_OLD")
    for candidate in "${candidates[@]}"; do
        [ -n "$candidate" ] || continue
        if [ "$(adb_do -s "$candidate" get-state)" = "device" ]; then
            printf '%s' "$candidate"
            return 0
        fi
    done
    for candidate in "${candidates[@]}"; do
        [ -n "$candidate" ] || continue
        adb_do connect "$candidate" >/dev/null
        if [ "$(adb_do -s "$candidate" get-state)" = "device" ]; then
            printf '%s' "$candidate"
            return 0
        fi
    done
    return 1
}

# 补授权 + 写回唤醒启动项。幂等; 只有值真的变了才回一行, 让调用方决定打不打日志。
# appops get 的输出带 "time=... ago"(每次用都会变), 所以只比冒号后、分号前的档位。
heal_grants() {
    local serial="$1"
    tvsh "$serial" '
        op() { appops get '"$GUARD_PKG"' "$1" 2>/dev/null | sed "s/;.*//" | tr -d "\r"; }
        en() { settings get secure accessibility_enabled 2>/dev/null | tr -d "\r"; }
        a11y() { settings get secure enabled_accessibility_services 2>/dev/null | grep -c "'"$A11Y_SERVICE"'"; }
        before="$(op SYSTEM_ALERT_WINDOW)|$(op GET_USAGE_STATS)|$(settings get system '"$STARTUP_KEY"')|$(en)|$(a11y)"
        appops set '"$GUARD_PKG"' SYSTEM_ALERT_WINDOW allow
        appops set '"$GUARD_PKG"' GET_USAGE_STATS allow
        settings put system '"$STARTUP_KEY"' '"$GUARD_PKG"'
        cur="$(settings get secure enabled_accessibility_services 2>/dev/null | tr -d "\r")"
        case "$cur" in
            *"'"$A11Y_SERVICE"'"*) ;;
            ""|"null") settings put secure enabled_accessibility_services "'"$A11Y_SERVICE"'" ;;
            *) settings put secure enabled_accessibility_services "$cur:'"$A11Y_SERVICE"'" ;;
        esac
        settings put secure accessibility_enabled 1
        after="$(op SYSTEM_ALERT_WINDOW)|$(op GET_USAGE_STATS)|$(settings get system '"$STARTUP_KEY"')|$(en)|$(a11y)"
        if [ "$before" != "$after" ]; then
            printf "授权/启动项已补回: %s -> %s\n" "$before" "$after"
        fi
    '
}

# 看护进程不在了就补回来(不动屏幕)。
ensure_service() {
    local serial="$1" guard_pid
    guard_pid="$(tvsh "$serial" "pidof $GUARD_PKG" | tr -d '\r')"
    [ -n "$guard_pid" ] && return 0
    # 注意: GuardService 是 exported=false, shell 的 am start-foreground-service 会被
    # ROM 拒掉("Requires permission not exported from uid"), 所以走 JobScheduler ——
    # 看护一直登记着 setPersisted 的 2001/2002 任务, 强制跑一下就能把服务叫回来,
    # 而且不会像 am start 那样动屏幕(小孩正看着的时候别抢他的画面)。
    adb_do -s "$serial" shell "cmd jobscheduler run -f $GUARD_PKG 2001" >/dev/null 2>&1
    note "看护进程不在, 已补起 GuardService ($serial)"
}

# 停在桌面/别的应用时把看护页拉回前台。直播信号源和哔哩哔哩都不去抢。
pull_guard_page() {
    local serial="$1" foreground
    foreground="$(tvsh "$serial" \
        'dumpsys activity activities 2>/dev/null | grep -m1 mResumedActivity' | tr -d '\r')"

    case "$foreground" in
        *"$GUARD_PKG"*|*"$BILI_PKG"*)
            # 已经停在看护页或哔哩哔哩里, 不用动
            return 0
            ;;
        *"$LIVETV_PKG"*)
            # 电视在 HDMI/直播信号源上：大人自己切过去的时候巡检别去抢看护页，
            # 否则刚切过去的画面会被顶掉（"切到别的信号源还被强制拉回"就是这么来的）。
            # 孩子在该看哔哩哔哩的时候乱跑，由看护自己的"拉回哔哩哔哩"兜着。
            return 0
            ;;
        *)
            # 停在系统桌面/设置等其它界面: 把看护页拉到前台
            adb_do -s "$serial" shell \
                "am start -n $GUARD_PKG/.MainActivity --ez boot_launch true" >/dev/null 2>&1
            note "电视停在 $foreground, 已拉起看护页 ($serial)"
            ;;
    esac
}

# 一轮: 只对"亮屏且 adb 连得上"的电视动手
pass() {
    local serial interactive healed
    serial="$(probe_serial)" || return 0

    interactive="$(tvsh "$serial" 'dumpsys power 2>/dev/null' \
        | grep -c 'mHalInteractiveModeEnabled=true')"
    [ "${interactive:-0}" -ge 1 ] || return 0

    healed="$(heal_grants "$serial")"
    [ -n "$healed" ] && note "$healed"

    ensure_service "$serial"
    if [ "$GRANT_ONLY" = "1" ]; then
        return 0
    fi
    pull_guard_page "$serial"
}

run_daemon() {
    exec 9>"$LOCK_FILE"
    if ! flock -n 9; then
        log "已有巡检守护在跑, 本次调用直接退出"
        exit 0
    fi
    echo $$ >"$PID_FILE"
    log "巡检守护启动 (pid $$, 每 ${POLL_SECONDS} 秒一轮, 只补授权=${GRANT_ONLY})"
    trap 'log "巡检守护退出 (pid $$)"; exit 0' TERM INT
    while true; do
        pass
        sleep "$POLL_SECONDS"
    done
}

show_status() {
    local serial
    echo "目录      : $BASE_DIR"
    echo "守护进程  : $(daemon_running && echo 在跑 || echo 没跑)"
    echo "守护 pid  : $(cat "$PID_FILE" 2>/dev/null || echo -)"
    if serial="$(probe_serial)"; then
        echo "电视      : $serial"
        tvsh "$serial" '
            echo "亮灭屏    : $(dumpsys power 2>/dev/null | grep -m1 mWakefulness)"
            echo "授权      : $(appops get '"$GUARD_PKG"' SYSTEM_ALERT_WINDOW 2>/dev/null | sed "s/;.*//")"
            echo "无障碍    : $(settings get secure enabled_accessibility_services 2>/dev/null | grep -c "'"$A11Y_SERVICE"'")"
            echo "启动项    : $(settings get system '"$STARTUP_KEY"')"
            echo "看护 pid  : $(pidof '"$GUARD_PKG"')"
            echo "前台      : $(dumpsys activity activities 2>/dev/null | grep -m1 mResumedActivity)"
        '
    else
        echo "电视      : 不在线"
    fi
    echo "--- 最近日志 ---"
    tail -n 10 "$RUN_LOG" 2>/dev/null || echo "(暂无)"
}

case "${1:-once}" in
daemon)
    run_daemon
    ;;
daemon-grant)
    GRANT_ONLY=1
    run_daemon
    ;;
keepalive)
    if daemon_running; then
        exit 0
    fi
    setsid nohup "$0" daemon >>"$RUN_LOG" 2>&1 &
    log "keepalive: 拉起巡检守护"
    ;;
keepalive-grant)
    if daemon_running; then
        exit 0
    fi
    setsid nohup "$0" daemon-grant >>"$RUN_LOG" 2>&1 &
    log "keepalive: 拉起巡检守护(只补授权, 不抢画面)"
    ;;
once)
    log "手动巡检一轮"
    pass
    show_status
    ;;
once-grant)
    GRANT_ONLY=1
    log "手动巡检一轮(只补授权)"
    pass
    show_status
    ;;
status)
    show_status
    ;;
*)
    echo "用法: $0 [keepalive|keepalive-grant|daemon|daemon-grant|status|once|once-grant]" >&2
    exit 2
    ;;
esac
