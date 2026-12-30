package com.freereader.android.core.tests;

import com.freereader.android.core.finder.DownloadCheck;
import com.freereader.android.core.ir.Book;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.pdf.PdfBook;
import com.freereader.android.core.pdf.PdfMargins;
import com.freereader.android.core.pdf.PdfScroll;
import com.freereader.android.core.pdf.PdfStrips;
import com.freereader.android.core.pdf.PdfView;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;
import static com.freereader.android.core.tests.TestUtil.near;

/** PDF（固定版式）纯 Java 断言：书模型/进度、视口变换（适页/适宽/捏合/拖动/裁白边原点）、裁白边检测、下载核验。 */
public final class TestPdf {

    private TestPdf() {
    }

    public static void run() {
        bookModel();
        viewFit();
        viewZoomPan();
        margins();
        downloadCheck();
        scroll();
        strips();
    }

    private static void bookModel() {
        check(PdfBook.looksLikePdf("%PDF-1.7\n...".getBytes()), "looksLikePdf magic");
        check(!PdfBook.looksLikePdf("%PD".getBytes()), "looksLikePdf short");
        check(!PdfBook.looksLikePdf("hello".getBytes()), "looksLikePdf no");
        check(!PdfBook.looksLikePdf(null), "looksLikePdf null");
        // PDF 规范允许文件头之前有前导字节（前 1024 字节内找到 %PDF- 即可）
        check(PdfBook.looksLikePdf("\uFEFF  \n%PDF-1.7\n...".getBytes()), "looksLikePdf header after leading bytes");
        byte[] junk = new byte[1100];
        java.util.Arrays.fill(junk, (byte) ' ');
        System.arraycopy("%PDF-1.4".getBytes(), 0, junk, 1040, 8);
        check(!PdfBook.looksLikePdf(junk), "looksLikePdf header beyond 1024 bytes rejected");
        eq(PdfBook.hexHead("%PDF".getBytes(), 4), "25 50 44 46", "hexHead");
        eq(PdfBook.hexHead(null, 4), "", "hexHead null");

        Book b = PdfBook.model("某书", "某人", 12);
        eq(b.format, "PDF", "book format PDF");
        eq(b.sections.size(), 12, "book sections = pages");
        eq(b.titleOf(0), "第 1 页", "page title 1");
        eq(b.titleOf(11), "第 12 页", "page title 12");
        check(b.sections.get(0).layoutKind == Section.PDF, "section layoutKind PDF");
        check(b.isFixedLayout(), "isFixedLayout true");
        eq(b.totalChars(), 0, "pdf no text");
        // 非重排节即使没有 blocks 也算有内容（否则阅读器会把它当空节跳过）
        check(Book.hasContent(b.sections.get(0)), "pdf page hasContent");
        eq(b.readableSection(0, 1), 0, "pdf readableSection keeps page");
        eq(b.readableSection(11, 1), 11, "pdf readableSection last page");
        eq(PdfBook.model("x", "", 0).sections.size(), 1, "model min 1 page");

        near(PdfBook.percent(0, 10), 10.0, 0.001, "percent page 1/10");
        near(PdfBook.percent(9, 10), 100.0, 0.001, "percent last page");
        near(PdfBook.percent(4, 8), 62.5, 0.001, "percent 5/8");
        near(PdfBook.percent(5, 0), 0.0, 0.001, "percent no pages");
        near(PdfBook.percent(-3, 4), 25.0, 0.001, "percent clamps low");
        near(PdfBook.percent(99, 4), 100.0, 0.001, "percent clamps high");
    }

