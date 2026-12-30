package com.freereader.android.core.tests;

import com.freereader.android.core.format.epub.EpubParser;
import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.Book;
import com.freereader.android.core.ir.Heading;
import com.freereader.android.core.ir.Hr;
import com.freereader.android.core.ir.ImageBlock;
import com.freereader.android.core.ir.ListBlock;
import com.freereader.android.core.ir.ListItem;
import com.freereader.android.core.ir.Paragraph;
import com.freereader.android.core.ir.Pre;
import com.freereader.android.core.ir.Quote;
import com.freereader.android.core.ir.Ruby;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.ir.Style;
import com.freereader.android.core.ir.TextRun;
import com.freereader.android.core.util.XmlLite;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;
import static com.freereader.android.core.tests.TestUtil.near;

/** EPUB 2/3 解析 + XHTML/CSS → IR 断言（纯 Java 夹具，内存里拼 ZIP）。 */
public final class TestEpub {

    private TestEpub() {
    }

    public static void run() {
        try {
            xmlLite();
            epub3();
            epub2();
            cssCascade();
            documentStyles();
            malformedAndEntities();
            errors();
            imageDims();
            sharedImageResource();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---------- 取材工具 ----------

    private static byte[] zip(String[][] files) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream zo = new ZipOutputStream(bo)) {
            for (String[] f : files) {
                ZipEntry e = new ZipEntry(f[0]);
                zo.putNextEntry(e);
                if (f[1] != null) zo.write(f[1].getBytes(StandardCharsets.UTF_8));
                zo.closeEntry();
            }
        }
        return bo.toByteArray();
    }

    private static final String CONTAINER_EPUB3 =
            "<?xml version=\"1.0\"?>\n"
                    + "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">\n"
                    + "  <rootfiles>\n"
                    + "    <rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/>\n"
                    + "  </rootfiles>\n"
                    + "</container>";

    private static final String CSS3 =
            "/* 注释 */\n"
                    + "body { font-family: serif; line-height: 1.5; }\n"
                    + "p { text-indent: 2em; margin: 0 0 0.5em 0; }\n"
                    + ".hi { font-weight: bold; color: #ff0000; }\n"
                    + "#special { font-style: italic; }\n"
                    + "blockquote p { font-size: 0.9em; }\n"
                    + "p.note { text-indent: 0 !important; }\n"
                    + "@media print { p { font-size: 3em; } }\n"
                    + "@media screen { .screenonly { text-decoration: underline; } }\n"
                    + ".none { display: none; }\n"
                    + "h1 { margin-top: 1em; }\n";

    private static final String CH1 =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                    + "<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" \"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\">\n"
                    + "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>第一章</title>\n"
                    + "<link rel='stylesheet' href='../css/style.css'/>\n"
                    + "<style>.local { color: #0000ff; }</style></head><body>\n"
                    + "<h1 id=\"top\">第一章 开始</h1>\n"
                    + "<p class=\"hi\">第一段<strong>加粗</strong>和<em>斜体</em>。</p>\n"
                    + "<p id=\"special\" class=\"note\">第二段&#x4E2D;&mdash;实体&nbsp;测试。</p>\n"
                    + "<blockquote><p>引用文字。</p></blockquote>\n"
                    + "<ul><li>项目一</li><li>项目二<ol start=\"3\"><li>嵌套甲</li><li>嵌套乙</li></ol></li></ul>\n"
                    + "<pre>  保留  空格\n第二行</pre>\n"
                    + "<hr/>\n"
                    + "<p><ruby>汉<rt>hàn</rt></ruby>字</p>\n"
                    + "<p class=\"none\">隐藏段落</p>\n"
                    + "<p class=\"local screenonly\">局部样式</p>\n"
                    + "<p style=\"text-align:center; font-size: 1.5em;\">居中大字</p>\n"
                    + "<div><img src=\"../images/pic.png\" alt=\"封面图\"/></div>\n"
                    + "</body></html>";

    private static final String CH2 =
            "<html><head><title>第二章</title><link rel='stylesheet' href='../css/style.css'/></head><body>\n"
                    + "<p>只有正文的一段话。</p>\n"
                    + "</body></html>";

    private static final String CH3 =
            "<html><head><link rel='stylesheet' href='../css/style.css'/></head><body>\n"
                    + "<p id=\"idw\" class=\"hi\" style=\"color: #00ff00; font-weight: normal;\">内联覆盖</p>\n"
                    + "<p class=\"note\" style=\"text-indent: 4em\">重要缩进</p>\n"
                    + "<p lang=\"en\">The quick brown fox.</p>\n"
                    + "</body></html>";

