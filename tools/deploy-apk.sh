#!/usr/bin/env bash
# 装一个看护 APK 到电视, 并把 `install -r` 会重置掉的授权补回来。
#
#   tools/deploy-apk.sh build/tv_boot_guard_1.0.5.apk        # 电视不在线就一直等
#   TV_WAIT_SECONDS=0 tools/deploy-apk.sh ...                # 不等, 试一次就退出
#   TV_SERIAL=192.168.1.168:5555 tools/deploy-apk.sh ...     # 换一台/换 Wi-Fi 口
#
# 电视待机时整机进 STR, 网卡是断的(adb 连不上), 所以这里默认等它亮起来 ——
# 机主把电视打开就行, 装上只要十几秒, 不用在旁边守着。
set -euo pipefail

APK="${1:?用法: tools/deploy-apk.sh <apk>}"
PKG=com.awen.tvguard
STARTUP_KEY=settings_startup_source_custom_pkg_key
SERIAL="${TV_SERIAL:-192.168.1.128:5555}"
WAIT="${TV_WAIT_SECONDS:-3600}"
ADB="${ADB:-adb}"

log() { printf '[%s] %s\n' "$(date '+%F %T')" "$*"; }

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
    log "电视不在线(待机?), 10 秒后再试: $SERIAL"
    sleep 10
done

log "电视在线, 开始安装: $APK"
installed=0
for try in 1 2 3; do
    # 电视可能在休息/关机流程里, 装到一半就待机了, 所以要重试
    if timeout 300 "$ADB" -s "$SERIAL" install -r "$APK" 2>&1 | tail -3; then
        if timeout 10 "$ADB" -s "$SERIAL" get-state >/dev/null 2>&1; then
            installed=1
            break
        fi
    fi
    log "第 $try 次安装没成功(电视可能又待机了), 15 秒后重试"
    sleep 15
done
[ "$installed" = 1 ] || { log "三次都没装上, 放弃: $APK"; exit 1; }

# 这三条 install -r 都会重置, 必须补回(199 上的巡检守护也会补, 这里立刻补一次)
timeout 20 "$ADB" -s "$SERIAL" shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow
timeout 20 "$ADB" -s "$SERIAL" shell appops set "$PKG" GET_USAGE_STATS allow
# 唤醒/开机首屏指向**桌面**而不是看护: 2026-12-19 机主定「看护不要开机自启动」,
# 以前这里写看护是为了开机第一屏进认字页, 代价就是一开电视卡在启动界面。
timeout 20 "$ADB" -s "$SERIAL" shell settings put system "$STARTUP_KEY" "${TV_HOME_PKG:-com.gathin.tvhome}"

# 自动跳过哔哩哔哩启动广告用的无障碍服务。电视上本来就有 7 个系统服务,
# 不能覆盖, 只能追加; 已经启用过就跳过。
a11y="$PKG/$PKG.AdSkipService"
current_a11y="$(timeout 20 "$ADB" -s "$SERIAL" shell settings get secure enabled_accessibility_services \
    | tr -d '\r')"
if [ "$current_a11y" = "null" ] || [ -z "$current_a11y" ]; then
    next_a11y="$a11y"
elif printf '%s' "$current_a11y" | grep -qF "$a11y"; then
    next_a11y="$current_a11y"
else
    next_a11y="$current_a11y:$a11y"
fi
timeout 20 "$ADB" -s "$SERIAL" shell settings put secure enabled_accessibility_services "$next_a11y"
timeout 20 "$ADB" -s "$SERIAL" shell settings put secure accessibility_enabled 1

version="$(timeout 20 "$ADB" -s "$SERIAL" shell dumpsys package "$PKG" \
    | grep -m1 versionName | tr -d '\r')"
log "版本: $version"
log "授权: $(timeout 20 "$ADB" -s "$SERIAL" shell appops get "$PKG" SYSTEM_ALERT_WINDOW \
    | tr -d '\r') / $(timeout 20 "$ADB" -s "$SERIAL" shell appops get "$PKG" GET_USAGE_STATS \
    | tr -d '\r')"

# 重新拉起看护(装完进程是停的, 计时和关机都靠它)
timeout 20 "$ADB" -s "$SERIAL" shell am start -n "$PKG/.MainActivity" >/dev/null
log "已拉起看护页面, 部署完成"
