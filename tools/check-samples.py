#!/usr/bin/env python3
"""读真机排版样张（下载/FreeReader/sample-*/meta.json + PNG），断言排版质量：
  - 行首不出现禁则标点（闭合类），行尾不出现开括号类
  - 行宽不超版心、行底不超内容区
  - 跨页段落没有孤行/寡行（首块/尾块 ≥2 行；块总行数 <4 时放宽）
  - 每页有内容、节内偏移连续、内置字体真的加载了、PNG 存在且非空
用法: python3 tools/check-samples.py [sample-dir]   （默认取下载目录下最新的 sample-*）
"""
import json
import os
import pathlib
import struct
import sys
import zlib

DL = pathlib.Path(os.environ.get("FREEREADER_DL", "/storage/emulated/0/Download/FreeReader"))

BAD_START = set("，。、；：？！）】》」』”’…·〉〕〗,.!?;:)]}%‰℃")
BAD_END = set("（【《「『“‘〈〔〖([{")


def decode_png(path):
    """纯标准库 PNG 解码（8-bit 非隔行），返回 (w, h, channels, pixels)。"""
    data = pathlib.Path(path).read_bytes()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "not a png"
    pos = 8
    idat = b""
    w = h = ct = None
    while pos < len(data):
        ln, typ = struct.unpack(">I4s", data[pos:pos + 8])
        pos += 8
        chunk = data[pos:pos + ln]
        pos += ln + 4
        if typ == b"IHDR":
            w, h, bd, ct, _, _, il = struct.unpack(">IIBBBBB", chunk)
            assert bd == 8 and il == 0, "only 8-bit non-interlaced png supported"
        elif typ == b"IDAT":
            idat += chunk
        elif typ == b"IEND":
            break
    ch = {0: 1, 2: 3, 4: 2, 6: 4}[ct]
    raw = zlib.decompress(idat)
    stride = w * ch
    out = bytearray(h * stride)
    prev = bytearray(stride)
    p = 0
    for y in range(h):
        f = raw[p]
        p += 1
        line = bytearray(raw[p:p + stride])
        p += stride
        if f == 1:
            for i in range(ch, stride):
                line[i] = (line[i] + line[i - ch]) & 255
        elif f == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 255
        elif f == 3:
            for i in range(stride):
                a = line[i - ch] if i >= ch else 0
                line[i] = (line[i] + ((a + prev[i]) >> 1)) & 255
        elif f == 4:
            for i in range(stride):
                a = line[i - ch] if i >= ch else 0
                b = prev[i]
                c = prev[i - ch] if i >= ch else 0
                pa = abs(b - c)
                pb = abs(a - c)
                pc = abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 255
        out[y * stride:(y + 1) * stride] = line
        prev = line
    return w, h, ch, out


def _is_ink(img, i, ch, bg):
    """像素与背景（图左上角）的差超过阈值就算墨迹：日间/夜间主题都适用。"""
    for k in range(min(ch, 3)):
        if abs(img[i + k] - bg[k]) > 60:
            return True
    return False


def margin_ink(path, left, right, top, bottom):
    """统计正文行区间内、版心左右之外的墨迹像素数（真正的溢出判据）。"""
    w, h, ch, img = decode_png(path)
    stride = w * ch
    bg = img[0:ch]
    lo, hi = max(0, left - 2), min(w, right + 2)
    ink = 0
    for y in range(top, bottom):
        base = y * stride
        for x in list(range(0, lo)) + list(range(hi, w)):
            if _is_ink(img, base + x * ch, ch, bg):
                ink += 1
    return ink, w, h


def band_ink(path, left, right, top, bottom):
    """统计版心内某一段横向整行（top..bottom）里的墨迹像素数：用于查“页尾漏画的多余行”。"""
    w, h, ch, img = decode_png(path)
    stride = w * ch
    bg = img[0:ch]
    ink = 0
    for y in range(max(0, top), min(h, bottom)):
        base = y * stride
        for x in range(max(0, left), min(w, right)):
            if _is_ink(img, base + x * ch, ch, bg):
                ink += 1
    return ink