    private static void viewFit() {
        // 视口 1000x2000，页面 500x700 点
        PdfView p = PdfView.fit(PdfView.FIT_PAGE, 1000, 2000, 500, 700, 0, 0);
        near(p.scale, 2.0, 0.0001, "fit page scale = min(w/cw, h/ch)");
        near(p.tx, 0.0, 0.0001, "fit page centered x");
        near(p.ty, (2000 - 700 * 2.0) / 2.0, 0.0001, "fit page centered y");
        check(!p.pannable(), "fit page not pannable");
        float[] m = p.matrix();
        near(m[0], 2.0, 0.0001, "matrix scale");
        near(m[1], 0.0, 0.0001, "matrix tx");
        near(m[2], 300.0, 0.0001, "matrix ty");

        // 高页：页面 500x1400 → 适宽 scale=2.0（1000/500），高度 2800 > 2000 → 可上下拖，起始顶对齐
        PdfView w = PdfView.fit(PdfView.FIT_WIDTH, 1000, 2000, 500, 1400, 0, 0);
        near(w.scale, 2.0, 0.0001, "fit width scale = w/cw");
        near(w.tx, 0.0, 0.0001, "fit width tx 0");
        near(w.ty, 0.0, 0.0001, "fit width top aligned");
        check(w.pannable(), "fit width tall page pannable");
        // 适页对高页 scale = min(2.0, 2000/1400=1.4286)
        PdfView w2 = PdfView.fit(PdfView.FIT_PAGE, 1000, 2000, 500, 1400, 0, 0);
        near(w2.scale, 2000f / 1400f, 0.0001, "fit page tall scale by height");
        near(w2.tx, (1000 - 500 * (2000f / 1400f)) / 2f, 0.0001, "fit page tall centered x");

        // 裁白边原点：有效内容从页面 (100, 50) 点开始、尺寸 300x400 点
        PdfView c = PdfView.fit(PdfView.FIT_PAGE, 600, 800, 300, 400, 100, 50);
        near(c.scale, 2.0, 0.0001, "crop fit scale");
        float[] cm = c.matrix();
        near(cm[1], -100 * 2.0, 0.0001, "crop matrix shifts origin x");
        near(cm[2], -50 * 2.0, 0.0001, "crop matrix shifts origin y");
    }

    private static void viewZoomPan() {
        PdfView p = PdfView.fit(PdfView.FIT_PAGE, 1000, 2000, 500, 1000, 0, 0);
        near(p.scale, 2.0, 0.0001, "base scale");
        near(p.tx, 0.0, 0.0001, "base tx");
        near(p.ty, 0.0, 0.0001, "base ty");
        // 放大 2 倍，焦点在 (500, 1000)：焦点下的页面内容保持不动
        p.zoomBy(2f, 500, 1000);
        near(p.scale, 4.0, 0.0001, "zoomBy doubles scale");
        near((500 - p.tx) / p.scale, 250.0, 0.001, "zoom keeps focus content x");
        near((1000 - p.ty) / p.scale, 500.0, 0.001, "zoom keeps focus content y");
        check(p.pannable(), "zoomed pannable");
        // 缩小到下限：min = 适页 = 2.0
        p.zoomBy(0.01f, 500, 1000);
        near(p.scale, 2.0, 0.0001, "zoom clamps to fit-page min");
        check(!p.pannable(), "min scale fits page");
        // 放大到上限：max = fitWidth*5 = (1000/500)*5 = 10
        for (int i = 0; i < 40; i++) p.zoomBy(2f, 500, 1000);
        near(p.scale, 10.0, 0.0001, "zoom clamps to max 5x");
        // 拖动边界：内容 5000x10000，视口 1000x2000 → tx ∈ [-4000, 0], ty ∈ [-8000, 0]
        p.panBy(99999, 99999);
        near(p.tx, 0.0, 0.001, "pan clamp left/top at 0");
        near(p.ty, 0.0, 0.001, "pan clamp top at 0");
        p.panBy(-99999, -99999);
        near(p.tx, -4000.0, 0.001, "pan clamp right edge");
        near(p.ty, -8000.0, 0.001, "pan clamp bottom edge");
        p.panBy(100, 50);
        near(p.tx, -3900.0, 0.001, "pan by dx");
        near(p.ty, -7950.0, 0.001, "pan by dy");
        p.panBy(0, -99999);
        near(p.ty, -8000.0, 0.001, "pan dy clamps at bottom edge");

        // 非有限/非正 factor 忽略
        PdfView q = PdfView.fit(PdfView.FIT_PAGE, 800, 600, 400, 300, 0, 0);
        float before = q.scale;
        q.zoomBy(Float.NaN, 10, 10);
        q.zoomBy(0f, 10, 10);
        q.zoomBy(-2f, 10, 10);
        near(q.scale, before, 0.0001, "invalid zoom factors ignored");
        // resetFit 回到适配
        q.zoomBy(3f, 400, 300);
        q.resetFit();
        near(q.scale, before, 0.0001, "resetFit restores scale");
        near(q.tx, 0.0, 0.001, "resetFit tx 0");
        near(q.ty, 0.0, 0.001, "resetFit ty 0");
    }

