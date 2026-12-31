#!/bin/bash
# 一键编译「小智 · 内置形象版」（原生 Kotlin/Compose 基座）
# 需要：JDK 17、Android SDK(platform 35 / build-tools 34.0.0 / NDK 27.0.12077973 / CMake 3.22.1)、网络
# 已配置腾讯云 Maven 聚合仓库，国内可直连，无需访问 dl.google.com / services.gradle.org
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR/xiaozhi_portrait_native" 2>/dev/null || cd xiaozhi_portrait_native

echo "[0/3] 环境检查"
java -version 2>&1 | head -1
[ -n "$ANDROID_HOME" ] || [ -n "$ANDROID_SDK_ROOT" ] || [ -f local.properties ] || {
  echo "请设置 ANDROID_HOME 指向 Android SDK，或创建 local.properties 写 sdk.dir=..."; exit 1; }
chmod +x gradlew

echo "[1/3] 解析依赖（首次需下载 AGP 8.5.2 / Kotlin 2.0.21 / Compose BOM / NDK CMake 依赖）"
if [ -x "$GRADLE_HOME/bin/gradle" ] 2>/dev/null; then GRADLE="$GRADLE_HOME/bin/gradle"; else GRADLE="./gradlew"; fi
$GRADLE --version | head -6

echo "[2/3] 编译 Release APK（已配置复用 debug 签名，产物可直接安装）"
$GRADLE :app:assembleRelease --no-daemon

echo "[3/3] 产物"
APK=app/build/outputs/apk/release/app-release.apk
ls -lh "$APK"
cp "$APK" "$DIR/小智_内置形象版_原生客户端.apk"
echo "已复制为 $DIR/小智_内置形象版_原生客户端.apk，传到手机安装即可"
