package com.freereader.android.core.tests;

import com.freereader.android.core.text.MarkdownText;

import java.util.List;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

/** Markdown 解析断言（AI 回复渲染用）。 */
public final class TestMarkdown {

    private TestMarkdown() {
    }

    public static void run() {
        inline();
        blocks();
        links();
        lists();
        tablesAndEscapes();
        plainText();
    }

    private static MarkdownText.Span find(List<MarkdownText.Span> spans, String text) {
        for (MarkdownText.Span s : spans) if (text.equals(s.text)) return s;
        return null;
    }

    private static void inline() {
        List<MarkdownText.Block> bs = MarkdownText.parse("这是 **加粗** 和 *斜体* 以及 ~~删除~~ 和 `code()` 结尾");
        eq(bs.size(), 1, "md inline: one block");
        MarkdownText.Block b = bs.get(0);
        eq(b.kind, MarkdownText.P, "md inline: paragraph");
        MarkdownText.Span bold = find(b.spans, "加粗");
        check(bold != null && bold.bold && !bold.italic, "md inline: bold span");
        MarkdownText.Span italic = find(b.spans, "斜体");
        check(italic != null && italic.italic && !italic.bold, "md inline: italic span");
        MarkdownText.Span strike = find(b.spans, "删除");
        check(strike != null && strike.strike, "md inline: strike span");
        MarkdownText.Span code = find(b.spans, "code()");
        check(code != null && code.code, "md inline: code span");
        eq(b.text(), "这是 加粗 和 斜体 以及 删除 和 code() 结尾", "md inline: text preserved");

        // 粗斜体 / 下划线写法
        MarkdownText.Block bi = MarkdownText.parse("***粗斜*** 与 __粗__ 与 _斜_").get(0);
        MarkdownText.Span s1 = find(bi.spans, "粗斜");
        check(s1 != null && s1.bold && s1.italic, "md inline: bold+italic");
        MarkdownText.Span s2 = find(bi.spans, "粗");
        check(s2 != null && s2.bold, "md inline: __ bold");
        MarkdownText.Span s3 = find(bi.spans, "斜");
        check(s3 != null && s3.italic, "md inline: _ italic");
        // 词内下划线不斜体；中文强调正常
        MarkdownText.Block snake = MarkdownText.parse("name_a_b 不是斜体").get(0);
        check(find(snake.spans, "name_a_b 不是斜体") != null, "md inline: snake_case literal");
        MarkdownText.Block cn = MarkdownText.parse("**看这里**很重要").get(0);
        check(find(cn.spans, "看这里") != null && find(cn.spans, "看这里").bold, "md inline: bold chinese");
        // 未闭合标记按字面
        MarkdownText.Block bad = MarkdownText.parse("这里有 ** 没闭合").get(0);
        check(bad.text().contains("**"), "md inline: unclosed marker literal: " + bad.text());
    }

    private static void blocks() {
        String md = "# 大标题\n\n正文一段\n第二行\n\n## 二级\n\n```java\nint x = 1;\n  indented();\n```\n\n---\n\n> 引用一\n> 引用二\n";
        List<MarkdownText.Block> bs = MarkdownText.parse(md);
        eq(bs.get(0).kind, MarkdownText.H, "md blocks: heading");
        eq(bs.get(0).level, 1, "md blocks: h1 level");
        eq(bs.get(0).text(), "大标题", "md blocks: h1 text");
        eq(bs.get(1).kind, MarkdownText.P, "md blocks: paragraph");
        eq(bs.get(1).text(), "正文一段\n第二行", "md blocks: paragraph keeps line breaks");
        eq(bs.get(2).kind, MarkdownText.H, "md blocks: h2");
        eq(bs.get(2).level, 2, "md blocks: h2 level");
        eq(bs.get(3).kind, MarkdownText.CODE, "md blocks: code block");
        eq(bs.get(3).text(), "int x = 1;\n  indented();", "md blocks: code preserved");
        check(bs.get(3).spans.get(0).code, "md blocks: code span flagged");
        eq(bs.get(4).kind, MarkdownText.HR, "md blocks: hr");
        eq(bs.get(5).kind, MarkdownText.QUOTE, "md blocks: quote");
        eq(bs.get(5).text(), "引用一\n引用二", "md blocks: quote merged lines");
        // 代码块内不解析 markdown
        MarkdownText.Block code = MarkdownText.parse("```\n**not bold**\n[x](y)\n```").get(0);
        eq(code.kind, MarkdownText.CODE, "md blocks: code only");
        check(code.text().contains("**not bold**"), "md blocks: code literal");
        // 未闭合围栏吃到结尾
        MarkdownText.Block unclosed = MarkdownText.parse("```\nabc\ndef").get(0);
        eq(unclosed.kind, MarkdownText.CODE, "md blocks: unclosed fence is code");
        eq(unclosed.text(), "abc\ndef", "md blocks: unclosed fence body");
    }

