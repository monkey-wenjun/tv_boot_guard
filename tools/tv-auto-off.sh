#!/usr/bin/env bash
# 海信电视 (VIDAA_TV 192.168.1.128, MAC bc:5c:17:06:55:5c) 自动关机
#
# 逻辑: 检测到电视处于开机状态 (ADB 可连接 且 系统处于唤醒态) 满 N 分钟后, 自动关机
#       电视关掉/断开后计时器复位, 下次开机重新计时;
#       另外记一本"当日总账": 当天累计亮屏超过 M 分钟也直接关机, 跨零点清零。
#       (看护 app 自己也有一套计时, 这本账是服务端侧的兜底 —— app 被卸掉/进程被杀
#        的时候, 这台 46 上的 cron 照样能按 15/30 分钟把电视关掉。)
#
# 用法:
#   ./tv_auto_off.sh            # 定时任务调用(每分钟一次)
#   ./tv_auto_off.sh status     # 查看当前状态和历史日志
#   ./tv_auto_off.sh off-now    # 立刻关机(手动测试)
#   ./tv_auto_off.sh connect    # 只做一次 adb 连接
#
# 可用环境变量:
#   TV_HOST / TV_PORT  电视地址, 默认 192.168.1.128:5555
#   TV_ADDR            直接指定完整地址, 优先级更高
#   TV_OFF_AFTER_MIN   开机多少分钟后关机, 默认 15
#   TV_DAILY_MAX_MIN   当日累计上限(分钟), 默认 30, 0 = 不限
#   TV_DRY_RUN=1       只记录不真的关机

set -uo pipefail

ADB="${ADB:-/home/wenjun/bin/adb}"
TV_HOST="${TV_HOST:-192.168.1.128}"
TV_PORT="${TV_PORT:-5555}"
TV_ADDR="${TV_ADDR:-$TV_HOST:$TV_PORT}"
OFF_AFTER_MIN="${TV_OFF_AFTER_MIN:-15}"
DAILY_MAX_MIN="${TV_DAILY_MAX_MIN:-30}"
DRY_RUN="${TV_DRY_RUN:-0}"

BASE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
STATE_DIR="$BASE_DIR/state"
SEEN_FILE="$STATE_DIR/seen_since"   # 本轮开机计时的起点
OFF_FILE="$STATE_DIR/last_off"      # 上一次执行关机的时刻
SERIAL_FILE="$STATE_DIR/serial"     # 电视序列号, 用于 mDNS 兜底识别
RUN_FILE="$STATE_DIR/last_run"      # 心跳: 最近一次检查时间
DAILY_DATE_FILE="$STATE_DIR/daily_date"   # 这本日账是哪一天的
DAILY_USED_FILE="$STATE_DIR/daily_used"   # 当日累计亮屏秒数
LOCK_FILE="$STATE_DIR/.lock"
LOG_FILE="$BASE_DIR/tv_auto_off.log"
LOG_MAX_BYTES=524288

# 关机后多久内不重新计时(秒): 防止待机时 adb 仍连着导致连环关机
REARM_GRACE=600
PROBE_TIMEOUT=15
# 关机确认: adb 连续离线这么多秒才算真关掉(单次连不上也可能只是 Wi-Fi 抖一下)
OFFLINE_CONFIRM=30

MODE="${1:-run}"

mkdir -p "$STATE_DIR"

rotate_log() {
    [ -f "$LOG_FILE" ] || return 0
    local size
    size=$(stat -c%s "$LOG_FILE" 2>/dev/null || echo 0)
    [ "$size" -gt "$LOG_MAX_BYTES" ] || return 0
    tail -n 500 "$LOG_FILE" > "$LOG_FILE.tmp" && mv "$LOG_FILE.tmp" "$LOG_FILE"
}

# 日志走 stderr, 这样 probe 的 stdout 可以安全地被命令替换捕获
log() {
    printf '[%s] %s\n' "$(date '+%F %T')" "$*" >&2
}

adb_do() {
    timeout "$PROBE_TIMEOUT" "$ADB" "$@" 2>/dev/null
}

