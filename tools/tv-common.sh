#!/usr/bin/env bash
# 两个脚本共用的部分: 找到电视的 adb 串号, 没连上就先连。
#
# 这台电视有两个网络身份:
#   有线 90:3c:1d:29:c1:2c -> 192.168.1.162
#   Wi-Fi bc:5c:17:06:55:5c -> 192.168.1.168
# 有线更稳(而且看护应用就是靠它), 所以优先。可以用 TV_SERIAL 覆盖。

TV_ETH="192.168.1.162:5555"
TV_WIFI="192.168.1.168:5555"

tv_serial() {
    if [ -n "${TV_SERIAL:-}" ]; then
        printf '%s' "$TV_SERIAL"
        return 0
    fi
    local candidate
    for candidate in "$TV_ETH" "$TV_WIFI"; do
        if adb -s "$candidate" get-state >/dev/null 2>&1; then
            printf '%s' "$candidate"
            return 0
        fi
    done
    # 没连上就主动连一次(电视刚开机时 adbd 要几十秒才起来, 慢一点是正常的)
    for candidate in "$TV_ETH" "$TV_WIFI"; do
        adb connect "$candidate" >/dev/null 2>&1 || true
        if adb -s "$candidate" get-state >/dev/null 2>&1; then
            printf '%s' "$candidate"
            return 0
        fi
    done
    return 1
}
