package com.freereader.android.core.format.html;

import com.freereader.android.core.format.css.CssSheet;
import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.BreakLine;
import com.freereader.android.core.ir.Heading;
import com.freereader.android.core.ir.Hr;
import com.freereader.android.core.ir.ImageBlock;
import com.freereader.android.core.ir.Inline;
import com.freereader.android.core.ir.ListBlock;
import com.freereader.android.core.ir.ListItem;
import com.freereader.android.core.ir.Paragraph;
import com.freereader.android.core.ir.Pre;
import com.freereader.android.core.ir.Quote;
import com.freereader.android.core.ir.Ruby;
import com.freereader.android.core.ir.Style;
import com.freereader.android.core.ir.TextRun;
import com.freereader.android.core.util.XmlLite;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * XHTML/HTML DOM → IR（纯 Java）。EPUB 与将来的 HTML 单文件共用。
 * 覆盖 M1 关心的子集：h1-h6 / p / div / blockquote / ul,ol(嵌套) / pre / hr / img / table(展平) /
 * ruby / br / b,strong,i,em,u,s,del,sub,sup,code,small,big,font,span,a 等行内标签与 CSS 样式。
 * 空白按 HTML 规则折叠（pre / white-space:pre 保留）。
 */
public final class HtmlToIr {

    /** 图片解析回调：由外层容器（EPUB/HTML）把 src 解析成资源引用与宽高。 */
    public interface ImageResolver {
        ImageBlock resolve(String src, int attrW, int attrH, String alt);
    }

    public static final class Output {
        public final List<Block> blocks = new ArrayList<>();
        public String firstHeading = "";
    }

    private static final Set<String> BLOCK_TAGS = new HashSet<>(Arrays.asList(
            "address", "article", "aside", "blockquote", "body", "center", "dd", "div", "dl", "dt",
            "fieldset", "figcaption", "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6",
            "header", "hgroup", "hr", "li", "main", "nav", "ol", "p", "pre", "section", "table",
            "tbody", "td", "tfoot", "th", "thead", "tr", "ul"
    ));

    private static final Set<String> SKIP_TAGS = new HashSet<>(Arrays.asList(
            "head", "script", "style", "title", "meta", "link", "noscript", "template", "svg",
            "audio", "video", "canvas", "iframe", "object", "embed", "map", "area", "base"
    ));

    private HtmlToIr() {
    }

    public static Output convert(XmlLite.Node body, CssSheet css, ImageResolver images) {
        Output out = new Output();
        if (body == null) return out;
        CssSheet sheet = css == null ? new CssSheet() : css;
        // 从根到 body 逐层算样式，得到 body 的继承基础样式
        List<XmlLite.Node> chain = new ArrayList<>();
        for (XmlLite.Node n = body; n != null; n = n.parent) {
            if (n.isElement()) chain.add(n);
        }
        java.util.Collections.reverse(chain);
        Style inherited = new Style();
        for (XmlLite.Node n : chain) {
            CssSheet.Resolved r = resolveEl(n, inherited, sheet);
            if (r.displayNone) return out;
            inherited = r.style;
        }
        Builder b = new Builder(sheet, images, out);
        b.container(body, inherited, out.blocks, false);
        return out;
    }

    /** 计算元素样式：继承 parent → 标签默认 → CSS 规则 → 行内 style。 */
    static CssSheet.Resolved resolveEl(XmlLite.Node el, Style parent, CssSheet css) {
        Style defaults = tagDefaults(el);
        String inline = el.attr("style");
        return css.resolve(el, parent, defaults, inline);
    }