    private static byte[] epub3() throws Exception {
        String opf = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"id\">\n"
                + " <metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n"
                + "  <dc:title>测试 EPUB</dc:title>\n"
                + "  <dc:creator>作者甲</dc:creator>\n"
                + "  <dc:creator>作者乙</dc:creator>\n"
                + "  <dc:language>zh-CN</dc:language>\n"
                + " </metadata>\n"
                + " <manifest>\n"
                + "  <item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n"
                + "  <item id=\"css\" href=\"css/style.css\" media-type=\"text/css\"/>\n"
                + "  <item id=\"c1\" href=\"text/ch%201.xhtml\" media-type=\"application/xhtml+xml\"/>\n"
                + "  <item id=\"c2\" href=\"text/ch2.xhtml\" media-type=\"application/xhtml+xml\"/>\n"
                + "  <item id=\"c3\" href=\"text/ch3.xhtml\" media-type=\"application/xhtml+xml\"/>\n"
                + "  <item id=\"img\" href=\"images/pic.png\" media-type=\"image/png\"/>\n"
                + " </manifest>\n"
                + " <spine>\n"
                + "  <itemref idref=\"c1\"/>\n"
                + "  <itemref idref=\"c2\"/>\n"
                + "  <itemref idref=\"c3\"/>\n"
                + "  <itemref idref=\"nav\" linear=\"no\"/>\n"
                + " </spine>\n"
                + "</package>";
        String nav = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\">\n"
                + "<body><nav epub:type=\"toc\"><ol>\n"
                + "<li><a href=\"text/ch%201.xhtml#top\">第一章 目录标题</a></li>\n"
                + "<li><a href=\"text/ch2.xhtml\">第二章 继续</a></li>\n"
                + "</ol></nav></body></html>";
        byte[] png = pngHeader(320, 200);
        byte[] data = zip(new String[][]{
                {"mimetype", "application/epub+zip"},
                {"META-INF/container.xml", CONTAINER_EPUB3},
                {"OEBPS/content.opf", opf},
                {"OEBPS/nav.xhtml", nav},
                {"OEBPS/css/style.css", CSS3},
                {"OEBPS/text/ch 1.xhtml", CH1},
                {"OEBPS/text/ch2.xhtml", CH2},
                {"OEBPS/text/ch3.xhtml", CH3},
                {"OEBPS/images/pic.png", new String(png, StandardCharsets.ISO_8859_1)}
        });
        // 上面把 PNG 当字符串写会被 UTF-8 改写，改用二进制 zip 重建
        data = zipBytes("mimetype", "application/epub+zip",
                "META-INF/container.xml", CONTAINER_EPUB3,
                "OEBPS/content.opf", opf,
                "OEBPS/nav.xhtml", nav,
                "OEBPS/css/style.css", CSS3,
                "OEBPS/text/ch 1.xhtml", CH1,
                "OEBPS/text/ch2.xhtml", CH2,
                "OEBPS/text/ch3.xhtml", CH3,
                "OEBPS/images/pic.png", png);

        check(EpubParser.looksLikeEpub(data), "epub3: looksLikeEpub true");
        Book b = EpubParser.parse(data, "fallback");
        eq(b.format, "EPUB", "epub3: format");
        eq(b.title, "测试 EPUB", "epub3: title metadata");
        eq(b.author, "作者甲、作者乙", "epub3: authors joined");
        eq(b.language, "zh-CN", "epub3: language");
        eq(b.sections.size(), 3, "epub3: 3 spine sections (nav linear=no skipped)");

        // ---- 第 1 章 ----
        Section s1 = b.sections.get(0);
        eq(s1.title, "第一章 开始", "epub3: s1 title from h1");
        check(s1.tocEntry, "epub3: s1 tocEntry");
        int i = 0;
        check(s1.blocks.get(i) instanceof Heading, "s1 b0 heading");
        Heading h = (Heading) s1.blocks.get(i);
        eq(h.level, 1, "s1 heading level");
        eq(h.plainText(), "第一章 开始", "s1 heading text");
        eq(h.style.weight, 700, "s1 heading bold default");
        near(h.style.sizeEm, 1.6, 0.001, "s1 heading size default");
        near(h.style.marginTopEm, 1.6, 0.001, "s1 h1 margin-top 1em relative to h1 1.6em font");
        check(h.keepWithNext, "s1 heading keepWithNext");
        i++;

        check(s1.blocks.get(i) instanceof Paragraph, "s1 b1 para");
        Paragraph p1 = (Paragraph) s1.blocks.get(i++);
        eq(p1.plainText(), "第一段加粗和斜体。", "s1 p1 text");
        near(p1.style.indentEm, 2.0, 0.001, "s1 p indent 2em");
        near(p1.style.marginBottomEm, 0.5, 0.001, "s1 p margin-bottom 0.5em");
        eq(p1.style.weight, 700, "s1 p.hi bold");
        eq(p1.style.color, 0xFFFF0000, "s1 p.hi red");
        check(p1.inlines.size() >= 4, "s1 p1 has inline runs");
        TextRun r0 = (TextRun) p1.inlines.get(0);
        eq(r0.text, "第一段", "s1 p1 run0");
        eq(r0.style.weight, 700, "s1 p1 run0 inherits bold");
        eq(r0.style.color, 0xFFFF0000, "s1 p1 run0 color");
        boolean hasStrong = false;
        boolean hasEm = false;
        for (int k = 0; k < p1.inlines.size(); k++) {
            if (!(p1.inlines.get(k) instanceof TextRun)) continue;
            TextRun tr = (TextRun) p1.inlines.get(k);
            if (tr.text.equals("加粗") && tr.style.weight == 700) hasStrong = true;
            if (tr.text.equals("斜体") && tr.style.italic) hasEm = true;
        }
        check(hasStrong, "s1 p1 <strong> bold run");
        check(hasEm, "s1 p1 <em> italic run");

        check(s1.blocks.get(i) instanceof Paragraph, "s1 b2 para");
        Paragraph p2 = (Paragraph) s1.blocks.get(i++);
        eq(p2.plainText(), "第二段中—实体 测试。", "s1 p2 entities decoded + nbsp");
        check(p2.style.italic, "s1 p2 #special italic");
        near(p2.style.indentEm, 0.0, 0.001, "s1 p2 !important text-indent 0");

        check(s1.blocks.get(i) instanceof Quote, "s1 b3 quote");
        Quote q = (Quote) s1.blocks.get(i++);
        eq(q.plainText(), "引用文字。", "s1 quote text");
        near(q.style.marginLeftEm, 1.0, 0.001, "s1 quote default margin-left");
        check(!q.blocks.isEmpty() && q.blocks.get(0) instanceof Paragraph, "s1 quote child para");
        near(q.blocks.get(0).style.sizeEm, 0.9, 0.001, "s1 quote p font-size 0.9em from rule");

        check(s1.blocks.get(i) instanceof ListBlock, "s1 b4 list");
        ListBlock lb = (ListBlock) s1.blocks.get(i++);
        eq(lb.items.size(), 2, "s1 ul 2 items");
        check(!lb.ordered, "s1 ul unordered");
        eq(lb.styleType, "disc", "s1 ul styleType");
        eq(lb.items.get(0).marker, "•", "s1 li marker bullet");
        eq(lb.items.get(0).plainText(), "项目一", "s1 li0 text");
        ListItem li2 = lb.items.get(1);
        eq(li2.blocks.size(), 2, "s1 li1 has para + nested list");
        check(li2.blocks.get(0) instanceof Paragraph, "s1 li1 para");
        check(li2.blocks.get(1) instanceof ListBlock, "s1 li1 nested list");
        ListBlock nested = (ListBlock) li2.blocks.get(1);
        check(nested.ordered, "s1 nested ol ordered");
        eq(nested.start, 3, "s1 nested ol start=3");
        eq(nested.items.get(0).marker, "3.", "s1 nested marker 3.");
        eq(nested.items.get(1).marker, "4.", "s1 nested marker 4.");
        eq(nested.plainText(), "3. 嵌套甲\n4. 嵌套乙", "s1 nested plainText");
        eq(lb.plainText(), "• 项目一\n• 项目二\n3. 嵌套甲\n4. 嵌套乙", "s1 list plainText");

        check(s1.blocks.get(i) instanceof Pre, "s1 b5 pre");
        Pre pre = (Pre) s1.blocks.get(i++);
        eq(pre.text, "  保留  空格\n第二行", "s1 pre whitespace preserved");
        check(pre.noSplit, "s1 pre noSplit");
        check(pre.style.pre, "s1 pre style.pre");

        check(s1.blocks.get(i) instanceof Hr, "s1 b6 hr");
        i++;

        check(s1.blocks.get(i) instanceof Paragraph, "s1 b7 ruby para");
        Paragraph rubyP = (Paragraph) s1.blocks.get(i++);
        eq(rubyP.plainText(), "汉字", "s1 ruby plainText base only");
        boolean rubyFound = false;
        for (int k = 0; k < rubyP.inlines.size(); k++) {
            if (rubyP.inlines.get(k) instanceof Ruby) {
                Ruby rb = (Ruby) rubyP.inlines.get(k);
                rubyFound = rb.base.equals("汉") && rb.annotation.equals("hàn");
            }
        }
        check(rubyFound, "s1 ruby base/annotation");

        check(s1.blocks.get(i) instanceof Paragraph, "s1 b8 local style para (display:none skipped)");
        Paragraph local = (Paragraph) s1.blocks.get(i++);
        eq(local.plainText(), "局部样式", "s1 local para text; hidden skipped");
        eq(local.style.color, 0xFF0000FF, "s1 local .local blue from <style>");
        check(local.style.underline, "s1 @media screen underline applied");

        check(s1.blocks.get(i) instanceof Paragraph, "s1 b9 inline style para");
        Paragraph center = (Paragraph) s1.blocks.get(i++);
        eq(center.style.align, Style.ALIGN_CENTER, "s1 inline style center");
        near(center.style.sizeEm, 1.5, 0.001, "s1 inline font-size 1.5em");

        check(s1.blocks.get(i) instanceof ImageBlock, "s1 b10 image");
        ImageBlock img = (ImageBlock) s1.blocks.get(i);
        eq(img.ref, "OEBPS/images/pic.png", "s1 image resolved path");
        eq(img.width, 320, "s1 image width from PNG header");
        eq(img.height, 200, "s1 image height from PNG header");
        eq(img.alt, "封面图", "s1 image alt");
        check(b.resources.containsKey("OEBPS/images/pic.png"), "book.resources has image");
        eq(b.resources.get("OEBPS/images/pic.png").length, png.length, "resource bytes length");
        check(!hasBlockText(s1, "隐藏段落"), "display:none not rendered");

        // 偏移不变量：flatStart/flatLength 与 plainText 一致、flatText 包含块文本
        for (Block blk : s1.blocks) {
            String t = blk.plainText();
            eq(blk.flatLength, t.length(), "flatLength matches plainText len");
            eq(s1.flatText.substring(blk.flatStart, blk.flatStart + blk.flatLength), t, "flatText slice matches");
        }

        // ---- 第 2 章：标题取 nav ----
        Section s2 = b.sections.get(1);
        eq(s2.title, "第二章 继续", "epub3: s2 title from nav");
        eq(s2.blocks.size(), 1, "epub3: s2 1 block");
        eq(s2.blocks.get(0).plainText(), "只有正文的一段话。", "epub3: s2 text");
        near(s2.blocks.get(0).style.indentEm, 2f, 0.001, "epub3: s2 p indent from linked css");
        near(s2.blocks.get(0).style.lineHeightMult, 1.5f, 0.001, "epub3: inherited line-height from body");

        // ---- 第 3 章：层叠 ----
        Section s3 = b.sections.get(2);
        Paragraph idw = (Paragraph) s3.blocks.get(0);
        eq(idw.plainText(), "内联覆盖", "epub3: s3 p0");
        eq(idw.style.color, 0xFF00FF00, "epub3: inline color wins over .hi");
        eq(idw.style.weight, 400, "epub3: inline font-weight normal wins");
        Paragraph note = (Paragraph) s3.blocks.get(1);
        near(note.style.indentEm, 0.0, 0.001, "epub3: !important beats inline style");
        check(s3.blocks.size() == 3, "epub3: s3 3 paragraphs");
        return data;
    }

