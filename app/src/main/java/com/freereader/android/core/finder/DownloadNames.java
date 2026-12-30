package com.freereader.android.core.finder;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 下载文件名的清洗（纯 Java，JVM 可断言）。
 * WebView 的 DownloadListener 给的 name（URLUtil.guessFileName 的结果）在百度网盘等处会是一串脏值：
 * `%E4%B8%89%E4%BD%93...txt;filename*=UTF-8''%E4%B8%89...txt`（URL 编码 + 两段 Content-Disposition 参数），
 * 直接当书名/文件名会把乱码写进书架。这里解出真正的文件名。
 */
public final class DownloadNames {

    private DownloadNames() {
    }

    /** 清洗：优先取 filename*=（RFC 5987）/ filename=，百分号解码，去掉 `;参数`、引号、目录部分；兜底用 URL 最后一段。 */
    public static String cleanName(String raw, String url) {
        String s = raw == null ? "" : raw.trim();
        String fn = extractParam(s, "filename*=");
        if (fn.isEmpty()) fn = extractParam(s, "filename=");
        if (fn.isEmpty()) fn = s;
        fn = stripQuotes(fn);
        if (fn.isEmpty()) fn = s;
        fn = decode(fn);
        fn = cutParams(fn);
        fn = baseName(fn);
        fn = fn.replaceAll("[\\x00-\\x1f\\x7f]", "").trim();
        if (fn.isEmpty() || ".".equals(fn) || "..".equals(fn)) {
            String u = url == null ? "" : url;
            int q = u.indexOf('?');
            if (q >= 0) u = u.substring(0, q);
            int hash = u.indexOf('#');
            if (hash >= 0) u = u.substring(0, hash);
            fn = baseName(decode(u));
            fn = fn.replaceAll("[\\x00-\\x1f\\x7f]", "").trim();
        }
        return fn;
    }

    /** 从 `...filename*=UTF-8''xxx.txt;...` 取参数值（去掉 RFC 5987 的 charset'' 前缀）。 */
    private static String extractParam(String s, String key) {
        int i = s.toLowerCase(Locale.ROOT).indexOf(key);
        if (i < 0) return "";
        String v = s.substring(i + key.length());
        int semi = v.indexOf(';');
        if (semi >= 0) v = v.substring(0, semi);
        v = stripQuotes(v.trim());
        // RFC 5987: charset'lang'value
        int q1 = v.indexOf('\'');
        if (q1 >= 0) {
            int q2 = v.indexOf('\'', q1 + 1);
            if (q2 > q1) v = v.substring(q2 + 1);
        }
        return v.trim();
    }

    private static String stripQuotes(String s) {
        String t = s.trim();
        while (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            t = t.substring(1, t.length() - 1).trim();
        }
        if (t.startsWith("\"")) t = t.substring(1);
        if (t.endsWith("\"")) t = t.substring(0, t.length() - 1);
        return t.trim();
    }

    /** 截掉文件名后面的 `;filename*=...` 这类参数。 */
    private static String cutParams(String s) {
        int semi = s.indexOf(';');
        if (semi >= 0) s = s.substring(0, semi);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        return s.trim();
    }

    private static String baseName(String s) {
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        String t = slash >= 0 ? s.substring(slash + 1) : s;
        return t.trim();
    }

    /** 百分号解码（不把 + 当空格：文件名里的 + 就是 +）。非法的 % 序列原样保留。 */
    public static String decode(String s) {
        if (s == null || s.indexOf('%') < 0) return s == null ? "" : s;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = hex(s.charAt(i + 1));
                int lo = hex(s.charAt(i + 2));
                if (hi >= 0 && lo >= 0) {
                    bos.write((hi << 4) | lo);
                    i += 3;
                    continue;
                }
            }
            if (bos.size() > 0) {
                out.append(new String(bos.toByteArray(), StandardCharsets.UTF_8));
                bos.reset();
            }
            out.append(c);
            i++;
        }
        if (bos.size() > 0) out.append(new String(bos.toByteArray(), StandardCharsets.UTF_8));
        return out.toString();
    }

    private static int hex(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }
}
