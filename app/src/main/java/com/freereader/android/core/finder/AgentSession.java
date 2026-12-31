package com.freereader.android.core.finder;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.core.excerpt.ExcerptParts;
import com.freereader.android.core.excerpt.ExcerptRules;
import com.freereader.android.core.util.Json;
import com.freereader.android.core.util.JsonOut;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 找书 Agent（纯 Java）：模型 ↔ 浏览器工具循环。浏览器由 Browser 接口注入（Android 用 WebView 实现，
 * JVM 测试用脚本 mock）。模型返回 tool_calls → 本地执行 → 结果作为 tool 消息回传，直到 finish/give_up/步数上限。
 */
public final class AgentSession {

    public interface Browser {
        /** 打开网址，等加载完成后返回页面快照 JSON 字符串（title/url/text/links）。 */
        String open(String url) throws Exception;

        String click(int index) throws Exception;

        String clickText(String text) throws Exception;

        String back() throws Exception;

        String snapshot() throws Exception;

        /** 阻塞直到用户在页面上完成操作并点了“继续”。 */
        void waitLogin() throws Exception;

        /** 把对话里的图片本体拿去以图搜图（百度识图/搜狗识图等），返回识别结果页快照 JSON；
         *  imageIndex：0 或负数 = 最新一张；1..N = 按出现顺序的第 N 张（历史图片也能搜）。
         *  没有图片/不支持/失败返回 {"error":"..."}。 */
        default String imageSearch(int imageIndex) throws Exception {
            return "{\"error\":\"当前环境不支持以图搜图\"}";
        }
    }

    /**
     * AI 自动摘抄的落盘接口（Android 侧实现：写入本地摘抄本 + 导出注明出处的 Markdown）。
     * 不需要用户界面：模型在阅读在线页面时自己调用 excerpt 工具，由实现方补齐页面 URL/标题并保存。
     */
    public interface ExcerptSink {
        /** 保存一条摘抄；返回给模型的 JSON（ok/message 或 error）。 */
        String save(String text, String book, String author, String note) throws Exception;

        /** 查看摘抄文件（selector 为空列出全部；index>=1 只读某条）；返回 JSON。 */
        default String review(String selector, int index) throws Exception {
            return "{\"ok\":false,\"error\":\"当前环境不支持查看摘抄\"}";
        }

        /** 编辑某份摘抄文件里的第 index 条（append/text/note/delete）；返回 JSON。 */
        default String edit(String selector, int index, String text, String append, String note, boolean delete)
                throws Exception {
            return "{\"ok\":false,\"error\":\"当前环境不支持编辑摘抄\"}";
        }

        /** 整书分段抄录：把当前页面正文 [offset, offset+length) 直接存进该书的下一分段（正文不经过模型）；返回 JSON。 */
        default String copyPage(String book, String author, int offset, int length) throws Exception {
            return "{\"ok\":false,\"error\":\"当前环境不支持分段抄录\"}";
        }

        /** 整书分段抄录（AI 判定正文）：把当前页面第 from..to 段原样复制进该书下一分段（按段落偏移取原文）；返回 JSON。 */
        default String copyPageParas(String book, String author, int from, int to) throws Exception {
            return "{\"ok\":false,\"error\":\"当前环境不支持分段抄录\"}";
        }

        /** 读取当前页面正文的带编号段落（给 AI 判断哪些是正文）；返回 JSON。 */
        default String readPage(int from, int count) throws Exception {
            return "{\"ok\":false,\"error\":\"当前环境不支持读取页面段落\"}";
        }

        /** 整书分段抄录：把模型给的一段文字存进该书的下一分段（超过 MAX_PART_CHARS 由实现自动拆分成多段）；返回 JSON。 */
        default String addPart(String book, String author, String text) throws Exception {
            return "{\"ok\":false,\"error\":\"当前环境不支持分段抄录\"}";
        }

        /** 查看分段抄录进度（book 为空 = 列出所有在抄的书）；返回 JSON。 */
        default String partsStatus(String book) throws Exception {
            return "{\"ok\":false,\"error\":\"当前环境不支持分段抄录\"}";
        }

        /** 校验分段齐全并合并成整书抄录文件；返回 JSON。 */
        default String mergeParts(String book, int expectedChars, int expectedParts) throws Exception {
            return "{\"ok\":false,\"error\":\"当前环境不支持分段抄录\"}";
        }
    }

    public interface Listener {
        void onStep(int step, String message);

        void onTool(String name, String summary);

        /** 新的一步开始（请求模型之前）。消息列表用它开会话里的步骤组。 */
        default void onStepStart(int step) {
        }

