package com.freereader.android.core.ai;

import com.freereader.android.core.util.Json;
import com.freereader.android.core.util.JsonOut;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容 chat/completions 客户端（纯 Java；HTTP 由 Transport 注入，JVM 可测）。
 * 注意：DeepSeek thinking 模式要求把上一轮 assistant 的 reasoning_content 原样传回，否则 400。
 */
public final class AiClient {

    public interface Transport {
        String post(String url, Map<String, String> headers, String body) throws Exception;
    }

    /** 与兼容 API 的传输层互斥，不能把订阅凭证送到自定义 endpoint。 */
    public interface Subscription {
        boolean ready();
        Response chat(String model, AiConfig.Effort effort, List<Message> history, List<Map<String, Object>> tools);
    }

    public static final class ToolCall {
        public String id = "";
        public String name = "";
        public String arguments = "{}";

        public String toWire() {
            return "{id=" + id + ", name=" + name + "}";
        }
    }

    public static final class Message {
        public String role = "user"; // system | user | assistant | tool
        public String content = "";
        public String reasoning = ""; // assistant: reasoning_content
        public String toolCallId = ""; // tool
        public String toolName = ""; // tool（只用于本地日志）
        public final List<ToolCall> toolCalls = new ArrayList<>();
        /** user 消息附带的图片（data:image/...;base64,... 或图片 URL）；非空时 content 走多模态数组。
         *  只随最新一条用户消息发给模型；更早消息清空 images 保留 imageFiles 引用。 */
        public final List<String> images = new ArrayList<>();
        /** 持久化的图片文件名（相对 <chats>/img/<chatId>/）；用于历史对话里再拿旧图 image_search。 */
        public final List<String> imageFiles = new ArrayList<>();
        /** 系统内部插入的 user 消息（登录交接 bootstrap、请继续提醒等）：不算用户发言，编辑消息/统计已发言时跳过。 */
        public boolean internal;

        public boolean hasImages() {
            return !images.isEmpty();
        }

        public static Message system(String c) {
            Message m = new Message();
            m.role = "system";
            m.content = c;
            return m;
        }

        public static Message user(String c) {
            Message m = new Message();
            m.role = "user";
            m.content = c;
            return m;
        }

        public static Message user(String c, List<String> imgs) {
            Message m = user(c);
            if (imgs != null) {
                for (String s : imgs) if (s != null && !s.isEmpty()) m.images.add(s);
            }
            return m;
        }

        public static Message assistant(String c, String reasoning, List<ToolCall> calls) {
            Message m = new Message();
            m.role = "assistant";
            m.content = c == null ? "" : c;
            m.reasoning = reasoning == null ? "" : reasoning;
            if (calls != null) m.toolCalls.addAll(calls);
            return m;
        }

        public static Message tool(String callId, String name, String c) {
            Message m = new Message();
            m.role = "tool";
            m.toolCallId = callId;
            m.toolName = name;
            m.content = c == null ? "" : c;
            return m;
        }