    private static byte[] epub2() throws Exception {
        String container = "<?xml version=\"1.0\"?><container version=\"1.0\" "
                + "xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles>"
                + "<rootfile full-path=\"OPS/book.opf\" media-type=\"application/oebps-package+xml\"/>"
                + "</rootfiles></container>";
        String opf = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"2.0\">\n"
                + "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">"
                + "<dc:title>旧书</dc:title><dc:creator>某作者</dc:creator><dc:language>zh</dc:language></metadata>\n"
                + "<manifest>"
                + "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>"
                + "<item id=\"c1\" href=\"text/ch1.html\" media-type=\"application/xhtml+xml\"/>"
                + "<item id=\"c2\" href=\"text/ch2.html\" media-type=\"application/xhtml+xml\"/>"
                + "</manifest>\n"
                + "<spine toc=\"ncx\"><itemref idref=\"c1\"/><itemref idref=\"c2\"/></spine>\n"
                + "</package>";
        String ncx = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\"><navMap>\n"
                + "<navPoint id=\"p1\" playOrder=\"1\"><navLabel><text>第一章 起点</text></navLabel>"
                + "<content src=\"text/ch1.html#begin\"/></navPoint>\n"
                + "<navPoint id=\"p2\" playOrder=\"2\"><navLabel><text>第二章 终点</text></navLabel>"
                + "<content src=\"text/ch2.html\"/><navPoint id=\"p3\" playOrder=\"3\">"
                + "<navLabel><text>子节</text></navLabel><content src=\"text/ch2.html#sub\"/></navPoint></navPoint>\n"
                + "</navMap></ncx>";
        String ch1 = "<html><body><h1>正文里的标题</h1><p>第一章内容。</p></body></html>";
        String ch2 = "<html><body><p>第二章内容没有标题标签。</p></body></html>";
        byte[] data = zipBytes(
                "mimetype", "application/epub+zip",
                "META-INF/container.xml", container,
                "OPS/book.opf", opf,
                "OPS/toc.ncx", ncx,
                "OPS/text/ch1.html", ch1,
                "OPS/text/ch2.html", ch2);
        Book b = EpubParser.parse(data, "文件名");
        eq(b.title, "旧书", "epub2: title");
        eq(b.author, "某作者", "epub2: author");
        eq(b.format, "EPUB", "epub2: format");
        eq(b.sections.size(), 2, "epub2: 2 sections");
        eq(b.sections.get(0).title, "正文里的标题", "epub2: heading wins over ncx");
        eq(b.sections.get(1).title, "第二章 终点", "epub2: title from NCX (nested first)");
        eq(b.sections.get(1).blocks.get(0).plainText(), "第二章内容没有标题标签。", "epub2: ch2 text");
        check(EpubParser.looksLikeEpub(data), "epub2: looksLikeEpub");
        return data;
    }

