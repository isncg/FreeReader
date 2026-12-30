package com.freereader.android.core.finder;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 对话标题：由 AI 总结并在每轮对话结束后更新（纯 Java，提示词与清洗可 JVM 断言）。 */
public final class ChatTitle {

    private ChatTitle() {
    }

    public static final String SYSTEM =
            "你是阅读 App 里的找书助手。根据对话内容，用一句很短的中文标题概括这次对话在找什么"
                    + "（不超过 12 个字，例如「找《三体》txt」「轻松悬疑小说」「红楼梦 曹雪芹」）。"
                    + "只输出标题本身，不要引号、书名号、标点或解释。";


    private static final Pattern BOOK_MARK = Pattern.compile("《([^》]{1,80})》");
    private static final Pattern REFERENCE = Pattern.compile("(类似|好比|像.{1,12}(一样|那样|那种)|差不多|同类型|和.{1,20}一样|跟.{1,20}一样)");
    private static final Pattern PREFIX = Pattern.compile(
            "^(?i)(帮我|给我|请|麻烦|我想找|我想看|我想读|我要看|我要读|想看看|想找|我要找|想看|想读|找一下|搜索一下|搜索|搜一下|下载|求|"
                    + "找一本|找一部|找本|找些|要一本|来一本|拿一本|来点|推荐|找|要)\\s*");
    private static final Pattern LABEL = Pattern.compile("^(?:书名|标题|书名叫|名字叫)\\s*[:：]?\\s*(.+)$");
    private static final Pattern QUESTION = Pattern.compile(
            "(哪些|什么|为什么|怎么|如何|哪本|哪部|哪一本|谁写|谁著|谁写的|介绍|评价|值得|好读|讲了|讲的|"
                    + "内容简介|读后感|结局|是不是|多少字|有几章|有没有电子版|[?？]|[吗呢]$)");
    private static final Pattern FOLLOWUP = Pattern.compile(
            "(换一本|换一部|别的|其他|另外|还有别的|再来一本|不一样的|其他版本)");
    private static final Pattern SENTENCE_PUNCT = Pattern.compile("[，。！？?!；;\\n]");

    /**
     * 用户这句话里是否已经明确给出书名：明确就给书名本身（去掉「帮我找」「txt」等修饰），
     * 偏好描述/提问/寒暄/追问返回 ""（交给 AI 概括或沿用之前明确的书名）。
     */
    public static String explicitTitle(String userText) {
        if (userText == null) return "";
        String s = BookQuery.normalize(userText);
        if (s.isEmpty()) return "";
        // 1) 书名号《…》最明确（「类似《三体》的」只是参考书，不算）
        Matcher mb = BOOK_MARK.matcher(s);
        if (mb.find()) {
            if (REFERENCE.matcher(s).find()) return "";
            return clamp(explicitClean(mb.group(1)));
        }
        // 2) 书名：xxx / 标题：xxx
        String t = s;
        Matcher ml = LABEL.matcher(t);
        if (ml.matches()) t = ml.group(1);
        // 3) 去掉「帮我找 / 想看 / 找一本 / 推荐」等前缀（可叠加：「帮我 找一本」）
        for (int k = 0; k < 3; k++) {
            String n = PREFIX.matcher(t).replaceFirst("").trim();
            if (n.equals(t)) break;
            t = n;
        }
        if (t.isEmpty()) return "";
        if (FOLLOWUP.matcher(t).find()) return "";
        if (QUESTION.matcher(t).find() && !BOOK_MARK.matcher(s).find()) return "";
        if (SENTENCE_PUNCT.matcher(t).find()) return "";
        if (t.endsWith("的")) return "";
        // 洗掉格式/推广词（三体 txt → 三体），再判是不是偏好描述（想看轻松悬疑小说之类）
        t = explicitClean(t);
        if (t.isEmpty()) return "";
        // 常见「书名 作者」写法：中文书名 + 空格 + 2~4 字中文作者 → 取书名
        Matcher ma = Pattern.compile("^([\\u4e00-\\u9fff][\\u4e00-\\u9fffA-Za-z0-9·:：]{0,19})\\s+([\\u4e00-\\u9fff]{2,4})$").matcher(t);
        if (ma.matches()) t = ma.group(1).trim();
        if (BookQuery.looksLikePreference(t)) return "";
        if (QUESTION.matcher(t).find()) return "";
        if (t.matches("(?i)[0-9x\\-]{10,13}")) return ""; // 纯 ISBN 不算书名
        if (t.length() > 40) return "";
        return clamp(t);
    }

