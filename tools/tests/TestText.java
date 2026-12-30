package com.freereader.android.core.tests;

import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.Book;
import com.freereader.android.core.ir.Heading;
import com.freereader.android.core.ir.Style;
import com.freereader.android.core.ir.Paragraph;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.ir.TextRun;
import com.freereader.android.core.text.ChapterSplit;
import com.freereader.android.core.text.TextNorm;
import com.freereader.android.core.text.TxtParser;

import java.util.List;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

public final class TestText {

    private TestText() {
    }

    public static void run() {
        norm();
        chapterSplit();
        txtParser();
        longParagraph();
        sectionFinish();
    }

    private static void norm() {
        eq(TextNorm.normalize("\uFEFFa\r\nb\rc\u2028d\u00A0e\u200Bf"), "a\nb\nc\nd ef", "TextNorm");
        eq(TextNorm.normalize(""), "", "TextNorm empty");
        eq(TextNorm.normalize("\r\n\r\n"), "\n\n", "TextNorm crlf only");
    }

    private static void chapterSplit() {
        check(ChapterSplit.isHeading("第一章 开始"), "heading 第一章");
        check(ChapterSplit.isHeading("第12节"), "heading 第12节");
        check(ChapterSplit.isHeading("Chapter 3 The End"), "heading Chapter 3");
        check(ChapterSplit.isHeading("         楔子"), "heading 楔子");
        check(ChapterSplit.isHeading("番外一"), "heading 番外一");
        check(!ChapterSplit.isHeading("第一章 开始的故事。"), "not heading: ends with 。");
        check(!ChapterSplit.isHeading("他站在第一章开始的地方"), "not heading: prose");
        check(!ChapterSplit.isHeading("这是正文第一段"), "not heading: body");
        check(!ChapterSplit.isHeading(""), "not heading: empty");

        List<ChapterSplit.Chapter> chs = ChapterSplit.split(
                "前言内容\n第一章 开始\n内容A\n内容B\n第二章 继续\n内容C\n");
        eq(chs.size(), 3, "split: 3 chapters");
        eq(chs.get(0).title, "", "split: preamble no title");
        eq(chs.get(0).text, "前言内容\n", "split: preamble text");
        eq(chs.get(1).title, "第一章 开始", "split: ch1 title");
        eq(chs.get(1).text, "内容A\n内容B\n", "split: ch1 text");
        eq(chs.get(2).title, "第二章 继续", "split: ch2 title");
        eq(chs.get(2).text, "内容C\n", "split: ch2 text");

        StringBuilder big = new StringBuilder();
        String line = repeatX(100);
        for (int i = 0; i < 1485; i++) big.append(line).append('\n'); // 150000 字符
        List<ChapterSplit.Chapter> parts = ChapterSplit.split(big.toString());
        eq(parts.size(), 3, "split: big → 3 sections");
        eq(parts.get(0).tocEntry ? 1 : 0, 1, "split: first part toc");
        eq(parts.get(1).tocEntry ? 1 : 0, 0, "split: continuation not toc");
        eq(parts.get(2).tocEntry ? 1 : 0, 0, "split: continuation2 not toc");
        for (ChapterSplit.Chapter c : parts) {
            check(c.text.length() <= ChapterSplit.MAX_SECTION_CHARS, "split: part ≤ 64K (got " + c.text.length() + ")");
        }
        eq(parts.get(0).text.length() + parts.get(1).text.length() + parts.get(2).text.length(),
                big.length(), "split: total text preserved");
        String wide = repeatX(ChapterSplit.MAX_SECTION_CHARS - 1) + "𠮷甲";
        List<ChapterSplit.Chapter> hard = ChapterSplit.split(wide);
        check(hard.size() == 2 && hard.get(1).text.startsWith("𠮷甲"), "split: 64K 硬切不拆代理对");
        List<ChapterSplit.Chapter> exact = ChapterSplit.split(repeatX(ChapterSplit.MAX_SECTION_CHARS));
        check(exact.size() == 1 && exact.get(0).text.length() <= ChapterSplit.MAX_SECTION_CHARS,
                "split: 恰好 64K 不追加越界换行或空节");
    }

