package com.freereader.android.core.text;

import com.freereader.android.core.ir.Book;
import com.freereader.android.core.ir.Heading;
import com.freereader.android.core.ir.Paragraph;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.ir.Style;
import com.freereader.android.core.ir.TextRun;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TXT → IR。
 * - 编码识别后解码、规范化换行
 * - 开头若干行里识别「作者：/书名：」
 * - 章节切分（ChapterSplit）+ 超长段落软拆（> MAX_PARAGRAPH_CHARS 按句末拆成多块，后续块 softSplit）
 * - 行 → 段落；剥掉手工首行缩进（全角空格/≥2 半角空格/tab），缩进交给用户排版设置
 */
public final class TxtParser {

    public static final int MAX_PARAGRAPH_CHARS = 8000;

    private static final Pattern AUTHOR = Pattern.compile("^\\s*(?:作者|著)\\s*[:：]\\s*(.{1,40})$");
    private static final Pattern TITLE = Pattern.compile("^\\s*(?:书名|标题)\\s*[:：]\\s*(.{1,60})$");

    private TxtParser() {
    }

    public static Book parse(byte[] data, String defaultTitle) {
        String text = EncodingDetect.decodeText(data);
        return parseText(text, defaultTitle);
    }

    public static Book parseText(String raw, String defaultTitle) {
        String text = TextNorm.normalize(raw);
        String[] lines = text.split("\n", -1);
        String title = defaultTitle == null ? "" : defaultTitle.trim();
        String author = "";

        int scanLimit = Math.min(lines.length, 40);
        for (int i = 0; i < scanLimit; i++) {
            String t = lines[i].trim();
            if (t.isEmpty()) continue;
            if (ChapterSplit.isHeading(t)) break;
            Matcher ma = AUTHOR.matcher(t);
            if (ma.matches() && author.isEmpty()) {
                author = ma.group(1).trim();
                lines[i] = "";
                continue;
            }
            Matcher mt = TITLE.matcher(t);
            if (mt.matches()) {
                title = mt.group(1).trim();
                lines[i] = "";
            }
        }

        StringBuilder joined = new StringBuilder(text.length());
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) joined.append('\n');
            joined.append(lines[i]);
        }

        List<ChapterSplit.Chapter> chapters = ChapterSplit.split(joined.toString());
        Book book = new Book();
        book.title = title;
        book.author = author;
        book.format = "TXT";

        for (ChapterSplit.Chapter ch : chapters) {
            Section sec = new Section();
            sec.id = "s" + book.sections.size();
            sec.title = ch.title.isEmpty() ? (title.isEmpty() ? "正文" : title) : ch.title;
            sec.tocEntry = ch.tocEntry;
            String[] plines = ch.text.split("\n", -1);
            for (String line : plines) {
                String p = stripIndent(line);
                if (p.isEmpty()) continue;
                List<String> parts = splitLongParagraph(p);
                for (int k = 0; k < parts.size(); k++) {
                    Paragraph para = new Paragraph();
                    para.inlines.add(new TextRun(parts.get(k), null));
                    para.softSplit = k > 0;
                    sec.blocks.add(para);
                }
            }
            // 只有标题没正文的章（目录行、空章）不生成空节，否则翻到那节会显示“没有可显示的内容”
            if (sec.blocks.isEmpty()) continue;
            // 章标题渲染在正文前：加粗居中的 Heading 块（默认与下段同页；设为「单独一页」时分页器会另起一页）
            if (!ch.title.isEmpty()) {
                Heading h = new Heading(1);
                Style hs = new Style();
                hs.weight = 700;
                hs.align = Style.ALIGN_CENTER;
                hs.sizeEm = 1.15f;
                hs.marginTopEm = 0.6f;
                hs.marginBottomEm = 0.8f;
                h.style = hs;
                h.keepWithNext = true;
                Style rs = new Style();
                rs.weight = 700;
                h.inlines.add(new TextRun(ch.title, rs));
                sec.blocks.add(0, h);
            }
            sec.finish();
            book.sections.add(sec);
        }

        if (book.sections.isEmpty()) {
            Section sec = new Section();
            sec.id = "s0";
            sec.title = title.isEmpty() ? "正文" : title;
            sec.finish();
            book.sections.add(sec);
        }
        return book;
    }

    /** 去掉行首的手工缩进空白并 trim；全空返回 ""。 */
    public static String stripIndent(String line) {
        int i = 0;
        int n = line.length();
        while (i < n) {
            char c = line.charAt(i);
            if (c == '\u3000' || c == '\u2003' || c == '\u00A0') {
                i++;
            } else {
                break;
            }
        }
        if (i == 0) {
            int j = 0;
            while (j < n && (line.charAt(j) == ' ' || line.charAt(j) == '\t')) j++;
            if (j >= 2) i = j; // 两个以上半角空格/tab 视为缩进
        }
        return line.substring(i).trim();
    }

    /** 把超长段落按句末标点软拆成 ≤ MAX_PARAGRAPH_CHARS 的块。 */
    public static List<String> splitLongParagraph(String p) {
        if (p.length() <= MAX_PARAGRAPH_CHARS) {
            return Collections.singletonList(p);
        }
        List<String> out = new ArrayList<>();
        int start = 0;
        int n = p.length();
        while (n - start > MAX_PARAGRAPH_CHARS) {
            int limit = start + MAX_PARAGRAPH_CHARS;
            int cut = -1;
            for (int i = limit - 1; i > start + MAX_PARAGRAPH_CHARS / 2; i--) {
                char c = p.charAt(i);
                if (c == '。' || c == '！' || c == '？' || c == '；' || c == '…' || c == '\n'
                        || c == '.' || c == '!' || c == '?' || c == ';') {
                    int j = i + 1;
                    while (j < n && (p.charAt(j) == '”' || p.charAt(j) == '’' || p.charAt(j) == '」'
                            || p.charAt(j) == '』' || p.charAt(j) == '）' || p.charAt(j) == '"')) {
                        j++;
                    }
                    cut = j;
                    break;
                }
            }
            if (cut <= start) cut = limit;
            if (cut < n && cut > start && Character.isHighSurrogate(p.charAt(cut - 1))) cut--;
            if (cut <= start) cut = Math.min(n, start + MAX_PARAGRAPH_CHARS);
            out.add(p.substring(start, cut));
            start = cut;
        }
        if (start < n) out.add(p.substring(start));
        return out;
    }
}
