package com.freereader.android.core.pdf;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.Inflater;

/**
 * PDF 链接注释提取（纯 Java，自己解析 PDF 对象/交叉引用/页面树/注释）：
 * 系统 PdfRenderer 不提供链接 API，所以这里只做这件事：读 /Annots 里的 /Link 注释（/Rect + /A /URI 或 /Dest 内部跳转）。
 * 支持传统 xref 表与 PDF 1.5+ 的 xref 流、对象流（FlateDecode，含 PNG 预测器）、页面树继承 MediaBox/CropBox、命名目标。
 * 任何解析问题都吞掉（返回空表），不让阅读崩；随机读文件、不整份进内存。
 */
public final class PdfLinkIndex {

    private final Map<Integer, List<PdfLink>> byPage;
    private final int totalLinks;

    private PdfLinkIndex(Map<Integer, List<PdfLink>> byPage, int totalLinks) {
        this.byPage = byPage;
        this.totalLinks = totalLinks;
    }

    public static PdfLinkIndex empty() {
        return new PdfLinkIndex(Collections.<Integer, List<PdfLink>>emptyMap(), 0);
    }

    public List<PdfLink> linksForPage(int page) {
        List<PdfLink> l = byPage.get(page);
        return l == null ? Collections.<PdfLink>emptyList() : l;
    }

    public int totalLinks() {
        return totalLinks;
    }

    /** 有链接的页数。 */
    public int linkedPages() {
        return byPage.size();
    }

    /** 命中测试：点在（或离矩形 tol pt 以内）第一个链接上；没有返回 null。 */
    public static PdfLink hitTest(List<PdfLink> links, float x, float y, float tol) {
        if (links == null || links.isEmpty()) return null;
        for (PdfLink l : links) {
            if (x >= l.left - tol && x <= l.right + tol && y >= l.top - tol && y <= l.bottom + tol) return l;
        }
        return null;
    }

    /** 解析整个 PDF 的链接；出错/不支持的结构返回空索引（不抛异常）。 */
    public static PdfLinkIndex extract(File f) {
        if (f == null || !f.isFile() || f.length() < 32) return empty();
        PdfLinkExtractor ex = null;
        try {
            ex = new PdfLinkExtractor(f);
            Map<Integer, List<PdfLink>> byPage = new LinkedHashMap<>();
            int total = 0;
            int n = ex.pageCount();
            for (int i = 0; i < n; i++) {
                List<PdfLink> ls = ex.linksOfPage(i);
                if (ls != null && !ls.isEmpty()) {
                    byPage.put(i, ls);
                    total += ls.size();
                }
            }
            return new PdfLinkIndex(byPage, total);
        } catch (Throwable t) {
            return empty();
        } finally {
            if (ex != null) ex.close();
        }
    }

    // ================= 解析器 =================

    /** PDF 语法解析器（包内用）：按需随机读对象。 */
    static final class PdfLinkExtractor {

        static final class Ref {
            final int num, gen;

            Ref(int n, int g) {
                num = n;
                gen = g;
            }
        }

        static final class Entry {
            int type;      // 0 free / 1 offset / 2 in objstm
            long pos;      // type 1: 对象偏移
            int gen;
            int stm;       // type 2: 所在对象流对象号
            int idx;       // type 2: 在对象流里的序号
        }

        static final class StreamObj {
            final Map<String, Object> dict;
            final byte[] data;

            StreamObj(Map<String, Object> d, byte[] data) {
                dict = d;
                this.data = data;
            }
        }

        static final class PageNode {
            int objNum;
            Map<String, Object> dict;
            float[] crop; // {llx, lly, urx, ury}
        }

        private final java.io.RandomAccessFile raf;
        private final long len;
        private final Map<Integer, Entry> xref = new HashMap<>();
        private final Map<String, Object> trailer = new HashMap<>();
        private final Map<Integer, Object> cache = new HashMap<>();
        private final Map<Integer, Map<Integer, Object>> objStmCache = new HashMap<>();
        private final List<PageNode> pages = new ArrayList<>();
        private final Map<Integer, Integer> pageIndexByObjNum = new HashMap<>();
        private Map<String, Object> namedDests;
        private final Set<Integer> visitedPageNodes = new HashSet<>();
        private int parseBudget = 400000; // 解析动作上限，防恶意/畸形文件死循环

        PdfLinkExtractor(File f) throws IOException {
            raf = new java.io.RandomAccessFile(f, "r");
            len = raf.length();
            load();
        }

        void close() {
            try {
                raf.close();
            } catch (Throwable ignored) {
            }
        }

        int pageCount() {
            return pages.size();
        }

        // ---------- 读缓冲 ----------

        private final class Src {
            long pos;
            final byte[] buf = new byte[8192];
            long bufStart = -1;
            int bufLen;

            Src(long p) {
                pos = p;
            }

            void seek(long p) {
                pos = p;
            }

            int peek() throws IOException {
                if (bufStart < 0 || pos < bufStart || pos >= bufStart + bufLen) fill();
                if (bufStart < 0 || pos < bufStart || pos >= bufStart + bufLen) return -1;
                return buf[(int) (pos - bufStart)] & 0xFF;
            }

            int next() throws IOException {
                int c = peek();
                if (c >= 0) pos++;
                return c;
            }

            private void fill() throws IOException {
                if (pos < 0 || pos >= len) {
                    bufStart = -1;
                    bufLen = 0;
                    return;
                }
                raf.seek(pos);
                int n = raf.read(buf, 0, buf.length);
                bufStart = pos;
                bufLen = Math.max(0, n);
            }
        }

        private static boolean isWs(int c) {
            return c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32;
        }