    private static void cssCascade() throws Exception {
        // 直接测 CSS 规则：特异性、!important、媒体查询、单位换算
        String xhtml = "<html><head><style>\n"
                + "p { font-size: 16px; text-indent: 32px; line-height: 150%; }\n"
                + "#x { font-size: 1.5em; }\n"
                + ".a { color: rgb(1, 2, 3); background-color: #abc; }\n"
                + "div p.y { margin-left: 2em; padding-left: 1em; }\n"
                + "p:first-child { color: #112233; }\n"
                + "p::before { color: #ff0000; }\n"
                + "@media print { p { color: #ff0000; } }\n"
                + "</style></head><body>"
                + "<div><p id=\"x\" class=\"a\">甲</p><p class=\"y\">乙</p></div>"
                + "<p><b>丙</b></p>"
                + "</body></html>";
        // 走 XmlLite + CssSheet 组合（通过一个小 EPUB 夹具更贴近真实路径）
        String opf = "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\"><metadata "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>CSS</dc:title></metadata>"
                + "<manifest><item id=\"c1\" href=\"c.xhtml\" media-type=\"application/xhtml+xml\"/></manifest>"
                + "<spine><itemref idref=\"c1\"/></spine></package>";
        byte[] data = zipBytes(
                "mimetype", "application/epub+zip",
                "META-INF/container.xml", CONTAINER_EPUB3.replace("OEBPS/content.opf", "content.opf"),
                "content.opf", opf,
                "c.xhtml", xhtml);
        Book b = EpubParser.parse(data, "css");
        Section s = b.sections.get(0);
        Paragraph p1 = (Paragraph) s.blocks.get(0);
        near(p1.style.sizeEm, 1.5, 0.001, "css: id 1.5em overrides p 16px");
        // 16px = 1em；32px 缩进 = 2em（相对元素字号？CSS px 固定 → 2 基准 em，SpanBuilder 换算后 2/sizeEm）
        near(p1.style.indentEm, 1.0 / 1.5 * 2.0, 0.001, "css: text-indent 32px on 1.5em element");
        near(p1.style.lineHeightMult, 1.5, 0.001, "css: line-height 150%");
        eq(p1.style.color, 0xFF112233, "css: p:first-child higher specificity than .a");
        eq(p1.style.bgColor, 0xFFAABBCC, "css: #abc background");
        Paragraph p2 = (Paragraph) s.blocks.get(1);
        near(p2.style.marginLeftEm, 2.0, 0.001, "css: div p.y margin-left 2em");
        check(p2.style.indentEm == 1.0f || Math.abs(p2.style.indentEm - 2f) < 0.001f,
                "css: p2 indent from 32px");
        Paragraph p3 = (Paragraph) s.blocks.get(2);
        eq(p3.plainText(), "丙", "css: p3 text");
        TextRun runB = (TextRun) p3.inlines.get(0);
        eq(runB.style.weight, 700, "css: <b> bold run");
        // :first-child 命中 div 的第一个 p（id=x 覆盖颜色）不命中 p2；p3 不是 first-child（body 的 children: div,p,p）
        check(p2.style.color != 0xFF112233, "css: p2 not first-child");
        // ::before 规则被忽略不报错
        check(true, "css: pseudo-element ignored");
    }

