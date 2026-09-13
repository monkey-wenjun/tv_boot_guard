#!/usr/bin/env bash
# 开机巡检 + 授权自愈: 电视醒着时, 把 ROM 开机时会重置/破坏的东西补回去,
# 再确认前台停在看护页或哔哩哔哩里。
#
# 为什么要这个脚本 (都是实测踩出来的, 详见 README「这台电视上的坑」):
#   - SYSTEM_ALERT_WINDOW 这个 appop 每次开机都被 ROM 复位成 ignore,
#     复位后看护的"按主页键抓回"会被系统静默丢弃 (Abort background activity
#     starts), 孩子按一下主页键就能绕过认字页。必须每次开机后补回 allow。
#   - GET_USAGE_STATS 同理一并补, 用它判断哔哩哔哩是否在前台。
#   - 唤醒启动项 settings_startup_source_custom_pkg_key ROM 会按"遥控器最近
#     用过的应用"改写, 周期性地写回看护, 防止唤醒首屏变成别的应用。
#   - 看护进程被杀 / 电视停在系统桌面时, 把看护页拉回前台。
#
# 由 cron 周期调用, 建议 7x24 每 2 分钟 (电视睡着时脚本空跑, 什么都不做):
#
#   */2 * * * * /home/wenjun/Documents/code/tv_boot_guard/tools/tv-boot-check.sh
#
# 判定逻辑:
#   - 电视睡着/没开机(adb 连不上) -> 不管, 不替孩子开电视
#   - 补授权 (appops / 唤醒启动项, 幂等, 无需日志)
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

# --- 授权自愈 (幂等, ROM 开机时会把它们复位/改写) -------------------------
adb -s "$serial" shell '
    appops set com.awen.tvguard SYSTEM_ALERT_WINDOW allow
    appops set com.awen.tvguard GET_USAGE_STATS allow
    settings put system settings_startup_source_custom_pkg_key com.awen.tvguard
' >/dev/null 2>&1

guard_pid="$(adb -s "$serial" shell 'pidof com.awen.tvguard' | tr -d '\r')"
foreground="$(adb -s "$serial" shell \
    'dumpsys activity activities 2>/dev/null | grep -m1 mResumedActivity' | tr -d '\r')"

if [ -z "$guard_pid" ]; then
    # 看护进程不在了: 先补后台服务(计时/关机兜底都靠它)
    # 注意: GuardService 是 exported=false, shell 的 am start-foreground-service 会被
    # ROM 拒掉("Requires permission not exported from uid"), 所以走 JobScheduler ——
    # 看护一直登记着 setPersisted 的 2001/2002 任务, 强制跑一下就能把服务叫回来,
    # 而且不会像 am start 那样动屏幕(小孩正看着的时候别抢他的画面)。
    adb -s "$serial" shell 'cmd jobscheduler run -f com.awen.tvguard 2001' >/dev/null 2>&1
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