# 当日账本: 跨零点清零, 然后把"距上次检查这段亮屏时间"加上去, 输出今天的累计秒数。
# 间隔超过 3 分钟(脚本停过、电视刚醒)的那一段不算, 免得把没看的时间记进来。
daily_account() {
    local now="$1" prev="$2" state="$3" today used delta
    today=$(date '+%F')
    if [ "$(cat "$DAILY_DATE_FILE" 2>/dev/null)" != "$today" ]; then
        printf '%s' "$today" > "$DAILY_DATE_FILE"
        # 新的一天: 拿看护 app 报上来的今日用量当起点(电视上那个 app 一直在记),
        # 读不到(看护没跑/端口没开)就从 0 开始
        printf '%s' "$(seed_daily_from_tv)" > "$DAILY_USED_FILE"
    fi
    used=$(cat "$DAILY_USED_FILE" 2>/dev/null || echo 0)
    case "$used" in ''|*[!0-9]*) used=0 ;; esac
    if [ "$state" = "on" ] && [ "$prev" -gt 0 ] 2>/dev/null; then
        delta=$(( now - prev ))
        if [ "$delta" -gt 0 ] && [ "$delta" -le 180 ]; then
            used=$(( used + delta ))
        fi
    fi
    printf '%s' "$used" > "$DAILY_USED_FILE"
    echo "$used"
}

# 看护 app 在电视 8799 端口上报的状态里有今日已用毫秒数, 借它当起点
seed_daily_from_tv() {
    local ms
    ms=$(timeout 8 curl -s "http://${TV_HOST}:8799/status?token=awen-tv-guard" 2>/dev/null \
        | sed -n 's/^used_ms=\([0-9]*\).*/\1/p' | head -1)
    case "$ms" in ''|*[!0-9]*) echo 0; return ;; esac
    echo $(( ms / 1000 ))
}

# 找到能用的电视地址: 先直连配置地址, 连不上再用 mDNS 广播兜底(调试端口或 IP 变了的情况)
resolve_addr() {
    local addr name ip_port serial mdns
    addr="$TV_ADDR"
    adb_do connect "$addr" >/dev/null
    if [ "$(adb_do -s "$addr" get-state)" = "device" ]; then
        echo "$addr"
        return
    fi
    serial=$(cat "$SERIAL_FILE" 2>/dev/null)
    mdns=$(timeout 10 "$ADB" mdns services 2>/dev/null | awk '$2 ~ /^_adb/ {print $1"\t"$3}')
    while IFS=$'\t' read -r name ip_port; do
        [ -n "$ip_port" ] || continue
        case "$name" in adb-*) ;; *) continue ;; esac
        if [ -n "$serial" ]; then
            [ "${name#adb-}" = "$serial" ] || continue
        else
            case "$ip_port" in "$TV_HOST":*) ;; *) continue ;; esac
        fi
        adb_do connect "$ip_port" >/dev/null
        if [ "$(adb_do -s "$ip_port" get-state)" = "device" ]; then
            log "直连 $addr 失败, 通过 mDNS 改用 $ip_port"
            echo "$ip_port"
            return
        fi
    done <<< "$mdns"
    echo "$addr"
}

# 探测电视状态, 输出 on / off, 并把实际使用的地址写进 TARGET
probe() {
    local addr state wake serial
    addr=$(resolve_addr)
    TARGET="$addr"
    state=$(adb_do -s "$addr" get-state)
    if [ "$state" != "device" ]; then
        echo off
        return
    fi
    if [ ! -s "$SERIAL_FILE" ]; then
        serial=$(adb_do -s "$addr" shell getprop ro.serialno | tr -d '\r\n')
        [ -n "$serial" ] && echo "$serial" > "$SERIAL_FILE"
    fi
    wake=$(adb_do -s "$addr" shell dumpsys power \
           | sed -n 's/^ *mWakefulness=\([A-Za-z][A-Za-z]*\).*/\1/p' | head -1)
    case "$wake" in
        Asleep|Dozing) echo off ;;
        *)             echo on  ;;   # Awake 或读不到状态时, 以 adb 连着为准当作开机
    esac
}

