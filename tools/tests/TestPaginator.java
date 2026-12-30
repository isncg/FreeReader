package com.freereader.android.core.tests;

import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.Empty;
import com.freereader.android.core.ir.Heading;
import com.freereader.android.core.ir.ImageBlock;
import com.freereader.android.core.ir.Pre;
import com.freereader.android.core.ir.TextRun;
import com.freereader.android.core.ir.Paragraph;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.paginate.BlockLayout;
import com.freereader.android.core.paginate.BlockLayoutFactory;
import com.freereader.android.core.paginate.Page;
import com.freereader.android.core.paginate.PageList;
import com.freereader.android.core.paginate.Paginator;
import com.freereader.android.core.text.TxtParser;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;
import static com.freereader.android.core.tests.TestUtil.near;

/** 分页器断言：宽 100（每行 10 字）、页高 100（5 行，每行 20px）。 */
public final class TestPaginator {

    private static final TestUtil.FakeFactory F = new TestUtil.FakeFactory(10f, 20f);
    private static final float W = 100f;
    private static final float H = 100f; // 5 行

    private TestPaginator() {
    }

    private static Section sec(Block... blocks) {
        Section s = new Section();
        s.id = "t";
        for (Block b : blocks) s.blocks.add(b);
        s.finish();
        return s;
    }

