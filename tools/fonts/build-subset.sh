#!/usr/bin/env bash
# 生成内置中文衬线字体子集：思源宋体 / Noto Serif SC（SIL OFL-1.1）。
# 源字体不进仓库（tools/fonts/src/ 已 gitignore），产物入库：
#   app/src/main/assets/fonts/serif-sc-subset.ttf
# 用法: tools/fonts/build-subset.sh
set -euo pipefail
cd "$(dirname "$0")"
ROOT="$(cd ../.. && pwd)"
PY=python3.13
SRC_DIR=src
TTF="$SRC_DIR/NotoSerifSC-Regular.ttf"
OUT="$ROOT/app/src/main/assets/fonts/serif-sc-subset.ttf"

if [ ! -f "$TTF" ]; then
  mkdir -p "$SRC_DIR"
  echo "获取源字体 URL（Google Fonts CSS API）…"
  url="$(curl -sS -m 30 -A "Mozilla/5.0" \
    "https://fonts.googleapis.com/css2?family=Noto+Serif+SC:wght@400&display=swap" \
    | grep -oE 'https://[^)]+\.ttf' | head -1)"
  if [ -z "$url" ]; then echo "拿不到源字体 URL"; exit 1; fi
  echo "下载: $url"
  curl -sS -L -m 900 -o "$TTF" "$url"
fi

$PY -c "import fontTools" 2>/dev/null || $PY -m pip install --user --disable-pip-version-check -q fonttools

$PY build_charset.py charset.txt
export PATH="$HOME/.local/bin:$PATH"
mkdir -p "$(dirname "$OUT")"
pyftsubset "$TTF" --text-file=charset.txt --output-file="$OUT" --no-hinting

$PY - "$OUT" <<'EOF'
import sys, hashlib, pathlib
from fontTools.ttLib import TTFont
p = pathlib.Path(sys.argv[1])
f = TTFont(str(p), lazy=True)
cmap = f.getBestCmap()
need = ["中", "文", "，", "。", "“", "A", "1"]
missing = [c for c in need if ord(c) not in cmap]
data = p.read_bytes()
print(f"subset: {p} size={len(data)} bytes glyphs={f['maxp'].numGlyphs} cmap={len(cmap)} sha256={hashlib.sha256(data).hexdigest()[:16]}")
print("missing:", missing)
if missing:
    sys.exit(1)
EOF
