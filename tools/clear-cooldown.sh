#!/usr/bin/env bash
# 清掉"这一次的休息间隔", 不改策略(每轮看完仍然休息 60 分钟)。
#
#   tools/clear-cooldown.sh                 # 电视不在线就等着
#   TV_WAIT_SECONDS=0 tools/clear-cooldown.sh
#   TV_COOLDOWN_MINUTES=60 tools/clear-cooldown.sh   # 清完写回的间隔值
#
# 原理: 走看护自己的局域网接口
#   1. POST /config?cooldown=0  —— ConfigApply 见到 0 会顺手把 cooldown_until_wall
#      清零(当前这次休息作废), 但设置本身也变成 0;
#   2. 紧接着 POST /config?cooldown=60  —— 把设置改回来; 这一步不会再动
#      cooldown_until_wall, 所以"这次休息没了、策略还在"。
# 光清 prefs 拦不住已经在跑的关机: beginShutdown 已经把 shuttingDown 置真了,
# 所以最后重启一次看护进程, 把这次倒计时掐掉。
set -euo pipefail

SERIAL="${TV_SERIAL:-192.168.1.128:5555}"
HOST="${TV_HOST:-192.168.1.128}"
PORT="${TV_PORT:-8799}"
TOKEN="${TV_TOKEN:-awen-tv-guard}"
COOLDOWN_MINUTES="${TV_COOLDOWN_MINUTES:-60}"
WAIT="${TV_WAIT_SECONDS:-3600}"
PKG=com.awen.tvguard
ADB="${ADB:-adb}"

log() { printf '[%s] %s\n' "$(date '+%F %T')" "$*"; }
status() { timeout 6 curl -s "http://$HOST:$PORT/status?token=$TOKEN"; }

online() {
    timeout 8 "$ADB" connect "$SERIAL" >/dev/null 2>&1 || true
    [ "$(timeout 8 "$ADB" -s "$SERIAL" get-state 2>/dev/null)" = device ]
}

deadline=$(( $(date +%s) + WAIT ))
until online; do
    if [ "$(date +%s)" -ge "$deadline" ]; then
        log "等超时, 电视还没上线: $SERIAL"
        exit 1
    fi
    sleep 3
done
log "电视在线: $SERIAL"

# 刚开机时看护可能还没起来(8799 没在听), 拉一次页面把它叫起来再重试
for try in 1 2 3 4 5 6 7 8 9 10; do
    if status | grep -q '^ok=1'; then
        break
    fi
    timeout 20 "$ADB" -s "$SERIAL" shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
    sleep 2
done
log "清掉当前这一次的休息(设置仍是 ${COOLDOWN_MINUTES} 分钟)"
curl -s -X POST "http://$HOST:$PORT/config?token=$TOKEN&cooldown=0" -o /dev/null
curl -s -X POST "http://$HOST:$PORT/config?token=$TOKEN&cooldown=$COOLDOWN_MINUTES" -o /dev/null
status | grep -E '^(cooldown|cooldown_left_ms|status)='

# 掐掉已经在跑的那次倒计时关机
timeout 20 "$ADB" -s "$SERIAL" shell am force-stop "$PKG"
sleep 1
# 带 boot_launch: force-stop 会把"解除停页"时正在跑的拉起流程一起杀掉, 界面会停在
# 看护设置页不动; 这个入口会让看护等网络就绪后自己把哔哩哔哩拉回来。
timeout 20 "$ADB" -s "$SERIAL" shell am start -n "$PKG/.MainActivity" --ez boot_launch true >/dev/null
sleep 4
log "清完后的状态:"
status | grep -E '^(cooldown|cooldown_left_ms|gate_pending|status)='