    private static Paragraph para(int chars) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < chars; i++) sb.append((char) ('a' + (i % 26)));
        return TestUtil.para(sb.toString());
    }

    public static void run() {
        orphanMovesWholeBlock();
        widowBorrowsLine();
        keepWithNextMovesGroup();
        chapterTitleLayout();
        marginsCollapseAndPageTopDropsTopMargin();
        pageBreakBeforeAndPageBreak();
        longParagraphSpansPages();
        widowAdjustLastPage();
        maxPagesLimit();
        noSplitMovesToNextPage();
        noSplitOversizeOnEmptyPage();
        oversizePrePaginates();
        emptyBlocksSkipped();
        findPageBoundaries();
        imagePageAnchors();
        reflowKeepsAnchor();
        realTextSanity();
        twoLineParagraphOnTinyPage();
    }

    private static void reflowKeepsAnchor() {
        // 改版心/页高后重排：锚点（旧页首字符）必须落在新页的字符区间内（改字体/边距不丢位置）
        Section s = sec(para(120), para(240), para(180), para(60), para(300));
        PageList a = Paginator.paginate(s, 100f, 100f, F, Integer.MAX_VALUE);
        check(a.size() >= 4, "reflow: 排版后至少 4 页 (got " + a.size() + ")");
        int anchor = a.pages.get(1).startOffset;
        check(anchor > 0, "reflow: 第二页起点 > 0");
        PageList b = Paginator.paginate(s, 80f, 70f, F, Integer.MAX_VALUE);
        check(b.size() > a.size(), "reflow: 变窄变矮后页数变多");
        int pi = b.findPage(anchor);
        Page p = b.pages.get(pi);
        check(p.startOffset <= anchor && anchor < p.endOffset,
                "reflow: 锚点落在新页区间 [" + p.startOffset + "," + p.endOffset + ") anchor=" + anchor);
        // 每页区间必须连续覆盖 flatText（无字符丢失）
        // 每页区间首尾相接：跨块时相差 1 个块间分隔符 '\n'（flatText 里的 '\n' 不属于任何行）
        int prevEnd = 0;
        for (Page pp : b.pages) {
            check(pp.startOffset - prevEnd <= 1, "reflow: 页间连续 start=" + pp.startOffset + " prevEnd=" + prevEnd);
            check(pp.endOffset > pp.startOffset, "reflow: 页非空");
            prevEnd = pp.endOffset;
        }
        check(prevEnd >= s.textLength() - 1, "reflow: 末页 endOffset 覆盖到 textLength-1 (got " + prevEnd + " / " + s.textLength() + ")");
    }

    private static void orphanMovesWholeBlock() {
        Section s = sec(para(20), para(20), para(20)); // 各 2 行
        PageList pl = Paginator.paginate(s, W, H, F, Integer.MAX_VALUE);
        eq(pl.size(), 2, "orphan: 2 pages");
        eq(pl.pages.get(0).pieces.size(), 2, "orphan: page0 has p1,p2");
        eq(pl.pages.get(1).pieces.size(), 1, "orphan: page1 has only p3");
        Page.Piece pc = pl.pages.get(1).pieces.get(0);
        eq(pc.blockIndex, 2, "orphan: p3 moved to next page");
        eq(pc.lineFrom, 0, "orphan: from line 0");
        eq(pc.lineTo, 1, "orphan: to line 1");
        near(pc.y, 0, 1e-3, "orphan: page top y");
        eq(pl.pages.get(0).startOffset, 0, "orphan: page0 start");
        eq(pl.pages.get(0).endOffset, 41, "orphan: page0 end (p2 lineEnd 41)");
    }

    private static void widowBorrowsLine() {
        Section s = sec(para(20), para(40)); // 2 行 + 4 行
        PageList pl = Paginator.paginate(s, W, H, F, Integer.MAX_VALUE);
        eq(pl.size(), 2, "widow: 2 pages");
        Page p0 = pl.pages.get(0);
        eq(p0.pieces.size(), 2, "widow: p0 has p1+p2");
        eq(p0.pieces.get(1).lineFrom, 0, "widow: p2 from 0");
        eq(p0.pieces.get(1).lineTo, 1, "widow: p2 only 2 lines on page0 (borrowed)");
        near(p0.pieces.get(1).y, 40, 1e-3, "widow: p2 y=40");
        Page p1 = pl.pages.get(1);
        eq(p1.pieces.size(), 1, "widow: p1 one piece");
        eq(p1.pieces.get(0).lineFrom, 2, "widow: p2 resumes at 2");
        eq(p1.pieces.get(0).lineTo, 3, "widow: p2 ends at 3");
    }

    private static void keepWithNextMovesGroup() {
        Paragraph p1 = para(40); // 4 行 → y=80
        Paragraph h = para(10);
        h.keepWithNext = true;
        Paragraph p2 = para(20);
        Section s = sec(p1, h, p2);
        PageList pl = Paginator.paginate(s, W, H, F, Integer.MAX_VALUE);
        eq(pl.size(), 2, "keepWithNext: 2 pages");
        eq(pl.pages.get(0).pieces.size(), 1, "keepWithNext: page0 only p1");
        eq(pl.pages.get(1).pieces.size(), 2, "keepWithNext: page1 heading+para");
        eq(pl.pages.get(1).pieces.get(0).blockIndex, 1, "keepWithNext: heading first");
        near(pl.pages.get(1).pieces.get(1).y, 20, 1e-3, "keepWithNext: p2 right after heading");
    }

    private static Heading heading(String text) {
        Heading h = new Heading(1);
        h.inlines.add(new TextRun(text, null));
        h.keepWithNext = true;
        return h;
    }

    private static void chapterTitleLayout() {
        // 章节标题（Heading）分页：默认「与下段同页」；「单独一页」时标题独占一页、正文下一页
        Section a = sec(heading("第一章 开始"), para(15)); // 标题 1 行 + 正文 2 行 = 60px，一页放得下
        PageList same = Paginator.paginate(a, W, H, F, Integer.MAX_VALUE);
        eq(same.size(), 1, "chapterTitle: default same page");
        eq(same.pages.get(0).pieces.get(0).blockIndex, 0, "chapterTitle: heading first on page");
        eq(same.pages.get(0).pieces.size(), 2, "chapterTitle: heading+para same page");

        PageList own = Paginator.paginate(a, W, H, F, Integer.MAX_VALUE, true);
        eq(own.size(), 2, "chapterTitle: own page → 2 pages");
        eq(own.pages.get(0).pieces.size(), 1, "chapterTitle: title page only heading");
        eq(own.pages.get(0).pieces.get(0).blockIndex, 0, "chapterTitle: title block index 0");
        eq(own.pages.get(1).pieces.get(0).blockIndex, 1, "chapterTitle: body starts page 2");
        near(own.pages.get(1).pieces.get(0).y, 0, 1e-3, "chapterTitle: body at page top");

        // 默认模式下：标题放页尾放不下「下段前 2 行」→ 标题和正文一起挪到下一页
        Section b = sec(para(40), heading("第二章 开始"), para(20));
        PageList pl = Paginator.paginate(b, W, H, F, Integer.MAX_VALUE);
        eq(pl.size(), 2, "chapterTitle: keepWithNext pushes group");
        eq(pl.pages.get(0).pieces.size(), 1, "chapterTitle: page0 only p1");
        eq(pl.pages.get(1).pieces.get(0).blockIndex, 1, "chapterTitle: page1 begins with heading");

        // 单独一页模式：正文之后的标题仍独占一页
        PageList pl2 = Paginator.paginate(b, W, H, F, Integer.MAX_VALUE, true);
        eq(pl2.size(), 3, "chapterTitle: own-page after body → 3 pages");
        eq(pl2.pages.get(1).pieces.size(), 1, "chapterTitle: own page for heading");
        eq(pl2.pages.get(1).pieces.get(0).blockIndex, 1, "chapterTitle: heading on its page");
        eq(pl2.pages.get(2).pieces.get(0).blockIndex, 2, "chapterTitle: para after title on next page");
    }

    private static void marginsCollapseAndPageTopDropsTopMargin() {
        Block p1 = para(10);
        p1.style.marginBottomEm = 10f;
        Block p2 = para(10);
        p2.style.marginTopEm = 30f;
        Block p3 = para(10);
        p3.style.marginTopEm = 4f;
        Block p4 = para(10);
        p4.style.marginTopEm = 30f;
        Section s = sec(p1, p2, p3, p4);
        PageList pl = Paginator.paginate(s, W, H, F, Integer.MAX_VALUE);
        eq(pl.size(), 2, "margin: 2 pages");
        Page p = pl.pages.get(0);
        eq(p.pieces.size(), 3, "margin: page0 has 3 blocks");
        near(p.pieces.get(0).y, 0, 1e-3, "margin: p1 y=0");
        near(p.pieces.get(1).y, 50, 1e-3, "margin: p2 y=20+max(10,30)=50");
        near(p.pieces.get(2).y, 74, 1e-3, "margin: p3 y=70+max(0,4)=74");
        Page q = pl.pages.get(1);
        near(q.pieces.get(0).y, 0, 1e-3, "margin: page top drops top margin");
    }

    private static void pageBreakBeforeAndPageBreak() {
        Paragraph a = para(10);
        Paragraph b = para(10);
        b.pageBreakBefore = true;
        Paragraph c = para(10);
        Paragraph d = para(10);
        Section s = sec(a, b, c, new com.freereader.android.core.ir.PageBreak(), d);
        PageList pl = Paginator.paginate(s, W, H, F, Integer.MAX_VALUE);
        eq(pl.size(), 3, "breaks: 3 pages");
        eq(pl.pages.get(0).pieces.size(), 1, "breaks: page0 = a");
        eq(pl.pages.get(1).pieces.size(), 2, "breaks: page1 = b,c");
        eq(pl.pages.get(2).pieces.size(), 1, "breaks: page2 = d");
        eq(pl.pages.get(2).pieces.get(0).blockIndex, 4, "breaks: d is block 4");
    }

    private static void longParagraphSpansPages() {
        Section s = sec(para(120)); // 12 行
        PageList pl = Paginator.paginate(s, W, H, F, Integer.MAX_VALUE);
        eq(pl.size(), 3, "long: 3 pages");
        eq(pl.pages.get(0).pieces.get(0).lineFrom, 0, "long: p0 from 0");
        eq(pl.pages.get(0).pieces.get(0).lineTo, 4, "long: p0 to 4");
        eq(pl.pages.get(1).pieces.get(0).lineFrom, 5, "long: p1 from 5");
        eq(pl.pages.get(1).pieces.get(0).lineTo, 9, "long: p1 to 9");
        eq(pl.pages.get(2).pieces.get(0).lineFrom, 10, "long: p2 from 10");
        eq(pl.pages.get(2).pieces.get(0).lineTo, 11, "long: p2 to 11");
        eq(pl.pages.get(0).startOffset, 0, "long: p0 startOffset");
        eq(pl.pages.get(0).endOffset, 50, "long: p0 endOffset");
        eq(pl.pages.get(1).startOffset, 50, "long: p1 startOffset");
        eq(pl.pages.get(1).endOffset, 100, "long: p1 endOffset");
        eq(pl.pages.get(2).startOffset, 100, "long: p2 startOffset");
        eq(pl.pages.get(2).endOffset, 120, "long: p2 endOffset");
        near(pl.pages.get(1).pieces.get(0).y, 0, 1e-3, "long: continuation y=0");
    }

    private static void widowAdjustLastPage() {
        Section s = sec(para(110)); // 11 行：5 + (5→4) + 2
        PageList pl = Paginator.paginate(s, W, H, F, Integer.MAX_VALUE);
        eq(pl.size(), 3, "widow11: 3 pages");
        eq(pl.pages.get(0).pieces.get(0).lineTo, 4, "widow11: p0 0..4");
        eq(pl.pages.get(1).pieces.get(0).lineFrom, 5, "widow11: p1 from 5");
        eq(pl.pages.get(1).pieces.get(0).lineTo, 8, "widow11: p1 to 8 (borrow 1)");
        eq(pl.pages.get(2).pieces.get(0).lineFrom, 9, "widow11: p2 from 9");
        eq(pl.pages.get(2).pieces.get(0).lineTo, 10, "widow11: p2 to 10");
    }

    private static void maxPagesLimit() {
        Section s = sec(para(120));
        PageList p2 = Paginator.paginate(s, W, H, F, 2);
        eq(p2.size(), 2, "maxPages=2 → 2 pages");
        eq(p2.complete ? 1 : 0, 0, "maxPages=2 → incomplete");
        PageList p3 = Paginator.paginate(s, W, H, F, 3);
        eq(p3.size(), 3, "maxPages=3 → 3 pages");
        eq(p3.complete ? 1 : 0, 1, "maxPages=3 → complete");
        PageList p1 = Paginator.paginate(s, W, H, F, 1);
        eq(p1.size(), 1, "maxPages=1 → 1 page");
        eq(p1.complete ? 1 : 0, 0, "maxPages=1 → incomplete");
        PageList p0 = Paginator.paginate(s, W, H, F, 0);
        eq(p0.size(), 0, "maxPages=0 → 0 pages");
        eq(p0.complete ? 1 : 0, 0, "maxPages=0 → incomplete");
    }

    private static void noSplitMovesToNextPage() {
        Paragraph a = para(20);
        Paragraph b = para(20);
        b.noSplit = true;
        Section s = sec(a, b);
        PageList pl = Paginator.paginate(s, W, 60f, F, Integer.MAX_VALUE); // 仅 3 行
        eq(pl.size(), 2, "noSplit: 2 pages");
        eq(pl.pages.get(0).pieces.size(), 1, "noSplit: page0 only a");
        eq(pl.pages.get(1).pieces.size(), 1, "noSplit: page1 b whole");
        eq(pl.pages.get(1).pieces.get(0).lineFrom, 0, "noSplit: b from 0");
        eq(pl.pages.get(1).pieces.get(0).lineTo, 1, "noSplit: b to 1");
    }

    private static void noSplitOversizeOnEmptyPage() {
        Paragraph b = para(40); // 4 行
        b.noSplit = true;
        Section s = sec(b);
        PageList pl = Paginator.paginate(s, W, 60f, F, Integer.MAX_VALUE);
        eq(pl.size(), 1, "noSplit over: 1 page");
        eq(pl.pages.get(0).pieces.get(0).lineFrom, 0, "noSplit over: from 0");
        eq(pl.pages.get(0).pieces.get(0).lineTo, 3, "noSplit over: forced all 4 lines");
    }

    private static void oversizePrePaginates() {
        Pre pre = new Pre();
        pre.noSplit = true;
        pre.text = "123456789\n".repeat(5) + "123456789";
        Section s = sec(pre);
        PageList pl = Paginator.paginate(s, W, 60f, F, Integer.MAX_VALUE);
        eq(pl.size(), 2, "oversize pre: 6 lines split across two 3-line pages");
        int line = 0;
        for (Page p : pl.pages) {
            Page.Piece pc = p.pieces.get(0);
            eq(pc.lineFrom, line, "oversize pre: no missed or repeated lines");
            eq(pc.lineTo, line + 2, "oversize pre: fits the page");
            line = pc.lineTo + 1;
        }
        eq(line, 6, "oversize pre: all lines visible");
        pre.text = "123456789\n123456789";
        pl = Paginator.paginate(sec(para(20), pre), W, 60f, F, Integer.MAX_VALUE);
        eq(pl.pages.get(1).pieces.get(0).lineFrom, 0, "short pre still moves as a whole");
    }

    private static void emptyBlocksSkipped() {
        Section s = sec(para(10), new Empty(), para(10));
        PageList pl = Paginator.paginate(s, W, H, F, Integer.MAX_VALUE);
        eq(pl.size(), 1, "empty: 1 page");
        eq(pl.pages.get(0).pieces.size(), 2, "empty: empty block skipped");
    }

    private static void findPageBoundaries() {
        Section s = sec(para(120));
        PageList pl = Paginator.paginate(s, W, H, F, Integer.MAX_VALUE);
        eq(pl.findPage(0), 0, "findPage(0)=0");
        eq(pl.findPage(49), 0, "findPage(49)=0");
        eq(pl.findPage(50), 1, "findPage(50)=1");
        eq(pl.findPage(99), 1, "findPage(99)=1");
        eq(pl.findPage(100), 2, "findPage(100)=2");
        eq(pl.findPage(119), 2, "findPage(119)=2");
        eq(pl.findPage(999), 2, "findPage(999)=last");
    }

    private static void imagePageAnchors() {
        Section s = sec(new ImageBlock(), new ImageBlock(), para(10));
        BlockLayoutFactory images = new BlockLayoutFactory() {
            public float marginTop(Block b) { return 0; }
            public float marginBottom(Block b) { return 0; }
            public BlockLayout layout(Block b, float width) {
                if (!(b instanceof ImageBlock)) return F.layout(b, width);
                return new BlockLayout() {
                    public int lineCount() { return 1; }
                    public int lineStart(int i) { return 0; }
                    public int lineEnd(int i) { return 0; }
                    public float lineTop(int i) { return 0; }
                    public float lineBottom(int i) { return H; }
                };
            }
        };
        PageList pages = Paginator.paginate(s, W, H, images, Integer.MAX_VALUE);
        eq(pages.size(), 3, "two full-page images then text");
        for (int i = 0; i < pages.size(); i++) {
            Page page = pages.pages.get(i);
            eq(pages.findPage(page.startOffset), i, "restore page from saved anchor");
            check(page.startOffset < page.endOffset && page.endOffset <= s.textLength(),
                    "each image has an anchor in flatText");
        }
    }

    private static void twoLineParagraphOnTinyPage() {
        // 页只能放 2 行、段落 3 行：1/2 或 2/1 都违反一条规则；不允许死循环
        Section s = sec(para(30));
        PageList pl = Paginator.paginate(s, W, 40f, F, Integer.MAX_VALUE);
        eq(pl.size(), 2, "tiny: 2 pages");
        eq(pl.pages.get(0).pieces.get(0).lineTo, 0, "tiny: 1 line then 2");
        eq(pl.pages.get(1).pieces.get(0).lineFrom, 1, "tiny: resumes at 1");
        eq(pl.pages.get(1).pieces.get(0).lineTo, 2, "tiny: to 2");
    }

    private static void realTextSanity() {
        String text = "第一章 测试\n" + repeat("这是一个用于验证分页的段落，里面有中文标点和 English words 混排。", 6) + "\n"
                + repeat("短段。", 1) + "\n" + "第二章 继续\n" + repeat("另一章的内容，读起来应该自然。", 9) + "\n";
        com.freereader.android.core.ir.Book book = TxtParser.parseText(text, "测试书");
        eq(book.sections.size(), 2, "real: 2 sections");
        int totalPages = 0;
        for (Section s : book.sections) {
            PageList pl = Paginator.paginate(s, W, H, F, Integer.MAX_VALUE);
            checkPages(pl, s);
            totalPages += pl.size();
        }
        eq(totalPages >= 4 ? 1 : 0, 1, "real: at least 4 pages");
    }

    private static void checkPages(PageList pl, Section s) {
        eq(pl.complete ? 1 : 0, 1, "real: complete");
        int lastEnd = -1;
        for (int i = 0; i < pl.size(); i++) {
            Page p = pl.pages.get(i);
            eq(p.pieces.isEmpty() ? 0 : 1, 1, "real: page " + i + " not empty");
            eq(p.startOffset, p.pieces.get(0).startOffset, "real: page " + i + " startOffset");
            eq(p.endOffset, p.pieces.get(p.pieces.size() - 1).endOffset, "real: page " + i + " endOffset");
            if (lastEnd >= 0) {
                eq(p.startOffset >= lastEnd ? 1 : 0, 1, "real: page " + i + " starts after previous end");
            }
            lastEnd = p.endOffset;
            for (Page.Piece pc : p.pieces) {
                eq(pc.lineTo >= pc.lineFrom ? 1 : 0, 1, "real: piece line range");
                eq(pc.blockIndex >= 0 && pc.blockIndex < s.blocks.size() ? 1 : 0, 1, "real: piece block index");
                eq(pc.endOffset >= pc.startOffset ? 1 : 0, 1, "real: piece offsets");
            }
        }
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }
}