    private static Style tagDefaults(XmlLite.Node el) {
        String tag = el.local;
        Style d = new Style();
        switch (tag) {
            case "h1": d.weight = 700; d.sizeEm = 1.6f; d.marginTopEm = 0.8f; d.marginBottomEm = 0.5f; break;
            case "h2": d.weight = 700; d.sizeEm = 1.4f; d.marginTopEm = 0.7f; d.marginBottomEm = 0.45f; break;
            case "h3": d.weight = 700; d.sizeEm = 1.25f; d.marginTopEm = 0.6f; d.marginBottomEm = 0.4f; break;
            case "h4": d.weight = 700; d.sizeEm = 1.15f; d.marginTopEm = 0.5f; d.marginBottomEm = 0.35f; break;
            case "h5": d.weight = 700; d.sizeEm = 1.05f; d.marginTopEm = 0.5f; d.marginBottomEm = 0.3f; break;
            case "h6": d.weight = 700; d.sizeEm = 1.0f; d.marginTopEm = 0.5f; d.marginBottomEm = 0.3f; break;
            case "b": case "strong": d.weight = 700; break;
            case "i": case "em": case "cite": case "var": case "dfn": d.italic = true; break;
            case "u": case "ins": d.underline = true; break;
            case "s": case "strike": case "del": d.strike = true; break;
            case "sub": d.valign = Style.VALIGN_SUB; d.sizeEm = 0.75f; break;
            case "sup": d.valign = Style.VALIGN_SUPER; d.sizeEm = 0.75f; break;
            case "code": case "kbd": case "samp": case "tt": d.fontFamily = Style.FONT_MONO; break;
            case "small": d.sizeEm = 0.85f; break;
            case "big": d.sizeEm = 1.2f; break;
            case "center": d.align = Style.ALIGN_CENTER; break;
            case "blockquote": d.marginLeftEm = 1f; d.marginRightEm = 1f; break;
            case "pre": d.pre = true; d.fontFamily = Style.FONT_MONO; break;
            case "th": d.weight = 700; break;
            case "font": {
                String color = el.attr("color");
                if (color != null) {
                    int c = CssSheet.parseColor(color);
                    if (c != 0) d.color = c;
                }
                String face = el.attr("face");
                if (face != null) {
                    String low = face.toLowerCase(Locale.ROOT);
                    if (low.contains("mono") || low.contains("courier")) d.fontFamily = Style.FONT_MONO;
                    else if (low.contains("sans") || low.contains("arial") || low.contains("helvetica")) d.fontFamily = Style.FONT_SANS;
                    else d.fontFamily = Style.FONT_SERIF;
                }
                String size = el.attr("size");
                if (size != null) {
                    try {
                        int s = Integer.parseInt(size.trim().replace("+", ""));
                        float f;
                        if (s <= 1) f = 0.65f;
                        else if (s == 2) f = 0.75f;
                        else if (s == 3) f = 0.85f;
                        else if (s == 4) f = 1f;
                        else if (s == 5) f = 1.2f;
                        else if (s == 6) f = 1.4f;
                        else f = 1.6f;
                        d.sizeEm = f;
                    } catch (NumberFormatException ignored) {
                    }
                }
                break;
            }
            default:
                break;
        }
        return d;
    }

    private static final class InlineAcc {
        Style blockStyle;
        boolean pageBreakBefore;
        int headingLevel;
        final List<Inline> inlines = new ArrayList<>();

        InlineAcc(Style blockStyle, int headingLevel, boolean pageBreakBefore) {
            this.blockStyle = blockStyle;
            this.headingLevel = headingLevel;
            this.pageBreakBefore = pageBreakBefore;
        }
    }

    private static final class Builder {
        final CssSheet css;
        final ImageResolver images;
        final Output out;

        Builder(CssSheet css, ImageResolver images, Output out) {
            this.css = css;
            this.images = images;
            this.out = out;
        }

        /** 把一个块级容器（body/div/td…）的子节点转成块，段落沿用容器样式。 */
        void container(XmlLite.Node el, Style containerStyle, List<Block> dst, boolean inPre) {
            InlineAcc acc = new InlineAcc(containerStyle, 0, false);
            walk(el, containerStyle, dst, acc, inPre);
            flush(dst, acc);
        }

