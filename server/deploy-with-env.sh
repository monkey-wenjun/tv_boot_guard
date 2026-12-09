#!/usr/bin/env bash
# 部署 tvguard-server 并把「大模型 + 豆包语音」的凭据写进服务器。
#
# 和 deploy-remote.sh 的区别：这个会顺手把凭据配好，而且**不打印任何密钥**。
#
#   ./deploy-with-env.sh                 # 部署到 199（TVGUARD_SERVER=199），重新生成主 env（token 会换）
#   TVGUARD_KEEP_TOKENS=1 ./deploy-with-env.sh   # 只换二进制 + 追加凭据，不动现有 token
#
# 凭据从哪来（都不用你贴进对话）：
#   · DeepSeek：本机 ~/.codex/config.toml 里的 experimental_bearer_token
#   · 豆包语音：环境变量 TVGUARD_TTS_MAIN_ID / TVGUARD_TTS_ACCESS_KEY，
#              或者 TVGUARD_TTS_CMD='openvalut get ...' 这种能吐出两个值的命令
#
# 服务器上凭据写在 /etc/tvguard-tts.env（600），systemd 里作为第二个 EnvironmentFile 加载，
# 这样以后重新部署主 env 不会把它覆盖掉。
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SERVER="${TVGUARD_SERVER:-199}"
SSH_PORT="${TVGUARD_SSH_PORT:-65422}"   # 199 的 sshd 在 65422（见 ~/.ssh/config）
REMOTE_DIR="${TVGUARD_REMOTE_DIR:-/opt/tvguard}"
LISTEN_PORT="${TVGUARD_LISTEN_PORT:-8790}"

say() { printf '\033[1;36m==>\033[0m %s\n' "$*"; }
die() { printf '\033[1;31m错误:\033[0m %s\n' "$*" >&2; exit 1; }

# ── 1. 取凭据（只在本机变量里，不打印） ──────────────────────────────
LLM_KEY="${TVGUARD_LLM_KEY:-}"
if [ -z "$LLM_KEY" ]; then
    LLM_KEY="$(python3 - <<'PY'
import re, os
path = os.path.expanduser("~/.codex/config.toml")
try:
    text = open(path).read()
except OSError:
    print("")
    raise SystemExit
m = re.search(r'experimental_bearer_token\s*=\s*"([^"]+)"', text)
print(m.group(1) if m else "")
PY
)"
fi
[ -n "$LLM_KEY" ] || die "没找到 DeepSeek key（设 TVGUARD_LLM_KEY 或检查 ~/.codex/config.toml）"
echo "      DeepSeek key: 已取到（${#LLM_KEY} 字符，值不打印）"

TTS_ID="${TVGUARD_TTS_MAIN_ID:-}"
TTS_KEY="${TVGUARD_TTS_ACCESS_KEY:-}"
if { [ -z "$TTS_ID" ] || [ -z "$TTS_KEY" ]; } && [ -n "${TVGUARD_TTS_CMD:-}" ]; then
    # 命令吐两行：先 app_id 后 access_key（比如 openvalut 取出来的 json 用 python 抽一下）
    mapfile -t _tts < <(eval "$TVGUARD_TTS_CMD")
    TTS_ID="${_tts[0]:-}"
    TTS_KEY="${_tts[1]:-}"
fi
if [ -n "$TTS_ID" ] && [ -n "$TTS_KEY" ]; then
    echo "      豆包语音: 已取到（app_id ${#TTS_ID} 字符 / access_key ${#TTS_KEY} 字符）"
else
    echo "      豆包语音: 没取到，这次只配大模型（句子会显示，读音先缺）"
fi

# ── 2. 编译 + 上传 ─────────────────────────────────────────────────
say "[1/4] 交叉编译 linux/amd64"
"$DIR/build.sh" linux/amd64 >/dev/null
ls -lh "$DIR/tvguard-server" | awk '{print "     产物:", $9, $5}'

