package com.freereader.android.core.util;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;

/**
 * 压缩包识别与解压（纯 Java，JVM 可断言）。
 * ZIP 读中央目录（不解压全部条目也能列出文件名/大小，防 zip 炸弹）；只解出选中的条目，
 * 支持 stored(0) / deflate(8)，校验 CRC 与大小；非 UTF-8 文件名回退 GB18030（Windows 中文 zip）。
 * GZIP 单文件解出（优先用头里的 FNAME 当文件名）。RAR / 7Z 只识别并明确告知不支持解压。
 */
public final class Archives {

    public static final int KIND_NONE = 0;
    public static final int KIND_ZIP = 1;
    public static final int KIND_GZIP = 2;
    public static final int KIND_RAR = 3;
    public static final int KIND_7Z = 4;

    /** 压缩包内可作为书籍导入的条目下限（太小的多半是 readme 之类）。 */
    public static final long MIN_BOOK_BYTES = 256;
    /** 中央目录条目上限（防畸形包/超大目录拖垮界面）。 */
    public static final int MAX_ENTRIES = 4096;

    private Archives() {
    }

    /** 按魔数判断压缩包类型（扩展名可能是 .bin / .txt，不能信）。 */
    public static int detect(byte[] d) {
        if (d == null || d.length < 4) return KIND_NONE;
        if (d[0] == 'P' && d[1] == 'K'
                && ((d[2] == 3 && d[3] == 4) || (d[2] == 5 && d[3] == 6) || (d[2] == 7 && d[3] == 8))) {
            return KIND_ZIP;
        }
        if ((d[0] & 0xFF) == 0x1F && (d[1] & 0xFF) == 0x8B) return KIND_GZIP;
        if (d.length >= 6 && d[0] == 'R' && d[1] == 'a' && d[2] == 'r' && d[3] == '!'
                && d[4] == 0x1A && d[5] == 0x07) {
            return KIND_RAR;
        }
        if (d.length >= 6 && d[0] == '7' && d[1] == 'z'
                && (d[2] & 0xFF) == 0xBC && (d[3] & 0xFF) == 0xAF
                && (d[4] & 0xFF) == 0x27 && (d[5] & 0xFF) == 0x1C) {
            return KIND_7Z;
        }
        return KIND_NONE;
    }

    public static String kindLabel(int kind) {
        switch (kind) {
            case KIND_ZIP: return "ZIP";
            case KIND_GZIP: return "GZIP";
            case KIND_RAR: return "RAR";
            case KIND_7Z: return "7Z";
            default: return "";
        }
    }

    public static boolean isUnsupportedArchive(int kind) {
        return kind == KIND_RAR || kind == KIND_7Z;
    }

    // ---------- ZIP 中央目录 ----------

    public static final class Entry {
        public String name = "";
        public long size;               // 解压后大小
        public long compressedSize;
        public long crc;
        public int flags;
        public int method;
        public long localHeaderOffset;
        public boolean directory;

        public boolean encrypted() {
            return (flags & 1) != 0;
        }
    }

    public static final class ZipList {
        public boolean ok;
        public String error = "";   // NOT_ZIP / CORRUPT / TOO_MANY_ENTRIES
        public String detail = "";
        public final List<Entry> entries = new ArrayList<>();
    }