        /** 模型返回的文字与思考（可能为空）。 */
        default void onAssistant(int step, String content, String reasoning) {
        }

        /** 一次工具调用开始（参数原文）。 */
        default void onToolCall(int step, String name, String arguments) {
        }

        /** 一次工具调用返回（结果原文 JSON）。 */
        default void onToolResult(int step, String name, String arguments, String result) {
        }
    }

    public static final class Outcome {
        public String status = "ERROR"; // DONE | ANSWERED | GAVE_UP | PAUSED | ERROR
        public boolean usageLimited;
        public String note = "";
        public String answer = "";      // ANSWERED：直接回答用户的正文
        /** ANSWERED 是模型直接输出文字（没调 answer 工具）完成的：文字已经作为 assistant 消息显示过，UI 不要再加一条「回答」行。 */
        public boolean answeredInline;
        public String error = "";
        public int steps;
        public final List<Candidate> candidates = new ArrayList<>();
        public final List<String> trace = new ArrayList<>();
    }

    /** 连续空回复（无内容也无工具调用）时最多提醒几次，避免和模型互相刷「请继续」（参照 Kimchi EmptyTurnNudge 的 MAX_NUDGES=2）。 */
    public static final int MAX_EMPTY_NUDGES = 2;
    /** finish_reason=length（输出被截断）时最多续写几次。 */
    public static final int MAX_LENGTH_CONTINUATIONS = 2;
    public static final String EMPTY_NUDGE = "请继续：你上一条回复是空的。需要工具就调用工具"
            + "（open/click/click_text/back/snapshot/wait_login/image_search/excerpt/read_excerpts/edit_excerpt/finish/answer）；"
            + "已经能回答用户就直接输出文字（或调用 answer）说明结果；实在无法完成就调用 give_up。不要空回复。";
    public static final String LENGTH_NUDGE = "你上一条回复因输出长度被截断，请紧接着把没说完的部分说完（不要重复已经说过的内容，不要从头再来）。";

    public static final int MAX_TOOL_RESULT = 6000;

    /** 单轮（一次模型回复）里最多执行的工具调用数：允许多个并行搜索，但挡住模型一次吐几十条把界面/时间拖死。
     *  超出或已结束的调用仍要回一条 tool 消息（tool_call 必须一一配对，否则下一轮请求会被判无效）。 */
    public static final int MAX_CALLS_PER_STEP = 8;

    private AgentSession() {
    }

    /** 多轮聊天：同一个 Chat 的历史（含之前的工具调用与结果）跨多次 turn 保留，模型能记住上下文。 */
    public static final class Chat {
        /** 跨轮/跨进程保存的历史；用 CopyOnWriteArrayList 让 UI 线程快照落盘时不会撞上 worker 线程的追加。 */
        public final List<AiClient.Message> history = new java.util.concurrent.CopyOnWriteArrayList<>();

        /** 是否已经有过用户消息（后续消息走 followUp 而不是首次的 userGoal）。 */
        public boolean hasTurns() {
            return history.size() > 1;
        }

        public void reset() {
            history.clear();
        }

        public int size() {
            return history.size();
        }
    }

    public static Outcome run(BookQuery q, String rawInput, AiConfig cfg, Browser browser,
                              AiClient.Transport transport, Listener listener) {
        return run(q, rawInput, cfg, browser, transport, listener, null);
    }

    /** bootstrap 非空时作为第二条用户消息（例如登录交接后带当前页面快照继续）。 */
    public static Outcome run(BookQuery q, String rawInput, AiConfig cfg, Browser browser,
                              AiClient.Transport transport, Listener listener, String bootstrap) {
        return turn(new Chat(), q, rawInput, bootstrap, cfg, browser, transport, listener);
    }

    /**
     * 聊天模式：在同一个 Chat 上追加一轮用户消息并跑 agent。
     * 首轮发 userGoal；后续轮次发 followUp（模型带完整历史：之前的页面/工具结果都在）。
     * bootstrap 非空时再追加一条用户消息（例如登录交接后的当前页面快照）。
     */
    public static Outcome turn(Chat chat, BookQuery q, String rawInput, String bootstrap,
                               AiConfig cfg, Browser browser, AiClient.Transport transport,
                               Listener listener) {
        return turn(chat, q, rawInput, bootstrap, null, cfg, browser, transport, listener);
    }

    /** images 非空时本轮用户消息带图片（data URL），模型以多模态方式看图理解意图。 */
    public static Outcome turn(Chat chat, BookQuery q, String rawInput, String bootstrap,
                               List<String> images, AiConfig cfg, Browser browser,
                               AiClient.Transport transport, Listener listener) {
        return turn(chat, q, rawInput, bootstrap, images, cfg, browser, transport, listener, null);
    }

