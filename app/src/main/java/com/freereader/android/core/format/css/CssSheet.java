package com.freereader.android.core.format.css;

import com.freereader.android.core.ir.Style;
import com.freereader.android.core.util.XmlLite;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * EPUB/HTML 的 CSS 子集（纯 Java，JVM 可断言）。
 * 支持：标签/类/id/属性/后代/子代/逗号列表/*、:first-child/:first-of-type、!important 与特异性、
 * @media all|screen（print 忽略）、font-size（em/%/px/pt）、font-weight/style/family、text-align/indent、
 * line-height、letter-spacing、颜色/背景色、margin/padding、display（none/block/inline…）、
 * white-space、text-decoration、vertical-align、page-break-before、list-style-type、text-transform。
 * 其余属性静默忽略（不阻断解析）。
 */
public final class CssSheet {

    /** 解析结果：算平后的 Style + 若干块级行为标记。 */
    public static final class Resolved {
        public Style style = new Style();
        public boolean displayNone;
        public boolean pageBreakBefore;
        public String display = "";        // "block"/"inline"/"none"/"list-item"/"table"...
        public String listStyleType = "";
        public String textTransform = "";
    }

    private static final class Decl {
        String prop;
        String value;
        boolean important;
    }

    private static final class Rule {
        final List<Selector> selectors = new ArrayList<>();
        final List<Decl> decls = new ArrayList<>();
        int order;
    }

    private static final class Part {
        String tag = "*";
        String id;
        final List<String> classes = new ArrayList<>();
        final List<String[]> attrs = new ArrayList<>(); // {name, valueOrNull}
        boolean firstChild;
        boolean firstOfType;
    }

    private static final class Step {
        Part part;
        char comb; // 与上一个 step 的关系：' ' 后代 / '>' 子代
    }

    private static final class Selector {
        final List<Step> steps = new ArrayList<>();
        int a; // id 数
        int b; // class/attr/pseudo 数
        int c; // tag 数
    }

    private static final class Cand {
        String prop;
        String value;
        boolean important;
        int a;
        int b;
        int c;
        int order;
        int seq;
    }

    private final List<Rule> rules = new ArrayList<>();
    private int orderCounter;
    private int seqCounter;

    public CssSheet() {
    }

    public CssSheet copy() {
        CssSheet c = new CssSheet();
        c.orderCounter = orderCounter;
        c.seqCounter = seqCounter;
        c.rules.addAll(rules);
        return c;
    }

    public int ruleCount() {
        return rules.size();
    }

    // ---------- CSS 解析 ----------

    public void parse(String css) {
        if (css == null || css.isEmpty()) return;
        String clean = stripComments(css);
        parseRegion(clean, 0, clean.length());
    }

    private void parseRegion(String css, int start, int end) {
        int i = start;
        while (i < end) {
            while (i < end && Character.isWhitespace(css.charAt(i))) i++;
            if (i >= end) break;
            if (css.charAt(i) == '@') {
                int brace = findTop(css, i, end, '{');
                int semi = findTop(css, i, end, ';');
                if (semi >= 0 && (brace < 0 || semi < brace)) {
                    i = semi + 1; // @import / @charset 之类单行 at-rule
                    continue;
                }
                if (brace < 0) break;
                String prelude = css.substring(i, brace).trim().toLowerCase(Locale.ROOT);
                int close = matchBrace(css, brace, end);
                if (close < 0) break;
                if (prelude.startsWith("@media")) {
                    boolean printOnly = prelude.contains("print")
                            && !prelude.contains("screen") && !prelude.contains("all");
                    if (!printOnly) parseRegion(css, brace + 1, close);
                }
                // @font-face / @page / @keyframes / @supports 忽略
                i = close + 1;
                continue;
            }
            int brace = findTop(css, i, end, '{');
            if (brace < 0) break;
            int close = matchBrace(css, brace, end);
            if (close < 0) break;
            String selText = css.substring(i, brace).trim();
            String body = css.substring(brace + 1, close);
            Rule r = new Rule();
            r.order = orderCounter++;
            parseSelectors(selText, r.selectors);
            r.decls.addAll(parseDecls(body));
            if (!r.selectors.isEmpty() && !r.decls.isEmpty()) rules.add(r);
            i = close + 1;
        }
    }