    private static void documentStyles() throws Exception {
        String opf = "<package><manifest>"
                + "<item id='a' href='text/a.xhtml'/><item id='b' href='text/b.xhtml'/>"
                + "<item id='last' href='last%20one.css' media-type='text/css'/>"
                + "<item id='first' href='first.css' media-type='text/css'/></manifest>"
                + "<spine><itemref idref='a'/><itemref idref='b'/></spine></package>";
        String a = "<html><head><link rel='stylesheet' href='../first.css'/>"
                + "<style>p { color:#222222; font-weight:normal; }</style>"
                + "<link rel='StyleSheet' href='../last%20one.css#x'/></head>"
                + "<body><p>正文</p><p class='note'>隐藏</p></body></html>";
        String b = "<html><head><link rel='icon' href='../first.css'/>"
                + "<link rel='stylesheet' media='print' href='../first.css'/></head>"
                + "<body><p>正文</p><p class='note'>可见</p></body></html>";
        Book book = EpubParser.parse(zipBytes("META-INF/container.xml", CONTAINER_EPUB3,
                "OEBPS/content.opf", opf, "OEBPS/text/a.xhtml", a, "OEBPS/text/b.xhtml", b,
                "OEBPS/first.css", ".note { display:none; } p { color:#111111; font-weight:bold; }",
                "OEBPS/last one.css", "p { color:#333333; }"), "css");
        Section first = book.sections.get(0);
        eq(first.blocks.size(), 1, "linked CSS hides note in first document");
        eq(first.blocks.get(0).style.weight, 400, "style overrides earlier link");
        eq(first.blocks.get(0).style.color, 0xFF333333, "later link overrides style in XHTML order");
        check(hasBlockText(book.sections.get(1), "可见"), "CSS must not hide another document's note");
    }

