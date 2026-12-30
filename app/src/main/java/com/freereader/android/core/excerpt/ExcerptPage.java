package com.freereader.android.core.excerpt;

import java.util.ArrayList;
import java.util.List;

/**
 * 页面正文分段（纯 Java）：把「分段抄录」的页面全文按行/按长度切成带编号和精确字符偏移的段落，
 * 给 AI 的 page_read 看（带编号的段落文本）与 excerpt_page(from, to) 选（系统按偏移原样复制原文）。
 * 段落 text 都是 pageText 的原样子串（start/end 可精确回取），保证抄录逐字一致。
 */
public final class ExcerptPage {

    private ExcerptPage() {
    }

    public static final class Para {
        public int n;      // 1 开始
        public int start;  // 在 pageText 里的起始下标
        public int end;    // 结束下标（不含）
        public String text;
    }

    private static final String BREAKS = "。！？；!?;，,、）)」』】”\"'… ";

    /** UTF-16 偏移落在代理对中间时，整个字符留给下一段。 */
    public static int boundary(String text, int offset) {
        return offset > 0 && offset < text.length()
                && Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset)) ? offset - 1 : offset;
    }

    /** 把页面正文切成段落：每行独立，过长的行在标点/空格处切成 ≤ maxParaChars 的块。 */
    public static List<Para> split(String text, int maxParaChars) {
        List<Para> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        int max = Math.max(50, maxParaChars);
        int len = text.length();
        int i = 0;
        int n = 0;
        while (i < len) {
            int nl = text.indexOf('\n', i);
            int lineEnd = nl < 0 ? len : nl;
            int s = i;
            while (s < lineEnd && (text.charAt(s) == ' ' || text.charAt(s) == '\t')) s++;
            int e = lineEnd;
            while (e > s && (text.charAt(e - 1) == ' ' || text.charAt(e - 1) == '\t')) e--;
            if (e > s) {
                int pos = s;
                while (pos < e) {
                    int end = Math.min(e, pos + max);
                    if (end < e) {
                        int cut = findBreak(text, pos, end);
                        if (cut > pos + max / 2) end = cut;
                        else end = boundary(text, end);
                    }
                    int ce = end;
                    while (ce > pos && text.charAt(ce - 1) == ' ') ce--;
                    if (ce > pos) {
                        Para p = new Para();
                        p.n = ++n;
                        p.start = pos;
                        p.end = ce;
                        p.text = text.substring(pos, ce);
                        out.add(p);
                    }
                    pos = end;
                    while (pos < e && text.charAt(pos) == ' ') pos++;
                }
            }
            i = nl < 0 ? len : nl + 1;
        }
        return out;
    }

    /** 在 [pos, end) 里往回找最近的断点（标点/空格之后），找到返回断点后一位，否则返回 -1。 */
    private static int findBreak(String text, int pos, int end) {
        for (int i = end - 1; i >= pos; i--) {
            if (BREAKS.indexOf(text.charAt(i)) >= 0) return i + 1;
        }
        return -1;
    }

    /** 取第 from..to 段（1 开始，含两端）的原样文本（含段间原有换行/空白）。越界返回 null。 */
    public static String slice(List<Para> paras, String text, int from, int to) {
        if (paras == null || text == null || paras.isEmpty()) return null;
        if (from < 1 || to < from || to > paras.size()) return null;
        int start = paras.get(from - 1).start;
        int end = paras.get(to - 1).end;
        if (start < 0 || end > text.length() || start >= end) return null;
        return text.substring(start, end);
    }

    /** 段号转字符串（status/preview 用）。 */
    public static String range(int from, int to) {
        return from == to ? String.valueOf(from) : from + "–" + to;
    }
}