    /** excerpts 非空时模型可以调用 excerpt 工具自动摘抄（在线阅读时由模型自己决定摘什么）；null = 不支持。 */
    public static Outcome turn(Chat chat, BookQuery q, String rawInput, String bootstrap,
                               List<String> images, AiConfig cfg, Browser browser,
                               AiClient.Transport transport, Listener listener, ExcerptSink excerpts) {
        Outcome out = new Outcome();
        if (chat == null) chat = new Chat();
        List<AiClient.Message> history = chat.history;
        boolean excerptTask = excerpts != null
                && (AgentPrompt.looksLikeExcerptRequest(rawInput) || isExcerptChat(chat));
        int maxSteps = effectiveMaxSteps(cfg == null ? 0 : cfg.maxSteps, rawInput, chat, excerpts != null);
        if (excerptTask) out.trace.add("maxSteps=" + maxSteps + " (excerpt task)");
        if (history.isEmpty()) history.add(AiClient.Message.system(AgentPrompt.SYSTEM));
        boolean followUp = chat.hasTurns();
        String userText = followUp ? AgentPrompt.followUp(q, rawInput) : AgentPrompt.userGoal(q, rawInput);
        if (AgentPrompt.looksLikeExcerptRequest(rawInput)) userText = userText + "\n" + AgentPrompt.excerptHint();
        boolean hasImg = images != null && !images.isEmpty();
        if (hasImg) userText = AgentPrompt.withImage(userText, images.size(), rawInput);
        // 图片只随最新一条用户消息发给模型（省 token）：更早的 user 消息清掉 images，保留 imageFiles 引用（可再用 image_search 搜）
        for (AiClient.Message old : history) {
            if (old.hasImages()) old.images.clear();
        }
        history.add(AiClient.Message.user(userText, hasImg ? images : null));
        if (bootstrap != null && !bootstrap.isEmpty()) {
            AiClient.Message bm = AiClient.Message.user(bootstrap);
            bm.internal = true;
            history.add(bm);
        }
        List<Map<String, Object>> tools = AgentTools.definitions();
        boolean finished = false;
        int emptyNudges = 0;
        int lengthNudges = 0;
        StringBuilder pendingReply = new StringBuilder();
        boolean excerptWork = false;
        String exBook = "", exFile = "";
        int exParts = -1;
        long exChars = -1;
        for (int step = 1; step <= maxSteps && !finished; step++) {
            out.steps = step;
            compact(history);
            if (listener != null) listener.onStep(step, "第 " + step + " 步：请求模型…");
            if (listener != null) listener.onStepStart(step);
            AiClient.Response resp = AiClient.chat(cfg, history, tools, transport);
            if (!resp.ok) {
                if (resp.usageLimited) {
                    out.status = "PAUSED";
                    out.usageLimited = true;
                    out.answer = resp.error + "。任务已暂停，额度恢复后回复「继续」。可在设置中管理用量。";
                    return out;
                }
                out.status = "ERROR";
                out.error = resp.error;
                out.trace.add("step" + step + " model error: " + resp.error);
                return out;
            }
            out.trace.add("step" + step + " model: " + (resp.content.isEmpty() ? "(tool_calls)" : shorten(resp.content, 120)));
            history.add(AiClient.Message.assistant(resp.content, resp.reasoning, resp.toolCalls));
            if (listener != null) listener.onAssistant(step, resp.content, resp.reasoning);
            if (resp.toolCalls.isEmpty()) {
                String content = resp.content == null ? "" : resp.content.trim();
                String finish = resp.finish == null ? "" : resp.finish.trim();
                if (!content.isEmpty()) {
                    // 对齐主流 Agent Harness（Claude Code / Codex / Hermes）：没有 tool_calls 的最终回复 = 本轮结束，交还用户。
                    // 例外：finish_reason=length（输出被 max_tokens 截断）不是完整回复 → 续写拼接（有界）。
                    pendingReply.append(resp.content);
                    if ("length".equalsIgnoreCase(finish) && lengthNudges < MAX_LENGTH_CONTINUATIONS) {
                        lengthNudges++;
                        out.trace.add("step" + step + " finish=length -> continue (" + lengthNudges + "/"
                                + MAX_LENGTH_CONTINUATIONS + ")");
                        AiClient.Message cont = AiClient.Message.user(LENGTH_NUDGE);
                        cont.internal = true;
                        history.add(cont);
                        continue;
                    }
                    out.answer = pendingReply.toString();
                    out.status = "ANSWERED";
                    out.answeredInline = true;
                    out.trace.add("step" + step + " text reply (no tool_calls, finish=" + finish + ") -> ANSWERED");
                    finished = true;
                    continue;
                }
                // 拒绝 / 内容过滤（没有正文）：直接报错，不要用 nudge 绕过去
                String low = finish.toLowerCase(Locale.ROOT);
                if (low.contains("content_filter") || low.contains("refusal") || low.contains("safety")
                        || low.contains("guardrail")) {
                    out.status = "ERROR";
                    out.error = "模型拒绝或内容被过滤（finish_reason=" + finish + "），请换个说法再试";
                    out.trace.add("step" + step + " finish=" + finish + " (empty, refused) -> ERROR");
                    finished = true;
                    continue;
                }
                // 完全空回复（没有文字也没有工具调用）：提醒模型继续，最多 MAX_EMPTY_NUDGES 次
                if (emptyNudges >= MAX_EMPTY_NUDGES) {
                    out.status = "ERROR";
                    out.error = "模型连续 " + (emptyNudges + 1) + " 次空回复（既没有内容也没有工具调用）";
                    out.trace.add("step" + step + " empty reply x" + (emptyNudges + 1) + " -> ERROR");
                    finished = true;
                    continue;
                }
                emptyNudges++;
                AiClient.Message nudge = AiClient.Message.user(EMPTY_NUDGE);
                nudge.internal = true;
                out.trace.add("step" + step + " empty reply -> nudge (" + emptyNudges + "/" + MAX_EMPTY_NUDGES + ")");
                history.add(nudge);
                continue;
            }
            emptyNudges = 0;
            lengthNudges = 0;
            int calls = 0;
            for (AiClient.ToolCall tc : resp.toolCalls) {
                calls++;
                Map<?, ?> args = parseArgs(tc.arguments);
                String result;
                if (listener != null) listener.onToolCall(step, tc.name, tc.arguments);
                if (finished) {
                    // 同一轮里 finish/give_up 之后的调用：不执行，但必须回一条配对的 tool 消息
                    result = okJson("本轮已由 finish/give_up 结束，本条未执行");
                } else if (calls > MAX_CALLS_PER_STEP) {
                    result = errJson("单轮最多 " + MAX_CALLS_PER_STEP + " 个工具调用，本条未执行，请在下一步再调用");
                } else {
                    try {
                        result = dispatch(tc.name, args, q, browser, out, listener, excerpts);
                    } catch (Throwable t) {
                        result = errJson(t.getClass().getSimpleName() + ": " + t.getMessage());
                    }
                }
                if (listener != null) listener.onToolResult(step, tc.name, tc.arguments, result);
                if (listener != null) listener.onTool(tc.name, shorten(tc.arguments, 160));
                out.trace.add("step" + step + " tool " + tc.name + " -> " + shorten(result, 120));
                if (excerpts != null && result != null && result.contains("\"ok\":true")) {
                    String tn0 = tc.name == null ? "" : tc.name;
                    if (tn0.startsWith("excerpt") || "edit_excerpt".equals(tn0)) {
                        excerptWork = true;
                        String bk = jsonStr(result, "book");
                        if (!bk.isEmpty()) exBook = bk;
                        String fl = jsonStr(result, "file");
                        if (!fl.isEmpty()) exFile = fl;
                        long pv = jsonNum(result, "parts");
                        if (pv < 0) pv = jsonNum(result, "seq");
                        if (pv >= 0) exParts = (int) pv;
                        long cv = jsonNum(result, "totalChars");
                        if (cv < 0) cv = jsonNum(result, "chars");
                        if (cv >= 0) exChars = Math.max(exChars, cv);
                    }
                }
                try {
                    compactLargeToolArgs(tc, result);
                    evictRecordedPageText(tc, result, history);
                } catch (Throwable ignored) {
                }
                history.add(AiClient.Message.tool(tc.id, tc.name, shorten(result, MAX_TOOL_RESULT)));
                if ("DONE".equals(out.status) || "GAVE_UP".equals(out.status) || "ANSWERED".equals(out.status)) finished = true;
            }
        }
        if (!finished && "ERROR".equals(out.status) && out.error.isEmpty()) {
            if (excerptTask) {
                // 摘抄/抄录任务到步数上限不算失败：已抄分段都在，提示用户回「继续」接着抄（新一轮步数重新计）
                out.status = "PAUSED";
                out.error = "";
                StringBuilder msg = new StringBuilder();
                msg.append("已达到本轮步数上限（").append(maxSteps).append("）");
                if (excerptWork) {
                    msg.append("，摘抄进度已保存");
                    if (!exBook.isEmpty()) msg.append("：《").append(exBook).append("》");
                    if (exParts >= 0 && !exBook.isEmpty()) msg.append(" 已抄 ").append(exParts).append(" 段");
                    else if (exParts >= 0) msg.append("已抄 ").append(exParts).append(" 段");
                    if (exChars >= 0) msg.append(" ").append(exChars).append(" 字");
                    if (!exFile.isEmpty()) msg.append("；合并文件 ").append(exFile);
                }
                msg.append("。回复「继续」即可接着抄（从已抄位置继续，不会重头抄）。");
                out.answer = msg.toString();
                out.trace.add("step limit -> PAUSED (excerpt task)");
            } else {
                out.error = "达到最大步数（" + maxSteps + "）仍未完成";
            }
        }
        return out;
    }