        private static boolean isDelim(int c) {
            return c == '(' || c == ')' || c == '<' || c == '>' || c == '[' || c == ']'
                    || c == '{' || c == '}' || c == '/' || c == '%';
        }

        private void skipWs(Src s) throws IOException {
            while (true) {
                int c = s.peek();
                if (c < 0) return;
                if (isWs(c)) {
                    s.next();
                } else if (c == '%') {
                    while ((c = s.next()) >= 0 && c != '\n' && c != '\r') {
                        // comment
                    }
                } else {
                    return;
                }
            }
        }

        private String readToken(Src s) throws IOException {
            skipWs(s);
            StringBuilder sb = new StringBuilder();
            while (true) {
                int c = s.peek();
                if (c < 0 || isWs(c) || isDelim(c)) break;
                sb.append((char) c);
                s.next();
            }
            return sb.toString();
        }

        private String readKeyword(Src s) throws IOException {
            skipWs(s);
            StringBuilder sb = new StringBuilder();
            while (true) {
                int c = s.peek();
                if (c < 0 || !((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))) break;
                sb.append((char) c);
                s.next();
            }
            return sb.toString();
        }

        private String readName(Src s) throws IOException {
            StringBuilder sb = new StringBuilder();
            while (true) {
                int c = s.peek();
                if (c < 0 || isWs(c) || isDelim(c)) break;
                s.next();
                if (c == '#') {
                    int h1 = hexVal(s.peek());
                    if (h1 >= 0) {
                        s.next();
                        int h2 = hexVal(s.peek());
                        int v = h1;
                        if (h2 >= 0) {
                            s.next();
                            v = h1 * 16 + h2;
                        }
                        sb.append((char) v);
                    } else {
                        sb.append('#');
                    }
                } else {
                    sb.append((char) c);
                }
            }
            return sb.toString();
        }

        private static int hexVal(int c) {
            if (c >= '0' && c <= '9') return c - '0';
            if (c >= 'a' && c <= 'f') return c - 'a' + 10;
            if (c >= 'A' && c <= 'F') return c - 'A' + 10;
            return -1;
        }

        private Object parseValue(Src s) throws IOException {
            if (--parseBudget <= 0) throw new IOException("pdf parse budget exceeded");
            skipWs(s);
            int c = s.peek();
            if (c < 0) return null;
            if (c == '/') {
                s.next();
                return readName(s);
            }
            if (c == '<') {
                s.next();
                if (s.peek() == '<') {
                    s.next();
                    return parseDict(s);
                }
                return parseHexString(s);
            }
            if (c == '(') {
                s.next();
                return parseLiteralString(s);
            }
            if (c == '[') {
                s.next();
                ArrayList<Object> arr = new ArrayList<>();
                while (true) {
                    skipWs(s);
                    int p = s.peek();
                    if (p < 0) break;
                    if (p == ']') {
                        s.next();
                        break;
                    }
                    Object v = parseValue(s);
                    if (v == null && s.peek() < 0) break;
                    arr.add(v);
                }
                return arr;
            }
            if (c == '>' || c == ']' || c == ')' || c == '}' || c == '{') {
                s.next();
                return null;
            }
            String tok = readToken(s);
            if (tok.isEmpty()) {
                s.next();
                return null;
            }
            if (tok.equals("true")) return Boolean.TRUE;
            if (tok.equals("false")) return Boolean.FALSE;
            if (tok.equals("null")) return null;
            if (isIntToken(tok)) {
                long save = s.pos;
                skipWs(s);
                String t2 = readToken(s);
                if (isIntToken(t2)) {
                    skipWs(s);
                    if (s.peek() == 'R') {
                        s.next(); // 消耗 'R'
                        int n = s.peek();
                        if (n < 0 || isWs(n) || isDelim(n)) {
                            return new Ref((int) Long.parseLong(tok), (int) Long.parseLong(t2));
                        }
                    }
                }
                s.seek(save);
                return Long.parseLong(tok);
            }
            if (isNumToken(tok)) {
                try {
                    return Double.parseDouble(tok);
                } catch (Throwable t) {
                    return 0.0;
                }
            }
            return tok; // 关键字（endobj/stream/obj 等）
        }

        private static boolean isIntToken(String t) {
            if (t == null || t.isEmpty()) return false;
            int i = 0;
            if (t.charAt(0) == '+' || t.charAt(0) == '-') i = 1;
            if (i >= t.length()) return false;
            for (; i < t.length(); i++) {
                char ch = t.charAt(i);
                if (ch < '0' || ch > '9') return false;
            }
            return true;
        }

        private static boolean isNumToken(String t) {
            if (t == null || t.isEmpty()) return false;
            boolean digit = false, dot = false;
            for (int i = 0; i < t.length(); i++) {
                char ch = t.charAt(i);
                if (ch >= '0' && ch <= '9') {
                    digit = true;
                } else if (ch == '.' && !dot) {
                    dot = true;
                } else if ((ch == '+' || ch == '-') && i == 0) {
                    // sign
                } else {
                    return false;
                }
            }
            return digit;
        }

        private Map<String, Object> parseDict(Src s) throws IOException {
            HashMap<String, Object> map = new HashMap<>();
            int guard = 0;
            while (guard++ < 100000) {
                skipWs(s);
                int c = s.peek();
                if (c < 0) break;
                if (c == '>') {
                    s.next();
                    if (s.peek() == '>') s.next();
                    break;
                }
                if (c != '/') {
                    // 畸形：跳过这个值
                    Object junk = parseValue(s);
                    if (junk == null && s.peek() < 0) break;
                    continue;
                }
                s.next();
                String key = readName(s);
                Object val = parseValue(s);
                map.put(key, val);
            }
            return map;
        }

