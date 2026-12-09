#!/usr/bin/env bash
# 开机/唤醒自动抓包 —— 电视的 adb 一上线就立刻把日志和状态落盘。
#
# 为什么需要它: "开机后哔哩哔哩很卡 / 停在加载失败页" 这类问题只在唤醒那一刻
# 出现, 等我们人肉连上去看的时候, 那一刻的日志早被 ROM 那几条刷屏日志挤掉了。
# 这个脚本 7x24 待命, 电视一上线就开抓, 下线就收工, 每个"场次"存一个目录。
#
# 用法:
#   tv-capture.sh keepalive   # 没在跑就拉起来(cron 每分钟调一次, 见下)
#   tv-capture.sh daemon      # 常驻循环本体
#   tv-capture.sh status      # 看抓到了哪些场次
#   tv-capture.sh once        # 前台跑一场(手动测试用, 电视下线或到时退出)
#
# 199 上的部署(和 tv-auto-off / tv-boot-check 一样的路子):
#   ~/tv-capture/tv-capture.sh + tv-common.sh
#   * * * * * /home/wenjun/tv-capture/tv-capture.sh keepalive >/dev/null 2>&1
#
# 每场目录里:
#   snapshot.txt  刚上线那一刻的状态(唤醒启动项 / appops / 被禁用的接收器 /
#                 uptime / 内存 / 前台 / 看护 8799 的状态)
#   timeline.txt  周期采样: uptime + 亮灭屏 + 前台应用 + 可用内存 + 两个 pid
#                 (刚上线的头 2 分钟每 5 秒一次, 之后每 30 秒一次)
#   logcat.txt    main+system+events 三个缓冲区(滤掉 ROM 那几条每秒刷屏的)
#
# 只读: 全程只有 get-state / dumpsys / logcat / settings get, 不动电视任何状态。
set -uo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=tv-common.sh
. "$DIR/tv-common.sh"

BASE_DIR="${TV_CAPTURE_DIR:-$HOME/tv-capture}"
SESSION_DIR="$BASE_DIR/sessions"
STATE_DIR="$BASE_DIR/state"
RUN_LOG="$BASE_DIR/capture.log"
PID_FILE="$STATE_DIR/capture.pid"
LOCK_FILE="$STATE_DIR/.lock"

POLL_SECONDS="${TV_CAPTURE_POLL:-5}"
DENSE_SECONDS="${TV_CAPTURE_DENSE:-120}"
TIMELINE_DENSE="${TV_CAPTURE_TIMELINE_DENSE:-5}"
TIMELINE_LOOSE="${TV_CAPTURE_TIMELINE_LOOSE:-30}"
KEEP_SESSIONS="${TV_CAPTURE_KEEP:-10}"
MAX_LOG_BYTES="${TV_CAPTURE_MAX_BYTES:-16777216}"
PROBE_TIMEOUT="${TV_CAPTURE_PROBE_TIMEOUT:-15}"
ONCE_SECONDS="${TV_CAPTURE_ONCE_SECONDS:-90}"

# ROM 自己那几条每秒刷屏的日志, 留着只会把有用的挤掉(实测占日志量 90%+)
SKIP_TAGS='TVMW@audiodata|_MI_WDT_SendHeartBeat|rtk_heartbeat|am_pss|notification_enqueue|auditd|sysui_multi_action|JniMqttClient|HsAmbienceMqtt|resolv|liblog'

mkdir -p "$SESSION_DIR" "$STATE_DIR"

log() { printf '[%s] %s\n' "$(date '+%F %T')" "$*" >> "$RUN_LOG"; }

# 用锁文件判断守护在不在 —— pgrep -f 会被调用方自己的命令行误伤
# (keepalive 的 ssh 命令行里就带着 "tv-capture.sh daemon" 这串字)
daemon_running() { ! flock -n "$LOCK_FILE" true 2>/dev/null; }

adb_do() { timeout "$PROBE_TIMEOUT" adb "$@" 2>/dev/null; }

# 找电视: 先看已连上的候选, 再主动 connect 一次。整体带 timeout, 免得电视
# 睡着时 adb connect 卡住(那样循环就废了)。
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

sh() { timeout "$PROBE_TIMEOUT" adb -s "$1" shell "${@:2}" 2>/dev/null; }