    /** 摘抄/整书抄录任务的有效步数上限：普通任务用配置值；摘抄/抄录任务（当前消息含摘抄意图或对话历史用过摘抄工具）自动放宽到 DEFAULT_MAX_STEPS_EXCERPT。 */
    public static int effectiveMaxSteps(int configured, String rawInput, Chat chat, boolean hasExcerptSink) {
        int base = configured <= 0 ? AiConfig.DEFAULT_MAX_STEPS : configured;
        if (!hasExcerptSink) return base;
        if (AgentPrompt.looksLikeExcerptRequest(rawInput) || isExcerptChat(chat)) {
            if (base <= AiConfig.DEFAULT_MAX_STEPS) return AiConfig.DEFAULT_MAX_STEPS_EXCERPT;
        }
        return base;
    }

    /** 对话历史里是否已经用过摘抄/抄录工具（说明这个会话是摘抄任务）。 */
    public static boolean isExcerptChat(Chat chat) {
        if (chat == null) return false;
        for (AiClient.Message m : chat.history) {
            if (m == null) continue;
            if (m.toolCalls != null) {
                for (AiClient.ToolCall tc : m.toolCalls) {
                    String n = tc == null || tc.name == null ? "" : tc.name;
                    if (n.startsWith("excerpt") || "page_read".equals(n) || "edit_excerpt".equals(n) || "read_excerpts".equals(n)) return true;
                }
            }
            String tn = m.toolName == null ? "" : m.toolName;
            if (tn.startsWith("excerpt") || "page_read".equals(tn) || "edit_excerpt".equals(tn) || "read_excerpts".equals(tn)) return true;
        }
        return false;
    }

