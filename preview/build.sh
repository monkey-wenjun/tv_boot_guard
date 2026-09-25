#!/usr/bin/env bash
# 认字页预览版（装手机上看效果用），复用电视端的 HanziData / StrokeOrderView 和
# 同一份 assets/hanzi 数据。
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$HERE/.." && pwd)"
SDK_DIR="${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}"
BUILD_TOOLS="$SDK_DIR/build-tools/34.0.0"
ANDROID_JAR="$SDK_DIR/platforms/android-31/android.jar"
JAVA_HOME="${JAVA_HOME_17:-$HOME/.local/share/mise/installs/java/17.0.2}"

BUILD_DIR="$HERE/build"
APK_NAME="hanzi_preview.apk"

[ -d "$PROJECT_DIR/assets/hanzi" ] || {
    echo "缺少 $PROJECT_DIR/assets/hanzi，先跑: node $PROJECT_DIR/tools/hanzi/gen-hanzi.mjs" >&2
    exit 1
}

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/classes" "$BUILD_DIR/dex"

echo "[1/5] aapt2"
"$BUILD_TOOLS/aapt2" compile --dir "$HERE/res" -o "$BUILD_DIR/res.zip"
"$BUILD_TOOLS/aapt2" link \
    -o "$BUILD_DIR/base.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$HERE/AndroidManifest.xml" \
    --min-sdk-version 24 \
    --target-sdk-version 30 \
    --version-code 1 \
    --version-name 1.0 \
    -A "$PROJECT_DIR/assets" \
    "$BUILD_DIR/res.zip"

echo "[2/5] javac"
"$JAVA_HOME/bin/javac" -source 8 -target 8 -nowarn \
    -bootclasspath "$ANDROID_JAR" -cp "$ANDROID_JAR" \
    -d "$BUILD_DIR/classes" \
    "$PROJECT_DIR/src/com/awen/tvguard/Config.java" \
    "$PROJECT_DIR/src/com/awen/tvguard/Prefs.java" \
    "$PROJECT_DIR/src/com/awen/tvguard/HanziVoice.java" \
    "$PROJECT_DIR/src/com/awen/tvguard/HanziData.java" \
    "$PROJECT_DIR/src/com/awen/tvguard/StrokeOrderView.java" \
    "$HERE/src/com/awen/tvguard/PreviewActivity.java"

echo "[3/5] d8"
"$BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 24 \
    --output "$BUILD_DIR/dex" $(find "$BUILD_DIR/classes" -name '*.class')

echo "[4/5] 打包对齐"
cp "$BUILD_DIR/base.apk" "$BUILD_DIR/unsigned.apk"
(cd "$BUILD_DIR/dex" && zip -q "$BUILD_DIR/unsigned.apk" classes.dex)
"$BUILD_TOOLS/zipalign" -f 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

echo "[5/5] 签名"
"$BUILD_TOOLS/apksigner" sign \
    --ks "$HOME/.android/debug.keystore" --ks-key-alias androiddebugkey \
    --ks-pass pass:android --key-pass pass:android \
    --out "$BUILD_DIR/$APK_NAME" "$BUILD_DIR/aligned.apk"

echo "完成: $BUILD_DIR/$APK_NAME"