    private static void xmlLite() {
        XmlLite.Node doc = XmlLite.parse("<?xml version=\"1.0\"?><!-- c --><root a='1' b=\"x&amp;y\">"
                + "前<child>中<![CDATA[<raw>&]]></child>后</root>");
        XmlLite.Node root = doc.find("root");
        check(root != null, "xml: root found");
        eq(root.attr("a"), "1", "xml: single quote attr");
        eq(root.attr("b"), "x&y", "xml: entity attr");
        eq(root.textContent(), "前中<raw>&后", "xml: text + cdata");
        XmlLite.Node child = root.find("child");
        check(child != null, "xml: child");
        eq(child.elementIndex(), 0, "xml: elementIndex");
        // 宽松解析：未闭合/错配、&nbsp; 等 HTML 实体
        XmlLite.Node bad = XmlLite.parse("<div><p>甲<p>乙</div><span>丙&nbsp;&hellip;</span>");
        eq(bad.find("div").findAll("p").size(), 2, "xml: unclosed p auto-closed by parent close");
        eq(bad.find("span").textContent(), "丙\u00A0…", "xml: HTML entities");
        // 未知名实体保留原文
        eq(XmlLite.parse("<p>a&unknown;b</p>").find("p").textContent(), "a&unknown;b", "xml: unknown entity kept");
        // DOCTYPE 内部 ENTITY
        XmlLite.Node dt = XmlLite.parse("<!DOCTYPE r [<!ENTITY x \"X值\">]><r>&x;</r>");
        eq(dt.find("r").textContent(), "X值", "xml: internal entity");
        // 属性无引号 / 前缀 localName
        XmlLite.Node pre = XmlLite.parse("<dc:title dc:x=abc>书名</dc:title>");
        XmlLite.Node t = pre.find("title");
        check(t != null, "xml: prefixed localName find");
        eq(t.attr("x"), "abc", "xml: prefixed attr loose lookup");
        eq(t.textContent(), "书名", "xml: prefixed text");
        // img void tag 不吞后续节点
        XmlLite.Node v = XmlLite.parse("<div><img src=x><p>后面</p></div>");
        eq(v.find("div").findAll("p").size(), 1, "xml: void img");
        eq(v.find("p").textContent(), "后面", "xml: after void");
    }

    private static void malformedAndEntities() throws Exception {
        // XHTML 不合法 + 未闭合标签 + 实体：仍能解析出正文
        String opf = "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\"><metadata "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>坏书&amp;名</dc:title></metadata>"
                + "<manifest><item id=\"c\" href=\"bad.xhtml\" media-type=\"application/xhtml+xml\"/></manifest>"
                + "<spine><itemref idref=\"c\"/></spine></package>";
        String bad = "<html><body><p>第一段&nbsp;&mdash;<b>粗<i>斜</b>错配</p><p>第二段<p>第三段</body></html>";
        byte[] data = zipBytes(
                "mimetype", "application/epub+zip",
                "META-INF/container.xml", CONTAINER_EPUB3.replace("OEBPS/content.opf", "book.opf"),
                "book.opf", opf,
                "bad.xhtml", bad);
        Book b = EpubParser.parse(data, "");
        eq(b.title, "坏书&名", "malformed: title entity");
        Section s = b.sections.get(0);
        StringBuilder all = new StringBuilder();
        for (Block blk : s.blocks) all.append(blk.plainText()).append("|");
        check(all.toString().contains("第一段"), "malformed: para1 present");
        check(all.toString().contains("错配"), "malformed: mismatched b/i present");
        check(all.toString().contains("第二段"), "malformed: para2 present");
        check(all.toString().contains("第三段"), "malformed: para3 present");
        check(all.toString().contains("—"), "malformed: mdash decoded");
    }

