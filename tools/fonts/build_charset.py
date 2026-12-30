#!/usr/bin/env python3
"""生成内置字体的字符集文件（UTF-8，一行全部字符，无换行）。

集合：GB2312 全部可解码字符（6763 汉字 + 符号区）+ ASCII 可打印字符 + 常用中英文标点/拉丁补充。
用法: python3.13 build_charset.py [out.txt]
"""
import pathlib
import sys


def main() -> None:
    out = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "charset.txt")
    cps = set()
    # ASCII 可打印
    for cp in range(0x20, 0x7F):
        cps.add(cp)
    # GB2312 双字节全部
    for hi in range(0xA1, 0xF8):
        for lo in range(0xA1, 0xFF):
            try:
                s = bytes([hi, lo]).decode("gb2312")
            except UnicodeDecodeError:
                continue
            if len(s) == 1:
                cps.add(ord(s))
    # 常用中文标点/符号（GB2312 之外的补充）
    extra = "　、。〃々〆〇〈〉《》「」『』【】〔〕〖〗〘〙〚〛〜〝〞〟〰〾〿–—‘’‛“”„‟…‧﹏·×÷°±‰"
    for ch in extra:
        cps.add(ord(ch))
    # 常用通用标点区间
    for cp in range(0x2010, 0x2028):
        cps.add(cp)
    cps.update(range(0x3000, 0x3040))
    # 拉丁补充（人名/欧文常用带音标字母）
    cps.update(range(0x00C0, 0x0100))
    cps.update([0x00A0, 0x00A9, 0x00AE])
    cps.discard(0x09)
    cps.discard(0x0A)
    cps.discard(0x0D)
    text = "".join(chr(c) for c in sorted(cps) if c >= 0x20)
    out.write_text(text, encoding="utf-8")
    print(f"charset: {len(text)} chars -> {out}")


if __name__ == "__main__":
    main()
