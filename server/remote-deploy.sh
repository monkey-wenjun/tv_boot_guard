#!/usr/bin/env bash
# 在服务器上以 root 运行(由 deploy-remote.sh 上传后 sudo 调用)。
# 环境变量: TVGUARD_REMOTE_DIR / TVGUARD_DOMAIN / TVGUARD_LISTEN_PORT
set -euo pipefail

REMOTE_DIR="${TVGUARD_REMOTE_DIR:-/opt/tvguard}"
DOMAIN="${TVGUARD_DOMAIN:-tvguard.awen.me}"
PORT="${TVGUARD_LISTEN_PORT:-8085}"
SRC=/tmp/tvguard-deploy

echo "==> 安装二进制到 $REMOTE_DIR"
install -d -m 755 "$REMOTE_DIR"
if [ -f "$REMOTE_DIR/tvguard-server" ]; then
    install -d -m 755 "$REMOTE_DIR/backup"
    cp "$REMOTE_DIR/tvguard-server" "$REMOTE_DIR/backup/tvguard-server.$(date +%Y%m%d_%H%M%S)"
fi
install -m 755 "$SRC/tvguard-server" "$REMOTE_DIR/tvguard-server"

echo "==> 凭据文件 /etc/tvguard.env"
if [ ! -f /etc/tvguard.env ]; then
    umask 077
    {
        echo "TVGUARD_ADMIN_TOKEN=$(openssl rand -hex 24)"
        echo "TVGUARD_DEVICE_TOKEN=$(openssl rand -hex 24)"
        echo "TVGUARD_PORT=$PORT"
        echo "TVGUARD_DATA=/var/lib/tvguard/data.json"
    } > /etc/tvguard.env
    chmod 600 /etc/tvguard.env
    echo "    已生成新口令(两个), 文件: /etc/tvguard.env"
else
    echo "    沿用已有 /etc/tvguard.env"
fi

echo "==> 用户与数据目录"
id -u tvguard >/dev/null 2>&1 || useradd --system --home /var/lib/tvguard --shell /usr/sbin/nologin tvguard
install -d -o tvguard -g tvguard -m 755 /var/lib/tvguard

echo "==> systemd"
install -m 644 "$SRC/tvguard.service" /etc/systemd/system/tvguard.service
systemctl daemon-reload
systemctl enable tvguard >/dev/null 2>&1 || true
systemctl restart tvguard
sleep 1
systemctl is-active tvguard

# 内网 IP 不需要域名/证书: 直接监听端口
if printf '%s' "$DOMAIN" | grep -qE '^[0-9]+(\.[0-9]+){3}$'; then
    echo "==> 目标是内网 IP, 跳过 nginx/证书(直接用 http://${DOMAIN}:${PORT})"
elif [ "${TVGUARD_SKIP_NGINX:-}" = "1" ]; then
    echo "==> TVGUARD_SKIP_NGINX=1, 跳过 nginx"
elif command -v nginx >/dev/null 2>&1; then
    install -m 644 "$SRC/tvguard.nginx.conf" "/etc/nginx/conf.d/${DOMAIN}.conf"
    if command -v certbot >/dev/null 2>&1 && [ ! -d "/etc/letsencrypt/live/${DOMAIN}" ]; then
        echo "    申请证书 $DOMAIN"
        certbot --nginx -d "$DOMAIN" --non-interactive --agree-tos \
            --register-unsafely-without-email --redirect || \
            echo "    certbot 失败(DNS 未生效或 80 被挡), 可稍后重跑"
    fi
    if nginx -t; then
        systemctl reload nginx
        echo "    nginx ok"
    else
        echo "    nginx 配置有问题, 已跳过 reload"
    fi
else
    echo "    未安装 nginx, 跳过(只监听 127.0.0.1:PORT)"
fi

echo "==> 健康检查"
curl -s --max-time 5 "http://127.0.0.1:${PORT}/healthz" && echo