    /** 读 ZIP 中央目录：只解析文件名、大小、压缩方式，不解压数据。 */
    public static ZipList listZip(byte[] data) {
        ZipList r = new ZipList();
        if (detect(data) != KIND_ZIP) {
            r.error = "NOT_ZIP";
            r.detail = "不是 ZIP 文件";
            return r;
        }
        int eocd = -1;
        int min = Math.max(0, data.length - 22 - 65535);
        for (int i = data.length - 22; i >= min; i--) {
            if (le32(data, i) == 0x06054b50L) {
                int commentLen = le16(data, i + 20);
                if (i + 22 + commentLen <= data.length) {
                    eocd = i;
                    break;
                }
            }
        }
        if (eocd < 0) {
            r.error = "CORRUPT";
            r.detail = "找不到 ZIP 目录（文件可能损坏或不完整）";
            return r;
        }
        long count = le16(data, eocd + 10);
        long cdSize = le32(data, eocd + 12);
        long cdOff = le32(data, eocd + 16);
        if (count == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOff == 0xFFFFFFFFL) {
            int loc = eocd - 20;
            if (loc >= 0 && le32(data, loc) == 0x07064b50L) {
                long off = le64(data, loc + 8);
                if (off >= 0 && off + 56 <= data.length && le32(data, (int) off) == 0x06064b50L) {
                    long c64 = le64(data, (int) off + 32);
                    long s64 = le64(data, (int) off + 40);
                    long o64 = le64(data, (int) off + 48);
                    if (c64 >= 0) count = c64;
                    if (s64 >= 0) cdSize = s64;
                    if (o64 >= 0) cdOff = o64;
                }
            }
        }
        if (count < 0 || count > MAX_ENTRIES) {
            r.error = "TOO_MANY_ENTRIES";
            r.detail = "压缩包内条目太多（" + count + "）";
            return r;
        }
        if (cdOff < 0 || cdSize < 0 || cdOff + cdSize > data.length) {
            r.error = "CORRUPT";
            r.detail = "ZIP 目录位置不合法（文件可能损坏）";
            return r;
        }
        long p = cdOff;
        long cdEnd = cdOff + cdSize;
        for (long n = 0; n < count; n++) {
            if (p + 46 > cdEnd || p + 46 > data.length || le32(data, (int) p) != 0x02014b50L) {
                r.error = "CORRUPT";
                r.detail = "ZIP 目录条目损坏（第 " + (n + 1) + " 个）";
                r.entries.clear();
                return r;
            }
            int pos = (int) p;
            int flags = le16(data, pos + 8);
            int method = le16(data, pos + 10);
            long crc = le32(data, pos + 16);
            long csize = le32(data, pos + 20);
            long usize = le32(data, pos + 24);
            int nameLen = le16(data, pos + 28);
            int extraLen = le16(data, pos + 30);
            int commentLen = le16(data, pos + 32);
            long lho = le32(data, pos + 42);
            int nameStart = pos + 46;
            int extraStart = nameStart + nameLen;
            long next = (long) extraStart + extraLen + commentLen;
            if (next > data.length) {
                r.error = "CORRUPT";
                r.detail = "ZIP 目录条目越界";
                r.entries.clear();
                return r;
            }
            if (usize == 0xFFFFFFFFL || csize == 0xFFFFFFFFL || lho == 0xFFFFFFFFL) {
                int ep = extraStart;
                int ee = extraStart + extraLen;
                while (ep + 4 <= ee && ee <= data.length) {
                    int id = le16(data, ep);
                    int sz = le16(data, ep + 2);
                    int val = ep + 4;
                    if (val + sz > ee) break;
                    if (id == 1) {
                        int q = val;
                        if (usize == 0xFFFFFFFFL && q + 8 <= val + sz) {
                            usize = le64(data, q);
                            q += 8;
                        }
                        if (csize == 0xFFFFFFFFL && q + 8 <= val + sz) {
                            csize = le64(data, q);
                            q += 8;
                        }
                        if (lho == 0xFFFFFFFFL && q + 8 <= val + sz) {
                            lho = le64(data, q);
                        }
                        break;
                    }
                    ep = val + sz;
                }
            }
            String name = decodeName(data, nameStart, nameLen, (flags & 0x800) != 0);
            Entry e = new Entry();
            e.name = cleanEntryName(name);
            e.size = usize;
            e.compressedSize = csize;
            e.crc = crc;
            e.flags = flags;
            e.method = method;
            e.localHeaderOffset = lho;
            e.directory = e.name.endsWith("/") || (usize == 0 && e.name.endsWith("\\"));
            if (e.directory && !e.name.endsWith("/")) e.name = e.name + "/";
            r.entries.add(e);
            p = next;
        }
        r.ok = true;
        return r;
    }

