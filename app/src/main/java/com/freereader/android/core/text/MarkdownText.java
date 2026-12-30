package com.freereader.android.core.text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量 Markdown 解析（纯 Java，JVM 可断言）：把 AI 回复里常见的 Markdown 解析成块 + 行内样式，
 * 由 Android 层（finder/MarkdownRenderer）画成 Spannable。支持：
 * 标题 # ~ ######、粗体/斜体/粗斜体（* _）、删除线 ~ ~、行内代码 `、围栏代码块 ```、
 * 无序/有序/任务列表（含缩进层级）、引用 >、分割线 ---、链接 [文字](url)、图片 ![alt](url)、
 * 自动链接 <http://…>、裸链接 http(s)://…、转义 \*、GFM 表格（按行显示，去掉分隔行）。
 * 原始 markdown 仍原样存在消息行里（编辑/重发/复制用），这里只负责显示。
 */
public final class MarkdownText {

    public static final int P = 0;     // 普通段落（可含换行）
    public static final int H = 1;     // 标题：level 1..6
    public static final int CODE = 2;  // 代码块（原样保留空白）
    public static final int ITEM = 3;  // 列表项：level=缩进层级，marker="• "/"1. "/"☐ "/"☑ "
    public static final int QUOTE = 4; // 引用（可多行）
    public static final int HR = 5;    // 分割线

    public static final class Span {
        public String text = "";
        public boolean bold;
        public boolean italic;
        public boolean code;
        public boolean strike;
        public String link = "";

        public Span(String t) {
            text = t == null ? "" : t;
        }
    }

    public static final class Block {
        public int kind = P;
        public int level;
        public String marker = "";
        public final List<Span> spans = new ArrayList<>();

        public String text() {
            StringBuilder sb = new StringBuilder();
            for (Span s : spans) sb.append(s.text);
            return sb.toString();
        }
    }

    private static final Pattern HEADING = Pattern.compile("^\\s{0,3}(#{1,6})(?:\\s+(.*?))?\\s*#*\\s*$");
    private static final Pattern HR_LINE = Pattern.compile("^\\s{0,3}(\\*\\s*){3,}$|^\\s{0,3}(-\\s*){3,}$|^\\s{0,3}(_\\s*){3,}$");
    private static final Pattern ITEM_LINE = Pattern.compile("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(.*)$");
    private static final Pattern TABLE_SEP = Pattern.compile("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)+\\|?\\s*$");
    private static final Pattern TASK = Pattern.compile("^\\[([ xX])\\]\\s+(.*)$");

    private MarkdownText() {
    }

    /** 解析 markdown 为块列表（总能返回非 null）。 */
    public static List<Block> parse(String md) {
        List<Block> out = new ArrayList<>();
        if (md == null || md.isEmpty()) return out;
        String[] lines = md.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        int i = 0;
        StringBuilder para = new StringBuilder();
        Block quote = null;
        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();

            // 围栏代码块
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                flushPara(para, out);
                quote = null;
                String fence = trimmed.startsWith("```") ? "```" : "~~~";
                StringBuilder code = new StringBuilder();
                i++;
                while (i < lines.length && !lines[i].trim().startsWith(fence)) {
                    if (code.length() > 0) code.append('\n');
                    code.append(lines[i]);
                    i++;
                }
                i++; // 跳过结束围栏（没有结束围栏就到末尾）
                Block b = new Block();
                b.kind = CODE;
                Span sp = new Span(code.toString());
                sp.code = true;
                b.spans.add(sp);
                out.add(b);
                continue;
            }

            if (trimmed.isEmpty()) {
                flushPara(para, out);
                quote = null;
                i++;
                continue;
            }

            // 标题
            Matcher hm = HEADING.matcher(line);
            if (hm.matches()) {
                flushPara(para, out);
                quote = null;
                Block b = new Block();
                b.kind = H;
                b.level = hm.group(1).length();
                parseInline(hm.group(2) == null ? "" : hm.group(2).trim(), b.spans, false, false, false, "");
                out.add(b);
                i++;
                continue;
            }

            // 分割线（在列表前判断，避免 `---` 被当成列表项）
            if (HR_LINE.matcher(line).matches() && !trimmed.startsWith("**")) {
                flushPara(para, out);
                quote = null;
                Block hr = new Block();
                hr.kind = HR;
                out.add(hr);
                i++;
                continue;
            }