    private static String jsonStr(String json, String key) {
        if (json == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"" + key + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        if (!m.find()) return "";
        return m.group(1).replace("\\\"", "\"").replace("\\\\", "\\");
    }

    private static long jsonNum(String json, String key) {
        if (json == null) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"" + key + "\"\\s*:\\s*(-?\\d+)").matcher(json);
        if (!m.find()) return -1;
        try {
            return Long.parseLong(m.group(1));
        } catch (Exception e) {
            return -1;
        }
    }

    /** 执行一个工具调用，返回给模型的文本（JSON 字符串）。finish/give_up 会写 out。 */
    static String dispatch(String name, Map<?, ?> args, BookQuery q, Browser browser, Outcome out,
                           Listener listener) throws Exception {
        return dispatch(name, args, q, browser, out, listener, null);
    }

    static String dispatch(String name, Map<?, ?> args, BookQuery q, Browser browser, Outcome out,
                           Listener listener, ExcerptSink excerpts) throws Exception {
        if (name == null) return errJson("缺少工具名");
        switch (name) {
            case AgentTools.OPEN: {
                String url = str(args.get("url"));
                if (url.isEmpty()) return errJson("缺少 url");
                if (!url.startsWith("http://") && !url.startsWith("https://")) return errJson("url 必须以 http(s):// 开头");
                if (listener != null) listener.onStep(0, "打开 " + shorten(url, 90));
                return browser.open(url);
            }
            case AgentTools.CLICK: {
                int idx = (int) num(args.get("index"));
                if (idx <= 0) return errJson("index 必须是正整数");
                if (listener != null) listener.onStep(0, "点击链接 #" + idx);
                return browser.click(idx);
            }
            case AgentTools.CLICK_TEXT: {
                String text = str(args.get("text"));
                if (text.isEmpty()) return errJson("缺少 text");
                if (listener != null) listener.onStep(0, "点击「" + shorten(text, 40) + "」");
                return browser.clickText(text);
            }
            case AgentTools.BACK: {
                if (listener != null) listener.onStep(0, "返回上一页");
                return browser.back();
            }
            case AgentTools.SNAPSHOT: {
                if (listener != null) listener.onStep(0, "重新读取页面");
                return browser.snapshot();
            }
            case AgentTools.WAIT_LOGIN: {
                if (listener != null) listener.onStep(0, "等待用户登录/操作…");
                browser.waitLogin();
                return browser.snapshot();
            }
            case AgentTools.FINISH: {
                List<Candidate> list = new ArrayList<>();
                java.util.Set<String> seenUrls = new java.util.HashSet<>();
                for (Object o : Json.select(args, "candidates[]")) {
                    if (!(o instanceof Map)) continue;
                    String title = Json.firstString(o, "title");
                    String url = Json.firstString(o, "url");
                    if (title.isEmpty() || url.isEmpty()) continue;
                    if (!url.startsWith("http://") && !url.startsWith("https://")) continue;
                    if (!seenUrls.add(url)) continue;
                    String author = Json.firstString(o, "author");
                    String fmt = CandidateLinks.normalizeFormat(Json.firstString(o, "format"), url);
                    Candidate c = new Candidate();
                    c.sourceId = "ai";
                    c.sourceName = "AI 浏览器";
                    c.titleRaw = title;
                    c.title = TitleCleaner.clean(title);
                    c.author = author;
                    c.format = fmt;
                    c.downloadUrl = url;
                    c.pageUrl = url;
                    c.needsLogin = AgentPrompt.looksLikePan(url);
                    c.sourceKind = c.needsLogin ? SourceDef.KIND_PAN : SourceDef.KIND_DIRECT;
                    c.score = 100;
                    list.add(c);
                    if (list.size() >= 5) break;
                }
                if (list.isEmpty()) return errJson("candidates 为空或字段不完整（至少需要 title 和 http(s) 的 url）");
                out.candidates.clear();
                out.candidates.addAll(list);
                out.note = Json.firstString(args, "note");
                out.status = "DONE";
                if (listener != null) listener.onStep(0, "已找到 " + list.size() + " 个候选");
                return okJson("已记录 " + list.size() + " 个候选，任务结束");
            }
            case AgentTools.IMAGE_SEARCH: {
                int idx = (int) num(args.get("index")); // 0 = 最新一张；>0 = 第 N 张
                if (listener != null) listener.onStep(0, idx > 0 ? "以图搜图（第 " + idx + " 张）…" : "以图搜图…");
                return browser.imageSearch(idx);
            }
            case AgentTools.ANSWER: {
                String text = str(args.get("text"));
                if (text.isEmpty()) return errJson("缺少 text（回答正文）");
                out.answer = text;
                out.status = "ANSWERED";
                out.answeredInline = false;
                if (listener != null) listener.onStep(0, "已直接回答");
                return okJson("已回复用户，本轮结束");
            }
            case AgentTools.EXCERPT: {
                String text = str(args.get("text"));
                if (text.isEmpty()) return errJson("缺少 text（要摘抄的短片段）");
                String problem = ExcerptRules.validate(text);
                if (!problem.isEmpty()) return errJson(problem + " 请缩短后再调用 excerpt。");
                if (excerpts == null) return errJson("当前环境不支持摘抄");
                String norm = ExcerptRules.normalize(text);
                if (listener != null) listener.onStep(0, "摘抄 " + norm.length() + " 字到本地");
                return excerpts.save(norm, str(args.get("book")), str(args.get("author")), str(args.get("note")));
            }
            case AgentTools.READ_EXCERPTS: {
                if (excerpts == null) return errJson("当前环境不支持摘抄");
                if (listener != null) listener.onStep(0, "回看摘抄文件");
                return excerpts.review(str(args.get("book")), (int) num(args.get("index")));
            }
            case AgentTools.EDIT_EXCERPT: {
                if (excerpts == null) return errJson("当前环境不支持摘抄");
                String book = str(args.get("book"));
                if (book.isEmpty()) return errJson("缺少 book（书名或文件名；可先调用 read_excerpts 查看）");
                int index = (int) num(args.get("index"));
                if (index <= 0) return errJson("index 必须是正整数（第几条，用 read_excerpts 查看编号）");
                boolean del = bool(args.get("delete"));
                String text = raw(args.get("text"));
                String append = raw(args.get("append"));
                String note = raw(args.get("note"));
                if (!del && text.trim().isEmpty() && append.trim().isEmpty() && note.trim().isEmpty()) {
                    return errJson("没有要修改的内容（append / text / note / delete 至少给一个）");
                }
                if (!text.trim().isEmpty()) {
                    String problem = ExcerptRules.validate(text);
                    if (!problem.isEmpty()) return errJson(problem + " 请缩短后再调用 edit_excerpt。");
                }
                if (listener != null) listener.onStep(0, (del ? "删除摘抄 #" : "编辑摘抄 #") + index + "「" + book + "」");
                return excerpts.edit(book, index, text, append, note, del);
            }
            case AgentTools.PAGE_READ: {
                if (excerpts == null) return errJson("当前环境不支持摘抄");
                int from = (int) num(args.get("from"));
                if (from <= 0) from = 1;
                int count = (int) num(args.get("count"));
                if (count <= 0) count = 20;
                if (count > 40) count = 40;
                if (listener != null) listener.onStep(0, "读取页面段落 #" + from + " 起 " + count + " 段");
                return excerpts.readPage(from, count);
            }
            case AgentTools.EXCERPT_PAGE: {
                if (excerpts == null) return errJson("当前环境不支持摘抄");
                String book = str(args.get("book"));
                if (book.isEmpty()) return errJson("缺少 book（书名）");
                int from = (int) num(args.get("from"));
                int to = (int) num(args.get("to"));
                if (from > 0) {
                    if (to <= 0) to = from;
                    if (to < from) return errJson("to 不能小于 from（from=起始段号，to=结束段号，含两端）");
                    if (listener != null) listener.onStep(0, "抄录第 " + (from == to ? String.valueOf(from) : from + "–" + to) + " 段（《" + book + "》）");
                    return excerpts.copyPageParas(book, str(args.get("author")), from, to);
                }
                int offset = (int) num(args.get("offset"));
                if (offset < 0) return errJson("offset 不能为负（从 0 开始）");
                int length = (int) num(args.get("length"));
                if (length <= 0) length = ExcerptParts.DEFAULT_PAGE_CHUNK;
                if (length > ExcerptParts.MAX_PART_CHARS) length = ExcerptParts.MAX_PART_CHARS;
                if (listener != null) listener.onStep(0, "抄录页面正文 @ " + offset + " 起 " + length + " 字（《" + book + "》）");
                return excerpts.copyPage(book, str(args.get("author")), offset, length);
            }
            case AgentTools.EXCERPT_PART: {
                if (excerpts == null) return errJson("当前环境不支持摘抄");
                String book = str(args.get("book"));
                if (book.isEmpty()) return errJson("缺少 book（书名）");
                String text = raw(args.get("text"));
                if (text.trim().isEmpty()) return errJson("缺少 text（这一段文字）");
                if (listener != null) listener.onStep(0, "存分段 " + text.length() + " 字（《" + book + "》）");
                return excerpts.addPart(book, str(args.get("author")), text);
            }
            case AgentTools.EXCERPT_STATUS: {
                if (excerpts == null) return errJson("当前环境不支持摘抄");
                String book = str(args.get("book"));
                if (listener != null) listener.onStep(0, book.isEmpty() ? "查看分段抄录进度" : "查看《" + book + "》分段抄录进度");
                return excerpts.partsStatus(book);
            }
            case AgentTools.EXCERPT_MERGE: {
                if (excerpts == null) return errJson("当前环境不支持摘抄");
                String book = str(args.get("book"));
                if (book.isEmpty()) return errJson("缺少 book（书名；先用 excerpt_status 确认是哪本书）");
                int expectedParts = (int) num(args.get("expected_parts"));
                int expectedChars = (int) num(args.get("expected_chars"));
                if (listener != null) listener.onStep(0, "校验并合并《" + book + "》分段");
                return excerpts.mergeParts(book, expectedChars, expectedParts);
            }
            case AgentTools.GIVE_UP: {
                out.note = Json.firstString(args, "reason");
                out.status = "GAVE_UP";
                return okJson("已结束");
            }
            default:
                return errJson("未知工具：" + name + "（可用：open/click/click_text/back/snapshot/wait_login/image_search/"
                        + "excerpt/read_excerpts/edit_excerpt/page_read/excerpt_page/excerpt_part/excerpt_status/excerpt_merge/finish/answer/give_up）");
        }
    }

