package com.freereader.android.core.finder;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.core.util.Json;

import java.util.ArrayList;
import java.util.List;

/**
 * 下载后的内容核验（纯 Java，JVM 可断言）：文件下载并通过 FileVerifier 之后，
 * 由模型判断「这是不是用户要找的那本书」，产出简短报告；没模型/失败时用规则兜底
 * （TXT 已通过魔数与解析校验 + 书内元数据/文件名/开头文字）。
 */
public final class DownloadCheck {

    private DownloadCheck() {
    }

    public static final class Result {
        public boolean ok;          // 内容核验是否通过
        public String title = "";   // 书名（用于默认标题）
        public String author = "";
        public String format = "TXT";
        public String summary = ""; // 一句话内容
        public String reason = "";  // 未通过/失败原因
        public boolean aiUsed;      // true=模型核验，false=规则兜底
    }

    public static final String SYSTEM =
            "你是阅读 App 里的找书助手。用户要找一本书，刚从网上（网盘/网页）下载到一个文件。"
                    + "根据用户要找的书、文件名、文件大小和文件开头内容，判断：这是不是一本完整可读的书、是否与用户要找的书相符。"
                    + "只输出一行 JSON：{\"ok\":true|false,\"title\":\"书名\",\"author\":\"作者（未知留空）\","
                    + "\"format\":\"小写文件后缀（如 txt / epub）\",\"summary\":\"不超过 40 字的中文内容简介\","
                    + "\"reason\":\"ok=false 时说明为什么\"}。不要输出其他文字。";

    /** 给模型的用户消息。excerpt 传入文件开头若干字。 */
    public static String userPrompt(String want, String fileName, int bytes, int chars, String excerpt) {
        return userPrompt(want, fileName, bytes, chars, 0, excerpt);
    }

    /** 同上；pages > 0 表示固定版式 PDF（没有文字层，只有页数）。 */
    public static String userPrompt(String want, String fileName, int bytes, int chars, int pages, String excerpt) {
        StringBuilder sb = new StringBuilder();
        sb.append("用户要找的书/需求：").append(oneLine(want, 100)).append("\n");
        sb.append("下载到的文件：").append(oneLine(fileName, 120)).append("\n");
        sb.append("大小：").append(bytes).append(" 字节，");
        if (pages > 0) sb.append("PDF 共 ").append(pages).append(" 页（固定版式渲染，无文字层）\n");
        else sb.append("解析出约 ").append(chars).append(" 个正文字符\n");
        String ex = oneLine(excerpt, 700);
        if (ex.isEmpty() && pages > 0) ex = "（PDF 无文字层，无法提取文字）";
        sb.append("文件开头内容：\n").append(ex).append("\n");
        sb.append("请核验并输出 JSON。");
        return sb.toString();
    }

    /** 解析模型返回的一行 JSON；不是合法 JSON 或没有 ok 字段返回 null。 */
    public static Result parse(String content) {
        if (content == null) return null;
        String s = content.trim();
        // 容忍 ```json 包裹或前后有文字：取第一个 { 到最后一个 }
        int a = s.indexOf('{');
        int b = s.lastIndexOf('}');
        if (a < 0 || b <= a) return null;
        Object o;
        try {
            o = Json.parse(s.substring(a, b + 1));
        } catch (Throwable t) {
            return null;
        }
        if (o == null) return null;
        String okRaw = Json.firstString(o, "ok").trim().toLowerCase(java.util.Locale.ROOT);
        String reason = Json.firstString(o, "reason").trim();
        if (!okRaw.equals("true") && !okRaw.equals("false")) {
            return null;
        }
        Result r = new Result();
        r.ok = okRaw.equals("true");
        r.title = cleanTitle(Json.firstString(o, "title"));
        r.author = cleanTitle(Json.firstString(o, "author"));
        r.format = Json.firstString(o, "format").trim().toUpperCase(java.util.Locale.ROOT);
        r.summary = oneLine(Json.firstString(o, "summary"), 60);
        r.reason = oneLine(reason, 80);
        r.aiUsed = true;
        return r;
    }

