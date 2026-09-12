#!/usr/bin/env bash
# 交叉编译成 Linux 静态二进制(阿里云一般是 linux/amd64)。
#
#   ./build.sh              # 本机架构
#   ./build.sh linux/amd64  # 阿里云 ECS
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TARGET="${1:-}"
OUT="$DIR/tvguard-server"

cd "$DIR"
if [ -n "$TARGET" ]; then
    GOOS="${TARGET%%/*}"
    GOARCH="${TARGET##*/}"
    echo "交叉编译 $GOOS/$GOARCH -> $OUT"
    CGO_ENABLED=0 GOOS="$GOOS" GOARCH="$GOARCH" go build -trimpath -ldflags "-s -w" -o "$OUT" .
else
    echo "编译本机 -> $OUT"
    CGO_ENABLED=0 go build -trimpath -ldflags "-s -w" -o "$OUT" .
fi
ls -lh "$OUT"