    private static void txtParser() {
        Book b = TxtParser.parseText("书名：测试书\n作者：张三\n\n第一章 开始\n段一\n段二\n第二章 继续\n段三\n", "原始文件名");
        eq(b.title, "测试书", "txt: title from meta line");
        eq(b.author, "张三", "txt: author from meta line");
        eq(b.format, "TXT", "txt: format");
        eq(b.sections.size(), 2, "txt: 2 sections");
        eq(b.sections.get(0).title, "第一章 开始", "txt: section0 title");
        // 章标题渲染在正文前：blocks[0] 是加粗居中的 Heading，其余是正文段落
        eq(b.sections.get(0).blocks.size(), 3, "txt: heading + 2 paragraphs");
        check(b.sections.get(0).blocks.get(0) instanceof Heading, "txt: first block is heading");
        Heading h0 = (Heading) b.sections.get(0).blocks.get(0);
        eq(h0.plainText(), "第一章 开始", "txt: heading text = chapter title");
        eq(h0.style.weight, 700, "txt: heading bold");
        eq(h0.style.align, Style.ALIGN_CENTER, "txt: heading centered");
        check(h0.keepWithNext, "txt: heading keepWithNext");
        check(h0.inlines.size() == 1 && h0.inlines.get(0) instanceof TextRun, "txt: heading text run");
        eq(b.sections.get(0).blocks.get(1).plainText(), "段一", "txt: paragraph0");
        eq(b.sections.get(0).blocks.get(2).plainText(), "段二", "txt: paragraph1");
        eq(b.sections.get(1).title, "第二章 继续", "txt: section1 title");
        check(b.sections.get(1).blocks.get(0) instanceof Heading
                && "第二章 继续".equals(b.sections.get(1).blocks.get(0).plainText()), "txt: section1 heading");
        eq(b.sections.get(1).blocks.get(1).plainText(), "段三", "txt: section1 paragraph");
        for (Section s : b.sections) {
            for (int bi = 0; bi < s.blocks.size(); bi++) {
                Block blk = s.blocks.get(bi);
                if (bi == 0) {
                    check(blk instanceof Heading, "txt: blocks[0] is heading");
                    continue;
                }
                check(blk instanceof Paragraph, "txt: rest blocks are paragraphs");
                Paragraph p = (Paragraph) blk;
                eq(p.inlines.size(), 1, "txt: 1 text run");
                check(p.inlines.get(0) instanceof TextRun, "txt: TextRun");
            }
        }

        Book ind = TxtParser.parseText("\u3000\u3000第一段\n  第二段\n第三段\n", "T");
        eq(ind.sections.size(), 1, "indent: 1 section");
        eq(ind.sections.get(0).blocks.size(), 3, "indent: 3 paragraphs");
        eq(ind.sections.get(0).blocks.get(0).plainText(), "第一段", "indent: fullwidth stripped");
        eq(ind.sections.get(0).blocks.get(1).plainText(), "第二段", "indent: 2 spaces stripped");
        eq(ind.sections.get(0).blocks.get(2).plainText(), "第三段", "indent: no indent");

        Book pre = TxtParser.parseText("序言一段。\n第一章 开始\n正文。\n", "我的书");
        eq(pre.sections.size(), 2, "preamble: 2 sections");
        eq(pre.sections.get(0).title, "我的书", "preamble: title = book title");
        eq(pre.sections.get(0).blocks.get(0).plainText(), "序言一段。", "preamble: paragraph");
        eq(pre.sections.get(1).title, "第一章 开始", "preamble: chapter after");

        Book empty = TxtParser.parseText("   \n\n", "T");
        eq(empty.sections.size(), 1, "empty: 1 section");
        eq(empty.sections.get(0).blocks.size(), 0, "empty: no blocks");
        eq(empty.totalChars(), 0, "empty: 0 chars");

        Book authorLater = TxtParser.parseText("第一章 x\n作者：不是元数据\n", "T");
        eq(authorLater.author, "", "author: not scanned past heading");
        eq(authorLater.sections.get(0).blocks.get(1).plainText(), "作者：不是元数据", "author: kept as body");

        Book noHead = TxtParser.parseText("只有一段正文。\n", "书名甲");
        eq(noHead.sections.size(), 1, "no heading: 1 section");
        eq(noHead.sections.get(0).title, "书名甲", "no heading: section title = book title");

        // 只有标题没正文的空章（书前目录连续章节标题会出现）不生成空节 → 不会翻到「没有可显示的内容」
        Book toc = TxtParser.parseText("第一章 甲\n第二章 乙\n第三章 丙\n第一章 甲\n正文一\n第二章 乙\n正文二\n", "T");
        eq(toc.sections.size(), 2, "toc: empty chapters dropped");
        eq(toc.sections.get(0).title, "第一章 甲", "toc: section0 title");
        eq(toc.sections.get(0).blocks.size(), 2, "toc: section0 heading + body");
        eq(toc.sections.get(0).blocks.get(0).plainText(), "第一章 甲", "toc: section0 heading");
        eq(toc.sections.get(0).blocks.get(1).plainText(), "正文一", "toc: section0 text");
        eq(toc.sections.get(1).title, "第二章 乙", "toc: section1 title");
        eq(toc.sections.get(1).blocks.get(1).plainText(), "正文二", "toc: section1 text");

        // 目录区里的标题行不当分节：目录后的正文不能被挂到目录最后一章（否则下一章开头缺内容）
        Book toc2 = TxtParser.parseText(
                "目录\n第一部 地球往事\n第1章 科学边界\n第2章 台球\n\n"
                        + "第一部 地球往事\n第1章 科学边界\n\n汪淼觉得，来找他的这四个人是一个奇怪的组合。\n\n"
                        + "第2章 台球\n\n汪淼坐在丁仪的旁边。\n", "三体");
        eq(toc2.sections.size(), 2, "toc marker: 2 real chapters: " + toc2.sections.size());
        eq(toc2.sections.get(0).title, "第1章 科学边界", "toc marker: chapter1 title");
        eq(toc2.sections.get(0).blocks.get(1).plainText(),
                "汪淼觉得，来找他的这四个人是一个奇怪的组合。", "toc marker: chapter1 body keeps first paragraph");
        eq(toc2.sections.get(1).title, "第2章 台球", "toc marker: chapter2 title");
        eq(toc2.sections.get(1).blocks.get(1).plainText(),
                "汪淼坐在丁仪的旁边。", "toc marker: chapter2 body");

        Book shortBook = TxtParser.parseText("目录\n1. 春\n2. 夏\n第一章 春\n天亮了。\n他起身。\n第二章 夏\n下雨了。", "书");
        eq(shortBook.sections.size(), 2, "编号目录后保留短章");
        eq(shortBook.sections.get(0).flatText, "第一章 春\n天亮了。\n他起身。\n", "短句正文不属于目录");
        eq(shortBook.sections.get(shortBook.sections.size() - 1).flatText, "第二章 夏\n下雨了。\n", "保留末尾单行正文");
        Book poem = TxtParser.parseText("目录\n春日\n风吹过\n灯亮了", "诗");
        check(poem.sections.get(0).flatText.contains("春日\n风吹过\n灯亮了"), "无法证明是目录时保留短行");
        Book single = TxtParser.parseText("目录\n第一章 甲\n「走！」", "书");
        eq(single.sections.get(0).flatText, "第一章 甲\n「走！」\n", "不删除没有重复的正文标题和对话");

        // 无目录标记：连续标题串（目录堆叠）+ 串尾重复标题是正文标题
        Book toc3 = TxtParser.parseText(
                "第1章 甲\n第2章 乙\n第3章 丙\n第1章 甲\n甲的开头正文\n第2章 乙\n乙的开头正文\n", "书");
        eq(toc3.sections.size(), 2, "toc run: 2 chapters");
        eq(toc3.sections.get(0).title, "第1章 甲", "toc run: title0");
        eq(toc3.sections.get(0).blocks.get(1).plainText(), "甲的开头正文", "toc run: body0 starts at chapter head");
        eq(toc3.sections.get(1).blocks.get(1).plainText(), "乙的开头正文", "toc run: body1");

        // 卷标题紧跟章标题：卷名降级为文本，章标题仍分节
        Book vol = TxtParser.parseText("第一卷 地球往事\n第一章 开始\n正文一\n", "书");
        eq(vol.sections.size(), 2, "volume+chapter: 2 sections");
        eq(vol.sections.get(1).title, "第一章 开始", "volume+chapter: chapter title");
        eq(vol.sections.get(1).blocks.get(1).plainText(), "正文一", "volume+chapter: chapter body");
        eq(vol.sections.get(0).blocks.get(0).plainText(), "第一卷 地球往事", "volume+chapter: volume line kept as text (no real title)");

        // readableSection：跳过空节（正反方向），有内容就留在原地，全空返回 -1
        Book rb = new Book();
        Section e0 = new Section();
        e0.title = "空章0";
        e0.finish();
        Section c1 = new Section();
        c1.title = "章1";
        Paragraph p1 = new Paragraph();
        p1.inlines.add(new TextRun("甲", null));
        c1.blocks.add(p1);
        c1.finish();
        Section e2 = new Section();
        e2.title = "空章2";
        e2.finish();
        Section c3 = new Section();
        c3.title = "章3";
        Paragraph p3 = new Paragraph();
        p3.inlines.add(new TextRun("乙", null));
        c3.blocks.add(p3);
        c3.finish();
        rb.sections.add(e0);
        rb.sections.add(c1);
        rb.sections.add(e2);
        rb.sections.add(c3);
        eq(rb.readableSection(0, 1), 1, "readable: skips empty forward from 0");
        eq(rb.readableSection(2, 1), 3, "readable: skips empty forward from 2");
        eq(rb.readableSection(2, -1), 1, "readable: skips empty backward from 2");
        eq(rb.readableSection(1, 1), 1, "readable: stays on non-empty");
        eq(rb.readableSection(3, 1), 3, "readable: last non-empty stays");
        check(!Book.hasContent(e0) && Book.hasContent(c1), "hasContent empty vs text");
        Book allEmpty = new Book();
        allEmpty.sections.add(e0);
        eq(allEmpty.readableSection(0, 1), -1, "readable: all empty → -1");
        eq(new Book().readableSection(0, 1), -1, "readable: no sections → -1");
    }

