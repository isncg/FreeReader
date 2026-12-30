package com.freereader.android.core.tests;

import com.freereader.android.core.util.Archives;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

/** 压缩包识别与解压（Archives）断言：ZIP 中央目录 / 提取 / CRC / 候选筛选 / GZIP。 */
public final class TestArchive {

    private TestArchive() {
    }

    public static void run() {
        try {
            detectKinds();
            zipListingAndExtract();
            zipStored();
            zipGbkNames();
            candidates();
            encryptedEntries();
            errorsAndLimits();
            zipCommentAndEmpty();
            gzipExtract();
            describeAndBase();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---------- helpers ----------

    private static byte[] text(int chars, String c) {
        StringBuilder sb = new StringBuilder(chars * c.length());
        while (sb.length() < chars * c.length()) sb.append(c);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static long crc(byte[] b) {
        CRC32 c = new CRC32();
        c.update(b, 0, b.length);
        return c.getValue();
    }

    private static byte[] zip(Charset cs, boolean deflate, String[] names, byte[][] contents, String comment)
            throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream zo = new ZipOutputStream(bo, cs)) {
            if (comment != null) zo.setComment(comment);
            for (int i = 0; i < names.length; i++) {
                ZipEntry ze = new ZipEntry(names[i]);
                if (!deflate && !names[i].endsWith("/")) {
                    ze.setMethod(ZipEntry.STORED);
                    ze.setSize(contents[i].length);
                    ze.setCompressedSize(contents[i].length);
                    ze.setCrc(crc(contents[i]));
                }
                zo.putNextEntry(ze);
                if (contents[i] != null) zo.write(contents[i]);
                zo.closeEntry();
            }
        }
        return bo.toByteArray();
    }

    private static int le32(byte[] d, int p) {
        return (d[p] & 0xFF) | ((d[p + 1] & 0xFF) << 8) | ((d[p + 2] & 0xFF) << 16) | ((d[p + 3] & 0xFF) << 24);
    }

    private static int le16(byte[] d, int p) {
        return (d[p] & 0xFF) | ((d[p + 1] & 0xFF) << 8);
    }

    private static int eocd(byte[] z) {
        for (int i = z.length - 22; i >= 0; i--) {
            if (le32(z, i) == 0x06054b50) return i;
        }
        return -1;
    }

    /** 找中央目录里 name 对应条目的起始偏移（测试里用来补丁 flags/method）。 */
    private static int centralOf(byte[] z, String name) {
        int e = eocd(z);
        int off = le32(z, e + 16);
        int count = le16(z, e + 10);
        for (int n = 0; n < count; n++) {
            int nameLen = le16(z, off + 28);
            int extraLen = le16(z, off + 30);
            int commentLen = le16(z, off + 32);
            if (off + 46 + nameLen <= z.length) {
                String nm = new String(z, off + 46, nameLen, StandardCharsets.UTF_8);
                if (nm.equals(name)) return off;
            }
            off = off + 46 + nameLen + extraLen + commentLen;
        }
        return -1;
    }

    // ---------- tests ----------

    private static void detectKinds() {
        eq(Archives.detect(new byte[]{'P', 'K', 3, 4, 0}), Archives.KIND_ZIP, "detect zip");
        eq(Archives.detect(new byte[]{'P', 'K', 5, 6}), Archives.KIND_ZIP, "detect empty zip");
        eq(Archives.detect(new byte[]{0x1F, (byte) 0x8B, 8, 0}), Archives.KIND_GZIP, "detect gzip");
        eq(Archives.detect(new byte[]{'R', 'a', 'r', '!', 0x1A, 0x07, 0}), Archives.KIND_RAR, "detect rar");
        eq(Archives.detect(new byte[]{'7', 'z', (byte) 0xBC, (byte) 0xAF, 0x27, 0x1C}), Archives.KIND_7Z, "detect 7z");
        eq(Archives.detect("第一章 三体\n刘慈欣".getBytes(StandardCharsets.UTF_8)), Archives.KIND_NONE, "detect txt");
        eq(Archives.detect(new byte[0]), Archives.KIND_NONE, "detect empty");
        eq(Archives.detect(null), Archives.KIND_NONE, "detect null");
        check(Archives.isUnsupportedArchive(Archives.KIND_RAR), "rar unsupported");
        check(Archives.isUnsupportedArchive(Archives.KIND_7Z), "7z unsupported");
        check(!Archives.isUnsupportedArchive(Archives.KIND_ZIP), "zip supported");
        eq(Archives.kindLabel(Archives.KIND_ZIP), "ZIP", "kind label zip");
        eq(Archives.kindLabel(Archives.KIND_7Z), "7Z", "kind label 7z");
    }

    private static void zipListingAndExtract() throws Exception {
        byte[] a = text(200, "凡人修仙传");
        byte[] b = text(80, "短文本");
        byte[] cover = "not an image".getBytes(StandardCharsets.UTF_8);
        byte[] z = zip(StandardCharsets.UTF_8, true,
                new String[]{"目录/", "目录/凡人修仙传.txt", "短文本.txt", "封面.jpg"},
                new byte[][]{null, a, b, cover}, null);
        Archives.ZipList zl = Archives.listZip(z);
        check(zl.ok, "zip list ok: " + zl.detail);
        eq(zl.entries.size(), 4, "zip entries");
        check(zl.entries.get(0).directory, "dir entry marked");
        eq(zl.entries.get(0).name, "目录/", "dir entry name");
        eq(zl.entries.get(1).name, "目录/凡人修仙传.txt", "utf8 name");
        eq(zl.entries.get(1).size, a.length, "entry size from central dir");
        eq(zl.entries.get(1).method, 8, "deflate method");
        check(!zl.entries.get(1).directory, "file not dir");
        check(!zl.entries.get(1).encrypted(), "not encrypted");

        Archives.Extract ex = Archives.extractZipEntry(z, zl.entries.get(1), 1 << 20);
        check(ex.ok, "extract deflate ok: " + ex.detail);
        check(java.util.Arrays.equals(ex.data, a), "extract deflate content equal");
        eq(ex.name, "凡人修仙传.txt", "extract entry base name");

        Archives.Extract ex2 = Archives.extractZipEntry(z, zl.entries.get(2), 1 << 20);
        check(ex2.ok, "extract second entry ok");
        check(java.util.Arrays.equals(ex2.data, b), "second entry content");
        eq(ex2.data.length, b.length, "second entry size");
    }

    private static void zipStored() throws Exception {
        byte[] a = text(100, "存储模式文本");
        byte[] z = zip(StandardCharsets.UTF_8, false, new String[]{"a.txt"}, new byte[][]{a}, null);
        Archives.ZipList zl = Archives.listZip(z);
        check(zl.ok, "stored list ok");
        eq(zl.entries.get(0).method, 0, "stored method");
        Archives.Extract ex = Archives.extractZipEntry(z, zl.entries.get(0), 1 << 20);
        check(ex.ok, "stored extract ok: " + ex.detail);
        check(java.util.Arrays.equals(ex.data, a), "stored content");
    }

    private static void zipGbkNames() throws Exception {
        byte[] body = text(60, "中文内容");
        byte[] z = zip(Charset.forName("GBK"), true,
                new String[]{"凡人修仙传.txt", "子目录/第二章.txt"},
                new byte[][]{body, body}, null);
        Archives.ZipList zl = Archives.listZip(z);
        check(zl.ok, "gbk zip list ok: " + zl.detail);
        eq(zl.entries.size(), 2, "gbk entry count");
        eq(zl.entries.get(0).name, "凡人修仙传.txt", "gbk name decoded");
        eq(zl.entries.get(1).name, "子目录/第二章.txt", "gbk nested name decoded");
        Archives.Extract ex = Archives.extractZipEntry(z, zl.entries.get(0), 1 << 20);
        check(ex.ok && java.util.Arrays.equals(ex.data, body), "gbk zip content ok");
    }

    private static void candidates() throws Exception {
        byte[] big = text(2000, "长");
        byte[] mid = text(1500, "中");
        byte[] small = text(300, "小");
        byte[] tiny = text(20, "短");
        byte[] jpg = text(400, "j");
        byte[] z = zip(StandardCharsets.UTF_8, true, new String[]{
                "__MACOSX/._book.txt", "readme.txt", "book.txt", "BIG.TXT", ".hidden.txt",
                "cover.jpg", "sub/小.txt", "Thumbs.db", "empty.txt"
        }, new byte[][]{
                small, tiny, mid, big, small, jpg, small, small, new byte[0]
        }, null);
        Archives.ZipList zl = Archives.listZip(z);
        check(zl.ok, "candidates list ok");
        List<Archives.Entry> c = Archives.bookCandidates(zl.entries, new String[]{"txt"});
        eq(c.size(), 3, "candidate count");
        eq(c.get(0).name, "BIG.TXT", "largest first (case-insensitive ext)");
        eq(c.get(1).name, "book.txt", "second by size");
        eq(c.get(2).name, "sub/小.txt", "nested kept");
        eq(Archives.bookCandidates(zl.entries, new String[]{"epub"}).size(), 0, "no epub candidates");
        eq(Archives.bookCandidates(zl.entries, new String[0]).size(), 0, "no supported ext → none");
        eq(Archives.bookCandidates(null, new String[]{"txt"}).size(), 0, "null entries");
        eq(Archives.entryBase("a/b/c.txt"), "c.txt", "entryBase slash");
        eq(Archives.entryBase("a\\b\\c.txt"), "c.txt", "entryBase backslash");
        eq(Archives.entryBase("书名.txt"), "书名.txt", "entryBase plain");
    }

    private static void encryptedEntries() throws Exception {
        byte[] a = text(100, "加密测试");
        byte[] z = zip(StandardCharsets.UTF_8, true, new String[]{"secret.txt", "plain.txt", "sizes.txt"},
                new byte[][]{a, a, a}, null);
        int c = centralOf(z, "secret.txt");
        check(c > 0, "found central header");
        z[c + 8] |= 1; // flags 加密位
        Archives.ZipList zl = Archives.listZip(z);
        check(zl.ok, "encrypted list ok");
        Archives.Entry sec = null, plain = null;
        for (Archives.Entry e : zl.entries) {
            if (e.name.equals("secret.txt")) sec = e;
            if (e.name.equals("plain.txt")) plain = e;
        }
        check(sec != null && sec.encrypted(), "entry flagged encrypted");
        check(plain != null && !plain.encrypted(), "other entry not encrypted");
        check(Archives.hasEncrypted(zl.entries), "hasEncrypted true");
        eq(Archives.bookCandidates(zl.entries, new String[]{"txt"}).size(), 2, "encrypted entry excluded from candidates");
        Archives.Extract ex = Archives.extractZipEntry(z, sec, 1 << 20);
        check(!ex.ok, "extract encrypted fails");
        eq(ex.error, "ENCRYPTED", "extract encrypted code");
        Archives.Extract ok = Archives.extractZipEntry(z, plain, 1 << 20);
        check(ok.ok && java.util.Arrays.equals(ok.data, a), "unencrypted entry still extracts");
    }

    private static void errorsAndLimits() throws Exception {
        byte[] a = text(200, "错误测试");
        byte[] z = zip(StandardCharsets.UTF_8, true, new String[]{"a.txt"}, new byte[][]{a}, null);
        Archives.ZipList zl = Archives.listZip(z);
        Archives.Entry e = zl.entries.get(0);

        eq(Archives.extractZipEntry(z, null, 1 << 20).error, "NOT_FOUND", "null entry");
        eq(Archives.extractZipEntry(z, e, 10).error, "TOO_LARGE", "entry larger than cap");

        // 不是 zip
        Archives.ZipList notZip = Archives.listZip("hello".getBytes(StandardCharsets.UTF_8));
        check(!notZip.ok, "not zip fails");
        eq(notZip.error, "NOT_ZIP", "not zip code");

        // 尾部被截断（无 EOCD）
        byte[] cut = java.util.Arrays.copyOf(z, z.length - 30);
        Archives.ZipList cutList = Archives.listZip(cut);
        check(!cutList.ok, "truncated zip fails");
        eq(cutList.error, "CORRUPT", "truncated zip code");

        // 破坏压缩数据
        byte[] bad = z.clone();
        // 本地头之后就是压缩数据；改第一个压缩字节
        int dataOff = 30 + "a.txt".length();
        bad[dataOff] ^= 0xFF;
        bad[dataOff + 1] ^= 0x55;
        Archives.Extract ex = Archives.extractZipEntry(bad, e, 1 << 20);
        check(!ex.ok, "corrupt data fails");
        eq(ex.error, "CORRUPT", "corrupt data code");

        // 压缩方式不支持（改中央目录 method=12）
        byte[] m = z.clone();
        int c = centralOf(m, "a.txt");
        m[c + 10] = 12;
        m[c + 11] = 0;
        Archives.ZipList ml = Archives.listZip(m);
        check(ml.ok, "patched-method list ok");
        Archives.Extract mex = Archives.extractZipEntry(m, ml.entries.get(0), 1 << 20);
        eq(mex.error, "UNSUPPORTED_METHOD", "unsupported method code");

        // 大小不符（改中央目录 uncompressed size）
        byte[] s = z.clone();
        int c2 = centralOf(s, "a.txt");
        s[c2 + 24] = (byte) ((a.length + 7) & 0xFF);
        s[c2 + 25] = (byte) (((a.length + 7) >> 8) & 0xFF);
        Archives.ZipList sl = Archives.listZip(s);
        Archives.Extract sex = Archives.extractZipEntry(s, sl.entries.get(0), 1 << 20);
        check(!sex.ok, "size mismatch fails");
        eq(sex.error, "CORRUPT", "size mismatch code");

        // 截断压缩数据（compressed size 改大 → 越界）
        byte[] o = z.clone();
        int c3 = centralOf(o, "a.txt");
        int cs = le32(o, c3 + 20);
        int bigger = cs + 200;
        o[c3 + 20] = (byte) (bigger & 0xFF);
        o[c3 + 21] = (byte) ((bigger >> 8) & 0xFF);
        Archives.ZipList ol = Archives.listZip(o);
        Archives.Extract oex = Archives.extractZipEntry(o, ol.entries.get(0), 1 << 20);
        eq(oex.error, "CORRUPT", "compressed size out of bounds");
    }

    private static void zipCommentAndEmpty() throws Exception {
        byte[] a = text(100, "注释测试");
        byte[] z = zip(StandardCharsets.UTF_8, true, new String[]{"a.txt"}, new byte[][]{a},
                "这是压缩包注释，含 PK 字符也不怕");
        Archives.ZipList zl = Archives.listZip(z);
        check(zl.ok, "zip with comment list ok: " + zl.detail);
        eq(zl.entries.size(), 1, "comment zip entries");

        byte[] empty = zip(StandardCharsets.UTF_8, true, new String[0], new byte[0][], null);
        eq(Archives.detect(empty), Archives.KIND_ZIP, "empty zip magic");
        Archives.ZipList el = Archives.listZip(empty);
        check(el.ok, "empty zip list ok: " + el.detail);
        eq(el.entries.size(), 0, "empty zip entries");
        eq(Archives.describeNames(el.entries, 4), "空压缩包", "describe empty");
        eq(Archives.bookCandidates(el.entries, new String[]{"txt"}).size(), 0, "empty zip no candidates");
    }

    private static void gzipExtract() throws Exception {
        byte[] body = text(500, "gzip 里的书");
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream go = new GZIPOutputStream(bo)) {
            go.write(body);
        }
        byte[] gz = bo.toByteArray();
        eq(Archives.detect(gz), Archives.KIND_GZIP, "detect built gzip");
        Archives.Extract ex = Archives.extractGzip(gz, "凡人修仙传.txt.gz", 1 << 20);
        check(ex.ok, "gzip extract ok: " + ex.detail);
        check(java.util.Arrays.equals(ex.data, body), "gzip content");
        eq(ex.name, "凡人修仙传.txt", "gzip name strips .gz");

        Archives.Extract big = Archives.extractGzip(gz, "a.gz", 10);
        check(!big.ok, "gzip too large fails");
        eq(big.error, "TOO_LARGE", "gzip too large code");

        byte[] cut = java.util.Arrays.copyOf(gz, gz.length - 6);
        Archives.Extract bad = Archives.extractGzip(cut, "a.gz", 1 << 20);
        check(!bad.ok, "gzip truncated fails");
        eq(bad.error, "CORRUPT", "gzip truncated code");

        Archives.Extract notGz = Archives.extractGzip(body, "a.gz", 1 << 20);
        eq(notGz.error, "NOT_GZIP", "gzip not gzip");

        // 构造带头部 FNAME 的 gzip
        byte[] named = new byte[0];
        ByteArrayOutputStream nb = new ByteArrayOutputStream();
        byte[] header = java.util.Arrays.copyOf(gz, 10);
        header[3] |= 8; // FNAME
        nb.write(header);
        nb.write("原始书名.txt".getBytes(StandardCharsets.UTF_8));
        nb.write(0);
        nb.write(gz, 10, gz.length - 10);
        named = nb.toByteArray();
        Archives.Extract fex = Archives.extractGzip(named, "wrong-name.gz", 1 << 20);
        check(fex.ok, "gzip fname extract ok: " + fex.detail);
        eq(fex.name, "原始书名.txt", "gzip FNAME preferred");
        check(java.util.Arrays.equals(fex.data, body), "gzip fname content");
    }

    private static void describeAndBase() throws Exception {
        byte[] a = text(100, "x");
        byte[] z = zip(StandardCharsets.UTF_8, true, new String[]{"dir/", "a.epub", "b.pdf", "c.mobi", "d.txt"},
                new byte[][]{null, a, a, a, a}, null);
        Archives.ZipList zl = Archives.listZip(z);
        eq(Archives.describeNames(zl.entries, 2), "dir/、a.epub 等 5 个", "describe truncated");
        eq(Archives.describeNames(zl.entries, 10), "dir/、a.epub、b.pdf、c.mobi、d.txt", "describe all");
    }
}