# 关机后的状态判定(比 probe 严格: 单次连不上不算数, 免得 Wi-Fi 抖一下被当成关机成功)
#   asleep —— adb 连着但系统已休眠: 确定关了
#   gone   —— adb 这次连不上, 由调用方累计时长后再判定
#   awake  —— 还亮着
shutdown_check() {
    local addr wake
    addr=$(resolve_addr)
    if [ "$(adb_do -s "$addr" get-state)" != "device" ]; then
        echo gone
        return
    fi
    wake=$(adb_do -s "$addr" shell dumpsys power \
           | sed -n 's/^ *mWakefulness=\([A-Za-z][A-Za-z]*\).*/\1/p' | head -1)
    case "$wake" in
        Asleep|Dozing) echo asleep ;;
        *)             echo awake  ;;
    esac
}

power_off() {
    local why="${1:-定时}" method i state gone_for
    if [ "$DRY_RUN" = "1" ]; then
        log "[dry-run] $why 触发关机, 四种方式都跳过"
        return 0
    fi
    # 关机手段按实测有效性排序(2026-09-26 定稿):
    #   1. VIDAA 中间件广播 —— 这台电视上唯一确实有效的入口: 宿主 com.jamdeo.tv.service
    #      是 system uid 且持有 android.permission.SHUTDOWN, 接收器 exported 不校验权限。
    #      看护 app 走的就是这条(见 src/com/awen/tvguard/Shutdowner.java)。
    #   2. 海信息屏 Activity —— 兜底, 只灭屏。
    #   3. reboot -p / input keyevent 26 —— shell 身份常常没权限, 仅作最后尝试。
    # 已删掉的两种(实测稳定无效, 详见 README「关机」一节):
    #   svc power shutdown —— com.android.shell 没被授予 android.permission.SHUTDOWN;
    #   hsshutdown         —— 它读 sys.power.mode, 该属性为空时直接 "Invalid power down mode"。
    for method in \
        "am broadcast -a com.jamdeo.intent.CAN_TV_API_SHUTDOWN -p com.jamdeo.tv.service" \
        "am start -a com.hisense.action.SCREEN_SHUTDOWN" \
        "reboot -p" \
        "input keyevent 26"
    do
        log "$why 关机: 尝试 $method"
        adb_do -s "${TARGET:-$TV_ADDR}" shell $method >/dev/null
        gone_for=0
        for i in 1 2 3 4 5 6; do
            sleep 5
            state=$(shutdown_check)
            case "$state" in
                asleep)
                    log "$why 关机成功 (方式: $method, 电视已休眠)"
                    return 0
                    ;;
                gone)
                    gone_for=$(( gone_for + 5 ))
                    if [ "$gone_for" -ge "$OFFLINE_CONFIRM" ]; then
                        log "$why 关机成功 (方式: $method, adb 已离线 ${gone_for} 秒)"
                        return 0
                    fi
                    ;;
                *) gone_for=0 ;;
            esac
        done
        log "$why 关机: $method 没有生效, 换下一种"
    done
    log "$why 关机失败: 所有方式都没能关掉电视"
    return 1
}

case "$MODE" in
status)
    echo "电视地址   : $TV_ADDR"
    echo "单次阈值   : ${OFF_AFTER_MIN} 分钟"
    echo "当日上限   : ${DAILY_MAX_MIN} 分钟 (0=不限)"
    echo "当前状态   : $(probe)"
    echo "实际连接   : ${TARGET:-无}"
    if [ -f "$SEEN_FILE" ]; then
        seen=$(cat "$SEEN_FILE")
        echo "计时起点   : $(date -d "@$seen" '+%F %T')  (已开机 $(( ($(date +%s) - seen) / 60 )) 分钟)"
    else
        echo "计时起点   : 未开始"
    fi
    if [ -f "$OFF_FILE" ]; then
        echo "上次关机   : $(date -d "@$(cat "$OFF_FILE")" '+%F %T')"
    else
        echo "上次关机   : -"
    fi
    if [ -f "$RUN_FILE" ]; then
        run_at=$(cat "$RUN_FILE")
        echo "上次检查   : $(date -d "@$run_at" '+%F %T')  ($(( $(date +%s) - run_at )) 秒前)"
    else
        echo "上次检查   : -"
    fi
    if [ -f "$DAILY_USED_FILE" ]; then
        used=$(cat "$DAILY_USED_FILE" 2>/dev/null || echo 0)
        case "$used" in ''|*[!0-9]*) used=0 ;; esac
        echo "今日累计   : $(( used / 60 ))分$(( used % 60 ))秒  (日期 $(cat "$DAILY_DATE_FILE" 2>/dev/null || echo -))"
    else
        echo "今日累计   : 未开始"
    fi
    echo "--- 最近日志 ---"
    tail -n 15 "$LOG_FILE" 2>/dev/null || echo "(暂无日志)"
    exit 0
    ;;