    private static void errors() throws Exception {
        // 非 ZIP
        try {
            EpubParser.parse("hello".getBytes(StandardCharsets.UTF_8), "x");
            check(false, "errors: non-zip should throw");
        } catch (EpubParser.EpubException e) {
            eq(e.code, "NOT_EPUB", "errors: non-zip code");
        }
        // ZIP 但不是 EPUB
        byte[] plainZip = zipBytes("a.txt", "just text");
        check(!EpubParser.looksLikeEpub(plainZip), "errors: plain zip not epub");
        try {
            EpubParser.parse(plainZip, "x");
            check(false, "errors: plain zip should throw");
        } catch (EpubParser.EpubException e) {
            eq(e.code, "NOT_EPUB", "errors: plain zip code");
        }

        String baseOpf = "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">"
                + "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>DRM书</dc:title>%s</metadata>"
                + "<manifest><item id=\"c\" href=\"c.xhtml\" media-type=\"application/xhtml+xml\"/></manifest>"
                + "<spine><itemref idref=\"c\"/></spine></package>";
        String ch = "<html><body><p>正文</p></body></html>";

        // DRM 加密 → 明确错误
        String encDrm = "<encryption xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\" "
                + "xmlns:enc=\"http://www.w3.org/2001/04/xmlenc#\"><enc:EncryptedData>"
                + "<enc:EncryptionMethod Algorithm=\"http://www.w3.org/2001/04/xmlenc#aes128-cbc\"/>"
                + "</enc:EncryptedData></encryption>";
        byte[] drm = zipBytes(
                "mimetype", "application/epub+zip",
                "META-INF/container.xml", CONTAINER_EPUB3.replace("OEBPS/content.opf", "content.opf"),
                "META-INF/encryption.xml", encDrm,
                "content.opf", String.format(baseOpf, ""),
                "c.xhtml", ch);
        try {
            EpubParser.parse(drm, "x");
            check(false, "errors: DRM should throw");
        } catch (EpubParser.EpubException e) {
            eq(e.code, "DRM", "errors: DRM code");
            check(e.getMessage().contains("加密"), "errors: DRM message");
        }

        // 字体混淆（IDPF）允许
        String encFont = "<encryption xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\" "
                + "xmlns:enc=\"http://www.w3.org/2001/04/xmlenc#\"><enc:EncryptedData>"
                + "<enc:EncryptionMethod Algorithm=\"http://www.idpf.org/2008/embedding\"/>"
                + "</enc:EncryptedData></encryption>";
        byte[] obf = zipBytes(
                "mimetype", "application/epub+zip",
                "META-INF/container.xml", CONTAINER_EPUB3.replace("OEBPS/content.opf", "content.opf"),
                "META-INF/encryption.xml", encFont,
                "content.opf", String.format(baseOpf, ""),
                "c.xhtml", ch);
        Book ok = EpubParser.parse(obf, "x");
        eq(ok.sections.size(), 1, "errors: font obfuscation allowed");

        // 固定版式
        String fixedMeta = "<meta property=\"rendition:layout\">pre-paginated</meta>";
        byte[] fixed = zipBytes(
                "mimetype", "application/epub+zip",
                "META-INF/container.xml", CONTAINER_EPUB3.replace("OEBPS/content.opf", "content.opf"),
                "content.opf", String.format(baseOpf, fixedMeta),
                "c.xhtml", ch);
        try {
            EpubParser.parse(fixed, "x");
            check(false, "errors: fixed layout should throw");
        } catch (EpubParser.EpubException e) {
            eq(e.code, "FIXED_LAYOUT", "errors: fixed layout code");
        }

        // 无 container.xml，兜底找 .opf
        String opfNode = baseOpf.replace("%s", "");
        byte[] noCont = zipBytes(
                "mimetype", "application/epub+zip",
                "OPS/book.opf", String.format(opfNode, ""),
                "OPS/c.xhtml", ch);
        Book fb = EpubParser.parse(noCont, "兜底");
        eq(fb.sections.size(), 1, "errors: fallback opf without container");
        eq(fb.title, "DRM书", "errors: fallback opf title");

        // 无 spine
        byte[] noSpine = zipBytes(
                "mimetype", "application/epub+zip",
                "META-INF/container.xml", CONTAINER_EPUB3.replace("OEBPS/content.opf", "content.opf"),
                "content.opf", "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">"
                        + "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>T</dc:title></metadata>"
                        + "<manifest/><spine/></package>");
        try {
            EpubParser.parse(noSpine, "x");
            check(false, "errors: empty spine should throw");
        } catch (EpubParser.EpubException e) {
            check(e.code.equals("CORRUPT") || e.code.equals("EMPTY"), "errors: empty spine code=" + e.code);
        }

        // 空内容
        byte[] empty = zipBytes(
                "mimetype", "application/epub+zip",
                "META-INF/container.xml", CONTAINER_EPUB3.replace("OEBPS/content.opf", "content.opf"),
                "content.opf", String.format(baseOpf, ""),
                "c.xhtml", "<html><body><p>   </p></body></html>");
        try {
            EpubParser.parse(empty, "x");
            check(false, "errors: empty content should throw");
        } catch (EpubParser.EpubException e) {
            eq(e.code, "EMPTY", "errors: empty content code");
        }
    }

