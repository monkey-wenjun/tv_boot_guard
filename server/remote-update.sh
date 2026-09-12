#!/usr/bin/env bash
# 在服务器上以 root 运行: 更新二进制 + nginx 站点, 可选轮换令牌。
# 环境变量 TVGUARD_ROTATE_TOKENS=1 时重新生成 /etc/tvguard.env 里的两个口令。
set -euo pipefail
SRC=/tmp/tvguard-deploy

echo "==> 更新二进制"
install -m 755 "$SRC/tvguard-server" /opt/tvguard/tvguard-server

echo "==> 更新 nginx 站点(关闭访问日志, 避免 query 里的令牌落日志)"
install -m 644 "$SRC/tvguard-lan.nginx.conf" /etc/nginx/sites-enabled/tvguard.awen.me.conf
nginx -t
systemctl reload nginx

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
