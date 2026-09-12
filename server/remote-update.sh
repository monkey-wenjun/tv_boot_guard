#!/usr/bin/env bash
# 在服务器上以 root 运行: 换二进制 + 重启服务(可选更新 nginx 站点、轮换令牌)。
#
#   sudo bash /tmp/tvguard-deploy/remote-update.sh                 # 只换二进制并重启
#   sudo TVGUARD_UPDATE_NGINX=1 bash .../remote-update.sh          # 顺便覆盖 nginx 站点
#   sudo TVGUARD_ROTATE_TOKENS=1 bash .../remote-update.sh         # 顺便轮换两个口令
#
# 两个刻意的默认值:
#   - 二进制先装成 .new 再 mv 改名, 不能直接覆盖正在运行的那个文件
#     (Linux 上覆盖运行中的可执行文件会报 "Text file busy")。
#   - nginx 站点默认不动: 线上那份是手调过的, 脚本里这份覆盖上去可能把
#     证书/端口改坏, 要改请显式给 TVGUARD_UPDATE_NGINX=1。
set -euo pipefail
SRC=/tmp/tvguard-deploy

echo "==> 更新二进制"
install -m 755 "$SRC/tvguard-server" /opt/tvguard/tvguard-server.new
mv -f /opt/tvguard/tvguard-server.new /opt/tvguard/tvguard-server

if [ "${TVGUARD_UPDATE_NGINX:-0}" = "1" ]; then
    echo "==> 更新 nginx 站点(关闭访问日志, 避免 query 里的令牌落日志)"
    install -m 644 "$SRC/tvguard-lan.nginx.conf" /etc/nginx/sites-enabled/tvguard.awen.me.conf
    nginx -t
    systemctl reload nginx
else
    echo "==> nginx 站点未动(要更新请加 TVGUARD_UPDATE_NGINX=1)"
fi

if [ "${TVGUARD_ROTATE_TOKENS:-0}" = "1" ]; then
    echo "==> 轮换令牌"
    umask 077
    {
        echo "TVGUARD_ADMIN_TOKEN=$(openssl rand -hex 24)"
        echo "TVGUARD_DEVICE_TOKEN=$(openssl rand -hex 24)"
        echo "TVGUARD_PORT=8790"
        echo "TVGUARD_DATA=/var/lib/tvguard/data.json"
    } > /etc/tvguard.env
    chmod 600 /etc/tvguard.env
fi

echo "==> 重启服务"
systemctl restart tvguard
sleep 1
systemctl is-active tvguard
curl -s --max-time 5 http://127.0.0.1:8790/healthz
echo