        private byte[] parseLiteralString(Src s) throws IOException {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            int depth = 1;
            while (true) {
                int c = s.next();
                if (c < 0) break;
                if (c == '\\') {
                    int e = s.next();
                    if (e < 0) break;
                    switch (e) {
                        case 'n': bo.write('\n'); break;
                        case 'r': bo.write('\r'); break;
                        case 't': bo.write('\t'); break;
                        case 'b': bo.write('\b'); break;
                        case 'f': bo.write('\f'); break;
                        case '(': bo.write('('); break;
                        case ')': bo.write(')'); break;
                        case '\\': bo.write('\\'); break;
                        case '\r': if (s.peek() == '\n') s.next(); break;
                        case '\n': break;
                        default:
                            if (e >= '0' && e <= '7') {
                                int v = e - '0';
                                for (int i = 0; i < 2; i++) {
                                    int n = s.peek();
                                    if (n >= '0' && n <= '7') {
                                        s.next();
                                        v = v * 8 + (n - '0');
                                    } else break;
                                }
                                bo.write(v & 0xFF);
                            } else {
                                bo.write(e);
                            }
                    }
                } else if (c == '(') {
                    depth++;
                    bo.write('(');
                } else if (c == ')') {
                    depth--;
                    if (depth == 0) break;
                    bo.write(')');
                } else {
                    bo.write(c);
                }
            }
            return bo.toByteArray();
        }

        private byte[] parseHexString(Src s) throws IOException {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            int hi = -1;
            while (true) {
                int c = s.next();
                if (c < 0 || c == '>') break;
                int v = hexVal(c);
                if (v < 0) continue;
                if (hi < 0) {
                    hi = v;
                } else {
                    bo.write((hi << 4) | v);
                    hi = -1;
                }
            }
            if (hi >= 0) bo.write(hi << 4);
            return bo.toByteArray();
        }

        // ---------- 间接对象 / 流 ----------

        private Object parseIndirect(long off, boolean wantStream) throws IOException {
            Src s = new Src(off);
            String n1 = readToken(s);
            String n2 = readToken(s);
            String kw = readToken(s);
            if (n1.isEmpty() || n2.isEmpty() || !"obj".equals(kw)) {
                // 不是 "n g obj"：退回直接当值解析
                s.seek(off);
                return parseValue(s);
            }
            Object v = parseValue(s);
            if (!wantStream || !(v instanceof Map)) return v;
            skipWs(s);
            long save = s.pos;
            String k = readKeyword(s);
            if (!"stream".equals(k)) {
                s.seek(save);
                return v;
            }
            int nc = s.next();
            if (nc == '\r' && s.peek() == '\n') s.next();
            long dataStart = s.pos;
            byte[] data = readStreamBytes(s, (Map<?, ?>) v, dataStart);
            @SuppressWarnings("unchecked")
            Map<String, Object> dict = (Map<String, Object>) v;
            return new StreamObj(dict, data);
        }

        private byte[] readStreamBytes(Src s, Map<?, ?> dict, long dataStart) throws IOException {
            long length = -1;
            Object lv = dict.get("Length");
            if (lv instanceof Long) length = (Long) lv;
            else if (lv instanceof Ref) {
                Object r = getObject(((Ref) lv).num);
                if (r instanceof Long) length = (Long) r;
            }
            if (length >= 0 && dataStart + length <= len) {
                byte[] out = new byte[(int) length];
                raf.seek(dataStart);
                raf.readFully(out);
                return out;
            }
            // 找不到长度：向后扫描 endstream
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            long p = dataStart;
            byte[] chunk = new byte[16384];
            while (p < len) {
                raf.seek(p);
                int n = raf.read(chunk, 0, (int) Math.min(chunk.length, len - p));
                if (n <= 0) break;
                for (int i = 0; i + 9 < n; i++) {
                    if (chunk[i] == 'e' && chunk[i + 1] == 'n' && chunk[i + 2] == 'd'
                            && chunk[i + 3] == 's' && chunk[i + 4] == 't' && chunk[i + 5] == 'r'
                            && chunk[i + 6] == 'e' && chunk[i + 7] == 'a' && chunk[i + 8] == 'm') {
                        bo.write(chunk, 0, i);
                        return bo.toByteArray();
                    }
                }
                bo.write(chunk, 0, n);
                p += n;
            }
            return bo.toByteArray();
        }

        private byte[] decodeStream(Map<?, ?> dict, byte[] data) throws IOException {
            Object filter = resolveQuiet(dict.get("Filter"));
            List<Object> filters = new ArrayList<>();
            if (filter instanceof List) filters.addAll((List<?>) filter);
            else if (filter instanceof String) filters.add(filter);
            if (filters.isEmpty()) return data;
            byte[] cur = data;
            for (Object fObj : filters) {
                String f = String.valueOf(fObj);
                if ("FlateDecode".equals(f) || "Fl".equals(f)) {
                    cur = inflate(cur);
                } else {
                    throw new IOException("unsupported filter " + f);
                }
            }
            Object parms = resolveQuiet(dict.get("DecodeParms"));
            if (parms instanceof List) {
                List<?> pl = (List<?>) parms;
                parms = pl.isEmpty() ? null : resolveQuiet(pl.get(0));
            }
            if (parms instanceof Map) {
                cur = applyPredictor((Map<?, ?>) parms, cur);
            }
            return cur;
        }

        private Object resolveQuiet(Object o) {
            try {
                return resolve(o);
            } catch (Throwable t) {
                return o;
            }
        }