    // ---------- 提取 ----------

    public static final class Extract {
        public boolean ok;
        public String error = "";   // NOT_ZIP / NOT_GZIP / NOT_FOUND / ENCRYPTED / UNSUPPORTED_METHOD / CORRUPT / TOO_LARGE
        public String detail = "";
        public String name = "";    // 条目名（GZIP 为去掉目录/后缀后的文件名）
        public byte[] data;
    }

    /** 解出 ZIP 里的一个条目（只 inflate 这一条；maxBytes 上限防 zip 炸弹）。 */
    public static Extract extractZipEntry(byte[] zip, Entry e, long maxBytes) {
        Extract r = new Extract();
        if (e == null) {
            r.error = "NOT_FOUND";
            r.detail = "没有选中压缩包内的条目";
            return r;
        }
        r.name = entryBase(e.name);
        if (e.encrypted()) {
            r.error = "ENCRYPTED";
            r.detail = "压缩包有密码保护";
            return r;
        }
        if (e.directory) {
            r.error = "NOT_FOUND";
            r.detail = "选中的是文件夹";
            return r;
        }
        if (e.size > maxBytes) {
            r.error = "TOO_LARGE";
            r.detail = "解压后太大（" + e.size + " 字节）";
            return r;
        }
        long off = e.localHeaderOffset;
        if (off < 0 || off + 30 > zip.length || le32(zip, (int) off) != 0x04034b50L) {
            r.error = "CORRUPT";
            r.detail = "本地文件头损坏";
            return r;
        }
        int nameLen = le16(zip, (int) off + 26);
        int extraLen = le16(zip, (int) off + 28);
        long dataOff = off + 30 + nameLen + extraLen;
        long comp = e.compressedSize;
        if (dataOff < 0 || comp < 0 || dataOff + comp > zip.length) {
            r.error = "CORRUPT";
            r.detail = "压缩数据越界";
            return r;
        }
        if (e.method == 0) {
            if (comp > maxBytes) {
                r.error = "TOO_LARGE";
                r.detail = "解压后太大（" + comp + " 字节）";
                return r;
            }
            byte[] out = new byte[(int) comp];
            System.arraycopy(zip, (int) dataOff, out, 0, (int) comp);
            if (!crcOk(out, e.crc)) {
                r.error = "CORRUPT";
                r.detail = "CRC 校验失败";
                return r;
            }
            r.data = out;
            r.ok = true;
            return r;
        }
        if (e.method == 8) {
            Inflater inf = new Inflater(true);
            try {
                inf.setInput(zip, (int) dataOff, (int) comp);
                ByteArrayOutputStream bo = new ByteArrayOutputStream(
                        (int) Math.min(Math.max(e.size, 1024), 1 << 20));
                byte[] buf = new byte[1 << 16];
                long total = 0;
                while (true) {
                    int n;
                    try {
                        n = inf.inflate(buf);
                    } catch (java.util.zip.DataFormatException ex) {
                        r.error = "CORRUPT";
                        r.detail = "压缩数据损坏（" + ex.getMessage() + "）";
                        return r;
                    }
                    if (n > 0) {
                        total += n;
                        if (total > maxBytes) {
                            r.error = "TOO_LARGE";
                            r.detail = "解压后太大（超过 " + maxBytes + " 字节）";
                            return r;
                        }
                        bo.write(buf, 0, n);
                        continue;
                    }
                    if (inf.finished()) break;
                    if (inf.needsDictionary()) {
                        r.error = "UNSUPPORTED_METHOD";
                        r.detail = "压缩数据需要字典（不支持）";
                        return r;
                    }
                    if (inf.needsInput()) {
                        r.error = "CORRUPT";
                        r.detail = "压缩数据不完整";
                        return r;
                    }
                    break;
                }
                byte[] out = bo.toByteArray();
                if (e.size > 0 && out.length != e.size) {
                    r.error = "CORRUPT";
                    r.detail = "解压大小不符（" + out.length + " ≠ " + e.size + "）";
                    return r;
                }
                if (!crcOk(out, e.crc)) {
                    r.error = "CORRUPT";
                    r.detail = "CRC 校验失败";
                    return r;
                }
                r.data = out;
                r.ok = true;
                return r;
            } finally {
                inf.end();
            }
        }
        r.error = "UNSUPPORTED_METHOD";
        r.detail = "压缩方式 " + e.method + " 暂不支持";
        return r;
    }

