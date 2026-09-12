#!/usr/bin/env bash
# 给电视发遥控器按键 —— scrcpy 的补充。
#
# 为什么需要它: scrcpy 的 Enter 发的是 KEYCODE_ENTER, 电视上的"确定"一般是
# KEYCODE_DPAD_CENTER(23), 有些界面只认后者; 另外电视遥控上的搜索、频道、
# 播放控制键 scrcpy 也没有。
#
#   tools/tv-key.sh ok          # 确定
#   tools/tv-key.sh back
#   tools/tv-key.sh vol+        # 音量
#   tools/tv-key.sh 26          # 也可以直接给 keycode
#   tools/tv-key.sh text hello  # 输入文本
#
# 可用按键: up down left right ok back home menu power wakeup sleep
#           vol+ vol- mute play pause play_pause next prev search enter info
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=tv-common.sh
. "$DIR/tv-common.sh"

declare -A KEYS=(
    [up]=19 [down]=20 [left]=21 [right]=22
    [ok]=23 [center]=23 [enter]=66
    [back]=4 [home]=3 [menu]=82 [info]=165 [search]=84
    [power]=26 [wakeup]=224 [sleep]=223
    [vol+]=24 [vol-]=25 [mute]=164
    [play]=126 [pause]=127 [play_pause]=85 [next]=87 [prev]=88
)

usage() {
    echo "用法: $(basename "$0") <按键|keycode> [text 要输入的内容]" >&2
    echo "可用按键: ${!KEYS[*]}" >&2
}

[ $# -ge 1 ] || { usage; exit 2; }

SERIAL="$(tv_serial || true)"
if [ -z "$SERIAL" ]; then
    echo "连不上电视, 先 adb connect $TV_ETH" >&2
    exit 1
fi

key="$1"
shift || true

if [ "$key" = "text" ]; then
    [ $# -ge 1 ] || { usage; exit 2; }
    adb -s "$SERIAL" shell input text "$*"
    exit 0
fi

if [[ "$key" =~ ^[0-9]+$ ]]; then
    code="$key"
else
    code="${KEYS[$key]:-}"
fi

if [ -z "$code" ]; then
    echo "未知按键: $key" >&2
    usage
    exit 2
fi

adb -s "$SERIAL" shell input keyevent "$code"