start_logcat() {
    local session="$1" serial="$2"
    # 后台管道: $! 是 grep 的 pid, 杀掉它 adb logcat 下一次写就因为管道关闭退出
    adb -s "$serial" logcat -b main,system,events -v threadtime 2>&1 \
        | grep --line-buffered -vE "$SKIP_TAGS" >> "$session/logcat.txt" &
    echo $! > "$session/logcat.pid"
}

stop_logcat() {
    local session="$1"
    local pid
    pid="$(cat "$session/logcat.pid" 2>/dev/null)"
    [ -n "$pid" ] && kill "$pid" 2>/dev/null
    pkill -f "logcat -b main,system,events" 2>/dev/null
    sleep 1
    [ -n "$pid" ] && kill -9 "$pid" 2>/dev/null
    rm -f "$session/logcat.pid"
}

snapshot() {
    local session="$1" serial="$2"
    {
        echo "== 抓包开始: $(date '+%F %T')  ($serial) =="
        echo "-- 唤醒启动项:"
        sh "$serial" settings get system settings_startup_source_custom_pkg_key
        echo "-- appops:"
        sh "$serial" appops get com.awen.tvguard 2>/dev/null \
            | grep -E 'SYSTEM_ALERT_WINDOW|GET_USAGE_STATS'
        echo "-- 被 ROM 禁用的组件:"
        sh "$serial" dumpsys package com.awen.tvguard 2>/dev/null \
            | grep -A4 disabledComponents | grep -E 'com\.awen'
        echo "-- uptime:"
        sh "$serial" cat /proc/uptime
        echo "-- 内存:"
        sh "$serial" cat /proc/meminfo | head -3
        echo "-- 亮灭屏:"
        sh "$serial" dumpsys power | grep -m2 -E 'mWakefulness=|mHalInteractiveModeEnabled='
        echo "-- 前台:"
        sh "$serial" dumpsys activity activities | grep -m1 mResumedActivity
        echo "-- 进程:"
        echo "guard=$(sh "$serial" pidof com.awen.tvguard | tr -d '\r')"
        echo "bili=$(sh "$serial" pidof com.xiaodianshi.tv.yst | tr -d '\r')"
        echo "-- 看护 8799(可能还没起):"
        local ip="${serial%%:*}"
        timeout 5 curl -s "http://${ip}:8799/status?token=awen-tv-guard" \
            | grep -E 'status=|character=|gate_pending=|learned_today=|used_ms=|cooldown_left_ms='
    } > "$session/snapshot.txt" 2>&1
}

sample_timeline() {
    local session="$1" serial="$2"
    # 一次 adb shell 里把要的都打了 —— 电视慢, 每 5 秒发七八个 adb 往返会拖它
    {
        printf '%s ' "$(date '+%F %T')"
        timeout "$PROBE_TIMEOUT" adb -s "$serial" shell '
            printf "uptime=%s " "$(cut -d" " -f1 /proc/uptime)"
            printf "wake=%s " "$(dumpsys power | sed -n "s/^ *mWakefulness=\([A-Za-z]*\).*/\1/p" | head -1)"
            printf "interactive=%s " "$(dumpsys power | sed -n "s/^ *mHalInteractiveModeEnabled=\([a-z]*\).*/\1/p" | head -1)"
            printf "memAvail=%s " "$(sed -n "s/^MemAvailable: *\([0-9]*\) kB/\1/p" /proc/meminfo)"
            printf "guard=%s " "$(pidof com.awen.tvguard)"
            printf "bili=%s " "$(pidof com.xiaodianshi.tv.yst)"
            printf "fg=%s\n" "$(dumpsys activity activities | sed -n "s/.*mResumedActivity: ActivityRecord{[^ ]* u0 \([^ }]*\).*/\1/p" | head -1)"
        ' 2>/dev/null
    } >> "$session/timeline.txt"
}