            // 引用（连续多行合并到一个块）
            if (trimmed.startsWith(">")) {
                flushPara(para, out);
                if (quote == null) {
                    quote = new Block();
                    quote.kind = QUOTE;
                    out.add(quote);
                } else if (!quote.spans.isEmpty()) {
                    quote.spans.add(new Span("\n"));
                }
                String content = trimmed.substring(1).trim();
                parseInline(content, quote.spans, false, false, false, "");
                i++;
                continue;
            }
            quote = null;

            // GFM 表格：当前行含 | 且下一行是分隔行
            if (line.indexOf('|') >= 0 && i + 1 < lines.length && TABLE_SEP.matcher(lines[i + 1]).matches()) {
                flushPara(para, out);
                List<String> header = splitRow(line);
                Block hb = new Block();
                hb.kind = P;
                for (int c = 0; c < header.size(); c++) {
                    if (c > 0) hb.spans.add(new Span(" | "));
                    int start = hb.spans.size();
                    parseInline(header.get(c).trim(), hb.spans, true, false, false, "");
                    for (int k = start; k < hb.spans.size(); k++) hb.spans.get(k).bold = true;
                }
                out.add(hb);
                i += 2; // 跳过表头与分隔行
                while (i < lines.length && lines[i].indexOf('|') >= 0 && !lines[i].trim().isEmpty()) {
                    List<String> cells = splitRow(lines[i]);
                    Block rb = new Block();
                    rb.kind = P;
                    for (int c = 0; c < cells.size(); c++) {
                        if (c > 0) rb.spans.add(new Span(" | "));
                        parseInline(cells.get(c).trim(), rb.spans, false, false, false, "");
                    }
                    out.add(rb);
                    i++;
                }
                continue;
            }

            // 列表项（含任务列表、嵌套缩进；紧跟的续行并入同一项）
            Matcher im = ITEM_LINE.matcher(line);
            if (im.matches() && !HR_LINE.matcher(line).matches()) {
                flushPara(para, out);
                Block b = new Block();
                b.kind = ITEM;
                int spaces = im.group(1).length();
                b.level = spaces / 2;
                String bullet = im.group(2);
                String content = im.group(3);
                boolean ordered = Character.isDigit(bullet.charAt(0));
                String marker = ordered ? bullet + " " : "• ";
                Matcher tm = TASK.matcher(content);
                if (!ordered && tm.matches()) {
                    marker = ("x".equalsIgnoreCase(tm.group(1)) ? "☑ " : "☐ ");
                    content = tm.group(2);
                }
                b.marker = marker;
                parseInline(content, b.spans, false, false, false, "");
                out.add(b);
                i++;
                // 缩进的续行（不是新列表项/空行/标题）并入当前项
                while (i < lines.length) {
                    String nx = lines[i];
                    if (nx.trim().isEmpty()) break;
                    if (!Character.isWhitespace(nx.charAt(0))) break;
                    if (ITEM_LINE.matcher(nx).matches() || HEADING.matcher(nx).matches()
                            || nx.trim().startsWith(">") || nx.trim().startsWith("```")) break;
                    b.spans.add(new Span("\n"));
                    parseInline(nx.trim(), b.spans, false, false, false, "");
                    i++;
                }
                continue;
            }