def latest_dir():
    dirs = sorted([p for p in DL.glob("sample-*") if p.is_dir()], key=lambda p: p.name)
    if not dirs:
        sys.exit(f"没有样本目录: {DL}/sample-*")
    return dirs[-1]


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    d = pathlib.Path(args[0]) if args else latest_dir()
    meta = json.loads((d / "meta.json").read_text(encoding="utf-8"))
    ty = meta["typography"]
    tm = meta["timings"]
    pages = meta["pages"]
    cw = ty["contentWidth"]
    ch = ty["contentHeight"]
    base_px = ty.get("basePx", ty["fontSizeSp"] * meta["device"]["scaledDensity"])
    pngs = sorted(d.glob("page-*.png"))
    errs = []
    checks = 0
    do_pixels = "--no-pixels" not in sys.argv

    def ck(cond, msg):
        nonlocal checks
        checks += 1
        if not cond:
            errs.append(msg)

    ck(meta.get("sampleVersion", 0) >= 1, "sampleVersion")
    ck(ty["font"] in ("builtin_serif", "system_sans", "system_serif"), f"font={ty['font']}")
    if ty["font"] == "builtin_serif":
        ck(ty.get("builtinFontLoaded") is True, "内置字体未加载（回退系统字体）")
    ck(len(pages) >= 3, f"页数太少: {len(pages)}")
    ck(len(pngs) >= 1, "没有 PNG 样张")
    for p in pngs:
        ck(p.stat().st_size > 10000, f"{p.name} 太小 {p.stat().st_size} bytes")

    total_lines = 0
    block_segs = {}
    prev_end = {}
    for po in pages:
        lines = po["lines"]
        ck(len(lines) >= 1, f"page {po['page']} 空页")
        sec = po["section"]
        ck(po["endOffset"] > po["startOffset"], f"page {po['page']} 偏移区间异常")
        if sec in prev_end:
            ck(po["startOffset"] >= prev_end[sec], f"page {po['page']} 节内偏移回退")
        prev_end[sec] = po["endOffset"]
        for ln in lines:
            total_lines += 1
            t = ln["text"]
            ck(len(t) > 0, f"p{po['page']} 空行文本")
            if t:
                ck(t[0] not in BAD_START, f"p{po['page']} 行首禁则标点 {t[0]!r} in {t[:16]!r}")
                ck(t[-1] not in BAD_END, f"p{po['page']} 行尾开括号 {t[-1]!r} in {t[-16:]!r}")
            # getLineWidth 在两端对齐时把行尾空格的拉伸量也算进去（实测比实际墨迹宽 ~1em/空格），
            # 所以按行尾空白字符数放宽；真正的溢出用下方 PNG 像素扫描判定。
            trailing = len(t) - len(t.rstrip())
            w_tol = cw + 1.5 + trailing * base_px * 1.6
            ck(ln["width"] <= w_tol, f"p{po['page']} 行宽超版心 {ln['width']:.1f} > {w_tol:.1f}")
            ck(ln["top"] >= -0.5, f"p{po['page']} 行顶越界 {ln['top']}")
            ck(ln["bottom"] <= ch + 1.0, f"p{po['page']} 行底越界 {ln['bottom']:.1f} > {ch:.1f}")
            key = (sec, ln["block"])
            segs = block_segs.setdefault(key, [])
            if not segs or segs[-1][0] != po["page"]:
                segs.append([po["page"], 1])
            else:
                segs[-1][1] += 1

    for (sec, blk), segs in block_segs.items():
        if len(segs) > 1:
            total = sum(c for _, c in segs)
            if total >= 4:
                ck(segs[0][1] >= 2, f"sec{sec} block{blk} 孤行: 页 {segs[0][0]} 只有 {segs[0][1]} 行")
                ck(segs[-1][1] >= 2, f"sec{sec} block{blk} 寡行: 页 {segs[-1][0]} 只有 {segs[-1][1]} 行")

    # 像素级溢出：正文行区间内、版心左右之外的墨迹必须为 0（ground truth）
    if do_pixels:
        sw = meta["device"]["screenW"]
        sh = meta["device"]["screenH"]
        left = ty["marginHpx"]
        right = sw - ty["marginHpx"]
        top = int(ty["marginVpx"])
        bottom = int(sh - ty["marginVpx"] - ty["footerHeight"])
        for idx, p in enumerate(pngs):
            ink, pw, ph = margin_ink(p, left, right, top, bottom)
            ck(pw == sw and ph == sh, f"{p.name} 尺寸 {pw}x{ph} != {sw}x{sh}")
            ck(ink == 0, f"{p.name} 版心外墨迹 {ink} px（行区间内的左右边距）")
            # 页尾漏画：最后一行的下面到版心底边必须是空白。
            # PagePainter 对每个 piece 画的是整块 StaticLayout，块被拆页时多余的行会渗到这里（甚至被裁成半行）。
            pg = next((q for q in pages if q["page"] == idx), None)
            if pg and pg["lines"]:
                after = int(ty["marginVpx"] + max(l["bottom"] for l in pg["lines"])) + 2
                if bottom - after >= 10:
                    leak = band_ink(p, left, right, after, bottom)
                    ck(leak == 0, f"{p.name} 页尾多余墨迹 {leak} px（拆页块的行画到了页底）")

    print(f"样本目录: {d}")
    print(f"设备: {meta['device']['model']} sdk={meta['device']['sdk']} 屏 {meta['device']['screenW']}x{meta['device']['screenH']}")
    print(f"排版: font={ty['font']}(loaded={ty.get('builtinFontLoaded')}) {ty['fontSizeSp']}sp line={ty['lineSpacing']} "
          f"align={ty['align']} indent={ty['indentEm']} margins=({ty['marginHdp']}dp,{ty['marginVdp']}dp) theme={ty['theme']}")
    print(f"版心: {cw:.0f}x{ch:.0f}px 页数={len(pages)} 行数={total_lines} PNG={len(pngs)}")
    print(f"计时: parseSample={tm['parseSampleMs']}ms paginateSample={tm['paginateSampleMs']}ms "
          f"wall={tm['wallMs']}ms heap={tm.get('heapUsedKB', '?')}KB")
    if "perf1MB_parseMs" in tm:
        print(f"1MB TXT: parse={tm['perf1MB_parseMs']}ms firstPage={tm['perf1MB_firstPageMs']}ms "
              f"firstSection({tm['perf1MB_firstSectionChars']}字)={tm['perf1MB_firstSectionPaginateMs']}ms/"
              f"{tm['perf1MB_firstSectionPages']}页 sections={tm['perf1MB_sections']}")
    if errs:
        print(f"\nFAIL: {len(errs)} 项失败 / {checks} 项断言")
        for e in errs[:40]:
            print(" -", e)
        sys.exit(1)
    print(f"\nPASS: {checks} 项断言全部通过")


if __name__ == "__main__":
    main()