    private static void margins() {
        int w = 100, h = 140;
        // 白页 + 中间一块深色内容 (x 20..59, y 30..89)
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean ink = x >= 20 && x < 60 && y >= 30 && y < 90;
                px[y * w + x] = ink ? 0xFF000000 : 0xFFFFFFFF;
            }
        }
        float[] box = PdfMargins.contentBox(px, w, h, PdfMargins.DEFAULT_THRESHOLD);
        near(box[0], 0.20 - PdfMargins.PAD, 0.002, "crop l = 0.20 - pad");
        near(box[1], 30f / 140 - PdfMargins.PAD, 0.002, "crop t = 30/140 - pad");
        near(box[2], 0.60 + PdfMargins.PAD, 0.002, "crop r = 0.60 + pad");
        near(box[3], 90f / 140 + PdfMargins.PAD, 0.002, "crop b = 90/140 + pad");

        // 全白页 → 整页
        int[] white = new int[w * h];
        java.util.Arrays.fill(white, 0xFFFFFFFF);
        float[] full = PdfMargins.contentBox(white, w, h, PdfMargins.DEFAULT_THRESHOLD);
        near(full[0], 0.0, 0.0001, "blank l");
        near(full[1], 0.0, 0.0001, "blank t");
        near(full[2], 1.0, 0.0001, "blank r");
        near(full[3], 1.0, 0.0001, "blank b");

        // 只有两三个杂点 → 墨迹太少/太小，回退整页（不能裁成一小块把正文裁掉）
        int[] speck = new int[w * h];
        java.util.Arrays.fill(speck, 0xFFFFFFFF);
        speck[5] = 0xFF000000;
        speck[6] = 0xFF000000;
        speck[7] = 0xFF000000;
        float[] sp = PdfMargins.contentBox(speck, w, h, PdfMargins.DEFAULT_THRESHOLD);
        near(sp[0], 0.0, 0.0001, "speck fallback l");
        near(sp[2], 1.0, 0.0001, "speck fallback r");

        // 灰色（亮度 200）低于阈值 225 也算墨迹；阈值 180 下不算 → 空白页
        int[] gray = new int[w * h];
        for (int y = 40; y < 100; y++) for (int x = 30; x < 70; x++) gray[y * w + x] = 0xFFC8C8C8;
        float[] g1 = PdfMargins.contentBox(gray, w, h, 225);
        check(g1[0] < 0.30f && g1[2] > 0.70f, "gray counted as ink under 225");
        float[] g2 = PdfMargins.contentBox(gray, w, h, 150);
        near(g2[0], 0.0, 0.0001, "gray not ink under 150 → full page");
        // 透明像素按白处理
        int[] alpha = new int[w * h];
        for (int y = 30; y < 110; y++) for (int x = 10; x < 90; x++) alpha[y * w + x] = 0x00000000;
        float[] al = PdfMargins.contentBox(alpha, w, h, 225);
        near(al[0], 0.0, 0.0001, "transparent treated as white");
        // 非法输入回退整页
        float[] bad = PdfMargins.contentBox(null, 10, 10, 225);
        near(bad[2], 1.0, 0.0001, "null pixels fallback full");
        float[] bad2 = PdfMargins.contentBox(new int[4], 10, 10, 225);
        near(bad2[3], 1.0, 0.0001, "short array fallback full");
    }

    private static void downloadCheck() {
        // PDF 没有文字（chars=0）但页数 > 0 → 规则兜底仍算核验通过
        DownloadCheck.Result fb = DownloadCheck.fallback("三体", "三体.pdf", "", "", 2200000, 0, 120, "", true);
        check(fb.ok, "pdf fallback ok with pages");
        eq(fb.format, "PDF", "pdf fallback format from ext");
        check(fb.summary.contains("120 页"), "pdf fallback summary mentions pages: " + fb.summary);
        DownloadCheck.Result fbBad = DownloadCheck.fallback("x", "x.pdf", "", "", 100, 0, 0, "", true);
        check(!fbBad.ok, "no text no pages → not ok");
        DownloadCheck.Result fbNo = DownloadCheck.fallback("x", "x.pdf", "", "", 100, 0, 5, "", false);
        check(!fbNo.ok, "unverified → not ok");

        String up = DownloadCheck.userPrompt("三体", "三体.pdf", 2200000, 0, 120, "");
        check(up.contains("PDF 共 120 页"), "userPrompt mentions pages");
        check(up.contains("无文字层"), "userPrompt explains no text layer");
        String upTxt = DownloadCheck.userPrompt("三体", "三体.txt", 1000, 500, "正文");
        check(upTxt.contains("解析出约 500 个正文字符"), "txt userPrompt unchanged");

        DownloadCheck.Result r = new DownloadCheck.Result();
        r.ok = true;
        r.aiUsed = true;
        r.format = "PDF";
        r.title = "三体";
        String rep = DownloadCheck.report(r, "三体.pdf", 2200000, 0, 120);
        check(rep.contains("共 120 页") && rep.contains("AI 核验：通过"), "report mentions pages + verdict: " + rep);
        String repNoPages = DownloadCheck.report(r, "三体.txt", 1000, 500);
        check(!repNoPages.contains("页"), "report without pages unchanged");
    }

    private static void scroll() {
        // 3 页：500x700 / 500x700 / 500x350 点；视口 1000x800，页间 20px → 每页缩放 2.0，高 1400/1400/700
        PdfScroll s = new PdfScroll(new float[]{500, 500, 500}, new float[]{700, 700, 350});
        eq(s.pageCount(), 3, "scroll pageCount");
        s.layout(1000, 800, 20);
        near(s.pageScale(0), 2.0, 0.0001, "scroll scale = viewW/ptW");
        near(s.pageWidth(0), 1000.0, 0.001, "scroll page width fills view");
        near(s.pageHeight(0), 1400.0, 0.001, "scroll page height = h*scale");
        near(s.pageHeight(2), 700.0, 0.001, "scroll short page height");
        near(s.pageTop(0), 0.0, 0.001, "page 0 top");
        near(s.pageTop(1), 1420.0, 0.001, "page 1 top = 1400 + gap 20");
        near(s.pageTop(2), 2840.0, 0.001, "page 2 top");
        near(s.pageBottom(2), 3540.0, 0.001, "page 2 bottom");
        near(s.totalHeight(), 3540.0, 0.001, "scroll total height");
        near(s.maxScroll(), 2740.0, 0.001, "scroll max = total - viewH");
        near(s.scroll(), 0.0, 0.001, "scroll starts at 0");
        // 视口 0..800 中心 400 → 在第 0 页（0..1400）
        eq(s.currentPage(), 0, "current page at top");
        eq(s.firstVisible(), 0, "first visible at top");
        eq(s.lastVisible(), 0, "only page 0 visible at top");
        // 滚到 1450：视口 1450..2250，中心 1850 → 第 1 页（1420..2820）；只露出第 1 页
        s.setScroll(1450);
        eq(s.currentPage(), 1, "current page after scroll");
        eq(s.firstVisible(), 1, "first visible after scroll");
        eq(s.lastVisible(), 1, "only page 1 visible mid-scroll");
        // 滚到 2700：视口 2700..3500 → 第 1 页底部 + 第 2 页（2840..3540），中心 3100 在第 2 页
        s.setScroll(2700);
        eq(s.firstVisible(), 1, "first visible spans previous page bottom");
        eq(s.lastVisible(), 2, "last visible spans next page");
        eq(s.currentPage(), 2, "current page by viewport center");
        // 边界 clamp
        s.setScroll(-100);
        near(s.scroll(), 0.0, 0.001, "scroll clamps at top");
        s.setScroll(999999);
        near(s.scroll(), 2740.0, 0.001, "scroll clamps at bottom");
        eq(s.currentPage(), 2, "current page at bottom");
        eq(s.lastVisible(), 2, "last visible at bottom");
        s.scrollBy(-1000);
        near(s.scroll(), 1740.0, 0.001, "scrollBy dy");
        s.scrollBy(Float.NaN);
        near(s.scroll(), 1740.0, 0.001, "scrollBy NaN ignored");
        // 跳到某页：顶部对齐；末页 clamp
        s.scrollToPage(1);
        near(s.scroll(), 1420.0, 0.001, "scrollToPage 1");
        eq(s.currentPage(), 1, "current page 1 after jump");
        s.scrollToPage(2);
        near(s.scroll(), 2740.0, 0.001, "scrollToPage last clamps to bottom");
        s.scrollToPage(-5);
        near(s.scroll(), 0.0, 0.001, "scrollToPage negative clamps to first");
        s.scrollToPage(99);
        near(s.scroll(), 2740.0, 0.001, "scrollToPage large clamps to last");

        // 内容比视口矮 → 不能滚动
        PdfScroll small = new PdfScroll(new float[]{500}, new float[]{100});
        small.layout(1000, 1200, 10);
        near(small.pageHeight(0), 200.0, 0.001, "small page height");
        near(small.maxScroll(), 0.0, 0.001, "no scroll when content fits");
        small.scrollBy(500);
        near(small.scroll(), 0.0, 0.001, "scroll stays 0 when fits");
        eq(small.currentPage(), 0, "single page current");
        eq(small.firstVisible(), 0, "single page first");
        eq(small.lastVisible(), 0, "single page last");

        // 非法输入兜底
        PdfScroll bad = new PdfScroll(null, null);
        eq(bad.pageCount(), 1, "null input → 1 dummy page");
        bad.layout(0, 0, -5);
        check(bad.pageWidth(0) >= 1f, "zero size layout still valid");
        // 逐页尺寸修正（先按首页假设、发现不同再改）：
        PdfScroll u = new PdfScroll(new float[]{500, 500, 500}, new float[]{700, 700, 700});
        u.layout(1000, 800, 10);
        near(u.pageWidthPt(1), 500.0, 0.001, "assumed pt width");
        near(u.pageHeightPt(1), 700.0, 0.001, "assumed pt height");
        check(!u.setPageSize(1, 500, 700), "same size → no change");
        check(!u.setPageSize(-1, 500, 700), "invalid index ignored");
        check(!u.setPageSize(9, 500, 700), "index beyond ignored");
        check(u.setPageSize(1, 1000, 350), "different width/height → changed");
        near(u.pageWidthPt(1), 1000.0, 0.001, "pt width updated");
        near(u.pageScale(1), 1.0, 0.0001, "scale recomputed from new width (viewW/1000)");
        near(u.pageHeight(1), 350.0, 0.001, "height recomputed (350pt*1.0)");
        near(u.pageTop(2), 1410.0 + 350.0 + 10.0, 0.001, "following page top shifts"); // 1400+10+350+10
        near(u.totalHeight(), 1410.0 + 350.0 + 10.0 + 1400.0, 0.001, "total recomputed");
        near(u.maxScroll(), u.totalHeight() - 800.0, 0.001, "maxScroll recomputed");
        u.setScroll(999999);
        u.setPageSize(2, 500, 700); // no-op keeps scroll
        near(u.scroll(), u.maxScroll(), 0.001, "scroll stays clamped after size fix");
        // setPageSize 非法值按 1 处理
        PdfScroll neg = new PdfScroll(new float[]{100}, new float[]{100});
        neg.layout(200, 200, 0);
        check(neg.setPageSize(0, -5, 0), "invalid size → changed to min 1");
        near(neg.pageWidthPt(0), 1.0, 0.001, "invalid width → 1pt");
        near(neg.pageHeightPt(0), 1.0, 0.001, "invalid height → 1pt");

        // 尺寸变化重排：滚动位置按 clamp 保留
        PdfScroll r = new PdfScroll(new float[]{500, 500}, new float[]{700, 700});
        r.layout(1000, 800, 10);   // pages 1400 tall, gap 10, top1=1410, total 2810
        r.setScroll(1410);
        eq(r.currentPage(), 1, "before resize on page 1");
        r.layout(500, 800, 10);    // scale 1 → pages 700 tall, gap 10, top1=710, total 1410, maxScroll 610
        near(r.scroll(), 610.0, 0.001, "resize clamps scroll to new max");
        near(r.pageHeight(0), 700.0, 0.001, "resize recomputes height");
        near(r.totalHeight(), 1410.0, 0.001, "resize recomputes total");
    }

    private static void strips() {
        // 页高 2500px、横带高 1000px → 3 条（1000/1000/500）
        eq(PdfStrips.stripCount(2500, 1000), 3, "strip count ceil");
        eq(PdfStrips.stripCount(2000, 1000), 2, "strip count exact");
        eq(PdfStrips.stripCount(10, 1000), 1, "strip count min 1");
        eq(PdfStrips.stripCount(0, 1000), 1, "strip count zero page");
        near(PdfStrips.stripHeight(2500, 0, 1000), 1000.0, 0.001, "strip h full");
        near(PdfStrips.stripHeight(2500, 2, 1000), 500.0, 0.001, "strip h short last");

        // 页在内容里 top=1200；视口滚到 0（可见 0..1000）→ 该页不可见范围但函数给第 0 条
        // 页 top=1200、页高 2500（页占 1200..3700）：
        equalVisible(1200f, 2500f, 1200f, 1000f, 0, "viewport at page top → strip 0");
        equalVisible(1200f, 2500f, 1300f, 1000f, 0, "scrolled a bit into page → strip 0");
        // 视口顶部进入页内 1000px 处（scroll=2200）→ 从第 1 条开始
        eq(PdfStrips.firstVisible(2500, 1200, 2200, 1000, 1000), 1, "first visible strip 1");
        eq(PdfStrips.lastVisible(2500, 1200, 2200, 1000, 1000), 1, "last visible strip 1");
        // 视口跨两条（scroll=2700 → 页内 1500..2500 → 条 1 和条 2）
        eq(PdfStrips.firstVisible(2500, 1200, 2700, 1000, 1000), 1, "first visible spans 2 strips");
        eq(PdfStrips.lastVisible(2500, 1200, 2700, 1000, 1000), 2, "last visible spans 2 strips");
        // 超出页底 clamp 到末条
        eq(PdfStrips.lastVisible(2500, 1200, 5000, 1000, 1000), 2, "last visible clamps to last strip");
        eq(PdfStrips.firstVisible(2500, 1200, 0, 1000, 1000), 0, "first visible clamps to 0");
        // 非法参数不崩
        eq(PdfStrips.firstVisible(100, 0, 0, 0, 0), 0, "first visible zero stripH");
        eq(PdfStrips.lastVisible(100, 0, 0, 0, 0), 0, "last visible zero stripH");
        // key 不冲突
        check(PdfStrips.key(1, 0) != PdfStrips.key(0, 1), "strip key distinct");
        eq(PdfStrips.key(0, 1), 1L, "strip key low bits");
        eq(PdfStrips.key(2, 3), (2L << 32) | 3L, "strip key page high bits");
    }

    private static void equalVisible(float pageTop, float pageH, float scroll, float viewH, int expectFirst, String msg) {
        eq(PdfStrips.firstVisible(pageH, pageTop, scroll, viewH, 1000f), expectFirst, msg);
        check(PdfStrips.lastVisible(pageH, pageTop, scroll, viewH, 1000f) >= expectFirst, msg + " last>=first");
    }
}