    static String extFromUrl(String url) {
        return CandidateLinks.extFromUrl(url);
    }

    static Map<?, ?> parseArgs(String json) {
        if (json == null || json.trim().isEmpty()) return new LinkedHashMap<String, Object>();
        try {
            Object o = Json.parse(json);
            if (o instanceof Map) return (Map<?, ?>) o;
        } catch (RuntimeException ignored) {
        }
        return new LinkedHashMap<String, Object>();
    }

    /**
     * 成功执行后把大段正文参数（excerpt / excerpt_part / edit_excerpt 的 text、append）从历史里换成占位摘要：
     * 否则整书内容会随工具调用参数反复进入每次请求的上下文，很快耗尽窗口。失败时保留原文方便模型修正重试。
     */
    static void compactLargeToolArgs(AiClient.ToolCall tc, String result) {
        if (tc == null || tc.arguments == null || tc.arguments.length() <= 300) return;
        String n = tc.name == null ? "" : tc.name;
        if (!("excerpt".equals(n) || "excerpt_part".equals(n) || "edit_excerpt".equals(n))) return;
        Object res = Json.parse(result);
        if (res instanceof Map && "false".equals(String.valueOf(((Map<?, ?>) res).get("ok")))) return;
        Object o = Json.parse(tc.arguments);
        if (!(o instanceof Map)) return;
        Map<?, ?> src = (Map<?, ?>) o;
        Map<String, Object> out = new LinkedHashMap<>();
        boolean changed = false;
        for (Map.Entry<?, ?> en : src.entrySet()) {
            String k = String.valueOf(en.getKey());
            Object v = en.getValue();
            if (("text".equals(k) || "append".equals(k)) && v instanceof String && ((String) v).length() > 120) {
                String s = (String) v;
                out.put(k, "（原文 " + s.length() + " 字已存到本地摘抄文件，上下文里已省略）");
                changed = true;
            } else {
                out.put(k, v);
            }
        }
        if (changed) tc.arguments = JsonOut.write(out);
    }

