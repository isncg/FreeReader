#!/usr/bin/env bash
# 纯 Java 断言：core + tools/tests + 本机回环下载测试，不需要 Android SDK 与 gradle。
# 用法: tools/run-tests.sh [suite...]   无参数 = 全部
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=tools/out/test-classes
FINDER=app/src/main/java/com/freereader/android/finder
rm -rf "$OUT"
mkdir -p "$OUT"
javac -encoding UTF-8 -nowarn -d "$OUT" \
  $(find app/src/main/java/com/freereader/android/core -name '*.java') \
  "$FINDER"/{Http,Downloader,DownloadJobs,ChatGptApi,ChatGptSession,ChatGptProxy}.java "$FINDER"/ChatGpt*OAuth*.java \
  tools/TestFinderDownloads.java tools/TestChatGptOAuth.java tools/TestChatGptSession.java tools/tests/*.java
java -cp "$OUT" com.freereader.android.finder.TestFinderDownloads "$OUT"
java -cp "$OUT" com.freereader.android.finder.TestChatGptOAuth
java -cp "$OUT" com.freereader.android.finder.TestChatGptSession
java -cp "$OUT" com.freereader.android.core.tests.TestRun "$@"