    /** 没模型/调用失败/返回不合法时的规则兜底：文件已通过解析校验，用书内元数据、文件名与开头文字给出结果。 */
    public static Result fallback(String want, String fileName, String metaTitle, String metaAuthor,
                                  int bytes, int chars, String excerpt, boolean verified) {
        return fallback(want, fileName, metaTitle, metaAuthor, bytes, chars, 0, excerpt, verified);
    }

    /** 同上；pages > 0 表示固定版式 PDF（没有文字层，按页数算）。 */
    public static Result fallback(String want, String fileName, String metaTitle, String metaAuthor,
                                  int bytes, int chars, int pages, String excerpt, boolean verified) {
        Result r = new Result();
        r.ok = verified && (chars > 0 || pages > 0);
        String ext = "";
        if (fileName != null) {
            int dot = fileName.lastIndexOf('.');
            if (dot >= 0 && dot < fileName.length() - 1) ext = fileName.substring(dot + 1).toUpperCase(java.util.Locale.ROOT);
        }
        r.format = ext.isEmpty() ? "TXT" : ext;
        r.title = cleanTitle(metaTitle);
        if (r.title.isEmpty()) r.title = cleanTitle(baseName(fileName));
        r.author = cleanTitle(metaAuthor);
        StringBuilder sb = new StringBuilder();
        if (chars > 0) sb.append("约 ").append(fmtChars(chars)).append("字");
        if (pages > 0) {
            if (sb.length() > 0) sb.append("；");
            sb.append("PDF 共 ").append(pages).append(" 页（按页渲染阅读）");
        }
        String ex = oneLine(stripMeta(excerpt), 28);
        if (!ex.isEmpty()) {
            if (sb.length() > 0) sb.append("；");
            sb.append("开头「").append(ex).append("」");
        }
        r.summary = sb.toString();
        if (!r.ok) r.reason = "文件为空或不是可读内容";
        return r;
    }

    /** 调模型核验；未配 key/失败/JSON 不合法 → 规则兜底。 */
    public static Result verify(AiConfig cfg, AiClient.Transport transport, String want, String fileName,
                                int bytes, int chars, String excerpt, String metaTitle, String metaAuthor,
                                boolean verifiedByRules) {
        return verify(cfg, transport, want, fileName, bytes, chars, 0, excerpt, metaTitle, metaAuthor, verifiedByRules);
    }

    /** 同上；pages > 0 表示固定版式 PDF。 */
    public static Result verify(AiConfig cfg, AiClient.Transport transport, String want, String fileName,
                                int bytes, int chars, int pages, String excerpt, String metaTitle, String metaAuthor,
                                boolean verifiedByRules) {
        Result fb = fallback(want, fileName, metaTitle, metaAuthor, bytes, chars, pages, excerpt, verifiedByRules);
        if (cfg == null || !cfg.ready() || transport == null) return fb;
        List<AiClient.Message> h = new ArrayList<>();
        h.add(AiClient.Message.system(SYSTEM));
        h.add(AiClient.Message.user(userPrompt(want, fileName, bytes, chars, pages, excerpt)));
        AiClient.Response resp = AiClient.chat(cfg, h, null, transport);
        if (resp == null || !resp.ok) return fb;
        Result r = parse(resp.content);
        if (r == null) return fb;
        if (r.title.isEmpty()) r.title = fb.title;
        if (r.author.isEmpty()) r.author = fb.author;
        if (r.format.isEmpty()) r.format = fb.format;
        if (r.summary.isEmpty()) r.summary = fb.summary;
        if (!r.ok && r.reason.isEmpty()) r.reason = "内容与要找的书不符";
        return r;
    }

    /** 简短报告：下载成功 + 文件格式 + 内容 + 核验结论。 */
    public static String report(Result r, String fileName, int bytes, int chars) {
        return report(r, fileName, bytes, chars, 0);
    }

