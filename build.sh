#!/usr/bin/env bash
# 统一构建入口：提升版本号 -> 编译 -> 把 APK 复制到手机「下载」目录
# 用法:  ./build.sh [patch|minor|major|none]   （默认 patch；规则见 AGENTS.md）
set -euo pipefail
cd "$(dirname "$0")"

BUMP="${1:-patch}"
case "$BUMP" in
  major|minor|patch|none) ;;
  *) echo "用法: ./build.sh [patch|minor|major|none]（默认 patch）"; exit 1 ;;
esac

python3 scripts/bump-version.py "$BUMP"

gradle :app:assembleDebug --offline

APK=app/build/outputs/apk/debug/app-debug.apk
AAPT="$HOME/android-sdk/build-tools/36.1.0/aapt2"
BADGING="$("$AAPT" dump badging "$APK")"
VER="$(printf '%s\n' "$BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -1)"
CODE="$(printf '%s\n' "$BADGING" | sed -n "s/.*versionCode='\([^']*\)'.*/\1/p" | head -1)"

DST="/storage/emulated/0/Download/FreeReader-${VER}.apk"
if cp "$APK" "$DST" 2>/dev/null; then
  echo "已复制: $DST  ($(stat -c %s "$APK") bytes)"
  find /storage/emulated/0/Download -maxdepth 1 -name 'FreeReader-*.apk' \
       ! -name "$(basename "$DST")" -delete 2>/dev/null || true
else
  echo "复制到下载目录失败，APK 在: $(pwd)/$APK"
fi
echo "versionName=$VER versionCode=$CODE"
