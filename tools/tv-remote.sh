#!/usr/bin/env bash
# 在电脑上镜像 + 遥控电视 (海信 VIDAA, Android 11 / MT9653)。
#
#   tools/tv-remote.sh              # 默认参数
#   tools/tv-remote.sh --max-size 1280
#   TV_SERIAL=192.168.1.168:5555 tools/tv-remote.sh
#
# 额外参数会原样传给 scrcpy, 所以上面那种覆盖方式是可行的。
#
# 遥控键位(scrcpy 官方映射, MOD = Alt):
#   方向键 / Enter ...... 电视上的 方向 / 确定(ENTER)
#   MOD + h / b / m / p . 主页 / 返回 / 菜单 / 电源
#   MOD + ↑ / ↓ ......... 音量加 / 减
#   MOD + s / o / q ..... 最近任务 / 关屏 / 退出 scrcpy
#
# 注意: 电视上真正的"确定"是 DPAD_CENTER, scrcpy 只能发 ENTER, 有些界面
# 认不出来 —— 那种情况用 tools/tv-key.sh ok 补一下(见那个脚本的说明)。
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=tv-common.sh
. "$DIR/tv-common.sh"

if ! command -v scrcpy >/dev/null 2>&1; then
    cat >&2 <<'EOF'
还没装 scrcpy。它是 Genymobile 官方项目(Apache-2.0), Arch 官方仓库里就有:

    sudo pacman -S scrcpy
EOF
    exit 1
fi

SERIAL="$(tv_serial || true)"
if [ -z "$SERIAL" ]; then
    echo "连不上电视。确认电视开着、和电脑在同一个网段, 然后手动试:" >&2
    echo "    adb connect $TV_ETH" >&2
    exit 1
fi

echo "连接到 $SERIAL"

# --no-audio: 声音从电视出就行, 转发音频在 Android 11 上还容易出幺蛾子。
# 不加 --stay-awake / --turn-screen-off: 别和看护应用的计时关机对着干。
exec scrcpy \
    --serial "$SERIAL" \
    --no-audio \
    --max-size 1920 \
    --max-fps 30 \
    --window-title "电视 (VIDAA)" \
    "$@"