# 新的一场开始: 把老的场次盘一遍(老的先压掉), 只留最近 KEEP_SESSIONS 场
rotate_sessions() {
    local keep_current="$1" dirs=() i dir
    mapfile -t dirs < <(ls -1dt "$SESSION_DIR"/*/ 2>/dev/null)
    for ((i = 0; i < ${#dirs[@]}; i++)); do
        dir="${dirs[$i]}"
        if [ "$dir" = "$keep_current/" ] || [ "$dir" = "$keep_current" ]; then
            continue
        fi
        if [ "$i" -ge "$KEEP_SESSIONS" ]; then
            rm -rf "$dir"
        else
            gzip -f "$dir"/*.txt 2>/dev/null
        fi
    done
}

run_loop() {
    local once="${1:-0}"
    if [ "$once" = "1" ]; then
        daemon_running && echo "提示: 抓包守护正在跑, 这次是额外抓一场(互不影响)" >&2
    else
        exec 9>"$LOCK_FILE"
        if ! flock -n 9; then
            log "已有抓包进程在跑, 本次调用直接退出"
            exit 0
        fi
        echo $$ > "$PID_FILE"
        log "抓包守护启动 (pid $$)"
    fi

    local capturing=0 serial="" session="" session_start=0 last_sample=0
    while true; do
        if serial="$(probe_serial)"; then
            if [ "$capturing" = 0 ]; then
                session="$SESSION_DIR/$(date '+%Y%m%d-%H%M%S')"
                mkdir -p "$session"
                printf '%s\n' "$serial" > "$session/serial"
                printf 'started %s (%s)\n' "$(date '+%F %T')" "$serial" >> "$session/timeline.txt"
                start_logcat "$session" "$serial"
                snapshot "$session" "$serial"
                rotate_sessions "$session"
                capturing=1
                session_start=$(date +%s)
                last_sample=0
                log "电视上线($serial), 开始抓包: $session"
            fi
        elif [ "$capturing" = 1 ]; then
            stop_logcat "$session"
            printf 'stopped %s (电视已下线)\n' "$(date '+%F %T')" >> "$session/timeline.txt"
            log "电视下线, 本场结束: $session"
            capturing=0
            serial=""
            [ "$once" = "1" ] && return 0
        fi

        if [ "$capturing" = 1 ]; then
            local now interval size
            now=$(date +%s)
            interval="$TIMELINE_LOOSE"
            if [ $((now - session_start)) -le "$DENSE_SECONDS" ]; then
                interval="$TIMELINE_DENSE"
            fi
            if [ $((now - last_sample)) -ge "$interval" ]; then
                last_sample="$now"
                sample_timeline "$session" "$serial" >> "$session/timeline.txt" 2>&1
            fi
            size=$(stat -c%s "$session/logcat.txt" 2>/dev/null || echo 0)
            if [ "$size" -gt "$MAX_LOG_BYTES" ]; then
                stop_logcat "$session"
                mv -f "$session/logcat.txt" "$session/logcat-$(date '+%H%M%S').txt"
                start_logcat "$session" "$serial"
                log "本场日志超过上限, 已分段: $session"
            fi
            if [ "$once" = "1" ] && [ $((now - session_start)) -ge "$ONCE_SECONDS" ]; then
                stop_logcat "$session"
                printf 'stopped %s (once 到时)\n' "$(date '+%F %T')" >> "$session/timeline.txt"
                log "once 到时, 本场结束: $session"
                return 0
            fi
        elif [ "$once" = "1" ]; then
            log "once: 电视不在线, 退出"
            return 1
        fi

        sleep "$POLL_SECONDS"
    done
}

case "${1:-status}" in
daemon)
    run_loop 0
    ;;
keepalive)
    if daemon_running; then
        exit 0
    fi
    setsid nohup "$0" daemon >>"$RUN_LOG" 2>&1 &
    log "keepalive: 拉起抓包守护"
    ;;
once)
    run_loop 1
    ;;
status)
    echo "目录      : $SESSION_DIR"
    echo "守护进程  : $(daemon_running && echo 在跑 || echo 没跑)"
    echo "守护 pid  : $(cat "$PID_FILE" 2>/dev/null || echo -)"
    echo "抓包场次  : $(ls -1d "$SESSION_DIR"/*/ 2>/dev/null | wc -l) 场 (保留最近 $KEEP_SESSIONS 场)"
    echo "--- 最近场次 ---"
    for dir in $(ls -1dt "$SESSION_DIR"/*/ 2>/dev/null | head -5); do
        printf '%s  %s  logcat=%s  %s\n' \
            "$(basename "$dir")" \
            "$(head -1 "$dir/timeline.txt" 2>/dev/null | sed 's/^started //')" \
            "$(du -h "$dir"/logcat*.txt* 2>/dev/null | awk '{s=$1} END {print (s=="" ? "-" : s)}')" \
            "$(tail -1 "$dir/timeline.txt" 2>/dev/null)"
    done
    echo "--- 最近日志 ---"
    tail -n 10 "$RUN_LOG" 2>/dev/null || echo "(暂无)"
    ;;
*)
    echo "用法: $0 [daemon|keepalive|status|once]" >&2
    exit 2
    ;;
esac
