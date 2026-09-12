#!/usr/bin/env bash
# 开机巡检: 电视醒着但没进看护(或看护进程被杀)时, 自动把看护拉起来。
#
# 由 cron 在指定时段内周期调用, 例如周一到周五 5-9 点、16-21 点每 2 分钟:
#
#   */2 5-8,16-20 * * 1-5 /home/wenjun/Documents/code/tv_boot_guard/tools/tv-boot-check.sh
#   0,30 9,21 * * 1-5    /home/wenjun/Documents/code/tv_boot_guard/tools/tv-boot-check.sh
#
# 判定逻辑:
#   - 电视睡着/没开机(adb 连不上) -> 不管, 不替孩子开电视
#   - 看护进程活着 -> 它在自管, 不管
#   - 看护进程死了但哔哩哔哩在放 -> 只补起后台服务(不把界面顶掉, 不打断看片)
#   - 前台是系统桌面/其它应用且看护不在 -> 把看护页面拉到前台
set -u

TOOLS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=tv-common.sh
. "$TOOLS_DIR/tv-common.sh"

serial="$(tv_serial 2>/dev/null)" || exit 0

# 屏幕亮着才算"开机"
interactive="$(adb -s "$serial" shell 'dumpsys power 2>/dev/null' \
    | grep -c 'mHalInteractiveModeEnabled=true')" || exit 0
[ "$interactive" -ge 1 ] || exit 0

guard_pid="$(adb -s "$serial" shell 'pidof com.awen.tvguard' | tr -d '\r')"
foreground="$(adb -s "$serial" shell \
    'dumpsys activity activities 2>/dev/null | grep -m1 mResumedActivity' | tr -d '\r')"

if [ -z "$guard_pid" ]; then
    # 看护进程不在了: 先补后台服务(计时/关机兜底都靠它)
    adb -s "$serial" shell 'am start-foreground-service -n com.awen.tvguard/.GuardService' >/dev/null 2>&1
    echo "$(date '+%F %T') 看护进程不在, 已补起 GuardService ($serial)" >&2
fi

case "$foreground" in
    *com.awen.tvguard*|*com.xiaodianshi.tv.yst*)
        # 已经停在看护页或哔哩哔哩里, 不用动
        exit 0
        ;;
    *)
        # 停在系统桌面/设置等其它界面: 把看护页拉到前台
        adb -s "$serial" shell \
            'am start -n com.awen.tvguard/.MainActivity --ez boot_launch true' >/dev/null 2>&1
        echo "$(date '+%F %T') 电视停在 $foreground, 已拉起看护页 ($serial)" >&2
        ;;
esac