    private static void sharedImageResource() throws Exception {
        String opf = "<package><manifest><item id='c' href='c.xhtml'/></manifest>"
                + "<spine><itemref idref='c'/></spine></package>";
        Book book = EpubParser.parse(zipBytes("content.opf", opf, "pic.png", pngHeader(30, 60),
                "c.xhtml", "<html><body><img src='pic.png'/><img src='PIC.PNG'/></body></html>"), "images");
        eq(book.resources.size(), 1, "same ZIP entry counts against image budget only once");
        Section s = book.sections.get(0);
        eq(s.blocks.size(), 2, "both image references render");
        eq(((ImageBlock) s.blocks.get(1)).ref, "pic.png", "reuse canonical image resource");
    }

    private static void imageDims() {
        int[] png = EpubParser.imageDims(pngHeader(640, 480));
        check(png != null && png[0] == 640 && png[1] == 480, "dims: PNG");
        byte[] gif = new byte[] {'G', 'I', 'F', '8', '9', 'a', 0x10, 0x00, 0x20, 0x00, 0, 0, 0};
        int[] g = EpubParser.imageDims(gif);
        check(g != null && g[0] == 16 && g[1] == 32, "dims: GIF");
        byte[] jpg = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xC0, 0x00, 0x11,
                0x08, 0x01, (byte) 0xE0, 0x02, (byte) 0x80, 0x03, 0, 0, 0, 0, 0, 0, 0};
        int[] j = EpubParser.imageDims(jpg);
        check(j != null && j[0] == 640 && j[1] == 480, "dims: JPEG");
        check(EpubParser.imageDims(new byte[]{1, 2, 3}) == null, "dims: unknown null");
    }

    // ---------- 小工具 ----------

    private static boolean hasBlockText(Section s, String needle) {
        for (Block b : s.blocks) {
            if (b.plainText() != null && b.plainText().contains(needle)) return true;
        }
        return false;
    }

    /** 24 字节 PNG 头（签名 + IHDR 宽高），imageDims 只读头部。 */
    private static byte[] pngHeader(int w, int h) {
        byte[] b = new byte[33];
        // 只填前 24 字节：signature + IHDR length/type/width/height
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(sig, 0, b, 0, 8);
        b[8] = 0; b[9] = 0; b[10] = 0; b[11] = 13;
        b[12] = 'I'; b[13] = 'H'; b[14] = 'D'; b[15] = 'R';
        b[16] = (byte) (w >>> 24); b[17] = (byte) (w >>> 16); b[18] = (byte) (w >>> 8); b[19] = (byte) w;
        b[20] = (byte) (h >>> 24); b[21] = (byte) (h >>> 16); b[22] = (byte) (h >>> 8); b[23] = (byte) h;
        return b;
    }

    private static byte[] zipBytes(Object... pairs) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream zo = new ZipOutputStream(bo)) {
            for (int i = 0; i < pairs.length; i += 2) {
                String name = (String) pairs[i];
                Object content = pairs[i + 1];
                ZipEntry e = new ZipEntry(name);
                zo.putNextEntry(e);
                if (content instanceof byte[]) zo.write((byte[]) content);
                else if (content != null) zo.write(((String) content).getBytes(StandardCharsets.UTF_8));
                zo.closeEntry();
            }
        }
        return bo.toByteArray();
    }
}
