#!/usr/bin/env bash
# 真模型探针（不进 run-tests）：用 DEEPSEEK_API_KEY 走与 App 同一套 AiClient / AiHttp / AgentSession。
# 用法: DEEPSEEK_API_KEY=... tools/agent-probe.sh ["查询词"]
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=tools/out/agent-probe
rm -rf "$OUT"
mkdir -p "$OUT"
javac -encoding UTF-8 -nowarn -d "$OUT" \
  $(find app/src/main/java/com/freereader/android/core -name '*.java') \
  app/src/main/java/com/freereader/android/finder/Http.java \
  app/src/main/java/com/freereader/android/finder/AiHttp.java \
  tools/AgentProbe.java
java -cp "$OUT" AgentProbe "${1:-Pride and Prejudice}"