    /**
     * 上下文剔除（抽取记录）：页面正文抄进本地分段后，把源文本从历史里移除——
     * page_read 的段落文本整条换成记录占位；excerpt_page 成功后快照（open/click/snapshot…）里的 text 字段缩成一句提示
     * （保留 title/url/links 以便继续翻页）；带工具调用的中间 assistant 叙述过长也截短。
     * 复制失败或被跳过时不剔除（内容还没存下来）。
     */
    static void evictRecordedPageText(AiClient.ToolCall tc, String result, List<AiClient.Message> history) {
        if (tc == null || history == null) return;
        String n = tc.name == null ? "" : tc.name;
        boolean page = "excerpt_page".equals(n);
        boolean part = "excerpt_part".equals(n);
        if (!page && !part) return;
        Object res = Json.parse(result);
        if (!(res instanceof Map)) return;
        Map<?, ?> rm = (Map<?, ?>) res;
        if ("false".equals(String.valueOf(rm.get("ok")))) return;
        if ("true".equals(String.valueOf(rm.get("skipped")))) return;
        String marker = "{\"ok\":true,\"evicted\":true,\"note\":\"页面正文已抄录进分段并从上下文移除（抽取记录见后面的 excerpt_page / excerpt_part 结果）\"}";
        for (AiClient.Message m : history) {
            if ("tool".equals(m.role)) {
                if ("page_read".equals(m.toolName)) {
                    m.content = marker;
                } else if (page && m.content != null && m.content.startsWith("{")) {
                    try {
                        Object o = Json.parse(m.content);
                        if (o instanceof Map) {
                            Map<?, ?> mm = (Map<?, ?>) o;
                            Object text = mm.get("text");
                            if (text instanceof String && !((String) text).isEmpty()) {
                                Map<String, Object> copy = new LinkedHashMap<>();
                                for (Map.Entry<?, ?> e : mm.entrySet()) copy.put(String.valueOf(e.getKey()), e.getValue());
                                copy.put("text", "（页面正文已抄录并从上下文移除）");
                                m.content = JsonOut.write(copy);
                            }
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            } else if ("assistant".equals(m.role) && !m.toolCalls.isEmpty()
                    && m.content != null && m.content.length() > 300) {
                m.content = shorten(m.content, 200) + "…（正文已见抽取记录）";
            }
        }
    }

    /** 早期消息压缩：保留最近 6 条完整内容；更早的 tool/assistant 只留摘要，避免上下文膨胀。 */
    static void compact(List<AiClient.Message> h) {
        int keepFrom = Math.max(3, h.size() - 6);
        for (int i = 3; i < keepFrom; i++) {
            AiClient.Message m = h.get(i);
            if (m.content != null && m.content.length() > 160) m.content = m.content.substring(0, 160) + "…(截断)";
            if (m.reasoning != null && !m.reasoning.isEmpty()) m.reasoning = "";
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    /** 原文（不 trim：append 可能以换行开头）。 */
    private static String raw(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static boolean bool(Object o) {
        if (o instanceof Boolean) return (Boolean) o;
        return "true".equals(str(o));
    }

    private static double num(Object o) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        try {
            return Double.parseDouble(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String okJson(String msg) {
        return "{\"ok\":true,\"message\":" + com.freereader.android.core.util.JsonOut.quote(msg) + "}";
    }

    private static String errJson(String msg) {
        return "{\"ok\":false,\"error\":" + com.freereader.android.core.util.JsonOut.quote(msg) + "}";
    }

    public static String shorten(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