        private static byte[] inflate(byte[] in) throws IOException {
            Inflater inf = new Inflater();
            try {
                inf.setInput(in);
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(Math.max(64, in.length * 2));
                byte[] buf = new byte[16384];
                while (!inf.finished()) {
                    int n;
                    try {
                        n = inf.inflate(buf);
                    } catch (java.util.zip.DataFormatException e) {
                        break; // 截断的流：尽量保留已解出的部分
                    }
                    if (n <= 0) {
                        if (inf.needsInput() || inf.needsDictionary()) break;
                    }
                    bo.write(buf, 0, n);
                    if (bo.size() > 64 * 1024 * 1024) break; // 防炸弹
                }
                return bo.toByteArray();
            } finally {
                inf.end();
            }
        }

        private static byte[] applyPredictor(Map<?, ?> parms, byte[] data) {
            int predictor = (int) num(parms.get("Predictor"), 1);
            if (predictor <= 1) return data;
            int columns = (int) num(parms.get("Columns"), 1);
            int colors = (int) num(parms.get("Colors"), 1);
            int bpc = (int) num(parms.get("BitsPerComponent"), 8);
            int bpp = Math.max(1, (colors * bpc + 7) / 8);
            int rowBytes = (columns * colors * bpc + 7) / 8;
            if (rowBytes <= 0 || predictor < 10) return data;
            // PNG 预测器：每行前面 1 字节 filter type（0–4）
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(data.length);
            byte[] prev = new byte[rowBytes];
            int pos = 0;
            while (pos + 1 <= data.length) {
                int type = data[pos++] & 0xFF;
                int n = Math.min(rowBytes, data.length - pos);
                byte[] row = new byte[rowBytes];
                System.arraycopy(data, pos, row, 0, n);
                pos += n;
                for (int i = 0; i < rowBytes; i++) {
                    int raw = row[i] & 0xFF;
                    int left = i >= bpp ? (row[i - bpp] & 0xFF) : 0;
                    int up = prev[i] & 0xFF;
                    int upleft = i >= bpp ? (prev[i - bpp] & 0xFF) : 0;
                    int val;
                    switch (type) {
                        case 0: val = raw; break;
                        case 1: val = raw + left; break;
                        case 2: val = raw + up; break;
                        case 3: val = raw + ((left + up) >> 1); break;
                        case 4: val = raw + paeth(left, up, upleft); break;
                        default: val = raw;
                    }
                    row[i] = (byte) val;
                }
                bo.write(row, 0, n);
                prev = row;
                if (n < rowBytes) break;
            }
            return bo.toByteArray();
        }

        private static int paeth(int a, int b, int c) {
            int p = a + b - c;
            int pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
            if (pa <= pb && pa <= pc) return a;
            if (pb <= pc) return b;
            return c;
        }

        private static double num(Object o, double dflt) {
            if (o instanceof Number) return ((Number) o).doubleValue();
            return dflt;
        }

        // ---------- 对象读取 ----------

        private Object getObject(int num) {
            if (cache.containsKey(num)) return cache.get(num);
            Object v = null;
            try {
                Entry e = xref.get(num);
                if (e != null) {
                    if (e.type == 1) {
                        v = parseIndirect(e.pos, false);
                    } else if (e.type == 2) {
                        Map<Integer, Object> m = objStm(e.stm);
                        if (m != null) v = m.get(num);
                    }
                }
            } catch (Throwable t) {
                v = null;
            }
            if (cache.size() > 60000) cache.clear();
            cache.put(num, v);
            return v;
        }

        private Map<Integer, Object> objStm(int stmNum) throws IOException {
            Map<Integer, Object> cached = objStmCache.get(stmNum);
            if (cached != null) return cached;
            Entry e = xref.get(stmNum);
            if (e == null || e.type != 1) return null;
            Object o = parseIndirect(e.pos, true);
            if (!(o instanceof StreamObj)) return null;
            StreamObj so = (StreamObj) o;
            byte[] raw = decodeStream(so.dict, so.data);
            int n = (int) num(so.dict.get("N"), 0);
            int first = (int) num(so.dict.get("First"), 0);
            if (n <= 0 || first < 0 || first > raw.length) return null;
            // 头部：n 对 (对象号, 相对偏移)
            int[] objNums = new int[n];
            int[] offsets = new int[n];
            int pos = 0;
            for (int i = 0; i < n; i++) {
                pos = skipSpaces(raw, pos);
                int[] r1 = readInt(raw, pos);
                if (r1[0] < 0) break;
                objNums[i] = r1[0];
                pos = skipSpaces(raw, r1[1]);
                int[] r2 = readInt(raw, pos);
                if (r2[0] < 0) break;
                offsets[i] = r2[0];
                pos = r2[1];
            }
            Map<Integer, Object> map = new HashMap<>();
            MemSrc ms = new MemSrc(raw);
            for (int i = 0; i < n; i++) {
                if (objNums[i] == 0) continue;
                ms.seek((long) first + offsets[i]);
                Object v = parseValueMem(ms);
                map.put(objNums[i], v);
            }
            objStmCache.put(stmNum, map);
            return map;
        }

        private static int skipSpaces(byte[] a, int p) {
            while (p < a.length && (isWs(a[p] & 0xFF))) p++;
            return p;
        }

        /** 读一个整数：返回 {值, 新位置}，失败值 -1。 */
        private static int[] readInt(byte[] a, int p) {
            int start = p;
            while (p < a.length && (a[p] & 0xFF) >= '0' && (a[p] & 0xFF) <= '9') p++;
            if (p == start) return new int[]{-1, p};
            try {
                return new int[]{Integer.parseInt(new String(a, start, p - start, java.nio.charset.StandardCharsets.ISO_8859_1)), p};
            } catch (Throwable t) {
                return new int[]{-1, p};
            }
        }