        /** 处理块级元素。parentStyle 为父容器的计算样式（继承用）。 */
        void block(XmlLite.Node el, Style parentStyle, List<Block> dst, boolean inPre) {
            String tag = el.local;
            CssSheet.Resolved r = resolveEl(el, parentStyle, css);
            if (r.displayNone) return;
            Style st = r.style;
            boolean pre = inPre || st.pre;
            switch (tag) {
                case "h1": case "h2": case "h3": case "h4": case "h5": case "h6": {
                    int level = tag.charAt(1) - '0';
                    InlineAcc acc = new InlineAcc(st, level, r.pageBreakBefore);
                    walk(el, st, dst, acc, pre);
                    flush(dst, acc);
                    return;
                }
                case "p": {
                    InlineAcc acc = new InlineAcc(st, 0, r.pageBreakBefore);
                    walk(el, st, dst, acc, pre);
                    flush(dst, acc);
                    return;
                }
                case "pre": {
                    String text = rawText(el);
                    if (text.startsWith("\n")) text = text.substring(1);
                    if (text.endsWith("\n")) text = text.substring(0, text.length() - 1);
                    if (!text.trim().isEmpty()) {
                        Pre p = new Pre();
                        p.text = text;
                        p.style = st.copy();
                        p.style.pre = true;
                        p.noSplit = true;
                        p.pageBreakBefore = r.pageBreakBefore;
                        dst.add(p);
                    }
                    return;
                }
                case "blockquote": {
                    Quote q = new Quote();
                    q.style = st.copy();
                    q.pageBreakBefore = r.pageBreakBefore;
                    InlineAcc acc = new InlineAcc(st, 0, false);
                    walk(el, st, q.blocks, acc, pre);
                    flush(q.blocks, acc);
                    if (!q.blocks.isEmpty()) dst.add(q);
                    return;
                }
                case "ul": case "ol": {
                    ListBlock lb = listBlock(el, st, r, pre, tag.equals("ol"));
                    if (lb != null) {
                        lb.pageBreakBefore = r.pageBreakBefore;
                        dst.add(lb);
                    }
                    return;
                }
                case "hr": {
                    Hr hr = new Hr();
                    hr.style = st.copy();
                    hr.pageBreakBefore = r.pageBreakBefore;
                    dst.add(hr);
                    return;
                }
                case "img": {
                    ImageBlock ib = image(el, st, r);
                    if (ib != null) dst.add(ib);
                    return;
                }
                case "table": {
                    List<XmlLite.Node> rows = el.findAll("tr");
                    for (XmlLite.Node tr : rows) {
                        CssSheet.Resolved rr = resolveEl(tr, st, css);
                        if (rr.displayNone) continue;
                        for (XmlLite.Node cell : tr.children) {
                            if (!cell.isElement()) continue;
                            if (!cell.local.equals("td") && !cell.local.equals("th")) continue;
                            CssSheet.Resolved rc = resolveEl(cell, rr.style, css);
                            if (rc.displayNone) continue;
                            container(cell, rc.style, dst, pre);
                        }
                    }
                    return;
                }
                default: {
                    // div/section/article/figure/li/dd/dt/center/…：容器
                    InlineAcc acc = new InlineAcc(st, 0, r.pageBreakBefore);
                    walk(el, st, dst, acc, pre);
                    flush(dst, acc);
                }
            }
        }

        ListBlock listBlock(XmlLite.Node el, Style parentStyle, CssSheet.Resolved r, boolean inPre, boolean ordered) {
            ListBlock lb = new ListBlock();
            lb.ordered = ordered;
            lb.style = parentStyle.copy();
            String type = r.listStyleType;
            if (type.isEmpty()) type = ordered ? "decimal" : "disc";
            lb.styleType = type;
            int start = 1;
            String sa = el.attr("start");
            if (sa != null) {
                try {
                    start = Integer.parseInt(sa.trim());
                } catch (NumberFormatException ignored) {
                }
            }
            lb.start = start;
            int n = start;
            for (XmlLite.Node li : el.children) {
                if (!li.isElement() || !li.local.equals("li")) continue;
                CssSheet.Resolved lr = resolveEl(li, parentStyle, css);
                if (lr.displayNone) continue;
                ListItem it = new ListItem();
                it.style = lr.style.copy();
                it.marker = markerFor(ordered, type, n);
                InlineAcc acc = new InlineAcc(lr.style, 0, false);
                walk(li, lr.style, it.blocks, acc, inPre || lr.style.pre);
                flush(it.blocks, acc);
                if (!it.blocks.isEmpty()) {
                    lb.items.add(it);
                    n++;
                }
            }
            return lb.items.isEmpty() ? null : lb;
        }

