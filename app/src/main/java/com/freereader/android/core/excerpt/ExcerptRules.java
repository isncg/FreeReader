package com.freereader.android.core.excerpt;

import java.util.Locale;

/**
 * 摘抄规则（纯 Java）：
 * 尊重版权 → 单条只允许短片段（MAX_CHARS），文件必须注明出处与版权声明；
 * 同时负责文本规范化、网址取站点、文件名清洗和展示名/文件名推导。
 */
public final class ExcerptRules {

    private ExcerptRules() {
    }

    /** 单条摘抄最多字数：尊重版权，只摘录需要的短片段（整章/整页复制会被拒绝）。 */
    public static final int MAX_CHARS = 600;

    /** 写进导出文件的版权声明（导出文件必须带出处，见 ExcerptMarkdown）。 */
    public static final String COPYRIGHT_NOTE =
            "以下文字摘录自上述公开网页，仅供个人学习、阅读记录使用；文字版权归原作者及原出版方/权利人所有。"
                    + "请勿传播、转载或用于商业用途；如需引用请注明出处并遵守相关法律法规。";

    /** 规范化选中文字：统一换行、去行尾空白、压缩行内多余空格与空行、去首尾空白。 */
    public static String normalize(String raw) {
        if (raw == null) return "";
        String s = raw.replace("\r\n", "\n").replace('\r', '\n').replace('\u00A0', ' ').replace('\u3000', ' ');
        StringBuilder sb = new StringBuilder(s.length());
        for (String line : s.split("\n", -1)) {
            String t = line.replaceAll("[ \\t]+", " ").trim();
            sb.append(t).append('\n');
        }
        String out = sb.toString();
        out = out.replaceAll("\n{3,}", "\n\n");
        // 去首尾空行
        int a = 0, b = out.length();
        while (a < b && out.charAt(a) == '\n') a++;
        while (b > a && (out.charAt(b - 1) == '\n' || out.charAt(b - 1) == ' ')) b--;
        return out.substring(a, b);
    }

    /** 校验摘抄正文（已规范化）；返回错误说明，空串 = 通过。 */
    public static String validate(String text) {
        String t = normalize(text);
        if (t.isEmpty()) return "摘抄内容为空";
        if (t.length() > MAX_CHARS) {
            return "摘抄请只选一小段（最多 " + MAX_CHARS + " 字，当前 " + t.length()
                    + " 字）。尊重版权，请缩短后再摘抄。";
        }
        return "";
    }

