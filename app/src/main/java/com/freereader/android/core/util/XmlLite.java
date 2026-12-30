package com.freereader.android.core.util;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 轻量 XML/HTML 解析器（纯 Java，JVM 可断言；不依赖 XmlPullParser/SAX）。
 *
 * 面向 EPUB 里的 XHTML / OPF / NCX / container.xml：
 *  - 先按 DTD 实体声明 + 常见 HTML 命名实体 + 数字实体解码
 *  - 对不合法 XML 尽量宽松：未闭合标签自动闭合、错配结束标签弹栈到匹配项、属性值可不加引号
 *  - 节点树保留元素与文本（文本节点 name="#text"），元素名/属性名存小写原名，另提供 localName 去掉前缀
 *  - 跳过注释、处理指令、DOCTYPE 与 CDATA（CDATA 内容按文本保留）
 */
public final class XmlLite {

    public static final class Node {
        /** 元素名（小写、保留前缀，如 "dc:title"）；文本节点为 "#text"。 */
        public String name;
        /** 去掉命名空间前缀的小写名（"title"）。 */
        public String local;
        /** 文本节点内容；元素节点为 null。 */
        public String text;
        public final Map<String, String> attrs = new LinkedHashMap<>();
        public final List<Node> children = new ArrayList<>();
        public Node parent;

        public boolean isText() {
            return "#text".equals(name);
        }

        public boolean isElement() {
            return !isText();
        }

        public String attr(String key) {
            if (key == null) return null;
            String k = key.toLowerCase(Locale.ROOT);
            String v = attrs.get(k);
            if (v != null) return v;
            // 去掉前缀/补前缀的宽松查找（epub:type ↔ type）
            int ci = k.indexOf(':');
            String lk = ci >= 0 ? k.substring(ci + 1) : k;
            for (Map.Entry<String, String> e : attrs.entrySet()) {
                String ek = e.getKey();
                int ei = ek.indexOf(':');
                String el = ei >= 0 ? ek.substring(ei + 1) : ek;
                if (el.equals(lk)) return e.getValue();
            }
            return null;
        }

        public boolean hasAttr(String key) {
            return attr(key) != null;
        }

        /** 元素所有文本（含后代，不插入空白；跳过 script/style）。 */
        public String textContent() {
            if (isText()) return text == null ? "" : text;
            StringBuilder sb = new StringBuilder();
            appendText(this, sb);
            return sb.toString();
        }

        /** 原样取所有后代文本（含 script/style 内容，CDATA 已并入）。 */
        public String rawText() {
            StringBuilder sb = new StringBuilder();
            rawAll(this, sb);
            return sb.toString();
        }

        private static void rawAll(Node n, StringBuilder sb) {
            if (n.isText()) {
                if (n.text != null) sb.append(n.text);
                return;
            }
            for (Node c : n.children) rawAll(c, sb);
        }

        private static void appendText(Node n, StringBuilder sb) {
            if (n.isText()) {
                if (n.text != null) sb.append(n.text);
                return;
            }
            if ("script".equals(n.local) || "style".equals(n.local)) return;
            for (Node c : n.children) appendText(c, sb);
        }

        /** 直接子元素（按文档顺序）。 */
        public List<Node> elements() {
            List<Node> out = new ArrayList<>();
            for (Node c : children) if (c.isElement()) out.add(c);
            return out;
        }

        /** 直接子元素里第一个 localName 命中的。 */
        public Node child(String localName) {
            String t = localName.toLowerCase(Locale.ROOT);
            for (Node c : children) {
                if (c.isElement() && t.equals(c.local)) return c;
            }
            return null;
        }

        public List<Node> children(String localName) {
            List<Node> out = new ArrayList<>();
            String t = localName.toLowerCase(Locale.ROOT);
            for (Node c : children) {
                if (c.isElement() && t.equals(c.local)) out.add(c);
            }
            return out;
        }

        /** 深度优先找第一个 localName 命中的后代元素。 */
        public Node find(String localName) {
            String t = localName.toLowerCase(Locale.ROOT);
            for (Node c : children) {
                if (c.isElement()) {
                    if (t.equals(c.local)) return c;
                    Node r = c.find(t);
                    if (r != null) return r;
                }
            }
            return null;
        }

        public List<Node> findAll(String localName) {
            List<Node> out = new ArrayList<>();
            findAll(this, localName.toLowerCase(Locale.ROOT), out);
            return out;
        }

        private static void findAll(Node n, String target, List<Node> out) {
            for (Node c : n.children) {
                if (!c.isElement()) continue;
                if (target.equals(c.local)) out.add(c);
                findAll(c, target, out);
            }
        }