        void walk(XmlLite.Node container, Style containerStyle, List<Block> dst, InlineAcc acc, boolean inPre) {
            for (XmlLite.Node ch : container.children) {
                if (ch.isText()) {
                    appendText(ch.text, containerStyle, acc, inPre, "");
                    continue;
                }
                if (!ch.isElement()) continue;
                inlineElement(ch, containerStyle, dst, acc, inPre);
            }
        }

        void inlineElement(XmlLite.Node el, Style parentStyle, List<Block> dst, InlineAcc acc, boolean inPre) {
            String tag = el.local;
            if (SKIP_TAGS.contains(tag)) return;
            CssSheet.Resolved r = resolveEl(el, parentStyle, css);
            if (r.displayNone) return;
            Style st = r.style;
            boolean pre = inPre || st.pre;
            String disp = r.display;
            boolean cssBlock = disp.equals("block") || disp.equals("list-item") || disp.equals("table")
                    || disp.equals("table-row") || disp.equals("table-cell") || disp.equals("flex")
                    || disp.equals("grid") || disp.equals("flow-root");
            boolean cssInline = disp.equals("inline") || disp.equals("inline-block") || disp.equals("inline-table");
            boolean isBlock = cssBlock || (!cssInline && BLOCK_TAGS.contains(tag));
            if (isBlock) {
                flush(dst, acc);
                block(el, parentStyle, dst, inPre);
                return;
            }
            switch (tag) {
                case "br": {
                    acc.inlines.add(new BreakLine(rel(st, acc.blockStyle)));
                    return;
                }
                case "img": {
                    flush(dst, acc);
                    ImageBlock ib = image(el, st, r);
                    if (ib != null) dst.add(ib);
                    return;
                }
                case "ruby": {
                    Ruby rb = ruby(el, st, acc, css);
                    if (rb != null) acc.inlines.add(rb);
                    return;
                }
                default:
                    break;
            }
            for (XmlLite.Node ch : el.children) {
                if (ch.isText()) {
                    appendText(ch.text, st, acc, pre, r.textTransform);
                } else if (ch.isElement()) {
                    inlineElement(ch, st, dst, acc, pre);
                }
            }
        }

        Ruby ruby(XmlLite.Node el, Style st, InlineAcc acc, CssSheet css) {
            StringBuilder base = new StringBuilder();
            StringBuilder ann = new StringBuilder();
            for (XmlLite.Node ch : el.children) {
                if (ch.isText()) {
                    base.append(ch.text);
                } else if (ch.isElement()) {
                    if (ch.local.equals("rt")) {
                        ann.append(ch.textContent());
                    } else if (ch.local.equals("rp")) {
                        // 忽略括号
                    } else {
                        base.append(ch.textContent());
                    }
                }
            }
            String b = collapse(base.toString()).trim();
            String a = collapse(ann.toString()).trim();
            if (b.isEmpty() && a.isEmpty()) return null;
            if (a.isEmpty()) return null;
            return new Ruby(b, a, rel(st, acc.blockStyle));
        }

        ImageBlock image(XmlLite.Node el, Style st, CssSheet.Resolved r) {
            if (images == null) return null;
            String src = el.attr("src");
            if (src == null || src.trim().isEmpty()) return null;
            int w = parseIntLen(el.attr("width"));
            int h = parseIntLen(el.attr("height"));
            String alt = el.attr("alt");
            ImageBlock ib = images.resolve(src.trim(), w, h, alt == null ? "" : alt);
            if (ib == null) return null;
            ib.style = st.copy();
            ib.pageBreakBefore = r.pageBreakBefore;
            return ib;
        }

        void appendText(String raw, Style style, InlineAcc acc, boolean pre, String transform) {
            if (raw == null || raw.isEmpty()) return;
            String text;
            if (pre) {
                text = raw.replace("\r\n", "\n").replace('\r', '\n');
            } else {
                text = collapse(raw);
                if (text.isEmpty()) return;
                if (text.equals(" ")) {
                    if (acc.inlines.isEmpty() || endsWithSpace(acc.inlines)) return;
                    text = " ";
                } else if (text.startsWith(" ")) {
                    if (acc.inlines.isEmpty() || endsWithSpace(acc.inlines)) {
                        text = text.substring(1);
                    }
                }
                if (text.isEmpty()) return;
            }
            if (transform != null && !transform.isEmpty()) {
                if (transform.startsWith("upper")) text = text.toUpperCase(Locale.ROOT);
                else if (transform.startsWith("lower")) text = text.toLowerCase(Locale.ROOT);
                else if (transform.startsWith("capital")) text = capitalize(text);
            }
            if (!pre) {
                // 末尾空白等到下一段文本/结束时再处理（保留单个空格用于词间）
                if (text.endsWith(" ") && text.length() > 1 && endsWithSpace(acc.inlines)) {
                    text = text.substring(0, text.length() - 1);
                }
            }
            acc.inlines.add(new TextRun(text, rel(style, acc.blockStyle)));
        }

