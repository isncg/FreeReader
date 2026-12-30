#!/usr/bin/env bash
# 纯 Java 断言：core + tools/tests，不需要 Android SDK 与 gradle（秒级迭代）。
# 用法: tools/run-tests.sh [suite...]   无参数 = 全部
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=tools/out/test-classes
rm -rf "$OUT"
mkdir -p "$OUT"
javac -encoding UTF-8 -nowarn -d "$OUT" \
  $(find app/src/main/java/com/freereader/android/core -name '*.java') \
  tools/tests/*.java
java -cp "$OUT" com.freereader.android.core.tests.TestRun "$@"