        /** 对象流里的字节数组源（与 Src 同样的解析逻辑，但读内存）。 */
        private final class MemSrc {
            final byte[] a;
            long pos;

            MemSrc(byte[] a) {
                this.a = a;
            }

            void seek(long p) {
                pos = p;
            }

            int peek() {
                if (pos < 0 || pos >= a.length) return -1;
                return a[(int) pos] & 0xFF;
            }

            int next() {
                int c = peek();
                if (c >= 0) pos++;
                return c;
            }
        }

        private Object parseValueMem(MemSrc m) {
            try {
                return parseValueMemInner(m);
            } catch (Throwable t) {
                return null;
            }
        }

        // 把 Src 的解析逻辑复用在 MemSrc 上：用一个临时文件源太绕，这里单独写一份轻量版（只用于对象流里的简单值）
        private Object parseValueMemInner(MemSrc m) {
            if (--parseBudget <= 0) throw new RuntimeException("budget");
            while (true) {
                int c = m.peek();
                if (c < 0) return null;
                if (isWs(c)) {
                    m.next();
                    continue;
                }
                if (c == '%') {
                    while ((c = m.next()) >= 0 && c != '\n' && c != '\r') {
                        // comment
                    }
                    continue;
                }
                break;
            }
            int c = m.peek();
            if (c == '/') {
                m.next();
                return readNameMem(m);
            }
            if (c == '<') {
                m.next();
                if (m.peek() == '<') {
                    m.next();
                    HashMap<String, Object> map = new HashMap<>();
                    int guard = 0;
                    while (guard++ < 100000) {
                        skipMem(m);
                        int p = m.peek();
                        if (p < 0) break;
                        if (p == '>') {
                            m.next();
                            if (m.peek() == '>') m.next();
                            break;
                        }
                        if (p != '/') {
                            parseValueMemInner(m);
                            continue;
                        }
                        m.next();
                        String key = readNameMem(m);
                        Object val = parseValueMemInner(m);
                        map.put(key, val);
                    }
                    return map;
                }
                return hexMem(m);
            }
            if (c == '(') {
                m.next();
                return litMem(m);
            }
            if (c == '[') {
                m.next();
                ArrayList<Object> arr = new ArrayList<>();
                int guard = 0;
                while (guard++ < 200000) {
                    skipMem(m);
                    int p = m.peek();
                    if (p < 0) break;
                    if (p == ']') {
                        m.next();
                        break;
                    }
                    Object v = parseValueMemInner(m);
                    if (v == null && m.peek() < 0) break;
                    arr.add(v);
                }
                return arr;
            }
            String tok = tokenMem(m);
            if (tok.isEmpty()) {
                m.next();
                return null;
            }
            if (tok.equals("true")) return Boolean.TRUE;
            if (tok.equals("false")) return Boolean.FALSE;
            if (tok.equals("null")) return null;
            if (isIntToken(tok)) {
                long save = m.pos;
                skipMem(m);
                String t2 = tokenMem(m);
                if (isIntToken(t2)) {
                    skipMem(m);
                    if (m.peek() == 'R') {
                        m.next();
                        int n = m.peek();
                        if (n < 0 || isWs(n) || isDelim(n)) {
                            return new Ref((int) Long.parseLong(tok), (int) Long.parseLong(t2));
                        }
                    }
                }
                m.seek(save);
                return Long.parseLong(tok);
            }
            if (isNumToken(tok)) {
                try {
                    return Double.parseDouble(tok);
                } catch (Throwable t) {
                    return 0.0;
                }
            }
            return tok;
        }

        private void skipMem(MemSrc m) {
            while (true) {
                int c = m.peek();
                if (c < 0) return;
                if (isWs(c)) m.next();
                else if (c == '%') {
                    while ((c = m.next()) >= 0 && c != '\n' && c != '\r') {
                        // comment
                    }
                } else return;
            }
        }

        private String tokenMem(MemSrc m) {
            skipMem(m);
            StringBuilder sb = new StringBuilder();
            while (true) {
                int c = m.peek();
                if (c < 0 || isWs(c) || isDelim(c)) break;
                sb.append((char) c);
                m.next();
            }
            return sb.toString();
        }

        private String readNameMem(MemSrc m) {
            StringBuilder sb = new StringBuilder();
            while (true) {
                int c = m.peek();
                if (c < 0 || isWs(c) || isDelim(c)) break;
                m.next();
                if (c == '#') {
                    int h1 = hexVal(m.peek());
                    if (h1 >= 0) {
                        m.next();
                        int h2 = hexVal(m.peek());
                        int v = h1;
                        if (h2 >= 0) {
                            m.next();
                            v = h1 * 16 + h2;
                        }
                        sb.append((char) v);
                    } else sb.append('#');
                } else sb.append((char) c);
            }
            return sb.toString();
        }

        private byte[] hexMem(MemSrc m) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            int hi = -1;
            while (true) {
                int c = m.next();
                if (c < 0 || c == '>') break;
                int v = hexVal(c);
                if (v < 0) continue;
                if (hi < 0) hi = v;
                else {
                    bo.write((hi << 4) | v);
                    hi = -1;
                }
            }
            if (hi >= 0) bo.write(hi << 4);
            return bo.toByteArray();
        }