        void flush(List<Block> dst, InlineAcc acc) {
            if (acc.inlines.isEmpty()) return;
            trimInlines(acc.inlines);
            if (acc.inlines.isEmpty()) return;
            if (acc.headingLevel > 0) {
                Heading h = new Heading(acc.headingLevel);
                h.inlines.addAll(acc.inlines);
                h.style = acc.blockStyle.copy();
                h.pageBreakBefore = acc.pageBreakBefore;
                h.keepWithNext = true;
                if (acc.headingLevel <= 3 && out.firstHeading.isEmpty()) {
                    out.firstHeading = h.plainText().trim();
                }
                dst.add(h);
            } else {
                Paragraph p = new Paragraph();
                p.inlines.addAll(acc.inlines);
                p.style = acc.blockStyle.copy();
                p.pageBreakBefore = acc.pageBreakBefore;
                dst.add(p);
            }
            acc.inlines.clear();
            acc.pageBreakBefore = false;
        }
    }

    // ---------- 工具 ----------

    /** 行内样式相对块样式：SpanBuilder 用 blockEm * run.sizeEm，这里换算成相对值。 */
    private static Style rel(Style computed, Style blockStyle) {
        Style s = computed.copy();
        float b = blockStyle == null ? 1f : blockStyle.sizeEm;
        if (b <= 0.01f) b = 1f;
        s.sizeEm = computed.sizeEm / b;
        // 不把块级的对齐/缩进/边距带进行内
        s.align = Style.ALIGN_UNSET;
        s.indentEm = Float.NaN;
        s.marginTopEm = Float.NaN;
        s.marginBottomEm = Float.NaN;
        s.marginLeftEm = Float.NaN;
        s.marginRightEm = Float.NaN;
        s.lineHeightMult = Float.NaN;
        s.bgColor = computed.bgColor;
        return s;
    }

    private static boolean endsWithSpace(List<Inline> inlines) {
        for (int i = inlines.size() - 1; i >= 0; i--) {
            Inline in = inlines.get(i);
            if (in instanceof BreakLine) return true;
            String t = in.plainText();
            if (t == null || t.isEmpty()) continue;
            char c = t.charAt(t.length() - 1);
            return c == ' ' || c == '\n' || c == '\u00A0' || c == '\u3000';
        }
        return true;
    }

    private static void trimInlines(List<Inline> inlines) {
        // 去掉首尾空白 TextRun 的首尾空格
        for (int i = 0; i < inlines.size(); i++) {
            Inline in = inlines.get(i);
            if (in instanceof TextRun) {
                String t = ((TextRun) in).text;
                if (t.startsWith(" ")) {
                    t = t.substring(1);
                    inlines.set(i, new TextRun(t, in.style));
                }
                if (!t.isEmpty()) break;
            } else if (in instanceof BreakLine) {
                break;
            } else {
                break;
            }
        }
        for (int i = inlines.size() - 1; i >= 0; i--) {
            Inline in = inlines.get(i);
            if (in instanceof TextRun) {
                String t = ((TextRun) in).text;
                if (t.endsWith(" ")) {
                    t = t.substring(0, t.length() - 1);
                    inlines.set(i, new TextRun(t, in.style));
                }
                if (!t.isEmpty()) break;
            } else if (in instanceof BreakLine) {
                break;
            } else {
                break;
            }
        }
        // 删掉空 TextRun / 空 Ruby
        for (int i = inlines.size() - 1; i >= 0; i--) {
            Inline in = inlines.get(i);
            if (in instanceof TextRun && ((TextRun) in).text.isEmpty()) inlines.remove(i);
            if (in instanceof Ruby && ((Ruby) in).base.isEmpty() && ((Ruby) in).annotation.isEmpty()) inlines.remove(i);
        }
        // 合并连续空格（跨 run）
        boolean prevSpace = true;
        for (int i = 0; i < inlines.size(); i++) {
            Inline in = inlines.get(i);
            if (in instanceof TextRun) {
                TextRun tr = (TextRun) in;
                String t = tr.text;
                StringBuilder sb = new StringBuilder(t.length());
                for (int k = 0; k < t.length(); k++) {
                    char c = t.charAt(k);
                    if (c == ' ') {
                        if (prevSpace) continue;
                        prevSpace = true;
                        sb.append(c);
                    } else {
                        prevSpace = false;
                        sb.append(c);
                    }
                }
                if (!sb.toString().equals(t)) inlines.set(i, new TextRun(sb.toString(), tr.style));
            } else if (in instanceof BreakLine) {
                prevSpace = true;
            } else {
                prevSpace = false;
            }
        }
    }

