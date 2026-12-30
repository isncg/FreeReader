package com.freereader.android.core.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 极简只读 JSON 解析 + 路径取值（纯 Java，无依赖）。
 * 用于 sources.json 与书源响应。路径语法：a.b、results[]（展开数组再取下一段）。
 */
public final class Json {

    private final String s;
    private int i;

    private Json(String s) {
        this.s = s;
    }

    public static Object parse(String text) {
        if (text == null) return null;
        Json p = new Json(text);
        p.ws();
        if (p.i >= p.s.length()) return null;
        Object v = p.value();
        p.ws();
        if (p.i < p.s.length()) throw p.err("trailing data at " + p.i);
        return v;
    }

    private IllegalArgumentException err(String msg) {
        return new IllegalArgumentException("json: " + msg);
    }

    private void ws() {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\uFEFF') i++;
            else break;
        }
    }

    private Object value() {
        ws();
        if (i >= s.length()) throw err("unexpected end");
        char c = s.charAt(i);
        if (c == '{') return object();
        if (c == '[') return array();
        if (c == '"') return string();
        if (c == 't') { expect("true"); return Boolean.TRUE; }
        if (c == 'f') { expect("false"); return Boolean.FALSE; }
        if (c == 'n') { expect("null"); return null; }
        return number();
    }

    private void expect(String lit) {
        if (!s.startsWith(lit, i)) throw err("expected " + lit + " at " + i);
        i += lit.length();
    }

    private Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<>();
        i++; // {
        ws();
        if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
        while (true) {
            ws();
            if (i >= s.length() || s.charAt(i) != '"') throw err("expected key at " + i);
            String k = string();
            ws();
            if (i >= s.length() || s.charAt(i) != ':') throw err("expected ':' at " + i);
            i++;
            m.put(k, value());
            ws();
            if (i >= s.length()) throw err("unterminated object");
            char c = s.charAt(i);
            if (c == ',') { i++; continue; }
            if (c == '}') { i++; return m; }
            throw err("expected ',' or '}' at " + i);
        }
    }

    private List<Object> array() {
        List<Object> a = new ArrayList<>();
        i++; // [
        ws();
        if (i < s.length() && s.charAt(i) == ']') { i++; return a; }
        while (true) {
            a.add(value());
            ws();
            if (i >= s.length()) throw err("unterminated array");
            char c = s.charAt(i);
            if (c == ',') { i++; continue; }
            if (c == ']') { i++; return a; }
            throw err("expected ',' or ']' at " + i);
        }
    }

    private String string() {
        StringBuilder sb = new StringBuilder();
        i++; // opening quote
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"') return sb.toString();
            if (c != '\\') { sb.append(c); continue; }
            if (i >= s.length()) break;
            char e = s.charAt(i++);
            switch (e) {
                case '"': sb.append('"'); break;
                case '\\': sb.append('\\'); break;
                case '/': sb.append('/'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case 'n': sb.append('\n'); break;
                case 'r': sb.append('\r'); break;
                case 't': sb.append('\t'); break;
                case 'u':
                    if (i + 4 > s.length()) throw err("bad \\u escape");
                    sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    i += 4;
                    break;
                default:
                    throw err("bad escape \\" + e);
            }
        }
        throw err("unterminated string");
    }

    private Object number() {
        int start = i;
        while (i < s.length()) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') i++;
            else break;
        }
        if (i == start) throw err("unexpected char '" + s.charAt(i) + "' at " + i);
        String t = s.substring(start, i);
        try {
            if (t.indexOf('.') >= 0 || t.indexOf('e') >= 0 || t.indexOf('E') >= 0) return Double.parseDouble(t);
            return Long.parseLong(t);
        } catch (NumberFormatException ex) {
            throw err("bad number " + t);
        }
    }

    // ---------- 便捷取值 ----------

    /** 按路径取值，返回所有命中（不存在返回空列表）。 */
    public static List<Object> select(Object root, String path) {
        List<Object> cur = new ArrayList<>();
        if (root == null || path == null || path.isEmpty()) return cur;
        cur.add(root);
        for (String rawTok : path.split("\\.")) {
            String tok = rawTok;
            if (tok.isEmpty()) continue;
            boolean arr = tok.endsWith("[]");
            if (arr) tok = tok.substring(0, tok.length() - 2);
            List<Object> next = new ArrayList<>();
            if (arr && tok.isEmpty()) { // 根数组：[].x
                for (Object v : cur) if (v instanceof List) next.addAll((List<?>) v);
                if (next.isEmpty()) break;
                cur = next;
                continue;
            }
            for (Object v : cur) {
                if (!(v instanceof Map)) continue;
                Object child = ((Map<?, ?>) v).get(tok);
                if (child == null) continue;
                if (arr) {
                    if (child instanceof List) next.addAll((List<?>) child);
                } else {
                    next.add(child);
                }
            }
            cur = next;
            if (cur.isEmpty()) break;
        }
        return cur;
    }

    public static String firstString(Object root, String path) {
        for (Object v : select(root, path)) {
            String t = text(v);
            if (!t.isEmpty()) return t;
        }
        return "";
    }

    /** 标量转字符串（数字去掉 .0）；容器/ null 返回 ""。 */
    public static String text(Object v) {
        if (v == null) return "";
        if (v instanceof String) return ((String) v).trim();
        if (v instanceof Double) {
            double d = (Double) v;
            if (d == Math.rint(d) && !Double.isInfinite(d)) return Long.toString((long) d);
            return Double.toString(d);
        }
        if (v instanceof Number || v instanceof Boolean) return v.toString();
        return "";
    }
}
