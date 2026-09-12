#!/usr/bin/env bash
# 电视看护云端配置服务 · 远程部署(照 blog-api 那套流程)
#
#   ./deploy-remote.sh              # 部署(需要服务器 root)
#   ./deploy-remote.sh --dry-run    # 只编译, 不上传
#
# 会做这些事:
#   1. 本机交叉编译 linux/amd64 静态二进制
#   2. 上传二进制 + systemd 单元 + nginx 配置
#   3. 装到 /opt/tvguard, 生成 /etc/tvguard.env(600, 里面是随机口令)
#   4. systemctl enable --now tvguard
#   5. nginx 配置 + (有 certbot 的话)申请证书
#   6. 健康检查 http://127.0.0.1:8085/healthz
#
# 口令不会被打印出来, 只写进 /etc/tvguard.env, 需要时自己 ssh 上去看:
#   ssh aliyun 'sudo cat /etc/tvguard.env'
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SERVER="${TVGUARD_SERVER:-aliyun}"      # ~/.ssh/config 别名(用 sudo 提权到 root)
SSH_PORT="${TVGUARD_SSH_PORT:-65422}"
REMOTE_DIR="${TVGUARD_REMOTE_DIR:-/opt/tvguard}"
DOMAIN="${TVGUARD_DOMAIN:-tvguard.awen.me}"
LISTEN_PORT="${TVGUARD_LISTEN_PORT:-8085}"
LOCAL_BIN="$DIR/tvguard-server"
DRY_RUN="${1:-}"

say() { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
die() { printf '\033[1;31m错误:\033[0m %s\n' "$*" >&2; exit 1; }

say "[1/6] 交叉编译 linux/amd64"
"$DIR/build.sh" linux/amd64 >/dev/null
ls -lh "$LOCAL_BIN" | awk '{print "     产物:", $9, $5}'

if [ "$DRY_RUN" = "--dry-run" ]; then
    say "dry-run: 到此为止(没上传)"
    exit 0
fi

say "[2/5] 上传到服务器"
ssh -o StrictHostKeyChecking=no -p "$SSH_PORT" "$SERVER" \
    "rm -rf /tmp/tvguard-deploy && mkdir -p /tmp/tvguard-deploy"
scp -o StrictHostKeyChecking=no -P "$SSH_PORT" "$LOCAL_BIN" \
    "$SERVER:/tmp/tvguard-deploy/tvguard-server"
scp -o StrictHostKeyChecking=no -P "$SSH_PORT" "$DIR/tvguard.service" \
    "$SERVER:/tmp/tvguard-deploy/tvguard.service"
scp -o StrictHostKeyChecking=no -P "$SSH_PORT" "$DIR/tvguard.nginx.conf" \
    "$SERVER:/tmp/tvguard-deploy/tvguard.nginx.conf"
scp -o StrictHostKeyChecking=no -P "$SSH_PORT" "$DIR/remote-deploy.sh" \
    "$SERVER:/tmp/tvguard-deploy/remote-deploy.sh"

say "[3/5] 在服务器上安装(会要 sudo 密码; 用了密码登录的话还会要 SSH 密码)"
ssh -t -o StrictHostKeyChecking=no -p "$SSH_PORT" "$SERVER" \
    "sudo env TVGUARD_REMOTE_DIR='$REMOTE_DIR' TVGUARD_DOMAIN='$DOMAIN' \
     TVGUARD_LISTEN_PORT='$LISTEN_PORT' bash /tmp/tvguard-deploy/remote-deploy.sh"

say "[4/5] 健康检查"
ssh -o StrictHostKeyChecking=no -p "$SSH_PORT" "$SERVER" \
    "curl -s --max-time 5 http://127.0.0.1:${LISTEN_PORT}/healthz" \
    || die "健康检查失败, 看: ssh $SERVER 'sudo journalctl -u tvguard -n 50'"
echo
say "[5/5] 外网检查"
curl -s --max-time 10 "https://${DOMAIN}/healthz" || echo "    https 还没通(DNS/证书可能刚生效, 稍后再试)"
echo
say "部署完成"
cat <<EOF

  服务:      sudo systemctl status tvguard
  日志:      ssh $SERVER 'sudo journalctl -u tvguard -f'
  口令文件:  ssh $SERVER 'sudo cat /etc/tvguard.env'   (里面是手机/电视要用的两个口令)
  对外地址:  https://tvguard.awen.me   (需要 DNS tvguard.awen.me -> 8.152.212.165)
  本机自测:  curl "http://127.0.0.1:8085/healthz"

  装好后在两端配置:
    手机 App:  服务器填 https://tvguard.awen.me, 口令填 /etc/tvguard.env 里的 ADMIN
    电视 App:  用局域网接口把地址和 DEVICE 口令写进去(见 README「云端配置」)
EOF
