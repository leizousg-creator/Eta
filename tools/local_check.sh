#!/bin/sh
# 本地编译校验，避免把语法错误推给 CI 白等半小时。
#
# 关键坑：必须用 Gradle 9.7.1，不能用 wrapper 默认的 9.9.2 ——
# 9.9.2 在 chroot 环境里创建 daemon 目录会抛
#   java.io.IOException: Failed to create directory '/root/.gradle/daemon/9.9.2'
#   Caused by: java.io.IOException: Mount point not found
# 9.7.1 没有这个问题，编译产物与 9.9.2 一致。
#
# 用法：sh tools/local_check.sh            # 只编译 Kotlin
#       sh tools/local_check.sh --apk      # 额外打 debug APK（约 4 分钟）
set -e
cd "$(dirname "$0")/.." || exit 1

GRADLE_BIN=$(ls -d /root/.gradle/wrapper/dists/gradle-9.7.1-bin/*/gradle-9.7.1/bin/gradle 2>/dev/null | head -1)
if [ -z "$GRADLE_BIN" ]; then
  echo "找不到 Gradle 9.7.1，先确认 ~/.gradle/wrapper/dists 里有解压好的发行版" >&2
  exit 1
fi
export ANDROID_HOME="${ANDROID_HOME:-/root/android/sdk}"

TASK=":app:compileReleaseKotlin"
if [ "$1" = "--apk" ]; then
  TASK=":app:assembleDebug"
  shift
fi

exec "$GRADLE_BIN" --no-daemon --offline "$TASK" "$@"