        public Map<String, Object> toWire() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", role);
            if (!images.isEmpty()) {
                // OpenAI 兼容多模态：content = [{type:image_url,...}, {type:text,text:...}]
                List<Object> parts = new ArrayList<>();
                for (String u : images) {
                    Map<String, Object> img = new LinkedHashMap<>();
                    img.put("url", u);
                    Map<String, Object> part = new LinkedHashMap<>();
                    part.put("type", "image_url");
                    part.put("image_url", img);
                    parts.add(part);
                }
                String text = content == null ? "" : content;
                if (!text.isEmpty() || parts.isEmpty()) {
                    Map<String, Object> tp = new LinkedHashMap<>();
                    tp.put("type", "text");
                    tp.put("text", text);
                    parts.add(tp);
                }
                m.put("content", parts);
            } else {
                m.put("content", content == null ? "" : content);
            }
            if ("tool".equals(role)) {
                m.put("tool_call_id", toolCallId);
            }
            if ("assistant".equals(role)) {
                if (reasoning != null && !reasoning.isEmpty()) m.put("reasoning_content", reasoning);
                if (!toolCalls.isEmpty()) {
                    List<Object> arr = new ArrayList<>();
                    for (ToolCall t : toolCalls) {
                        Map<String, Object> fm = new LinkedHashMap<>();
                        fm.put("name", t.name);
                        fm.put("arguments", t.arguments == null || t.arguments.isEmpty() ? "{}" : t.arguments);
                        Map<String, Object> w = new LinkedHashMap<>();
                        w.put("id", t.id);
                        w.put("type", "function");
                        w.put("function", fm);
                        arr.add(w);
                    }
                    m.put("tool_calls", arr);
                }
            }
            return m;
        }
    }

    public static final class Response {
        public boolean ok;
        public String content = "";
        public String reasoning = "";
        public String finish = "";
        public String error = "";
        public String errorCode = "";
        public boolean usageLimited;
        public int promptTokens;
        public int completionTokens;
        public final List<ToolCall> toolCalls = new ArrayList<>();
    }

    private AiClient() {
    }

    public static Response chat(AiConfig cfg, List<Message> history, List<Map<String, Object>> tools,
                                Transport transport) {
        Response r = new Response();
        if (cfg != null && cfg.subscription != null) {
            if (cfg.ready()) return cfg.subscription.chat(cfg.model, cfg.reasoningEffort, history, tools);
            r.error = "请在设置中登录 ChatGPT 并授权使用订阅额度";
            return r;
        }
        if (cfg == null || !cfg.ready()) {
            r.error = "未配置模型（缺 endpoint 或 API key）";
            return r;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.model == null || cfg.model.trim().isEmpty() ? "deepseek-flash" : cfg.model.trim());
        if (cfg.reasoningEffort != AiConfig.Effort.DEFAULT) body.put("reasoning_effort", cfg.reasoningEffort.id);
        List<Object> msgs = new ArrayList<>();
        for (Message m : history) msgs.add(m.toWire());
        body.put("messages", msgs);
        body.put("stream", false);
        if (tools != null && !tools.isEmpty()) {
            body.put("tools", tools);
            body.put("tool_choice", "auto");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Authorization", "Bearer " + cfg.apiKey.trim());
        String respText;
        try {
            respText = transport.post(cfg.endpoint(), headers, JsonOut.write(body));
        } catch (Exception e) {
            r.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            return r;
        }
        return parseResponse(respText);
    }

    /** 解析 chat/completions 响应（也用于报错统一处理）。 */
    public static Response parseResponse(String respText) {
        Response r = new Response();
        if (respText == null || respText.trim().isEmpty()) {
            r.error = "空响应";
            return r;
        }
        Object root;
        try {
            root = Json.parse(respText);
        } catch (RuntimeException e) {
            r.error = "响应不是 JSON（可能被拦截/返回网页）: "
                    + respText.substring(0, Math.min(120, respText.length()));
            return r;
        }
        if (root instanceof Map) {
            Object err = ((Map<?, ?>) root).get("error");
            if (err instanceof Map) {
                r.error = Json.firstString(err, "message");
                if (r.error.isEmpty()) r.error = "API error";
                return r;
            } else if (err instanceof String) {
                r.error = (String) err;
                return r;
            }
        }
        List<Object> ch = Json.select(root, "choices[]");
        if (ch.isEmpty() || !(ch.get(0) instanceof Map)) {
            r.error = "响应缺 choices";
            return r;
        }
        Object msg = ((Map<?, ?>) ch.get(0)).get("message");
        if (!(msg instanceof Map)) {
            r.error = "响应缺 message";
            return r;
        }
        r.content = Json.firstString(msg, "content");
        r.reasoning = Json.firstString(msg, "reasoning_content");
        for (Object tc : Json.select(msg, "tool_calls[]")) {
            if (!(tc instanceof Map)) continue;
            ToolCall t = new ToolCall();
            t.id = Json.firstString(tc, "id");
            t.name = Json.firstString(tc, "function.name");
            t.arguments = Json.firstString(tc, "function.arguments");
            if (t.arguments.isEmpty()) t.arguments = "{}";
            if (!t.name.isEmpty()) r.toolCalls.add(t);
        }
        r.finish = Json.firstString(ch.get(0), "finish_reason");
        r.promptTokens = intOf(Json.select(root, "usage.prompt_tokens"));
        r.completionTokens = intOf(Json.select(root, "usage.completion_tokens"));
        r.ok = true;
        return r;
    }

    private static int intOf(List<Object> v) {
        if (v.isEmpty()) return 0;
        String s = Json.text(v.get(0));
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }

    /** 最简单的连通性测试：发一句用户消息，不带工具。 */
    public static Response ping(AiConfig cfg, Transport t) {
        List<Message> h = new ArrayList<>();
        h.add(Message.user("只回复两个字：可用"));
        return chat(cfg, h, null, t);
    }
}