            // 普通段落行：同一段落内的换行保留
            if (para.length() > 0) para.append('\n');
            para.append(line);
            i++;
        }
        flushPara(para, out);
        return out;
    }

    /** 纯文本版本（去格式，保留块间换行；复制/兜底用）。 */
    public static String plain(String md) {
        StringBuilder sb = new StringBuilder();
        for (Block b : parse(md)) {
            if (sb.length() > 0) sb.append('\n');
            if (b.kind == HR) {
                sb.append("---");
                continue;
            }
            if (b.kind == ITEM) {
                for (int k = 0; k < Math.max(0, b.level); k++) sb.append("    ");
                sb.append(b.marker);
            } else if (b.kind == QUOTE) {
                sb.append("> ");
            }
            sb.append(b.text());
        }
        return sb.toString();
    }

    // ---------- 内部 ----------

    private static void flushPara(StringBuilder para, List<Block> out) {
        if (para.length() == 0) return;
        Block b = new Block();
        b.kind = P;
        String text = para.toString();
        para.setLength(0);
        String[] ls = text.split("\n", -1);
        for (int k = 0; k < ls.length; k++) {
            if (k > 0) {
                Span br = new Span("\n");
                b.spans.add(br);
            }
            parseInline(ls[k], b.spans, false, false, false, "");
        }
        out.add(b);
    }

    private static List<String> splitRow(String line) {
        String t = line.trim();
        if (t.startsWith("|")) t = t.substring(1);
        if (t.endsWith("|")) t = t.substring(0, t.length() - 1);
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '\\' && i + 1 < t.length() && t.charAt(i + 1) == '|') {
                cur.append('|');
                i++;
            } else if (c == '|') {
                cells.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        cells.add(cur.toString());
        return cells;
    }

    /** 行内解析：粗/斜/粗斜、删除线、行内代码、链接、图片、自动链接、裸链接、转义、简单 HTML。 */
    static void parseInline(String s, List<Span> out, boolean bold, boolean italic, boolean strike, String link) {
        if (s == null || s.isEmpty()) return;
        int i = 0;
        StringBuilder plain = new StringBuilder();
        while (i < s.length()) {
            char c = s.charAt(i);
            // 转义
            if (c == '\\' && i + 1 < s.length()) {
                plain.append(s.charAt(i + 1));
                i += 2;
                continue;
            }
            // 行内代码 `...`（支持多个反引号）
            if (c == '`') {
                int ticks = 1;
                while (i + ticks < s.length() && s.charAt(i + ticks) == '`') ticks++;
                String fence = s.substring(i, i + ticks);
                int close = s.indexOf(fence, i + ticks);
                if (close > i) {
                    emit(out, plain, bold, italic, strike, link);
                    Span sp = new Span(s.substring(i + ticks, close).trim());
                    sp.code = true;
                    sp.bold = bold;
                    sp.italic = italic;
                    sp.strike = strike;
                    sp.link = link;
                    out.add(sp);
                    i = close + ticks;
                    continue;
                }
            }
            // 图片 ![alt](url)
            if (c == '!' && i + 1 < s.length() && s.charAt(i + 1) == '[') {
                int rb = matchBracket(s, i + 1);
                if (rb > 0 && rb + 1 < s.length() && s.charAt(rb + 1) == '(') {
                    int rp = s.indexOf(')', rb + 2);
                    if (rp > 0) {
                        String alt = s.substring(i + 2, rb).trim();
                        String url = s.substring(rb + 2, rp).trim();
                        emit(out, plain, bold, italic, strike, link);
                        Span sp = new Span("[图片" + (alt.isEmpty() ? "" : ": " + alt) + "]");
                        sp.link = cleanUrl(url);
                        sp.bold = bold;
                        sp.italic = italic;
                        out.add(sp);
                        i = rp + 1;
                        continue;
                    }
                }
            }
            // 链接 [text](url)
            if (c == '[') {
                int rb = matchBracket(s, i);
                if (rb > 0 && rb + 1 < s.length() && s.charAt(rb + 1) == '(') {
                    int rp = s.indexOf(')', rb + 2);
                    if (rp > 0) {
                        emit(out, plain, bold, italic, strike, link);
                        String text = s.substring(i + 1, rb);
                        String url = cleanUrl(s.substring(rb + 2, rp).trim());
                        parseInline(text, out, bold, italic, strike, url.isEmpty() ? link : url);
                        i = rp + 1;
                        continue;
                    }
                }
            }
            // 自动链接 <http://…>
            if (c == '<') {
                int gt = s.indexOf('>', i + 1);
                if (gt > i) {
                    String inner = s.substring(i + 1, gt).trim();
                    String low = inner.toLowerCase(Locale.ROOT);
                    if (low.startsWith("http://") || low.startsWith("https://")) {
                        emit(out, plain, bold, italic, strike, link);
                        Span sp = new Span(inner);
                        sp.link = inner;
                        sp.bold = bold;
                        sp.italic = italic;
                        out.add(sp);
                        i = gt + 1;
                        continue;
                    }
                    if (low.startsWith("br")) { // <br> / <br/>
                        emit(out, plain, bold, italic, strike, link);
                        Span sp = new Span("\n");
                        out.add(sp);
                        i = gt + 1;
                        continue;
                    }
                    // 其它 HTML 标签丢掉
                    if (inner.matches("/?[a-zA-Z][a-zA-Z0-9]*.*")) {
                        i = gt + 1;
                        continue;
                    }
                }
            }
            // 裸链接 http(s)://…
            if ((c == 'h' || c == 'H') && (s.regionMatches(true, i, "http://", 0, 7)
                    || s.regionMatches(true, i, "https://", 0, 8))) {
                if (link.isEmpty()) {
                    int j = i;
                    while (j < s.length()) {
                        char ch = s.charAt(j);
                        if (Character.isWhitespace(ch) || ch == '<' || ch == '>' || ch == '"' || ch == '）' || ch == '，' || ch == '。' || ch == '；' || ch == '、') break;
                        j++;
                    }
                    String url = s.substring(i, j);
                    while (url.endsWith(".") || url.endsWith(",") || url.endsWith(")") || url.endsWith("!") || url.endsWith("?")) {
                        url = url.substring(0, url.length() - 1);
                    }
                    if (url.length() > 8) {
                        emit(out, plain, bold, italic, strike, link);
                        Span sp = new Span(url);
                        sp.link = url;
                        sp.bold = bold;
                        sp.italic = italic;
                        out.add(sp);
                        i += url.length();
                        continue;
                    }
                }
            }
            // 粗斜体 *** / ___ 、粗体 ** / __ 、斜体 * / _ 、删除线 ~~
            if (c == '*' || c == '_' || c == '~') {
                int run = 1;
                while (i + run < s.length() && s.charAt(i + run) == c) run++;
                int use = 0;
                boolean b2 = bold;
                boolean it2 = italic;
                boolean st2 = strike;
                if (c == '~') {
                    if (run >= 2) {
                        use = 2;
                        st2 = !strike;
                    }
                } else if (run >= 3) {
                    use = 3;
                    b2 = !bold;
                    it2 = !italic;
                } else if (run == 2) {
                    use = 2;
                    b2 = !bold;
                } else {
                    use = 1;
                    it2 = !italic;
                }
                if (use > 0) {
                    String marker = s.substring(i, i + use);
                    int close = s.indexOf(marker, i + use);
                    // 斜体单字符不跨空白（避免 a_b_c 误判）
                    if (use == 1 && c == '_') {
                        // 单下划线斜体：词内（两侧有 ASCII 字母数字）按字面，中文场景照常斜体
                        boolean leftWord = i > 0 && asciiAlnum(s.charAt(i - 1));
                        boolean rightWord = i + use < s.length() && asciiAlnum(s.charAt(i + use));
                        if (leftWord || rightWord) close = -1;
                    }
                    if (close > i + use) {
                        String inner = s.substring(i + use, close);
                        if (!inner.isEmpty()) {
                            emit(out, plain, bold, italic, strike, link);
                            parseInline(inner, out, b2, it2, st2, link);
                            i = close + use;
                            continue;
                        }
                    }
                }
            }
            plain.append(c);
            i++;
        }
        emit(out, plain, bold, italic, strike, link);
    }

    private static void emit(List<Span> out, StringBuilder buf, boolean bold, boolean italic, boolean strike, String link) {
        if (buf.length() == 0) return;
        Span sp = new Span(buf.toString());
        sp.bold = bold;
        sp.italic = italic;
        sp.strike = strike;
        sp.link = link == null ? "" : link;
        out.add(sp);
        buf.setLength(0);
    }

    /** 找与 s[open] 匹配的 ']'，跳过转义；找不到 -1。 */
    private static int matchBracket(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '[') depth++;
            else if (c == ']') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static boolean asciiAlnum(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static String cleanUrl(String url) {
        if (url == null) return "";
        String u = url.trim();
        if (u.startsWith("<") && u.endsWith(">")) u = u.substring(1, u.length() - 1).trim();
        // 去掉标题 [text](url "title")
        int sp = u.indexOf(' ');
        if (sp > 0) u = u.substring(0, sp);
        return u;
    }
}
