#!/usr/bin/env bash
# 真网络探针（不走 gradle、不进 run-tests）：搜索 → 下载 → 校验 → TXT 解析。
# 用法: tools/finder-probe.sh ["查询词"] [输出目录]
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=tools/out/probe-classes
rm -rf "$OUT"
mkdir -p "$OUT"
javac -encoding UTF-8 -nowarn -d "$OUT" \
  $(find app/src/main/java/com/freereader/android/core -name '*.java') \
  app/src/main/java/com/freereader/android/finder/Http.java \
  app/src/main/java/com/freereader/android/finder/Downloader.java \
  app/src/main/java/com/freereader/android/finder/FileVerifier.java \
  tools/FinderProbe.java
java -cp "$OUT" FinderProbe "${1:-Pride and Prejudice}" "${2:-$OUT}"