        /** 元素在父元素里的兄弟元素下标（0-based，无父返回 -1）。 */
        public int elementIndex() {
            if (parent == null) return -1;
            int idx = 0;
            for (Node c : parent.children) {
                if (c == this) return idx;
                if (c.isElement()) idx++;
            }
            return -1;
        }

        public int sameTypeIndex() {
            if (parent == null) return -1;
            int idx = 0;
            for (Node c : parent.children) {
                if (c == this) return idx;
                if (c.isElement() && c.local.equals(local)) idx++;
            }
            return -1;
        }
    }

    private static final String[] VOID_TAGS = {
            "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param",
            "source", "track", "wbr"
    };

    private XmlLite() {
    }

    public static Node parse(byte[] bytes) {
        return parse(decodeXml(bytes), true);
    }

    /** XML 模式（OPF/NCX/container）：不做 HTML void 标签处理，<meta> 必须有结束标签或自闭合。 */
    public static Node parseBytesXml(byte[] bytes) {
        return parse(decodeXml(bytes), false);
    }

    public static Node parseXml(String xml) {
        return parse(xml, false);
    }

    /** 按 BOM / XML 声明 / UTF-8 解 XML 字节（XHTML 一般 UTF-8，GBK 兜底）。 */
    public static String decodeXml(byte[] bytes) {
        if (bytes == null) return "";
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        String head = new String(bytes, 0, Math.min(bytes.length, 400), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        int cs = head.indexOf("encoding");
        if (cs >= 0) {
            int q1 = -1;
            int start = cs + 8;
            while (start < head.length() && (head.charAt(start) == ' ' || head.charAt(start) == '=')) start++;
            if (start < head.length()) {
                char c = head.charAt(start);
                if (c == '"' || c == '\'') {
                    q1 = head.indexOf(c, start + 1);
                    if (q1 > start) {
                        String enc = head.substring(start + 1, q1).trim();
                        try {
                            return new String(bytes, java.nio.charset.Charset.forName(enc));
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        try {
            java.nio.charset.CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            return dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (Throwable t) {
            try {
                return new String(bytes, java.nio.charset.Charset.forName("GB18030"));
            } catch (Throwable t2) {
                return new String(bytes, StandardCharsets.ISO_8859_1);
            }
        }
    }

    public static Node parse(String xml) {
        return parse(xml, true);
    }

    private static Node parse(String xml, boolean htmlVoid) {
        Node document = new Node();
        document.name = "#document";
        document.local = "#document";
        if (xml == null || xml.isEmpty()) return document;

        Map<String, String> entities = new HashMap<>();
        entities.put("amp", "&");
        entities.put("lt", "<");
        entities.put("gt", ">");
        entities.put("quot", "\"");
        entities.put("apos", "'");
        addHtmlEntities(entities);

        List<Node> stack = new ArrayList<>();
        stack.add(document);
        int n = xml.length();
        int i = 0;
        StringBuilder text = new StringBuilder();
        while (i < n) {
            char c = xml.charAt(i);
            if (c != '<') {
                int next = xml.indexOf('<', i);
                if (next < 0) next = n;
                text.append(xml, i, next);
                i = next;
                continue;
            }
            // 先把攒着的文本提交
            if (text.length() > 0) {
                appendTextNode(stack.get(stack.size() - 1), decodeEntities(text.toString(), entities));
                text.setLength(0);
            }
            if (i + 1 >= n) {
                text.append('<');
                i++;
                continue;
            }
            char c1 = xml.charAt(i + 1);
            if (c1 == '!') {
                if (xml.startsWith("<!--", i)) {
                    int end = xml.indexOf("-->", i + 4);
                    i = end < 0 ? n : end + 3;
                } else if (xml.startsWith("<![CDATA[", i)) {
                    int end = xml.indexOf("]]>", i + 9);
                    String cd = end < 0 ? xml.substring(i + 9) : xml.substring(i + 9, end);
                    appendTextNode(stack.get(stack.size() - 1), cd);
                    i = end < 0 ? n : end + 3;
                } else if (xml.startsWith("<!DOCTYPE", i) || xml.startsWith("<!doctype", i)) {
                    // 跳过 DOCTYPE（处理内部子集 [...] 里的 ENTITY 声明）
                    i += 9;
                    int depth = 0;
                    while (i < n) {
                        char d = xml.charAt(i);
                        if (d == '[') {
                            depth++;
                            i++;
                        } else if (d == ']') {
                            if (depth > 0) depth--;
                            i++;
                        } else if (d == '>' && depth == 0) {
                            i++;
                            break;
                        } else if (xml.startsWith("<!ENTITY", i)) {
                            int end = xml.indexOf('>', i);
                            if (end < 0) end = n;
                            String decl = xml.substring(i + 8, end).trim();
                            int sp = 0;
                            while (sp < decl.length() && !Character.isWhitespace(decl.charAt(sp))) sp++;
                            String name = decl.substring(0, sp);
                            String rest = decl.substring(sp).trim();
                            if (!name.isEmpty() && rest.length() >= 2) {
                                char q = rest.charAt(0);
                                if (q == '"' || q == '\'') {
                                    int qe = rest.indexOf(q, 1);
                                    if (qe > 0) entities.put(name, decodeEntities(rest.substring(1, qe), entities));
                                }
                            }
                            i = end < 0 ? n : end + 1;
                        } else {
                            i++;
                        }
                    }
                } else {
                    int end = xml.indexOf('>', i);
                    i = end < 0 ? n : end + 1;
                }
                continue;
            }
            if (c1 == '?') {
                int end = xml.indexOf("?>", i + 2);
                i = end < 0 ? n : end + 2;
                continue;
            }
            if (c1 == '/') {
                int j = i + 2;
                while (j < n && Character.isWhitespace(xml.charAt(j))) j++;
                int ns = j;
                while (j < n && !Character.isWhitespace(xml.charAt(j)) && xml.charAt(j) != '>') j++;
                String name = xml.substring(ns, j).toLowerCase(Locale.ROOT);
                int end = xml.indexOf('>', j);
                i = end < 0 ? n : end + 1;
                // 弹栈到匹配的标签（宽松：中间没闭合的自动闭合）
                int match = -1;
                for (int k = stack.size() - 1; k >= 1; k--) {
                    if (stack.get(k).name.equals(name) || stack.get(k).local.equals(localOf(name))) {
                        match = k;
                        break;
                    }
                }
                if (match >= 1) {
                    while (stack.size() > match) stack.remove(stack.size() - 1);
                }
                continue;
            }
            // 开始标签
            int j = i + 1;
            while (j < n && Character.isWhitespace(xml.charAt(j))) j++;
            int ns = j;
            while (j < n) {
                char ch = xml.charAt(j);
                if (Character.isWhitespace(ch) || ch == '>' || ch == '/') break;
                j++;
            }
            if (j == ns) {
                // 单独的 '<'，按文本处理
                text.append('<');
                i++;
                continue;
            }
            String rawName = xml.substring(ns, j).toLowerCase(Locale.ROOT);
            Node el = new Node();
            el.name = rawName;
            el.local = localOf(rawName);
            boolean selfClose = false;
            while (j < n) {
                char ch = xml.charAt(j);
                if (Character.isWhitespace(ch)) {
                    j++;
                    continue;
                }
                if (ch == '>') {
                    j++;
                    break;
                }
                if (ch == '/') {
                    if (j + 1 < n && xml.charAt(j + 1) == '>') {
                        selfClose = true;
                        j += 2;
                        break;
                    }
                    j++;
                    continue;
                }
                int as = j;
                while (j < n && !Character.isWhitespace(xml.charAt(j)) && xml.charAt(j) != '='
                        && xml.charAt(j) != '>' && xml.charAt(j) != '/') j++;
                String aname = xml.substring(as, j).toLowerCase(Locale.ROOT);
                while (j < n && Character.isWhitespace(xml.charAt(j))) j++;
                String aval = "";
                if (j < n && xml.charAt(j) == '=') {
                    j++;
                    while (j < n && Character.isWhitespace(xml.charAt(j))) j++;
                    if (j < n && (xml.charAt(j) == '"' || xml.charAt(j) == '\'')) {
                        char q = xml.charAt(j++);
                        int vStart = j;
                        int qe = xml.indexOf(q, j);
                        if (qe < 0) qe = n;
                        aval = xml.substring(vStart, qe);
                        j = Math.min(n, qe + 1);
                    } else {
                        int vStart = j;
                        while (j < n && !Character.isWhitespace(xml.charAt(j)) && xml.charAt(j) != '>') j++;
                        aval = xml.substring(vStart, j);
                    }
                }
                if (!aname.isEmpty()) el.attrs.put(aname, decodeEntities(aval, entities));
            }
            Node parent = stack.get(stack.size() - 1);
            el.parent = parent;
            parent.children.add(el);
            i = j;
            if (!selfClose && !(htmlVoid && isVoid(el.local))) {
                stack.add(el);
            }
        }
        if (text.length() > 0) {
            appendTextNode(stack.get(stack.size() - 1), decodeEntities(text.toString(), entities));
        }
        return document;
    }

    private static void appendTextNode(Node parent, String s) {
        if (s == null || s.isEmpty()) return;
        if (!parent.children.isEmpty()) {
            Node last = parent.children.get(parent.children.size() - 1);
            if (last.isText()) {
                last.text = (last.text == null ? "" : last.text) + s;
                return;
            }
        }
        Node t = new Node();
        t.name = "#text";
        t.local = "#text";
        t.text = s;
        t.parent = parent;
        parent.children.add(t);
    }

    private static String localOf(String name) {
        int c = name.indexOf(':');
        return c >= 0 ? name.substring(c + 1) : name;
    }

    private static boolean isVoid(String local) {
        for (String v : VOID_TAGS) if (v.equals(local)) return true;
        return false;
    }

    /** 解码 XML/HTML 实体（未知名保留原样）。 */
    public static String decodeEntities(String s, Map<String, String> extra) {
        if (s == null || s.indexOf('&') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c != '&') {
                sb.append(c);
                i++;
                continue;
            }
            int semi = s.indexOf(';', i + 1);
            if (semi < 0 || semi - i > 32) {
                sb.append(c);
                i++;
                continue;
            }
            String ent = s.substring(i + 1, semi);
            if (ent.isEmpty()) {
                sb.append(c);
                i++;
                continue;
            }
            if (ent.charAt(0) == '#') {
                int cp = -1;
                try {
                    if (ent.length() > 1 && (ent.charAt(1) == 'x' || ent.charAt(1) == 'X')) {
                        cp = Integer.parseInt(ent.substring(2), 16);
                    } else {
                        cp = Integer.parseInt(ent.substring(1));
                    }
                } catch (NumberFormatException ignored) {
                }
                if (cp > 0 && cp <= 0x10FFFF) {
                    if (cp >= 0xD800 && cp <= 0xDFFF) cp = 0xFFFD;
                    sb.appendCodePoint(cp);
                    i = semi + 1;
                    continue;
                }
                sb.append(c);
                i++;
                continue;
            }
            String rep = CommonEntities.get(ent);
            if (rep == null && extra != null) rep = extra.get(ent);
            if (rep == null && extra != null) rep = extra.get(ent.toLowerCase(Locale.ROOT));
            if (rep == null) rep = CommonEntities.get(ent.toLowerCase(Locale.ROOT));
            if (rep != null) {
                sb.append(rep);
                i = semi + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    private static void addHtmlEntities(Map<String, String> m) {
        for (String[] kv : CommonEntities.LIST) m.put(kv[0], kv[1]);
    }

    /** 常见 HTML 命名实体表（EPUB XHTML 不用 DTD 时也会用）。 */
    public static final class CommonEntities {
        static final String[][] LIST = {
                {"nbsp", "\u00A0"}, {"mdash", "—"}, {"ndash", "–"}, {"hellip", "…"},
                {"ldquo", "“"}, {"rdquo", "”"}, {"lsquo", "‘"}, {"rsquo", "’"},
                {"laquo", "«"}, {"raquo", "»"}, {"middot", "·"}, {"bull", "•"},
                {"copy", "©"}, {"reg", "®"}, {"trade", "™"}, {"deg", "°"},
                {"plusmn", "±"}, {"times", "×"}, {"divide", "÷"}, {"frac12", "½"},
                {"frac14", "¼"}, {"frac34", "¾"}, {"sup2", "²"}, {"sup3", "³"},
                {"euro", "€"}, {"pound", "£"}, {"yen", "¥"}, {"cent", "¢"},
                {"sect", "§"}, {"para", "¶"}, {"dagger", "†"}, {"Dagger", "‡"},
                {"larr", "←"}, {"rarr", "→"}, {"uarr", "↑"}, {"darr", "↓"},
                {"harr", "↔"}, {"le", "≤"}, {"ge", "≥"}, {"ne", "≠"},
                {"alpha", "α"}, {"beta", "β"}, {"gamma", "γ"}, {"delta", "δ"},
                {"pi", "π"}, {"mu", "μ"}, {"sigma", "σ"}, {"omega", "ω"},
                {"ensp", "\u2002"}, {"emsp", "\u2003"}, {"thinsp", "\u2009"},
                {"zwnj", "\u200C"}, {"zwj", "\u200D"}, {"shy", "\u00AD"},
                {"iquest", "¿"}, {"iexcl", "¡"}, {"amp", "&"}, {"lt", "<"}, {"gt", ">"},
                {"quot", "\""}, {"apos", "'"}
        };

        private CommonEntities() {
        }

        public static String get(String name) {
            if (name == null) return null;
            if ("mdash".equals(name)) return "—";
            for (String[] kv : LIST) {
                if (kv[0].equals(name)) return kv[1];
            }
            // 大小写不敏感查找常见大写实体（Dagger）
            for (String[] kv : LIST) {
                if (kv[0].equalsIgnoreCase(name)) return kv[1];
            }
            return null;
        }
    }
}