    private static void links() {
        MarkdownText.Block b = MarkdownText.parse("看 [官网 **说明**](https://example.org/a?b=1) 和 <https://x.test> 以及 https://foo.bar/baz。").get(0);
        MarkdownText.Span linkText = find(b.spans, "官网 ");
        check(linkText != null && "https://example.org/a?b=1".equals(linkText.link), "md links: markdown link url");
        MarkdownText.Span boldInLink = find(b.spans, "说明");
        check(boldInLink != null && boldInLink.bold && "https://example.org/a?b=1".equals(boldInLink.link), "md links: styled inside link");
        MarkdownText.Span auto = find(b.spans, "https://x.test");
        check(auto != null && "https://x.test".equals(auto.link), "md links: autolink");
        MarkdownText.Span bare = find(b.spans, "https://foo.bar/baz");
        check(bare != null && "https://foo.bar/baz".equals(bare.link), "md links: bare url trim punctuation");
        MarkdownText.Block img = MarkdownText.parse("![封面图](https://img.test/c.jpg)").get(0);
        MarkdownText.Span im = find(img.spans, "[图片: 封面图]");
        check(im != null && "https://img.test/c.jpg".equals(im.link), "md links: image placeholder with link");
        MarkdownText.Block empty = MarkdownText.parse("[](https://a.test)").get(0);
        check(empty.text().isEmpty() || empty.spans.isEmpty(), "md links: empty link text tolerated");
    }

    private static void lists() {
        List<MarkdownText.Block> bs = MarkdownText.parse("- 第一项\n- 第二项\n  - 子项\n1. 有序一\n2. 有序二\n- [ ] 待办\n- [x] 完成\n");
        eq(bs.get(0).kind, MarkdownText.ITEM, "md lists: item kind");
        eq(bs.get(0).marker, "• ", "md lists: bullet marker");
        eq(bs.get(0).text(), "第一项", "md lists: item text");
        eq(bs.get(1).text(), "第二项", "md lists: second item");
        eq(bs.get(2).level, 1, "md lists: nested level");
        eq(bs.get(2).text(), "子项", "md lists: nested text");
        eq(bs.get(3).marker, "1. ", "md lists: ordered marker");
        eq(bs.get(4).marker, "2. ", "md lists: ordered second marker");
        eq(bs.get(5).marker, "☐ ", "md lists: todo unchecked");
        eq(bs.get(5).text(), "待办", "md lists: todo text");
        eq(bs.get(6).marker, "☑ ", "md lists: todo checked");
        // 续行并入同项
        List<MarkdownText.Block> cont = MarkdownText.parse("- 第一行\n  接着写第二行\n- 下一项");
        eq(cont.size(), 2, "md lists: continuation merged");
        eq(cont.get(0).text(), "第一行\n接着写第二行", "md lists: continuation text");
    }

    private static void tablesAndEscapes() {
        String md = "| 书名 | 作者 |\n| --- | --- |\n| 三体 | 刘慈欣 |\n| 呐喊 | 鲁迅 |\n";
        List<MarkdownText.Block> bs = MarkdownText.parse(md);
        eq(bs.size(), 3, "md table: header + 2 rows (separator dropped)");
        eq(bs.get(0).text(), "书名 | 作者", "md table: header text");
        MarkdownText.Span h = find(bs.get(0).spans, "书名");
        check(h != null && h.bold, "md table: header bold");
        eq(bs.get(1).text(), "三体 | 刘慈欣", "md table: row text");
        eq(bs.get(2).text(), "呐喊 | 鲁迅", "md table: row2 text");
        // 转义
        MarkdownText.Block esc = MarkdownText.parse("\\*不是斜体\\*").get(0);
        eq(esc.text(), "*不是斜体*", "md escape: literal stars");
        MarkdownText.Span st = find(esc.spans, "*不是斜体*");
        check(st != null && !st.italic, "md escape: not italic");
        // <br> 变换行，其它 HTML 标签丢弃
        MarkdownText.Block br = MarkdownText.parse("第一行<br>第二行 <b>粗</b>").get(0);
        check(br.text().contains("\n第二行"), "md html: br newline: " + br.text());
        check(br.text().contains("粗") && !br.text().contains("<b>"), "md html: tags stripped: " + br.text());
    }

    private static void plainText() {
        String plain = MarkdownText.plain("# 标题\n\n- **重点**\n- 普通\n\n> 引用\n\n---\n\n文案 [链接](https://a.test)");
        check(plain.contains("标题"), "md plain: heading text");
        check(plain.contains("• 重点"), "md plain: bullet marker: " + plain);
        check(plain.contains("• 普通"), "md plain: bullet plain");
        check(plain.contains("> 引用"), "md plain: quote marker");
        check(plain.contains("---"), "md plain: hr");
        check(plain.contains("文案 链接"), "md plain: link text only");
        check(!plain.contains("**") && !plain.contains("https://a.test"), "md plain: no markup: " + plain);
        eq(MarkdownText.parse(null).size(), 0, "md: null empty");
        eq(MarkdownText.parse("").size(), 0, "md: empty string");
        eq(MarkdownText.plain(null), "", "md plain: null");
    }
}