        private byte[] litMem(MemSrc m) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            int depth = 1;
            while (true) {
                int c = m.next();
                if (c < 0) break;
                if (c == '\\') {
                    int e = m.next();
                    if (e < 0) break;
                    switch (e) {
                        case 'n': bo.write('\n'); break;
                        case 'r': bo.write('\r'); break;
                        case 't': bo.write('\t'); break;
                        case 'b': bo.write('\b'); break;
                        case 'f': bo.write('\f'); break;
                        case '(': bo.write('('); break;
                        case ')': bo.write(')'); break;
                        case '\\': bo.write('\\'); break;
                        case '\r': if (m.peek() == '\n') m.next(); break;
                        case '\n': break;
                        default:
                            if (e >= '0' && e <= '7') {
                                int v = e - '0';
                                for (int i = 0; i < 2; i++) {
                                    int nn = m.peek();
                                    if (nn >= '0' && nn <= '7') {
                                        m.next();
                                        v = v * 8 + (nn - '0');
                                    } else break;
                                }
                                bo.write(v & 0xFF);
                            } else bo.write(e);
                    }
                } else if (c == '(') {
                    depth++;
                    bo.write('(');
                } else if (c == ')') {
                    depth--;
                    if (depth == 0) break;
                    bo.write(')');
                } else bo.write(c);
            }
            return bo.toByteArray();
        }

        private Object resolve(Object o) throws IOException {
            int guard = 0;
            while (o instanceof Ref && guard++ < 8) {
                o = getObject(((Ref) o).num);
            }
            return o;
        }

        // ---------- xref / trailer ----------

        private void load() throws IOException {
            long sx = findStartXref();
            if (sx < 0 || sx >= len) throw new IOException("no startxref");
            parseXrefAt(sx, 0);
            if (trailer.get("Root") == null) throw new IOException("no Root");
            buildPages();
        }

        private long findStartXref() throws IOException {
            int window = (int) Math.min(len, 4096);
            byte[] tail = new byte[window];
            raf.seek(len - window);
            raf.readFully(tail);
            String s = new String(tail, java.nio.charset.StandardCharsets.ISO_8859_1);
            int idx = s.lastIndexOf("startxref");
            if (idx < 0) return -1;
            int p = idx + 9;
            while (p < s.length() && isWs(s.charAt(p))) p++;
            int start = p;
            while (p < s.length() && s.charAt(p) >= '0' && s.charAt(p) <= '9') p++;
            if (p == start) return -1;
            try {
                return Long.parseLong(s.substring(start, p));
            } catch (Throwable t) {
                return -1;
            }
        }

        @SuppressWarnings("unchecked")
        private void parseXrefAt(long off, int depth) throws IOException {
            if (depth > 30 || off < 0 || off >= len) return;
            Src s = new Src(off);
            skipWs(s);
            long save = s.pos;
            String kw = readKeyword(s);
            if ("xref".equals(kw)) {
                parseClassicXref(s);
                skipWs(s);
                String tk = readKeyword(s);
                if ("trailer".equals(tk)) {
                    Object td = parseValue(s);
                    if (td instanceof Map) mergeTrailer((Map<String, Object>) td);
                }
                // 混合引用（XRefStm）与上一段 xref
                Object prev = trailer.get("Prev");
                if (prev instanceof Number) parseXrefAt(((Number) prev).longValue(), depth + 1);
                Object xstm = trailer.get("XRefStm");
                if (xstm instanceof Number) parseXrefAt(((Number) xstm).longValue(), depth + 1);
                return;
            }
            // xref 流：n g obj << ... >> stream
            s.seek(save);
            Object o = parseIndirect(off, true);
            if (!(o instanceof StreamObj)) return;
            StreamObj so = (StreamObj) o;
            Object type = resolve(so.dict.get("Type"));
            if (!"XRef".equals(String.valueOf(type))) return;
            byte[] data;
            try {
                data = decodeStream(so.dict, so.data);
            } catch (Throwable t) {
                return;
            }
            int[] w = ints(so.dict.get("W"));
            if (w == null || w.length < 3) return;
            List<Object> index = so.dict.get("Index") instanceof List ? (List<Object>) so.dict.get("Index") : null;
            Object sizeObj = so.dict.get("Size");
            int total = sizeObj instanceof Number ? ((Number) sizeObj).intValue() : 0;
            List<int[]> ranges = new ArrayList<>();
            if (index != null && index.size() >= 2) {
                for (int i = 0; i + 1 < index.size(); i += 2) {
                    ranges.add(new int[]{(int) num(index.get(i), 0), (int) num(index.get(i + 1), 0)});
                }
            } else if (total > 0) {
                ranges.add(new int[]{0, total});
            }
            int rowLen = w[0] + w[1] + w[2];
            if (rowLen <= 0) return;
            int pos = 0;
            for (int[] r : ranges) {
                int first = r[0], count = r[1];
                for (int i = 0; i < count && pos + rowLen <= data.length; i++, pos += rowLen) {
                    int f0 = w[0] > 0 ? readField(data, pos, w[0]) : 1;
                    int f1 = readField(data, pos + w[0], w[1]);
                    int f2 = readField(data, pos + w[0] + w[1], w[2]);
                    int objNum = first + i;
                    if (xref.containsKey(objNum)) continue;
                    Entry e = new Entry();
                    if (f0 == 1) {
                        e.type = 1;
                        e.pos = f1 & 0xFFFFFFFFL;
                        e.gen = f2;
                        xref.put(objNum, e);
                    } else if (f0 == 2) {
                        e.type = 2;
                        e.stm = f1;
                        e.idx = f2;
                        xref.put(objNum, e);
                    }
                }
            }
            mergeTrailer(so.dict);
            Object prev = so.dict.get("Prev");
            if (prev instanceof Number) parseXrefAt(((Number) prev).longValue(), depth + 1);
        }

        private static int readField(byte[] d, int pos, int w) {
            int v = 0;
            for (int i = 0; i < w && pos + i < d.length; i++) {
                v = (v << 8) | (d[pos + i] & 0xFF);
            }
            return v;
        }

        private void parseClassicXref(Src s) throws IOException {
            int guard = 0;
            while (guard++ < 100000) {
                skipWs(s);
                long save = s.pos;
                String t = readToken(s);
                if (t.isEmpty()) break;
                if ("trailer".equals(t)) {
                    s.seek(save);
                    break;
                }
                if (!isIntToken(t)) break;
                String cnt = readToken(s);
                if (!isIntToken(cnt)) break;
                int start = Integer.parseInt(t);
                int count = Integer.parseInt(cnt);
                for (int i = 0; i < count; i++) {
                    String offT = readToken(s);
                    String genT = readToken(s);
                    String typeT = readToken(s);
                    if (!isIntToken(offT) || !isIntToken(genT)) break;
                    if ("n".equals(typeT)) {
                        int num = start + i;
                        if (!xref.containsKey(num)) {
                            Entry e = new Entry();
                            e.type = 1;
                            e.pos = Long.parseLong(offT);
                            e.gen = Integer.parseInt(genT);
                            xref.put(num, e);
                        }
                    }
                }
            }
        }

        private void mergeTrailer(Map<String, Object> td) {
            for (Map.Entry<String, Object> e : td.entrySet()) {
                if (!trailer.containsKey(e.getKey())) trailer.put(e.getKey(), e.getValue());
            }
        }

        private static int[] ints(Object o) {
            if (!(o instanceof List)) return null;
            List<?> l = (List<?>) o;
            int[] out = new int[l.size()];
            for (int i = 0; i < l.size(); i++) out[i] = (int) num(l.get(i), 0);
            return out;
        }

        // ---------- 页面树 ----------

        @SuppressWarnings("unchecked")
        private void buildPages() throws IOException {
            Object root = resolve(trailer.get("Root"));
            if (!(root instanceof Map)) return;
            Object pagesObj = ((Map<String, Object>) root).get("Pages");
            walkPages(pagesObj, null, 0);
            for (int i = 0; i < pages.size(); i++) {
                if (pages.get(i).objNum >= 0) pageIndexByObjNum.put(pages.get(i).objNum, i);
            }
        }

        @SuppressWarnings("unchecked")
        private void walkPages(Object node, float[] inheritedBox, int depth) {
            if (depth > 64 || pages.size() > 200000) return;
            int objNum = -1;
            Object d;
            if (node instanceof Ref) {
                objNum = ((Ref) node).num;
                if (!visitedPageNodes.add(objNum)) return;
                d = getObject(objNum);
            } else {
                d = node;
            }
            if (!(d instanceof Map)) return;
            Map<String, Object> dict = (Map<String, Object>) d;
            float[] own = box(dict.get("MediaBox"));
            float[] crop = box(dict.get("CropBox"));
            float[] box = crop != null ? crop : (own != null ? own : inheritedBox);
            Object kids;
            try {
                kids = resolve(dict.get("Kids"));
            } catch (Throwable t) {
                kids = null;
            }
            String type = String.valueOf(resolveQuiet(dict.get("Type")));
            if (kids instanceof List && !"Page".equals(type)) {
                for (Object k : (List<?>) kids) {
                    walkPages(k, box, depth + 1);
                }
            } else {
                PageNode pn = new PageNode();
                pn.objNum = objNum;
                pn.dict = dict;
                pn.crop = box != null ? box : new float[]{0, 0, 1, 1};
                pages.add(pn);
            }
        }

        private float[] box(Object o) {
            Object r = resolveQuiet(o);
            if (!(r instanceof List)) return null;
            List<?> l = (List<?>) r;
            if (l.size() < 4) return null;
            double x1 = num(resolveQuiet(l.get(0)), 0), y1 = num(resolveQuiet(l.get(1)), 0);
            double x2 = num(resolveQuiet(l.get(2)), 0), y2 = num(resolveQuiet(l.get(3)), 0);
            float llx = (float) Math.min(x1, x2), lly = (float) Math.min(y1, y2);
            float urx = (float) Math.max(x1, x2), ury = (float) Math.max(y1, y2);
            if (urx - llx < 0.01f || ury - lly < 0.01f) return null;
            return new float[]{llx, lly, urx, ury};
        }

        // ---------- 链接注释 ----------

        @SuppressWarnings("unchecked")
        List<PdfLink> linksOfPage(int pageIndex) {
            if (pageIndex < 0 || pageIndex >= pages.size()) return null;
            PageNode pn = pages.get(pageIndex);
            Object annotsObj;
            try {
                annotsObj = resolve(pn.dict.get("Annots"));
            } catch (Throwable t) {
                return null;
            }
            if (!(annotsObj instanceof List)) return null;
            List<PdfLink> out = new ArrayList<>();
            float llx = pn.crop[0], ury = pn.crop[3];
            for (Object item : (List<?>) annotsObj) {
                try {
                    Object ao = resolve(item);
                    if (!(ao instanceof Map)) continue;
                    Map<String, Object> ad = (Map<String, Object>) ao;
                    String subtype = String.valueOf(resolveQuiet(ad.get("Subtype")));
                    if (!"Link".equals(subtype)) continue;
                    float[] r = box(ad.get("Rect"));
                    if (r == null) continue;
                    // PDF 坐标（左下原点）→ 页面左上原点
                    float l = r[0] - llx;
                    float rr = r[2] - llx;
                    float top = ury - r[3];
                    float bot = ury - r[1];
                    String uri = null;
                    int target = -1;
                    Object aObj = resolveQuiet(ad.get("A"));
                    if (aObj instanceof Map) {
                        Map<String, Object> act = (Map<String, Object>) aObj;
                        String s = String.valueOf(resolveQuiet(act.get("S")));
                        if ("URI".equals(s)) {
                            uri = decodePdfString(resolveQuiet(act.get("URI")));
                        } else if ("GoTo".equals(s)) {
                            target = resolveDest(act.get("D"), 0);
                        }
                    } else {
                        Object dest = ad.get("Dest");
                        if (dest != null) target = resolveDest(dest, 0);
                    }
                    if ((uri == null || uri.isEmpty()) && target < 0) continue;
                    out.add(new PdfLink(l, top, rr, bot, uri, target));
                } catch (Throwable ignored) {
                    // 单个注释坏掉不影响其它
                }
            }
            return out.isEmpty() ? null : out;
        }

        private int resolveDest(Object dest, int depth) throws IOException {
            if (dest == null || depth > 4) return -1;
            Object d = dest;
            int guard = 0;
            while (d instanceof Ref && guard++ < 4) {
                Ref ref = (Ref) d;
                // 先看它是不是直接指向页面对象
                Integer idx = pageIndexByObjNum.get(ref.num);
                if (idx != null) return idx;
                d = getObject(ref.num);
            }
            if (d instanceof List) {
                List<?> l = (List<?>) d;
                if (l.isEmpty()) return -1;
                Object first = l.get(0);
                if (first instanceof Ref) {
                    Integer idx = pageIndexByObjNum.get(((Ref) first).num);
                    if (idx != null) return idx;
                    Object r = resolve(first);
                    if (r instanceof Map && "Page".equals(String.valueOf(((Map<?, ?>) r).get("Type")))) {
                        // 内联页面引用：找不到对象号映射时放弃
                        return -1;
                    }
                    return -1;
                }
                if (first instanceof Number) {
                    int v = ((Number) first).intValue();
                    if (v >= 0 && v < pages.size()) return v;
                    return -1;
                }
                if (first instanceof String) return namedDest((String) first, depth + 1);
                if (first instanceof byte[]) return namedDest(decodePdfString(first), depth + 1);
                return -1;
            }
            if (d instanceof String) return namedDest((String) d, depth + 1);
            if (d instanceof byte[]) return namedDest(decodePdfString(d), depth + 1);
            if (d instanceof Map) {
                Object inner = ((Map<?, ?>) d).get("D");
                if (inner != null) return resolveDest(inner, depth + 1);
            }
            return -1;
        }

        private int namedDest(String name, int depth) {
            if (name == null || name.isEmpty()) return -1;
            if (namedDests == null) namedDests = loadNamedDests();
            Object val = namedDests.get(name);
            if (val == null) return -1;
            try {
                return resolveDest(val, depth + 1);
            } catch (Throwable t) {
                return -1;
            }
        }

        @SuppressWarnings("unchecked")
        private Map<String, Object> loadNamedDests() {
            Map<String, Object> out = new HashMap<>();
            try {
                Object root = resolve(trailer.get("Root"));
                if (!(root instanceof Map)) return out;
                Map<String, Object> cat = (Map<String, Object>) root;
                Object dests = resolveQuiet(cat.get("Dests"));
                if (dests instanceof Map) {
                    for (Map.Entry<String, Object> e : ((Map<String, Object>) dests).entrySet()) {
                        out.put(e.getKey(), e.getValue());
                    }
                }
                Object names = resolveQuiet(cat.get("Names"));
                if (names instanceof Map) {
                    walkNameTree(((Map<String, Object>) names).get("Dests"), out, 0, new HashSet<Integer>());
                }
            } catch (Throwable ignored) {
            }
            return out;
        }

        @SuppressWarnings("unchecked")
        private void walkNameTree(Object node, Map<String, Object> out, int depth, Set<Integer> seen) {
            if (node == null || depth > 32) return;
            Object d = resolveQuiet(node);
            if (!(d instanceof Map)) return;
            Map<String, Object> dict = (Map<String, Object>) d;
            Object names = resolveQuiet(dict.get("Names"));
            if (names instanceof List) {
                List<?> l = (List<?>) names;
                for (int i = 0; i + 1 < l.size(); i += 2) {
                    String key = decodePdfString(resolveQuiet(l.get(i)));
                    if (key != null) out.put(key, l.get(i + 1));
                }
            }
            Object kids = resolveQuiet(dict.get("Kids"));
            if (kids instanceof List) {
                for (Object k : (List<?>) kids) {
                    if (k instanceof Ref) {
                        if (!seen.add(((Ref) k).num)) continue;
                    }
                    walkNameTree(k, out, depth + 1, seen);
                }
            }
        }

        private static String decodePdfString(Object o) {
            if (o == null) return null;
            if (o instanceof byte[]) return decodePdfBytes((byte[]) o);
            if (o instanceof String) return (String) o;
            return String.valueOf(o);
        }

        private static String decodePdfBytes(byte[] b) {
            if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
                return new String(b, 2, b.length - 2, java.nio.charset.StandardCharsets.UTF_16BE).trim();
            }
            if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
                return new String(b, 3, b.length - 3, java.nio.charset.StandardCharsets.UTF_8).trim();
            }
            // PDFDocEncoding 与 Latin-1 对 ASCII 一致；非 ASCII 尽力而为
            return new String(b, java.nio.charset.StandardCharsets.ISO_8859_1).trim();
        }
    }
}