    /** 从网址取网站（host，小写，去端口）；取不到返回 ""。 */
    public static String siteOf(String url) {
        if (url == null) return "";
        String u = url.trim();
        if (u.isEmpty()) return "";
        try {
            java.net.URI uri = new java.net.URI(u);
            String h = uri.getHost();
            if (h == null || h.isEmpty()) {
                // 宽松兜底：手工拆 scheme://host/...
                int p = u.indexOf("://");
                String rest = p >= 0 ? u.substring(p + 3) : u;
                int slash = rest.indexOf('/');
                h = slash > 0 ? rest.substring(0, slash) : rest;
            }
            int at = h.indexOf('@');
            if (at >= 0) h = h.substring(at + 1);
            int colon = h.indexOf(':');
            if (colon >= 0) h = h.substring(0, colon);
            return h.toLowerCase(Locale.ROOT).trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 文件名清洗：去掉路径分隔符/系统保留字符/控制字符，去首尾点与空白；保留中文。 */
    public static String sanitizeFileName(String name) {
        return sanitizeFileName(name, 40);
    }

    public static String sanitizeFileName(String name, int maxLen) {
        if (name == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '\n' || c == '\t' || c == '\r') c = ' ';
            else if (c < 0x20 || c == 0x7F) continue;
            if (c == '<' || c == '>' || c == ':' || c == '"' || c == '/' || c == '\\' || c == '|' || c == '?' || c == '*') continue;
            sb.append(c);
        }
        // 压缩空白
        String s = sb.toString().replaceAll("\\s+", " ").trim();
        // 去首尾点（Windows/Android 隐藏文件与多级后缀隐患）
        int a = 0, b = s.length();
        while (a < b && (s.charAt(a) == '.' || s.charAt(a) == ' ')) a++;
        while (b > a && (s.charAt(b - 1) == '.' || s.charAt(b - 1) == ' ')) b--;
        s = s.substring(a, b);
        if (maxLen > 0 && s.length() > maxLen) {
            s = s.substring(0, maxLen).trim();
            while (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /** 书名清洗：去首尾空白与包裹的书名号《》（避免出现《《三体》》或按键分裂）。 */
    public static String cleanTitle(String s) {
        if (s == null) return "";
        String t = s.trim();
        while (t.length() >= 2 && t.startsWith("《") && t.endsWith("》")) t = t.substring(1, t.length() - 1).trim();
        if (t.startsWith("《")) t = t.substring(1).trim();
        if (t.endsWith("》")) t = t.substring(0, t.length() - 1).trim();
        return t;
    }

    /** 展示名：有书名 → 《书名》；否则网页标题；否则网站。 */
    public static String displayName(Excerpt e) {
        if (e == null) return "在线摘抄";
        String book = cleanTitle(e.bookTitle);
        if (!book.isEmpty()) return "《" + book + "》";
        String pt = trim(e.pageTitle);
        if (!pt.isEmpty()) return pt;
        String site = trim(e.site);
        if (!site.isEmpty()) return site;
        return "在线摘抄";
    }

    /** 导出文件名（不带重名消歧后缀）：书名或网页标题或站点 +（会话标签）+ "-摘抄.md"。 */
    public static String fileName(Excerpt e) {
        String book = cleanTitle(e == null ? "" : e.bookTitle);
        String pt = trim(e == null ? "" : e.pageTitle);
        String site = trim(e == null ? "" : e.site);
        String base = !book.isEmpty() ? book : (!pt.isEmpty() ? pt : site);
        String safe = sanitizeFileName(base, 40);
        if (safe.isEmpty()) safe = "在线摘抄";
        String tag = safeTag(e == null ? "" : e.session);
        return safe + (tag.isEmpty() ? "" : "-" + tag) + "-摘抄.md";
    }

    /**
     * 会话（摘抄任务）→ 存储目录名：只留字母数字 _ -，空 = "default"。
     * 每个会话的摘抄本/分段抄录各自独立，不同会话同名书也不会混在一起。
     */
    public static String sessionKey(String sessionId) {
        String s = sessionId == null ? "" : sessionId.trim();
        if (s.isEmpty()) return "default";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < 24; i++) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_' || c == '-') sb.append(c);
        }
        return sb.length() == 0 ? "default" : sb.toString();
    }

    /**
     * 会话（摘抄任务）→ 文件名/目录里的任务标签：毫秒时间戳 → yyyyMMdd-HHmmss（可读且基本唯一）；
     * 其它 id → 清洗后的短串；空 → ""（老数据/无会话，文件名保持旧格式）。只含 [0-9A-Za-z_-]。
     */
    public static String sessionTag(String sessionId) {
        String s = sessionId == null ? "" : sessionId.trim();
        if (s.isEmpty()) return "";
        boolean digits = s.length() >= 8 && s.length() <= 19;
        if (digits) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c < '0' || c > '9') {
                    digits = false;
                    break;
                }
            }
        }
        if (digits) {
            long ms = 0;
            try {
                ms = Long.parseLong(s);
            } catch (Exception ignored) {
            }
            if (ms > 0) {
                return new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new java.util.Date(ms));
            }
        }
        String k = sessionKey(s);
        if (!"default".equals(k)) return k.length() > 12 ? k.substring(k.length() - 12) : k;
        return ExcerptMarkdown.shortHash(s);
    }

    /** 文件名里用的会话标签清洗（只留 [0-9A-Za-z_-]，最长 20 字符）。 */
    public static String safeTag(String rawTag) {
        String t = rawTag == null ? "" : rawTag.trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length() && sb.length() < 20; i++) {
            char c = t.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_' || c == '-') sb.append(c);
        }
        return sb.toString();
    }

    /**
     * 摘抄来源归组键：有书名时按「同一本书」归为一个来源（原文分散在多页/多站点也写进同一份摘抄文件）；
     * 没有书名时按网址归组；都没有按页面标题+站点。
     */
    public static String sourceKey(Excerpt e) {
        if (e == null) return "unknown";
        String book = cleanTitle(e.bookTitle);
        if (!book.isEmpty()) return "book:" + book;
        String url = trim(e.url);
        if (!url.isEmpty()) return url;
        String pt = trim(e.pageTitle);
        String site = trim(e.site);
        if (!pt.isEmpty() || !site.isEmpty()) return "title:" + pt + "|" + site;
        return "unknown";
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
