#!/usr/bin/env bash
# 把「云端地址 + 电视口令」重新写回电视（重装 App / 换服务器 / 口令轮换之后跑一次）。
#
#   tools/tv-cloud.sh                      # 默认电视 192.168.1.128（adb 无线调试口）
#   tools/tv-cloud.sh 192.168.1.162        # 指定电视的局域网地址
#   TVGUARD_CLOUD_URL=https://tvguard.awen.me tools/tv-cloud.sh   # 想走域名时
#
# 口令从 ~/.config/secrets/tvguard-admin-token.txt 读（600），只经 curl 的配置文件从
# stdin 传进去：不进 argv、不进 URL 日志、不打印。手机 App 里那个「家长口令」就是它。
set -euo pipefail

TV="${1:-192.168.1.128}"
PORT="${TVGUARD_REMOTE_PORT:-8799}"
CLOUD="${TVGUARD_CLOUD_URL:-http://192.168.1.199:8790}"   # 默认走局域网直连；要域名就 TVGUARD_CLOUD_URL=https://tvguard.awen.me
TOKEN_FILE="${TVGUARD_TOKEN_FILE:-$HOME/.config/secrets/tvguard-admin-token.txt}"
LOCAL_TOKEN="awen-tv-guard"   # 电视局域网接口自己的口令，不是机密

say() { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
die() { printf '\033[1;31m错误:\033[0m %s\n' "$*" >&2; exit 1; }

[ -r "$TOKEN_FILE" ] || die "读不到口令文件: $TOKEN_FILE"
[ -s "$TOKEN_FILE" ] || die "口令文件是空的: $TOKEN_FILE"

# 目标是 adb serial（带 : 或纯 IP 都行）：先转发端口，走本机回环
TARGET="http://$TV:$PORT"
if command -v adb >/dev/null && adb -s "$TV" get-state >/dev/null 2>&1; then
    adb -s "$TV" forward "tcp:$PORT" "tcp:$PORT" >/dev/null
    TARGET="http://127.0.0.1:$PORT"
    say "走 adb 转发: $TV -> $TARGET"
fi

say "写入云端配置: $CLOUD"
# 口令与 URL 从 stdin 交给 curl（-K -），不出现在命令行参数里
TOKEN="$(tr -d '\r\n' < "$TOKEN_FILE")"
[ -n "$TOKEN" ] || die "口令文件里没有内容"
RESP="$(curl -sS --max-time 12 -K - <<EOF
url = "${TARGET}/config?token=${LOCAL_TOKEN}&cloud=${CLOUD}&cloud_token=${TOKEN}"
request = "POST"
EOF
)" || die "连不上电视的配置接口: $TARGET"
unset TOKEN

printf '%s\n' "$RESP" | grep -q '^ok=1' || {
    printf '%s\n' "$RESP" | sed -E 's/(cloud_token=)[^&]*/\1***/g'
    die "电视拒绝了这次配置（检查局域网口令/LAN 接口是否活着）"
}

printf '%s\n' "$RESP" | sed -E 's/(cloud_token=)[^&]*/\1***/g' | head -20
say "完成。电视下一分钟会自己去拉配置，读音和造句随后恢复。"