    private static void longParagraph() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            sb.append(repeatX(99)).append('。'); // 100 字符一句 → 20000 字符
        }
        String p = sb.toString();
        eq(p.length(), 20000, "long: fixture length");
        List<String> parts = TxtParser.splitLongParagraph(p);
        eq(parts.size(), 3, "long: 20000 → 3 parts");
        int sum = 0;
        for (String s : parts) {
            check(s.length() <= TxtParser.MAX_PARAGRAPH_CHARS, "long: part ≤ 8000 (" + s.length() + ")");
            sum += s.length();
        }
        eq(sum, 20000, "long: length preserved");

        Book b = TxtParser.parseText(p + "\n", "T");
        Section s = b.sections.get(0);
        eq(s.blocks.size(), 3, "long: 3 blocks in section");
        eq(s.blocks.get(0).softSplit ? 1 : 0, 0, "long: first not softSplit");
        eq(s.blocks.get(1).softSplit ? 1 : 0, 1, "long: second softSplit");
        eq(s.blocks.get(2).softSplit ? 1 : 0, 1, "long: third softSplit");
        eq(s.blocks.get(0).flatStart, 0, "long: flatStart0");
        eq(s.blocks.get(1).flatStart, parts.get(0).length() + 1, "long: flatStart1 (含块间分隔符)");
        eq(s.blocks.get(2).flatStart, parts.get(0).length() + parts.get(1).length() + 2, "long: flatStart2");
    }

    private static void sectionFinish() {
        Section s = new Section();
        Paragraph a = TestUtil.para("abc");
        Paragraph b = TestUtil.para("de");
        s.blocks.add(a);
        s.blocks.add(b);
        s.finish();
        eq(s.flatText, "abc\nde\n", "finish: flatText");
        eq(a.flatStart, 0, "finish: a.flatStart");
        eq(a.flatLength, 3, "finish: a.flatLength");
        eq(b.flatStart, 4, "finish: b.flatStart");
        eq(b.flatLength, 2, "finish: b.flatLength");
        eq(s.textLength(), 7, "finish: textLength");
    }

    private static String repeatX(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append('汉');
        return sb.toString();
    }
}