    private static String stripComments(String css) {
        StringBuilder sb = new StringBuilder(css.length());
        int i = 0;
        int n = css.length();
        while (i < n) {
            char c = css.charAt(i);
            if (c == '/' && i + 1 < n && css.charAt(i + 1) == '*') {
                int end = css.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                sb.append(' ');
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /** 在括号/引号之外找字符。 */
    private static int findTop(String s, int from, int end, char target) {
        int depth = 0;
        char quote = 0;
        for (int i = from; i < end; i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
                continue;
            }
            if (c == '(' || c == '[') depth++;
            else if (c == ')' || c == ']') depth = Math.max(0, depth - 1);
            else if (c == target && depth == 0) return i;
        }
        return -1;
    }

    private static int matchBrace(String s, int open, int end) {
        int depth = 0;
        char quote = 0;
        for (int i = open; i < end; i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static List<Decl> parseDecls(String body) {
        List<Decl> out = new ArrayList<>();
        for (String raw : splitTop(body, ';')) {
            String s = raw.trim();
            if (s.isEmpty()) continue;
            int colon = s.indexOf(':');
            if (colon <= 0) continue;
            String prop = s.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String val = s.substring(colon + 1).trim();
            boolean imp = false;
            if (val.toLowerCase(Locale.ROOT).endsWith("!important")) {
                imp = true;
                val = val.substring(0, val.length() - 10).trim();
            }
            if (prop.isEmpty() || val.isEmpty()) continue;
            addExpanded(out, prop, val, imp);
        }
        return out;
    }

    /** 展开常用简写为长写（保持声明顺序：前面的长写可被后面的简写覆盖，反之亦然）。 */
    private static void addExpanded(List<Decl> out, String prop, String val, boolean imp) {
        if (prop.equals("margin") || prop.equals("padding")) {
            String[] parts = splitSpace(val);
            String t, r, b, l;
            if (parts.length == 1) {
                t = r = b = l = parts[0];
            } else if (parts.length == 2) {
                t = b = parts[0];
                r = l = parts[1];
            } else if (parts.length == 3) {
                t = parts[0];
                r = l = parts[1];
                b = parts[2];
            } else if (parts.length >= 4) {
                t = parts[0];
                r = parts[1];
                b = parts[2];
                l = parts[3];
            } else {
                return;
            }
            String pfx = prop.equals("margin") ? "margin-" : "padding-";
            out.add(decl(pfx + "top", t, imp));
            out.add(decl(pfx + "right", r, imp));
            out.add(decl(pfx + "bottom", b, imp));
            out.add(decl(pfx + "left", l, imp));
            return;
        }
        if (prop.equals("background")) {
            String color = extractColor(val);
            if (color != null) {
                out.add(decl("background-color", color, imp));
                return;
            }
        }
        if (prop.equals("list-style")) {
            out.add(decl("list-style-type", val, imp));
            return;
        }
        if (prop.equals("font")) {
            // 只取其中的斜体/粗体/字号
            String low = val.toLowerCase(Locale.ROOT);
            if (low.contains("italic") || low.contains("oblique")) out.add(decl("font-style", "italic", imp));
            if (low.contains("bold")) out.add(decl("font-weight", "bold", imp));
            Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?(?:px|pt|em|%)|small|medium|large|x-small|xx-small|x-large|xx-large)(?:/(\\S+))?").matcher(low);
            if (m.find()) {
                out.add(decl("font-size", m.group(1), imp));
                if (m.group(2) != null) out.add(decl("line-height", m.group(2), imp));
            }
            return;
        }
        if (prop.equals("text-decoration")) {
            String low = val.toLowerCase(Locale.ROOT);
            if (low.contains("underline")) out.add(decl("text-decoration-underline", "true", imp));
            if (low.contains("line-through")) out.add(decl("text-decoration-strike", "true", imp));
            if (low.contains("none")) {
                out.add(decl("text-decoration-underline", "false", imp));
                out.add(decl("text-decoration-strike", "false", imp));
            }
            return;
        }
        out.add(decl(prop, val, imp));
    }

    private static Decl decl(String prop, String val, boolean imp) {
        Decl d = new Decl();
        d.prop = prop;
        d.value = val;
        d.important = imp;
        return d;
    }

    private static String[] splitSpace(String v) {
        String t = v.trim();
        if (t.isEmpty()) return new String[0];
        return t.split("\\s+");
    }

    private static List<String> splitTop(String s, char sep) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') quote = c;
            else if (c == '(' || c == '[') depth++;
            else if (c == ')' || c == ']') depth = Math.max(0, depth - 1);
            else if (c == sep && depth == 0) {
                out.add(s.substring(start, i));
                start = i + 1;
            }
        }
        out.add(s.substring(start));
        return out;
    }

    private static void parseSelectors(String text, List<Selector> out) {
        for (String raw : splitTop(text, ',')) {
            Selector sel = parseSelector(raw.trim());
            if (sel != null) out.add(sel);
        }
    }

    private static Selector parseSelector(String s) {
        if (s.isEmpty()) return null;
        Selector sel = new Selector();
        int i = 0;
        int n = s.length();
        char comb = 0;
        while (i < n) {
            while (i < n && Character.isWhitespace(s.charAt(i))) i++;
            if (i >= n) break;
            char c0 = s.charAt(i);
            if (c0 == '>' || c0 == '+' || c0 == '~') {
                if (c0 != '>') return null;
                comb = '>';
                i++;
                continue;
            }
            int start = i;
            while (i < n) {
                char c = s.charAt(i);
                if (Character.isWhitespace(c) || c == '>' || c == '+' || c == '~') break;
                i++;
            }
            String comp = s.substring(start, i);
            Part p = parsePart(comp);
            if (p == null) return null;
            Step st = new Step();
            st.part = p;
            st.comb = sel.steps.isEmpty() ? 0 : (comb == 0 ? ' ' : comb);
            sel.steps.add(st);
            comb = ' ';
            // 看后面有没有显式组合符
            int j = i;
            while (j < n && Character.isWhitespace(s.charAt(j))) j++;
            if (j < n && (s.charAt(j) == '>' || s.charAt(j) == '+' || s.charAt(j) == '~')) {
                if (s.charAt(j) != '>') return null;
                comb = '>';
                i = j + 1;
            }
        }
        if (sel.steps.isEmpty()) return null;
        // 统计特异性
        for (Step st : sel.steps) {
            Part p = st.part;
            if (p.id != null) sel.a++;
            sel.b += p.classes.size() + p.attrs.size() + (p.firstChild ? 1 : 0) + (p.firstOfType ? 1 : 0);
            if (!"*".equals(p.tag)) sel.c++;
        }
        return sel;
    }

    private static Part parsePart(String comp) {
        Part p = new Part();
        int i = 0;
        int n = comp.length();
        if (i < n && comp.charAt(i) == '*') {
            p.tag = "*";
            i++;
        } else {
            int start = i;
            while (i < n) {
                char c = comp.charAt(i);
                if (c == '.' || c == '#' || c == '[' || c == ':') break;
                i++;
            }
            if (i > start) p.tag = comp.substring(start, i).toLowerCase(Locale.ROOT);
            else if (i < n) p.tag = "*";
        }
        while (i < n) {
            char c = comp.charAt(i);
            if (c == '.') {
                i++;
                int start = i;
                while (i < n && comp.charAt(i) != '.' && comp.charAt(i) != '#' && comp.charAt(i) != '[' && comp.charAt(i) != ':') i++;
                if (i == start) return null;
                p.classes.add(comp.substring(start, i));
            } else if (c == '#') {
                i++;
                int start = i;
                while (i < n && comp.charAt(i) != '.' && comp.charAt(i) != '#' && comp.charAt(i) != '[' && comp.charAt(i) != ':') i++;
                if (i == start) return null;
                p.id = comp.substring(start, i);
            } else if (c == '[') {
                int close = comp.indexOf(']', i + 1);
                if (close < 0) return null;
                String inner = comp.substring(i + 1, close).trim();
                int eq = inner.indexOf('=');
                if (eq < 0) {
                    p.attrs.add(new String[]{inner.toLowerCase(Locale.ROOT), null});
                } else {
                    String k = inner.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                    String v = inner.substring(eq + 1).trim();
                    if (v.length() >= 2 && (v.charAt(0) == '"' || v.charAt(0) == '\'')) {
                        v = v.substring(1, v.length() - 1);
                    }
                    p.attrs.add(new String[]{k, v});
                }
                i = close + 1;
            } else if (c == ':') {
                i++;
                if (i < n && comp.charAt(i) == ':') return null; // 伪元素不支持
                int start = i;
                while (i < n && (Character.isLetterOrDigit(comp.charAt(i)) || comp.charAt(i) == '-')) i++;
                String ps = comp.substring(start, i).toLowerCase(Locale.ROOT);
                if (ps.equals("first-child")) p.firstChild = true;
                else if (ps.equals("first-of-type")) p.firstOfType = true;
                else return null;
                // 带括号的参数（:nth-child(...)）不支持
                if (i < n && comp.charAt(i) == '(') {
                    int close = comp.indexOf(')', i);
                    if (close < 0) return null;
                    i = close + 1;
                }
            } else {
                return null;
            }
        }
        return p;
    }

    // ---------- 选择器匹配 ----------

    private static boolean matchPart(XmlLite.Node el, Part p) {
        if (el == null || !el.isElement()) return false;
        if (!"*".equals(p.tag) && !p.tag.equals(el.local)) return false;
        if (p.id != null && !p.id.equals(el.attr("id"))) return false;
        if (!p.classes.isEmpty()) {
            String cls = el.attr("class");
            if (cls == null) return false;
            String[] tokens = cls.trim().split("\\s+");
            for (String want : p.classes) {
                boolean ok = false;
                for (String t : tokens) if (t.equals(want)) { ok = true; break; }
                if (!ok) return false;
            }
        }
        for (String[] a : p.attrs) {
            String v = el.attr(a[0]);
            if (v == null) return false;
            if (a[1] != null && !a[1].equals(v.trim())) return false;
        }
        if (p.firstChild && el.elementIndex() != 0) return false;
        if (p.firstOfType && el.sameTypeIndex() != 0) return false;
        return true;
    }

    private static boolean matchStep(XmlLite.Node el, Selector sel, int idx) {
        if (el == null || !el.isElement()) return false;
        Step st = sel.steps.get(idx);
        if (!matchPart(el, st.part)) return false;
        if (idx == 0) return true;
        if (st.comb == '>') {
            XmlLite.Node par = el.parent;
            while (par != null && !par.isElement()) par = par.parent;
            return matchStep(par, sel, idx - 1);
        }
        for (XmlLite.Node par = el.parent; par != null; par = par.parent) {
            if (par.isElement() && matchStep(par, sel, idx - 1)) return true;
        }
        return false;
    }

    private static boolean matches(XmlLite.Node el, Selector sel) {
        return matchStep(el, sel, sel.steps.size() - 1);
    }

    // ---------- 计算样式 ----------

    public Resolved resolve(XmlLite.Node el, Style parent) {
        return resolve(el, parent, null, null);
    }

    /**
     * 算平一个元素的样式：继承父级 → 标签默认（tagDefaults，可为 null）→ 匹配的 CSS 规则 → 行内 style。
     * 颜色/字体/行距等继承字段从 parent 复制；margin/bgColor 不继承。
     */
    public Resolved resolve(XmlLite.Node el, Style parent, Style tagDefaults, String inlineStyle) {
        Resolved res = new Resolved();
        Style s = new Style();
        Style par = parent == null ? new Style() : parent;
        // 继承字段
        s.fontFamily = par.fontFamily;
        s.sizeEm = par.sizeEm;
        s.weight = par.weight;
        s.italic = par.italic;
        s.underline = par.underline;
        s.strike = par.strike;
        s.color = par.color;
        s.align = par.align;
        s.lineHeightMult = par.lineHeightMult;
        s.indentEm = par.indentEm;
        s.letterSpacingEm = par.letterSpacingEm;
        s.valign = Style.VALIGN_NORMAL;
        s.pre = par.pre;
        // 不继承：bgColor / margins / valign
        float parentSize = par.sizeEm;

        if (tagDefaults != null) applyStyleDefaults(s, tagDefaults);

        List<Cand> cands = new ArrayList<>();
        if (el != null) {
            for (Rule r : rules) {
                for (Selector sel : r.selectors) {
                    if (!matches(el, sel)) continue;
                    for (Decl d : r.decls) {
                        Cand c = new Cand();
                        c.prop = d.prop;
                        c.value = d.value;
                        c.important = d.important;
                        c.a = sel.a;
                        c.b = sel.b;
                        c.c = sel.c;
                        c.order = r.order;
                        c.seq = seqCounter++;
                        cands.add(c);
                    }
                }
            }
            // HTML 表现属性 align / bgcolor（优先级最低）
            String al = el.attr("align");
            if (al != null) {
                Cand c = new Cand();
                c.prop = "text-align";
                c.value = al;
                c.order = -1;
                c.seq = -1;
                cands.add(c);
            }
            String bg = el.attr("bgcolor");
            if (bg != null) {
                Cand c = new Cand();
                c.prop = "background-color";
                c.value = bg;
                c.order = -1;
                c.seq = -2;
                cands.add(c);
            }
        }
        // 行内样式：特异性高于所有普通规则，但输给 !important 规则
        if (inlineStyle != null && !inlineStyle.isEmpty()) {
            for (Decl d : parseDecls(inlineStyle)) {
                Cand c = new Cand();
                c.prop = d.prop;
                c.value = d.value;
                c.important = d.important;
                c.a = d.important ? 1001 : 1000;
                c.order = Integer.MAX_VALUE - 1;
                c.seq = seqCounter++;
                cands.add(c);
            }
        }

        Collections.sort(cands, new Comparator<Cand>() {
            @Override
            public int compare(Cand x, Cand y) {
                int r = Boolean.compare(x.important, y.important);
                if (r != 0) return r;
                r = Integer.compare(x.a, y.a);
                if (r != 0) return r;
                r = Integer.compare(x.b, y.b);
                if (r != 0) return r;
                r = Integer.compare(x.c, y.c);
                if (r != 0) return r;
                r = Integer.compare(x.order, y.order);
                if (r != 0) return r;
                return Integer.compare(x.seq, y.seq);
            }
        });

        // 每个属性最终生效值
        LinkedHashMap<String, String> win = new LinkedHashMap<>();
        for (Cand c : cands) win.put(c.prop, c.value);

        // 1) font-size 先算（其他相对单位依赖它）
        String fs = win.get("font-size");
        if (fs != null) {
            Float ratio = fontSizeRatio(fs.trim());
            if (ratio != null) {
                float v = parentSize * ratio;
                s.sizeEm = Math.max(0.3f, Math.min(4f, v));
            }
        }
        float mySize = s.sizeEm;
        // 2) 其余属性
        for (Map.Entry<String, String> e : win.entrySet()) {
            if (e.getKey().equals("font-size")) continue;
            applyProp(s, res, el, e.getKey(), e.getValue(), mySize);
        }
        res.style = s;
        return res;
    }

    private static void applyStyleDefaults(Style s, Style d) {
        if (d.fontFamily != Style.FONT_UNSET) s.fontFamily = d.fontFamily;
        if (d.sizeEm != 1f) s.sizeEm = s.sizeEm * d.sizeEm;
        if (d.weight != 400) s.weight = d.weight;
        if (d.italic) s.italic = true;
        if (d.underline) s.underline = true;
        if (d.strike) s.strike = true;
        if (d.align != Style.ALIGN_UNSET) s.align = d.align;
        if (!Float.isNaN(d.marginTopEm)) s.marginTopEm = d.marginTopEm;
        if (!Float.isNaN(d.marginBottomEm)) s.marginBottomEm = d.marginBottomEm;
        if (!Float.isNaN(d.marginLeftEm)) s.marginLeftEm = d.marginLeftEm;
        if (!Float.isNaN(d.marginRightEm)) s.marginRightEm = d.marginRightEm;
        if (d.valign != Style.VALIGN_NORMAL) s.valign = d.valign;
        if (d.pre) s.pre = true;
    }

    private void applyProp(Style s, Resolved res, XmlLite.Node el, String prop, String value, float mySize) {
        String v = value.trim();
        String low = v.toLowerCase(Locale.ROOT);
        switch (prop) {
            case "font-family": {
                s.fontFamily = mapFontFamily(low);
                break;
            }
            case "font-weight": {
                s.weight = fontWeight(low) ? 700 : 400;
                break;
            }
            case "font-style": {
                s.italic = low.equals("italic") || low.equals("oblique") || low.startsWith("oblique ");
                break;
            }
            case "text-align": {
                if (low.equals("left") || low.equals("start")) s.align = Style.ALIGN_LEFT;
                else if (low.equals("center")) s.align = Style.ALIGN_CENTER;
                else if (low.equals("right") || low.equals("end")) s.align = Style.ALIGN_RIGHT;
                else if (low.equals("justify")) s.align = Style.ALIGN_JUSTIFY;
                break;
            }
            case "text-indent": {
                Float em = lengthToEm(low, mySize, true);
                if (em != null) s.indentEm = em;
                break;
            }
            case "line-height": {
                Float mult = lineHeight(low, mySize);
                if (mult != null) s.lineHeightMult = mult;
                break;
            }
            case "letter-spacing": {
                Float em = lengthToEm(low, mySize, false);
                if (em != null) s.letterSpacingEm = Math.max(-0.2f, Math.min(1f, em));
                break;
            }
            case "color": {
                int c = parseColor(v);
                if (c != 0) s.color = c;
                break;
            }
            case "background-color": {
                int c = parseColor(v);
                s.bgColor = c;
                break;
            }
            case "margin-top": {
                Float em = lengthToEm(low, mySize, false);
                if (em != null) s.marginTopEm = clampMargin(em);
                break;
            }
            case "margin-bottom": {
                Float em = lengthToEm(low, mySize, false);
                if (em != null) s.marginBottomEm = clampMargin(em);
                break;
            }
            case "margin-left": {
                Float em = lengthToEm(low, mySize, false);
                if (em != null) s.marginLeftEm = Math.max(0f, Math.min(3f, em));
                break;
            }
            case "margin-right": {
                Float em = lengthToEm(low, mySize, false);
                if (em != null) s.marginRightEm = Math.max(0f, Math.min(3f, em));
                break;
            }
            case "text-decoration-underline": {
                s.underline = low.equals("true");
                break;
            }
            case "text-decoration-strike": {
                s.strike = low.equals("true");
                break;
            }
            case "vertical-align": {
                if (low.equals("super")) s.valign = Style.VALIGN_SUPER;
                else if (low.equals("sub")) s.valign = Style.VALIGN_SUB;
                else s.valign = Style.VALIGN_NORMAL;
                break;
            }
            case "white-space": {
                s.pre = low.equals("pre") || low.equals("pre-wrap") || low.equals("pre-line") || low.equals("break-spaces");
                break;
            }
            case "display": {
                res.display = low;
                if (low.equals("none")) res.displayNone = true;
                break;
            }
            case "page-break-before":
            case "break-before": {
                if (low.startsWith("always") || low.startsWith("page") || low.startsWith("left") || low.startsWith("right")) {
                    res.pageBreakBefore = true;
                }
                break;
            }
            case "list-style-type": {
                String first = low.split("\\s+")[0];
                res.listStyleType = first;
                break;
            }
            case "text-transform": {
                res.textTransform = low;
                break;
            }
            default:
                break;
        }
    }

    // ---------- 单位/颜色解析 ----------

    private static float clampMargin(float em) {
        return Math.max(-1f, Math.min(3f, em));
    }

    private static boolean fontWeight(String v) {
        if (v.equals("bold") || v.equals("bolder")) return true;
        if (v.equals("normal") || v.equals("lighter")) return false;
        try {
            return Integer.parseInt(v.trim()) >= 600;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static Float fontSizeRatio(String v) {
        String low = v.toLowerCase(Locale.ROOT);
        switch (low) {
            case "xx-small": return 0.6f;
            case "x-small": return 0.75f;
            case "small": return 0.85f;
            case "medium": return 1f;
            case "large": return 1.2f;
            case "x-large": return 1.4f;
            case "xx-large": return 1.7f;
            case "smaller": return 0.85f;
            case "larger": return 1.2f;
            default: break;
        }
        int unit = unitStart(low);
        if (unit < 0) return null;
        String num = low.substring(0, unit).trim();
        String u = low.substring(unit).trim();
        float n;
        try {
            n = Float.parseFloat(num);
        } catch (NumberFormatException e) {
            return null;
        }
        if (u.equals("em")) return n;
        if (u.equals("rem") || u.equals("")) return n;
        if (u.equals("%")) return n / 100f;
        if (u.startsWith("px")) return n / 16f;   // 16px = 1em（AGENTS 覆盖表）
        if (u.startsWith("pt")) return n / 12f;   // 12pt = 1em
        if (u.startsWith("pc")) return n;         // 1pc = 16px = 1em
        return null;
    }

    private static int unitStart(String low) {
        for (int i = 0; i < low.length(); i++) {
            char c = low.charAt(i);
            if (!(Character.isDigit(c) || c == '.' || c == '-' || c == '+')) return i;
        }
        return -1;
    }

    /**
     * 长度 → 相对基准字号的 em 值（相对单位 em 已乘元素字号 mySize；px/pt 按 16px=1em、12pt=1em）。
     * forIndent=true 时返回 SpanBuilder 用的「相对元素字号的 em」（px 值要再除以 mySize）。
     */
    private static Float lengthToEm(String v, float mySize, boolean forIndent) {
        String low = v.trim().toLowerCase(Locale.ROOT);
        if (low.equals("auto") || low.equals("normal") || low.equals("none")) return null;
        // 只取第一个值（margin: ... 已在展开时拆过）
        int sp = low.indexOf(' ');
        if (sp > 0) low = low.substring(0, sp);
        int ui = unitStart(low);
        if (ui <= 0) {
            if (low.equals("0")) return 0f;
            return null;
        }
        String num = low.substring(0, ui);
        String u = low.substring(ui);
        float n;
        try {
            n = Float.parseFloat(num);
        } catch (NumberFormatException e) {
            return null;
        }
        if (u.equals("em")) return forIndent ? n : n * mySize;
        if (u.equals("rem")) return forIndent ? n / Math.max(0.01f, mySize) : n;
        if (u.equals("%")) {
            // 百分比：缩进按宽度无法算，这里按 0；margin 百分比近似 em（忽略）
            return null;
        }
        float baseEm;
        if (u.startsWith("px")) baseEm = n / 16f;
        else if (u.startsWith("pt")) baseEm = n / 12f;
        else if (u.startsWith("pc")) baseEm = n;
        else if (u.startsWith("mm")) baseEm = n * 96f / 25.4f / 16f;
        else if (u.startsWith("cm")) baseEm = n * 96f / 2.54f / 16f;
        else if (u.startsWith("in")) baseEm = n / 16f;
        else return null;
        return forIndent ? baseEm / Math.max(0.01f, mySize) : baseEm;
    }

    private static Float lineHeight(String v, float mySize) {
        String low = v.trim().toLowerCase(Locale.ROOT);
        if (low.equals("normal")) return null;
        int ui = unitStart(low);
        if (ui < 0) {
            try {
                float n = Float.parseFloat(low);
                return clampLineHeight(n);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (ui == 0) return null;
        try {
            float n = Float.parseFloat(low.substring(0, ui));
            String u = low.substring(ui);
            float ratio;
            if (u.startsWith("px")) ratio = (n / 16f) / Math.max(0.01f, mySize);
            else if (u.startsWith("pt")) ratio = (n / 12f) / Math.max(0.01f, mySize);
            else if (u.startsWith("%")) ratio = n / 100f;
            else if (u.startsWith("em")) ratio = n;
            else return null;
            return clampLineHeight(ratio);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Float clampLineHeight(float r) {
        if (r <= 0) return null;
        return Math.max(0.8f, Math.min(3f, r));
    }

    private static int mapFontFamily(String low) {
        if (low.contains("mono") || low.contains("courier") || low.contains("consolas") || low.contains("menlo")) {
            return Style.FONT_MONO;
        }
        if (low.contains("sans") || low.contains("arial") || low.contains("helvetica") || low.contains("verdana")
                || low.contains("tahoma") || low.contains("黑体")) {
            return Style.FONT_SANS;
        }
        if (low.contains("serif") || low.contains("times") || low.contains("georgia") || low.contains("song")
                || low.contains("ming") || low.contains("宋") || low.contains("楷")) {
            return Style.FONT_SERIF;
        }
        return Style.FONT_SERIF;
    }

    private static String extractColor(String val) {
        // 取 background 里的第一个可解析颜色词
        for (String tok : val.trim().split("\\s+")) {
            if (parseColor(tok) != 0) return tok;
        }
        return null;
    }

    private static final Map<String, Integer> NAMED = new HashMap<>();

    static {
        NAMED.put("black", 0xFF000000);
        NAMED.put("white", 0xFFFFFFFF);
        NAMED.put("red", 0xFFFF0000);
        NAMED.put("green", 0xFF008000);
        NAMED.put("blue", 0xFF0000FF);
        NAMED.put("gray", 0xFF808080);
        NAMED.put("grey", 0xFF808080);
        NAMED.put("silver", 0xFFC0C0C0);
        NAMED.put("yellow", 0xFFFFFF00);
        NAMED.put("cyan", 0xFF00FFFF);
        NAMED.put("aqua", 0xFF00FFFF);
        NAMED.put("magenta", 0xFFFF00FF);
        NAMED.put("fuchsia", 0xFFFF00FF);
        NAMED.put("orange", 0xFFFFA500);
        NAMED.put("brown", 0xFFA52A2A);
        NAMED.put("purple", 0xFF800080);
        NAMED.put("pink", 0xFFFFC0CB);
        NAMED.put("navy", 0xFF000080);
        NAMED.put("teal", 0xFF008080);
        NAMED.put("olive", 0xFF808000);
        NAMED.put("maroon", 0xFF800000);
        NAMED.put("lime", 0xFF00FF00);
        NAMED.put("darkgray", 0xFFA9A9A9);
        NAMED.put("darkgrey", 0xFFA9A9A9);
        NAMED.put("lightgray", 0xFFD3D3D3);
        NAMED.put("lightgrey", 0xFFD3D3D3);
    }

    /** 解析 CSS 颜色为 ARGB；不支持/透明返回 0（Style 0 = 主题色/无背景）。 */
    public static int parseColor(String v) {
        if (v == null) return 0;
        String s = v.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty() || s.equals("transparent") || s.equals("inherit") || s.equals("initial") || s.equals("none")) {
            return 0;
        }
        Integer named = NAMED.get(s);
        if (named != null) return named;
        if (s.charAt(0) == '#') {
            String h = s.substring(1);
            if (h.length() == 3) {
                try {
                    int r = Integer.parseInt(h.substring(0, 1), 16);
                    int g = Integer.parseInt(h.substring(1, 2), 16);
                    int b = Integer.parseInt(h.substring(2, 3), 16);
                    return 0xFF000000 | (r * 17 << 16) | (g * 17 << 8) | (b * 17);
                } catch (NumberFormatException e) {
                    return 0;
                }
            }
            if (h.length() == 6) {
                try {
                    return 0xFF000000 | Integer.parseInt(h, 16);
                } catch (NumberFormatException e) {
                    return 0;
                }
            }
            return 0;
        }
        if (s.startsWith("rgb(") && s.endsWith(")")) {
            String inner = s.substring(4, s.length() - 1);
            String[] p = inner.split(",");
            if (p.length == 3) {
                try {
                    int r = clampi((int) Float.parseFloat(p[0].trim()));
                    int g = clampi((int) Float.parseFloat(p[1].trim()));
                    int b = clampi((int) Float.parseFloat(p[2].trim()));
                    return 0xFF000000 | (r << 16) | (g << 8) | b;
                } catch (NumberFormatException e) {
                    return 0;
                }
            }
        }
        return 0;
    }

    private static int clampi(int v) {
        return Math.max(0, Math.min(255, v));
    }

    /** 解析行内 style 属性并直接写进给定 Style（供简单场景使用，不含块级标记）。 */
    public static void applyInline(Style target, String styleAttr, float parentSize) {
        if (target == null || styleAttr == null || styleAttr.isEmpty()) return;
        CssSheet tmp = new CssSheet();
        // 借助 resolve：构造一个空节点带上行内样式
        XmlLite.Node dummy = new XmlLite.Node();
        dummy.name = "span";
        dummy.local = "span";
        Resolved r = tmp.resolve(dummy, target, null, styleAttr);
        target.fontFamily = r.style.fontFamily;
        target.sizeEm = r.style.sizeEm * parentSize / Math.max(0.01f, target.sizeEm == 0 ? 1f : target.sizeEm);
        target.weight = r.style.weight;
        target.italic = r.style.italic;
        target.underline = r.style.underline;
        target.strike = r.style.strike;
        target.color = r.style.color;
        target.align = r.style.align;
        target.lineHeightMult = r.style.lineHeightMult;
        target.indentEm = r.style.indentEm;
        target.letterSpacingEm = r.style.letterSpacingEm;
        target.valign = r.style.valign;
        target.pre = r.style.pre;
    }
}