    /** 从对话历史里找最后一条明确给出书名的用户消息；没有返回 ""。 */
    public static String explicitFromHistory(List<AiClient.Message> history) {
        String found = "";
        if (history == null) return found;
        for (AiClient.Message m : history) {
            if (m == null || !"user".equals(m.role) || m.internal) continue;
            String content = m.content == null ? "" : m.content;
            if (content.startsWith("请继续") || content.startsWith("用户已在浏览器页面完成操作")) continue;
            String t = explicitTitle(content);
            if (!t.isEmpty()) found = t;
        }
        return found;
    }

    private static String explicitClean(String raw) {
        String t = clean(TitleCleaner.clean(raw), "");
        return "新对话".equals(t) ? "" : t;
    }

    private static String clamp(String t) {
        if (t == null) return "";
        String s = t.replaceAll("\\s+", " ").trim();
        if (s.length() > ChatStore.MAX_TITLE_CHARS) s = s.substring(0, ChatStore.MAX_TITLE_CHARS).trim();
        return s;
    }

    /** 摘要式的对话记录：只带用户消息和每轮结果（不带工具历史，省 token）。 */
    public static String userPrompt(List<AiClient.Message> history) {
        StringBuilder sb = new StringBuilder("对话记录：\n");
        int users = 0;
        if (history != null) {
            for (AiClient.Message m : history) {
                if (m == null) continue;
                if ("user".equals(m.role)) {
                    String t = oneLine(m.content, 120);
                    if (t.isEmpty()) continue;
                    if (t.startsWith("请继续") || t.startsWith("用户已在浏览器页面完成操作")) continue;
                    sb.append("用户：").append(t).append("\n");
                    users++;
                } else if ("tool".equals(m.role) && "finish".equals(m.toolName)) {
                    String t = oneLine(m.content, 120);
                    if (!t.isEmpty()) sb.append("结果：").append(t).append("\n");
                }
            }
        }
        if (users == 0) sb.append("（空）\n");
        sb.append("请给出标题。");
        return sb.toString();
    }

    /** 清洗模型返回的标题：取第一行、去引号书名号/首尾标点、限长；空则用 fallback。 */
    public static String clean(String raw, String fallback) {
        String t = raw == null ? "" : raw.trim();
        int nl = t.indexOf('\n');
        if (nl > 0) t = t.substring(0, nl).trim();
        t = t.replaceAll("^(?i)(标题|title)\\s*[:：]\\s*", "");
        t = t.replaceAll("[\"'“”‘’《》「」『』【】〈〉]+", "").trim();
        t = t.replaceAll("^[\\p{Punct}，。、；：！？—…～·]+|[\\p{Punct}，。、；：！？—…～·]+$", "").trim();
        t = t.replaceAll("\\s+", " ");
        if (t.length() > ChatStore.MAX_TITLE_CHARS) t = t.substring(0, ChatStore.MAX_TITLE_CHARS);
        return t.isEmpty() ? (fallback == null || fallback.isEmpty() ? "新对话" : fallback) : t;
    }

    /** 没模型/失败时的兜底标题：第一条用户消息压成一行。 */
    public static String fallback(String userText) {
        String t = oneLine(userText, ChatStore.MAX_TITLE_CHARS);
        return t.isEmpty() ? "新对话" : t;
    }

    /**
     * 更新对话标题：对话里明确给出了书名就直接用书名（不调模型）；否则让模型概括，
     * 未配 key/失败返回兜底标题。
     */
    public static String generate(AiConfig cfg, List<AiClient.Message> history, String fallbackText,
                                  AiClient.Transport transport) {
        String explicit = explicitFromHistory(history);
        if (explicit.isEmpty()) explicit = explicitTitle(fallbackText);
        if (!explicit.isEmpty()) return explicit;
        String fb = fallback(fallbackText);
        if (cfg == null || !cfg.ready() || transport == null) return fb;
        List<AiClient.Message> h = new ArrayList<>();
        h.add(AiClient.Message.system(SYSTEM));
        h.add(AiClient.Message.user(userPrompt(history)));
        AiClient.Response r = AiClient.chat(cfg, h, null, transport);
        if (!r.ok) return fb;
        return clean(r.content, fb);
    }

    static String oneLine(String s, int max) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        if (t.length() <= max) return t;
        return t.substring(0, Math.max(1, max - 1)) + "…";
    }
}
