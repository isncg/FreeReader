package com.freereader.android.core.tests;

import com.freereader.android.core.pdf.PdfLink;
import com.freereader.android.core.pdf.PdfLinkIndex;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.Deflater;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;
import static com.freereader.android.core.tests.TestUtil.near;

/** PDF 链接注释提取断言：经典 xref 表 + xref 流/对象流（Flate）、URI/内部跳转/命名目标、坐标换算、命中测试。 */
public final class TestPdfLinks {

    private TestPdfLinks() {
    }

    public static void run() {
        try {
            classicXref();
            xrefStreamAndObjStm();
            hitTestAndModel();
            emptyAndBroken();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static File tmp(byte[] data, String name) throws Exception {
        File f = File.createTempFile("pdf-links-" + name, ".pdf");
        try (FileOutputStream fo = new FileOutputStream(f)) {
            fo.write(data);
        }
        f.deleteOnExit();
        return f;
    }

    // ---------- 经典 xref 表 ----------

    private static byte[] classicPdf() {
        String[] bodies = {
                // 1 catalog（命名目标在 /Names << /Dests 9 0 R >>）
                "<< /Type /Catalog /Pages 2 0 R /Names << /Dests 9 0 R >> >>",
                // 2 pages（MediaBox 继承给子页）
                "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 200 400] >>",
                // 3 page 1：三个注释（URI、内部 Dest、非链接）
                "<< /Type /Page /Parent 2 0 R /Annots [5 0 R 6 0 R 7 0 R] >>",
                // 4 page 2：命名目标跳转回第 1 页
                "<< /Type /Page /Parent 2 0 R /Annots [8 0 R] >>",
                // 5 URI 链接
                "<< /Type /Annot /Subtype /Link /Rect [20 100 80 120] /A << /S /URI /URI (https://example.com/a?x=1) >> >>",
                // 6 内部跳转 → page 2
                "<< /Type /Annot /Subtype /Link /Rect [20 50 80 70] /Dest [4 0 R /Fit] >>",
                // 7 非链接注释（不应产生链接）
                "<< /Type /Annot /Subtype /Square /Rect [0 0 10 10] >>",
                // 8 GoTo 命名目标 ch2 → page 1
                "<< /Type /Annot /Subtype /Link /Rect [10 10 50 30] /A << /S /GoTo /D (ch2) >> >>",
                // 9 命名目标表
                "<< /Names [(ch2) [3 0 R /XYZ 0 400 0]] >>",
        };
        StringBuilder sb = new StringBuilder();
        sb.append("%PDF-1.4\n");
        int[] offsets = new int[bodies.length + 1];
        for (int i = 0; i < bodies.length; i++) {
            offsets[i + 1] = sb.length();
            sb.append(i + 1).append(" 0 obj\n").append(bodies[i]).append("\nendobj\n");
        }
        int xrefOff = sb.length();
        sb.append("xref\n0 ").append(bodies.length + 1).append("\n");
        sb.append("0000000000 65535 f \n");
        for (int i = 1; i <= bodies.length; i++) {
            sb.append(String.format("%010d 00000 n \n", offsets[i]));
        }
        sb.append("trailer\n<< /Size ").append(bodies.length + 1).append(" /Root 1 0 R >>\n");
        sb.append("startxref\n").append(xrefOff).append("\n%%EOF\n");
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static void classicXref() throws Exception {
        File f = tmp(classicPdf(), "classic");
        PdfLinkIndex idx = PdfLinkIndex.extract(f);
        eq(idx.totalLinks(), 3, "classic total links");
        eq(idx.linkedPages(), 2, "classic linked pages");

        List<PdfLink> p1 = idx.linksForPage(0);
        eq(p1.size(), 2, "page1 links (URI + internal; Square ignored)");
        PdfLink uri = p1.get(0);
        check(uri.isExternal(), "link0 external");
        eq(uri.uri, "https://example.com/a?x=1", "uri decoded");
        eq(uri.targetPage, -1, "uri link no target page");
        // Rect [20 100 80 120]，页面 200x400：top = 400-120 = 280, bottom = 400-100 = 300
        near(uri.left, 20, 0.001, "rect left");
        near(uri.right, 80, 0.001, "rect right");
        near(uri.top, 280, 0.001, "rect top (y flipped)");
        near(uri.bottom, 300, 0.001, "rect bottom (y flipped)");
        PdfLink internal = p1.get(1);
        check(!internal.isExternal(), "link1 internal");
        eq(internal.targetPage, 1, "internal dest → page index 1");
        near(internal.top, 330, 0.001, "internal rect top");
        near(internal.bottom, 350, 0.001, "internal rect bottom");

        List<PdfLink> p2 = idx.linksForPage(1);
        eq(p2.size(), 1, "page2 links");
        eq(p2.get(0).targetPage, 0, "named dest ch2 → page 0");
        eq(p2.get(0).uri, null, "named dest link no uri");

        // 不存在的页返回空
        check(idx.linksForPage(5).isEmpty(), "out of range page returns empty");
    }

    // ---------- xref 流 + 对象流 ----------

    private static byte[] xrefStreamPdf() throws Exception {
        // 4 个对象放进对象流 5：1 catalog, 2 pages, 3 page, 4 link annot
        String[] objs = {
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 /MediaBox [0 0 100 200] >>",
                "<< /Type /Page /Parent 2 0 R /Annots [5 0 R] >>", // 占位：下面改成 4 0 R
                "<< /Type /Annot /Subtype /Link /Rect [5 5 45 25] /A << /S /URI /URI <68747470733A2F2F6578616D706C652E6F7267> >> >>",
        };
        objs[2] = "<< /Type /Page /Parent 2 0 R /Annots [4 0 R] >>";
        StringBuilder header = new StringBuilder();
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < objs.length; i++) {
            header.append(i + 1).append(" ").append(body.length()).append(" ");
            body.append(objs[i]).append("\n");
        }
        String content = header + "\n" + body;
        byte[] raw = content.getBytes(StandardCharsets.ISO_8859_1);
        byte[] z = deflate(raw);

        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        bo.write("%PDF-1.5\n".getBytes(StandardCharsets.ISO_8859_1));
        int objStmOff = bo.size();
        String objStmHead = "5 0 obj\n<< /Type /ObjStm /N " + objs.length + " /First "
                + (header.length() + 1) + " /Filter /FlateDecode /Length " + z.length + " >>\nstream\n";
        bo.write(objStmHead.getBytes(StandardCharsets.ISO_8859_1));
        bo.write(z);
        bo.write("\nendstream\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));

        int xrefOff = bo.size();
        // xref 流对象 6：W [1 2 2]，Size 7：0 free, 1..4 type2 in objstm 5 idx 0..3, 5 type1 @objStmOff, 6 type1 @xrefOff
        ByteArrayOutputStream rows = new ByteArrayOutputStream();
        row(rows, 0, 0, 65535);
        for (int i = 0; i < 4; i++) row(rows, 2, 5, i);
        row(rows, 1, objStmOff, 0);
        row(rows, 1, xrefOff, 0);
        byte[] xz = deflate(rows.toByteArray());
        String xhead = "6 0 obj\n<< /Type /XRef /Size 7 /W [1 2 2] /Root 1 0 R /Filter /FlateDecode /Length "
                + xz.length + " >>\nstream\n";
        bo.write(xhead.getBytes(StandardCharsets.ISO_8859_1));
        bo.write(xz);
        bo.write("\nendstream\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        bo.write(("startxref\n" + xrefOff + "\n%%EOF\n").getBytes(StandardCharsets.ISO_8859_1));
        return bo.toByteArray();
    }

    private static void row(ByteArrayOutputStream bo, int type, int f1, int f2) {
        bo.write(type & 0xFF);
        bo.write((f1 >> 8) & 0xFF);
        bo.write(f1 & 0xFF);
        bo.write((f2 >> 8) & 0xFF);
        bo.write(f2 & 0xFF);
    }

    private static byte[] deflate(byte[] in) {
        Deflater d = new Deflater();
        d.setInput(in);
        d.finish();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        while (!d.finished()) {
            int n = d.deflate(buf);
            bo.write(buf, 0, n);
        }
        d.end();
        return bo.toByteArray();
    }

    private static void xrefStreamAndObjStm() throws Exception {
        File f = tmp(xrefStreamPdf(), "xrefstm");
        PdfLinkIndex idx = PdfLinkIndex.extract(f);
        eq(idx.totalLinks(), 1, "xref-stream pdf finds 1 link");
        List<PdfLink> p0 = idx.linksForPage(0);
        eq(p0.size(), 1, "xref-stream page0 links");
        // URI 用十六进制字符串 <...> 存
        eq(p0.get(0).uri, "https://example.org", "hex string uri decoded");
        near(p0.get(0).left, 5, 0.001, "xref-stream rect left");
        near(p0.get(0).top, 200 - 25, 0.001, "xref-stream rect top (flip)");
        near(p0.get(0).bottom, 200 - 5, 0.001, "xref-stream rect bottom");
    }

    // ---------- 模型/命中 ----------

    private static void hitTestAndModel() {
        PdfLink a = new PdfLink(10, 20, 60, 30, null, 3);
        PdfLink b = new PdfLink(100, 200, 140, 220, "https://x.org", -1);
        List<PdfLink> ls = java.util.Arrays.asList(a, b);
        check(PdfLinkIndex.hitTest(ls, 30, 25, 0) == a, "hit inside first");
        check(PdfLinkIndex.hitTest(ls, 120, 210, 0) == b, "hit inside second");
        check(PdfLinkIndex.hitTest(ls, 5, 25, 0) == null, "miss left of first without tol");
        check(PdfLinkIndex.hitTest(ls, 5, 25, 6) == a, "hit with tolerance");
        check(PdfLinkIndex.hitTest(ls, 300, 300, 0) == null, "miss far");
        check(PdfLinkIndex.hitTest(null, 0, 0, 0) == null, "null list");
        check(PdfLinkIndex.hitTest(java.util.Collections.<PdfLink>emptyList(), 0, 0, 0) == null, "empty list");
        // 反向矩形被规范化
        PdfLink r = new PdfLink(50, 60, 10, 20, null, -1);
        near(r.left, 10, 0.001, "normalize left");
        near(r.top, 20, 0.001, "normalize top");
        near(r.width(), 40, 0.001, "width");
        near(r.height(), 40, 0.001, "height");
        check(PdfLinkIndex.empty().totalLinks() == 0 && PdfLinkIndex.empty().linkedPages() == 0, "empty index");
    }

    private static void emptyAndBroken() throws Exception {
        check(PdfLinkIndex.extract(null).totalLinks() == 0, "extract null");
        File missing = new File("/definitely/not/here.pdf");
        check(PdfLinkIndex.extract(missing).totalLinks() == 0, "extract missing file");
        File junk = tmp("hello world this is not a pdf at all ............".getBytes(StandardCharsets.UTF_8), "junk");
        check(PdfLinkIndex.extract(junk).totalLinks() == 0, "extract junk file");
        File truncated = tmp("%PDF-1.4\ntrailer\n<< >>\nstartxref\n999999\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1), "trunc");
        check(PdfLinkIndex.extract(truncated).totalLinks() == 0, "extract broken xref");
    }
}
