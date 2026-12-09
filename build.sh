#!/usr/bin/env bash
# 不依赖 Gradle 和任何第三方库, 只用 Android SDK 自带的命令行工具打包。
#
# 用法: ./build.sh [版本号]
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK_DIR="${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}"
BUILD_TOOLS="$SDK_DIR/build-tools/34.0.0"
ANDROID_JAR="$SDK_DIR/platforms/android-31/android.jar"
# Android 需要 android.jar 作为 bootclasspath, 而 JDK 27 已不支持 -source 8,
# 因此固定用 JDK 17 编译（高版本 javac 会打出 d8 读不了的 class）。
if [ -z "${JAVA_HOME_17:-}" ]; then
    for candidate in "$HOME/.local/share/mise/installs/java"/temurin-17* \
                     /usr/lib/jvm/java-17-openjdk /usr/lib/jvm/jdk-17*; do
        [ -x "$candidate/bin/javac" ] && JAVA_HOME_17="$candidate" && break
    done
fi
JAVA_HOME="${JAVA_HOME_17:-$HOME/.local/share/mise/installs/java/temurin-17}"

VERSION_NAME="${1:-1.0}"
BUILD_DIR="$PROJECT_DIR/build"
APK_NAME="tv_boot_guard_${VERSION_NAME}.apk"

require_file() {
    [ -e "$1" ] || { echo "缺少: $1" >&2; exit 1; }
}

require_file "$ANDROID_JAR"
require_file "$BUILD_TOOLS/aapt2"
require_file "$BUILD_TOOLS/d8"
require_file "$BUILD_TOOLS/zipalign"
require_file "$BUILD_TOOLS/apksigner"
require_file "$JAVA_HOME/bin/javac"

# 认字页的字数据（拼音/笔画名/笔顺图形）不进仓库, 构建时按需生成
if [ ! -d "$PROJECT_DIR/assets/hanzi" ]; then
    echo "缺少 assets/hanzi（认字页数据），先跑一次生成脚本:" >&2
    echo "  node tools/hanzi/gen-hanzi.mjs      # 见 tools/hanzi/README.md" >&2
    exit 1
fi

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/classes" "$BUILD_DIR/dex"
cd "$PROJECT_DIR"

echo "[1/5] aapt2 compile + link"
"$BUILD_TOOLS/aapt2" compile \
    --dir "$PROJECT_DIR/res" \
    -o "$BUILD_DIR/res.zip"
"$BUILD_TOOLS/aapt2" link \
    -o "$BUILD_DIR/base.apk" \
    -I "$ANDROID_JAR" \
    --manifest AndroidManifest.xml \
    --min-sdk-version 21 \
    --target-sdk-version 28 \
    --version-code 1 \
    --version-name "$VERSION_NAME" \
    --replace-version \
    -A "$PROJECT_DIR/assets" \
    "$BUILD_DIR/res.zip"

echo "[2/5] javac"
"$JAVA_HOME/bin/javac" \
    -source 8 -target 8 -nowarn \
    -bootclasspath "$ANDROID_JAR" \
    -cp "$ANDROID_JAR" \
    -d "$BUILD_DIR/classes" \
    $(find src -name '*.java')

echo "[3/5] d8"
"$BUILD_TOOLS/d8" \
    --lib "$ANDROID_JAR" \
    --min-api 21 \
    --output "$BUILD_DIR/dex" \
    $(find "$BUILD_DIR/classes" -name '*.class')

echo "[4/5] 打包并对齐"
cp "$BUILD_DIR/base.apk" "$BUILD_DIR/unsigned.apk"
(cd "$BUILD_DIR/dex" && zip -q "$BUILD_DIR/unsigned.apk" classes.dex)
"$BUILD_TOOLS/zipalign" -f 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

echo "[5/5] 签名"
"$BUILD_TOOLS/apksigner" sign \
    --ks "$HOME/.android/debug.keystore" \
    --ks-key-alias androiddebugkey \
    --ks-pass pass:android \
    --key-pass pass:android \
    --out "$BUILD_DIR/$APK_NAME" \
    "$BUILD_DIR/aligned.apk"

echo "完成: $BUILD_DIR/$APK_NAME"