    /** 同上；pages > 0 时写出页数（PDF）。 */
    public static String report(Result r, String fileName, int bytes, int chars, int pages) {
        StringBuilder sb = new StringBuilder();
        sb.append("下载成功：").append(oneLine(fileName, 60))
                .append("（").append(r.format == null || r.format.isEmpty() ? "TXT" : r.format)
                .append("，").append(fmtBytes(bytes));
        if (chars > 0) sb.append("，约 ").append(fmtChars(chars)).append("字");
        if (pages > 0) sb.append("，共 ").append(pages).append(" 页");
        sb.append("）\n");
        String name = r.title == null || r.title.isEmpty() ? "" : "《" + r.title + "》";
        String author = r.author == null || r.author.isEmpty() ? "" : " 作者：" + r.author;
        if (!name.isEmpty() || !author.isEmpty()) {
            sb.append("识别为：").append(name).append(author).append("\n");
        }
        if (r.summary != null && !r.summary.isEmpty()) sb.append("内容：").append(r.summary).append("\n");
        if (r.ok) {
            sb.append("AI 核验：通过").append(r.aiUsed ? "" : "（规则核验：模型未参与）");
        } else {
            sb.append("AI 核验：未通过").append(r.reason == null || r.reason.isEmpty() ? "" : " —— " + r.reason);
        }
        return sb.toString().trim();
    }

    /** 用户输入的书名清洗：去控制字符与路径分隔符，压空白，限长；空则用 fallback。 */
    public static String sanitizeTitle(String raw, String fallback) {
        String t = raw == null ? "" : raw;
        t = t.replaceAll("[\\x00-\\x1f\\x7f]", " ");
        t = t.replaceAll("[/\\\\:*?\"<>|]", " ");
        t = t.replaceAll("\\s+", " ").trim();
        t = t.replaceAll("^\\.+|\\.+$", "").trim();
        if (t.length() > MAX_TITLE) t = t.substring(0, MAX_TITLE).trim();
        if (t.isEmpty()) {
            String f = fallback == null ? "" : fallback.replaceAll("[\\s]+", " ").trim();
            return f.isEmpty() ? "未命名" : f;
        }
        return t;
    }

    public static final int MAX_TITLE = 60;

    static String cleanTitle(String s) {
        if (s == null) return "";
        String t = s.replaceAll("[\\x00-\\x1f\\x7f]", " ");
        t = t.replaceAll("[\\\"'“”『』]+", "");
        t = t.replaceAll("\\s+", " ").trim();
        if (t.length() > MAX_TITLE) t = t.substring(0, MAX_TITLE).trim();
        return t;
    }

    static String baseName(String name) {
        if (name == null) return "";
        String t = name.trim();
        int dot = t.lastIndexOf('.');
        if (dot > 0) t = t.substring(0, dot);
        int slash = Math.max(t.lastIndexOf('/'), t.lastIndexOf('\\'));
        if (slash >= 0) t = t.substring(slash + 1);
        return t.trim();
    }

    /** 去掉开头的「书名：/作者：」元数据行，方便摘要里的开头文字更像正文。 */
    static String stripMeta(String excerpt) {
        if (excerpt == null) return "";
        String[] lines = excerpt.split("\n");
        StringBuilder sb = new StringBuilder();
        for (String ln : lines) {
            String s = ln.trim();
            if (s.isEmpty()) continue;
            if (s.matches("^(书名|作者|书名号|内容简介|简介|类别|分类|标签|整理|来源)[:：].*")) continue;
            if (s.startsWith("==") || s.startsWith("--")) continue;
            if (sb.length() > 0) sb.append(" ");
            sb.append(s);
            if (sb.length() >= 40) break;
        }
        return sb.toString();
    }

    public static String fmtBytes(int bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    public static String fmtChars(int chars) {
        if (chars < 10000) return Integer.toString(chars);
        return String.format(java.util.Locale.ROOT, "%.1f 万", chars / 10000.0);
    }

    static String oneLine(String s, int max) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        if (t.length() <= max) return t;
        return t.substring(0, Math.max(1, max - 1)) + "…";
    }
}