    /** GZIP 单文件解压；文件名优先取头里的 FNAME，否则 archiveName 去掉 .gz。 */
    public static Extract extractGzip(byte[] gz, String archiveName, long maxBytes) {
        Extract r = new Extract();
        if (detect(gz) != KIND_GZIP) {
            r.error = "NOT_GZIP";
            r.detail = "不是 GZIP 文件";
            return r;
        }
        r.name = gzipName(gz, archiveName);
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(1 << 16);
            byte[] buf = new byte[1 << 16];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > maxBytes) {
                    r.error = "TOO_LARGE";
                    r.detail = "解压后太大（超过 " + maxBytes + " 字节）";
                    return r;
                }
                bo.write(buf, 0, n);
            }
            r.data = bo.toByteArray();
            r.ok = true;
            return r;
        } catch (IOException ex) {
            r.error = "CORRUPT";
            r.detail = "GZIP 解压失败（" + ex.getMessage() + "）";
            return r;
        }
    }

    /** GZIP 头里的原始文件名（FNAME）；没有就 archiveName 去掉 .gz 再取文件名部分。 */
    static String gzipName(byte[] gz, String archiveName) {
        String fallback = archiveName == null ? "" : archiveName.trim();
        if (fallback.toLowerCase(Locale.ROOT).endsWith(".gz")) {
            fallback = fallback.substring(0, fallback.length() - 3);
        }
        int slash = Math.max(fallback.lastIndexOf('/'), fallback.lastIndexOf('\\'));
        if (slash >= 0) fallback = fallback.substring(slash + 1);
        fallback = fallback.replaceAll("[\\x00-\\x1f\\x7f]", "").trim();
        try {
            if (gz != null && gz.length >= 10 && (gz[0] & 0xFF) == 0x1F && (gz[1] & 0xFF) == 0x8B) {
                int flags = gz[3] & 0xFF;
                int p = 10;
                if ((flags & 4) != 0 && p + 2 <= gz.length) {
                    int xlen = (gz[p] & 0xFF) | ((gz[p + 1] & 0xFF) << 8);
                    p += 2 + xlen;
                }
                if ((flags & 8) != 0 && p < gz.length) {
                    int start = p;
                    while (p < gz.length && gz[p] != 0) p++;
                    if (p > start) {
                        String n = decodeName(gz, start, p - start, false);
                        n = cleanEntryName(n);
                        int sl = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
                        if (sl >= 0) n = n.substring(sl + 1);
                        n = n.replaceAll("[\\x00-\\x1f\\x7f]", "").trim();
                        if (!n.isEmpty() && !n.startsWith(".")) return n;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    // ---------- 候选条目 ----------

    /**
     * 压缩包里可作为书导入的条目：后缀在 supportedExt 里（不区分大小写），跳过目录、隐藏文件、
     * __MACOSX、系统垃圾文件、加密条目和小于 MIN_BOOK_BYTES 的文件；按大小降序（最大的最像正文）。
     */
    public static List<Entry> bookCandidates(List<Entry> entries, String[] supportedExt) {
        List<Entry> out = new ArrayList<>();
        if (entries == null) return out;
        for (Entry e : entries) {
            if (e == null || e.directory || e.encrypted()) continue;
            String name = e.name == null ? "" : e.name.replace('\\', '/');
            while (name.startsWith("./")) name = name.substring(2);
            while (name.startsWith("/")) name = name.substring(1);
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.startsWith("__macosx/") || lower.contains("/__macosx/")) continue;
            String base = name.substring(name.lastIndexOf('/') + 1);
            if (base.isEmpty() || base.startsWith(".")) continue;
            if (base.equalsIgnoreCase("thumbs.db") || base.equalsIgnoreCase("desktop.ini")) continue;
            String ext = extOf(base);
            if (ext.isEmpty() || !containsExt(supportedExt, ext)) continue;
            if (e.size < MIN_BOOK_BYTES) continue;
            out.add(e);
        }
        Collections.sort(out, (a, b) -> {
            int c = Long.compare(b.size, a.size);
            return c != 0 ? c : a.name.compareToIgnoreCase(b.name);
        });
        return out;
    }

    public static boolean hasEncrypted(List<Entry> entries) {
        if (entries == null) return false;
        for (Entry e : entries) if (e != null && e.encrypted()) return true;
        return false;
    }

    /** 条目基名（去掉目录部分与控制字符），用于书名/文件名。 */
    public static String entryBase(String entryName) {
        String n = entryName == null ? "" : entryName.replace('\\', '/');
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        n = n.replaceAll("[\\x00-\\x1f\\x7f]", "").trim();
        return n;
    }

    /** 压缩包内容摘要（给「里面没有 TXT」的提示用）：最多 max 个基名 + 总数。 */
    public static String describeNames(List<Entry> entries, int max) {
        if (entries == null || entries.isEmpty()) return "空压缩包";
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Entry e : entries) {
            if (e == null) continue;
            if (n >= max) break;
            if (n > 0) sb.append("、");
            sb.append(e.directory ? e.name : entryBase(e.name));
            n++;
        }
        int total = 0;
        for (Entry e : entries) if (e != null) total++;
        if (total > n) sb.append(" 等 ").append(total).append(" 个");
        return sb.toString();
    }

    // ---------- 小工具 ----------

    private static boolean containsExt(String[] exts, String ext) {
        if (exts == null) return false;
        for (String s : exts) if (s != null && s.equals(ext)) return true;
        return false;
    }

    static String extOf(String base) {
        int dot = base.lastIndexOf('.');
        if (dot < 0 || dot == base.length() - 1) return "";
        return base.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static String cleanEntryName(String s) {
        if (s == null) return "";
        String t = s.replace('\\', '/');
        while (t.startsWith("/")) t = t.substring(1);
        StringBuilder sb = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < 0x20 || c == 0x7f) continue;
            sb.append(c);
        }
        return sb.toString();
    }

    static String decodeName(byte[] d, int off, int len, boolean utf8Flag) {
        if (utf8Flag) return new String(d, off, len, StandardCharsets.UTF_8);
        try {
            CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return dec.decode(ByteBuffer.wrap(d, off, len)).toString();
        } catch (CharacterCodingException ex) {
            try {
                return new String(d, off, len, Charset.forName("GB18030"));
            } catch (Throwable t) {
                return new String(d, off, len, StandardCharsets.ISO_8859_1);
            }
        }
    }

    static boolean crcOk(byte[] data, long expectedCrc) {
        if (expectedCrc == 0) return true; // 部分工具不填 CRC（或条目为空），不因缺字段拒绝
        CRC32 c = new CRC32();
        c.update(data, 0, data.length);
        return c.getValue() == (expectedCrc & 0xFFFFFFFFL);
    }

    static int le16(byte[] d, int p) {
        return (d[p] & 0xFF) | ((d[p + 1] & 0xFF) << 8);
    }

    static long le32(byte[] d, int p) {
        return (d[p] & 0xFFL) | ((d[p + 1] & 0xFFL) << 8) | ((d[p + 2] & 0xFFL) << 16)
                | ((d[p + 3] & 0xFFL) << 24);
    }

    static long le64(byte[] d, int p) {
        long v = le32(d, p) | (le32(d, p + 4) << 32);
        return v;
    }
}