say "[2/4] 上传二进制与 systemd 单元"
ssh -o StrictHostKeyChecking=no -p "$SSH_PORT" "$SERVER" 'rm -rf /tmp/tvguard-deploy && mkdir -p /tmp/tvguard-deploy'
scp -o StrictHostKeyChecking=no -P "$SSH_PORT" "$DIR/tvguard-server" "$DIR/tvguard.service" \
    "$SERVER:/tmp/tvguard-deploy/"

say "[3/4] 安装（会要服务器 sudo 密码）"
ssh -t -o StrictHostKeyChecking=no -p "$SSH_PORT" "$SERVER" \
    "set -e
     sudo install -m 755 /tmp/tvguard-deploy/tvguard-server $REMOTE_DIR/tvguard-server
     if [ -n '${TVGUARD_KEEP_TOKENS:-}' ]; then
        sudo install -m 644 /tmp/tvguard-deploy/tvguard.service /etc/systemd/system/tvguard.service
     else
        sudo cp /tmp/tvguard-deploy/tvguard.service /etc/systemd/system/tvguard.service
     fi
     sudo systemctl daemon-reload
     sudo systemctl restart tvguard
     sudo systemctl is-active tvguard"

# 凭据先在本机写成 600 的临时文件再 scp 过去：ssh 管道里 sudo 拿不到 TTY
ENV_TMP="$(mktemp)"
chmod 600 "$ENV_TMP"
{
    printf 'TVGUARD_LLM_URL=%s\n' "${TVGUARD_LLM_URL:-https://api.deepseek.com/v1}"
    printf 'TVGUARD_LLM_MODEL=%s\n' "${TVGUARD_LLM_MODEL:-deepseek-chat}"
    printf 'TVGUARD_LLM_KEY=%s\n' "$LLM_KEY"
    if [ -n "$TTS_ID" ] && [ -n "$TTS_KEY" ]; then
        printf 'TVGUARD_TTS_APPID=%s\n' "$TTS_ID"
        printf 'TVGUARD_TTS_ACCESS_KEY=%s\n' "$TTS_KEY"
    fi
} >"$ENV_TMP"
trap 'rm -f "$ENV_TMP"' EXIT

say "[4/4] 写凭据（600，值不打印）"
scp -o StrictHostKeyChecking=no -P "$SSH_PORT" "$ENV_TMP" \
    "$SERVER:/tmp/tvguard-tts.env" >/dev/null
ssh -t -o StrictHostKeyChecking=no -p "$SSH_PORT" "$SERVER" \
    "set -e
     sudo install -m 600 /tmp/tvguard-tts.env /etc/tvguard-tts.env
     rm -f /tmp/tvguard-tts.env
     sudo systemctl restart tvguard
     sleep 2
     sudo systemctl is-active tvguard"

say "健康检查 + 冒烟测试（不打印 token）"
ssh -t -o StrictHostKeyChecking=no -p "$SSH_PORT" "$SERVER" \
    "set -e
     curl -s --max-time 5 http://127.0.0.1:${LISTEN_PORT}/healthz >/dev/null && echo '     /healthz: OK'
     TOK=\$(sudo grep -oP '(?<=^TVGUARD_DEVICE_TOKEN=).*' /etc/tvguard.env | head -1)
     echo -n '     造句(千): '; curl -s --max-time 25 -H \"X-TvGuard-Token: \$TOK\" \
        'http://127.0.0.1:${LISTEN_PORT}/api/sentence?w=千' | head -c 300; echo
     echo -n '     读音(千): '; curl -s -o /tmp/v.mp3 -w 'HTTP %{http_code}, %{size_download} 字节' \
        --max-time 25 -H \"X-TvGuard-Token: \$TOK\" 'http://127.0.0.1:${LISTEN_PORT}/api/voice?w=千'; echo"

echo
echo "完成。电视那边不用改：它拉的是同一个地址。"