connect)
    resolve_addr
    echo
    exit 0
    ;;
off-now)
    rotate_log
    exec >> "$LOG_FILE" 2>&1
    exec 9>"$LOCK_FILE"
    flock -n 9 || { log "另一个检查还在跑, 本次跳过"; exit 0; }
    probe >/dev/null
    log "手动触发关机"
    if power_off "手动"; then
        echo "$(date +%s)" > "$OFF_FILE"
        rm -f "$SEEN_FILE"
    fi
    exit $?
    ;;
run) ;;
*)
    echo "用法: $0 [run|status|connect|off-now]" >&2
    exit 2
    ;;
esac

# ---- 定时任务主流程 ----
exec 9>"$LOCK_FILE"
if ! flock -n 9; then
    exit 0
fi

rotate_log
exec >> "$LOG_FILE" 2>&1

now=$(date +%s)
prev_run=$(cat "$RUN_FILE" 2>/dev/null || echo 0)
echo "$now" > "$RUN_FILE"
state=$(probe)
daily_used=$(daily_account "$now" "$prev_run" "$state")

if [ "$state" = "off" ]; then
    if [ -f "$SEEN_FILE" ]; then
        log "电视已关闭/断开, 计时器复位 (今日累计 $(( daily_used / 60 ))分$(( daily_used % 60 ))秒)"
    fi
    rm -f "$SEEN_FILE" "$OFF_FILE"
    exit 0
fi

# 当日总账先看: 累计到了上限就直接关, 不管这一轮才开了多久
if [ "$DAILY_MAX_MIN" -gt 0 ] && [ "$daily_used" -ge $(( DAILY_MAX_MIN * 60 )) ]; then
    log "今日累计 $(( daily_used / 60 )) 分钟已到上限 ${DAILY_MAX_MIN} 分钟, 执行关机"
    if power_off "当日累计"; then
        echo "$now" > "$OFF_FILE"
    fi
    rm -f "$SEEN_FILE"
    exit 0
fi

# 电视是开着的
if [ -f "$OFF_FILE" ]; then
    last_off=$(cat "$OFF_FILE" 2>/dev/null || echo 0)
    if [ $(( now - last_off )) -le "$REARM_GRACE" ]; then
        exit 0
    fi
    log "关机后电视仍处于开机状态(可能被重新打开), 重新开始计时"
    rm -f "$OFF_FILE" "$SEEN_FILE"
fi

if [ ! -f "$SEEN_FILE" ]; then
    echo "$now" > "$SEEN_FILE"
    log "检测到电视开机, 开始计时, ${OFF_AFTER_MIN} 分钟后自动关机 (今日累计还可用 $(( (DAILY_MAX_MIN * 60 - daily_used) / 60 ))分$(( (DAILY_MAX_MIN * 60 - daily_used) % 60 ))秒)"
    exit 0
fi

seen=$(cat "$SEEN_FILE" 2>/dev/null || echo "$now")
elapsed=$(( now - seen ))
if [ "$elapsed" -ge $(( OFF_AFTER_MIN * 60 )) ]; then
    log "电视已连续开机 $(( elapsed / 60 )) 分钟 (阈值 ${OFF_AFTER_MIN} 分钟), 执行关机"
    if power_off "定时"; then
        echo "$now" > "$OFF_FILE"
    fi
    rm -f "$SEEN_FILE"
else
    log "计时中: 本轮 $(( elapsed / 60 ))分$(( elapsed % 60 ))秒 / ${OFF_AFTER_MIN} 分钟 · 今日累计 $(( daily_used / 60 ))分$(( daily_used % 60 ))秒 / ${DAILY_MAX_MIN} 分钟"
fi