    static String collapse(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        boolean pendingSpace = false;
        boolean sawWs = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ws = Character.isWhitespace(c) || c == '\u00A0' || c == '\u3000' || c == '\u2002' || c == '\u2003'
                    || c == '\uFEFF' || c == '\u2028' || c == '\u2029';
            if (ws) {
                pendingSpace = true;
                sawWs = true;
            } else {
                if (pendingSpace && sb.length() > 0) sb.append(' ');
                pendingSpace = false;
                if (c >= 0x20 && c != 0x7f) sb.append(c);
            }
        }
        if (pendingSpace && sb.length() > 0) sb.append(' ');
        if (sb.length() == 0 && sawWs) return " ";
        return sb.toString();
    }

    private static String capitalize(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        boolean up = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                up = true;
                sb.append(c);
            } else if (up) {
                sb.append(Character.toUpperCase(c));
                up = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String rawText(XmlLite.Node el) {
        StringBuilder sb = new StringBuilder();
        rawText(el, sb);
        return sb.toString();
    }

    private static void rawText(XmlLite.Node n, StringBuilder sb) {
        for (XmlLite.Node c : n.children) {
            if (c.isText()) {
                if (c.text != null) sb.append(c.text);
            } else if (c.isElement()) {
                if (c.local.equals("br")) sb.append('\n');
                else if (!SKIP_TAGS.contains(c.local)) rawText(c, sb);
            }
        }
    }

    private static int parseIntLen(String v) {
        if (v == null) return 0;
        String s = v.trim().toLowerCase(Locale.ROOT);
        if (s.endsWith("px")) s = s.substring(0, s.length() - 2).trim();
        int dot = s.indexOf('.');
        if (dot > 0) s = s.substring(0, dot);
        try {
            return Math.max(0, Integer.parseInt(s));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String markerFor(boolean ordered, String styleType, int n) {
        String t = styleType == null ? "" : styleType.toLowerCase(Locale.ROOT);
        if (t.equals("none")) return "";
        if (!ordered) {
            if (t.equals("circle")) return "◦";
            if (t.equals("square")) return "▪";
            return "•";
        }
        if (t.equals("lower-alpha") || t.equals("lower-latin")) return alpha(n) + ".";
        if (t.equals("upper-alpha") || t.equals("upper-latin")) return alpha(n).toUpperCase(Locale.ROOT) + ".";
        if (t.equals("lower-roman")) return roman(n).toLowerCase(Locale.ROOT) + ".";
        if (t.equals("upper-roman")) return roman(n) + ".";
        return n + ".";
    }

    private static String alpha(int n) {
        if (n <= 0) return "a";
        StringBuilder sb = new StringBuilder();
        int v = n;
        while (v > 0) {
            v--;
            sb.insert(0, (char) ('a' + (v % 26)));
            v /= 26;
        }
        return sb.toString();
    }

    private static String roman(int n) {
        if (n <= 0 || n >= 4000) return String.valueOf(n);
        int[] vals = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] syms = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder sb = new StringBuilder();
        int v = n;
        for (int i = 0; i < vals.length; i++) {
            while (v >= vals[i]) {
                sb.append(syms[i]);
                v -= vals[i];
            }
        }
        return sb.toString();
    }
}
