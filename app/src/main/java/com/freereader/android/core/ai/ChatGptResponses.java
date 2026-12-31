package com.freereader.android.core.ai;

import com.freereader.android.core.util.Json;
import com.freereader.android.core.util.JsonOut;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ChatGPT 订阅的无状态 Responses 协议。只做编解码，不接触凭据或网络。 */
public final class ChatGptResponses {
    private static final String NAMESPACE = "freereader";

    private ChatGptResponses() {
    }

    /** 消息和工具定义与 chat/completions 共用，但不能直接序列化 Message.toWire()。 */
    public static String body(String model, List<AiClient.Message> history, List<Map<String, Object>> tools) {
        return body(model, AiConfig.Effort.DEFAULT, history, tools);
    }

    public static String body(String model, AiConfig.Effort effort, List<AiClient.Message> history,
                              List<Map<String, Object>> tools) {
        List<Object> input = new ArrayList<>();
        StringBuilder instructions = new StringBuilder();
        for (AiClient.Message m : history) {
            String text = m.content == null ? "" : m.content;
            switch (m.role) {
                case "system":
                    if (instructions.length() > 0) instructions.append("\n\n");
                    instructions.append(text);
                    break;
                case "user":
                    if (!m.hasImages()) {
                        input.add(obj("role", "user", "content", text));
                    } else {
                        List<Object> parts = new ArrayList<>();
                        for (String u : m.images) parts.add(obj("type", "input_image", "image_url", u));
                        if (!text.isEmpty()) parts.add(obj("type", "input_text", "text", text));
                        input.add(obj("role", "user", "content", parts));
                    }
                    break;
                case "assistant":
                    if (!text.isEmpty()) input.add(obj("role", "assistant", "content", text));
                    for (AiClient.ToolCall t : m.toolCalls) {
                        input.add(obj("type", "function_call", "namespace", NAMESPACE, "name", t.name,
                                "call_id", t.id, "arguments", t.arguments));
                    }
                    break;
                case "tool":
                    input.add(obj("type", "function_call_output", "call_id", m.toolCallId, "output", text));
                    break;
            }
        }
        Map<String, Object> req = obj("model", model, "stream", true, "store", false,
                "instructions", instructions.toString(), "input", input);
        if (effort != AiConfig.Effort.DEFAULT) req.put("reasoning", obj("effort", effort.id));
        if (tools != null && !tools.isEmpty()) {
            List<Object> functions = new ArrayList<>();
            for (Map<String, Object> tool : tools) {
                Map<?, ?> fn = (Map<?, ?>) tool.get("function");
                functions.add(obj("type", "function", "name", fn.get("name"), "description", fn.get("description"),
                        "parameters", fn.get("parameters"), "strict", false));
            }
            req.put("tools", Collections.singletonList(obj("type", "namespace", "name", NAMESPACE,
                    "description", "FreeReader 找书与阅读工具", "tools", functions)));
        }
        return JsonOut.write(req);
    }

    private static Map<String, Object> obj(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
        return map;
    }

    /** 先限制底层字节数，不能等 readLine 读完任意长的一行再判超限。流由 HTTP 层关闭。 */
    public static AiClient.Response read(InputStream in) throws IOException {
        InputStream limited = new FilterInputStream(in) {
            private int left = 4 * 1024 * 1024;

            @Override public int read() throws IOException {
                if (left == 0) return -1;
                left--;
                return super.read();
            }

            @Override public int read(byte[] b, int off, int len) throws IOException {
                if (left == 0) return -1;
                int n = super.read(b, off, Math.min(left, len));
                if (n > 0) left -= n;
                return n;
            }
        };
        BufferedReader lines = new BufferedReader(new InputStreamReader(limited, StandardCharsets.UTF_8.newDecoder()));
        Stream stream = new Stream();
        StringBuilder data = new StringBuilder();
        String event = "";
        boolean first = true;
        try {
            for (String line; (line = lines.readLine()) != null; ) {
                if (first && line.startsWith("\uFEFF")) line = line.substring(1);
                first = false;
                if (line.startsWith("event:")) {
                    event = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    if (data.length() > 0) data.append('\n');
                    data.append(line, line.startsWith("data: ") ? 6 : 5, line.length());
                } else if (line.isEmpty()) {
                    if (data.length() > 0) {
                        AiClient.Response terminal = stream.accept(event, parseObject(data.toString()));
                        if (terminal != null) return terminal;
                    }
                    event = "";
                    data.setLength(0);
                }
            }
        } catch (CharacterCodingException invalidUtf8) {
            return invalid();
        }
        return failure("stream_incomplete", "ChatGPT 响应中断或超出大小限制，请重试。");
    }

    private static AiClient.Response invalid() {
        return failure("invalid_response", "ChatGPT 返回的内容或工具调用无效，请重试。");
    }

    /** 整轮只在 response.completed 时提交；此前的增量和完成项都不能交给 Agent。 */
    private static final class Stream {
        final StringBuilder deltas = new StringBuilder();
        final StringBuilder fullText = new StringBuilder();
        final TreeMap<Long, Object> done = new TreeMap<>();
        final Set<String> started = new HashSet<>();

        AiClient.Response accept(String event, Map<?, ?> frame) {
            if (frame.isEmpty()) return invalid();
            if (frame.get("error") != null) return mappedError(0, frame);
            String type = string(frame.get("type"));
            if (type.isEmpty()) type = event;
            if (!event.isEmpty() && !event.equals(type) && !"message".equals(event)) return invalid();
            switch (type) {
                case "": return invalid();
                case "error":
                case "response.error":
                case "response.failed":
                case "response.incomplete":
                case "response.cancelled":
                    return mappedError(0, frame);
                case "response.output_text.delta":
                    deltas.append(string(frame.get("delta")));
                    break;
                case "response.output_text.done":
                    fullText.append(string(frame.get("text")));
                    break;
                case "response.output_item.added":
                    if ("function_call".equals(Json.firstString(frame, "item.type"))) {
                        started.add(Json.firstString(frame, "item.call_id"));
                    }
                    break;
                case "response.output_item.done":
                    Object index = frame.get("output_index");
                    long key = index instanceof Long ? (Long) index : done.isEmpty() ? 0L : done.lastKey() + 1;
                    if (!(frame.get("item") instanceof Map) || done.put(key, frame.get("item")) != null) return invalid();
                    break;
                case "response.completed":
                    if (!(frame.get("response") instanceof Map)) return invalid();
                    return complete((Map<?, ?>) frame.get("response"));
            }
            return null;
        }

        AiClient.Response complete(Map<?, ?> response) {
            if (response.get("error") != null || !completed(response)) return mappedError(0, response);
            if (response.containsKey("output") && !(response.get("output") instanceof List)) return invalid();
            List<Object> output = Json.select(response, "output[]");
            Output items = new Output(), snapshot = new Output();
            if (!items.collect(done.values()) || !snapshot.collect(output)) return invalid();
            // 同一调用通常出现两次，最终快照不得改写或遗漏已完成的调用。
            if (!output.isEmpty()) {
                for (AiClient.ToolCall t : items.calls.values()) {
                    AiClient.ToolCall last = snapshot.calls.get(t.id);
                    if (last == null || !t.name.equals(last.name) || !t.arguments.equals(last.arguments)) return invalid();
                }
            }
            Output result = output.isEmpty() ? items : snapshot;
            if (!result.calls.keySet().containsAll(started)) return invalid();
            AiClient.Response r = new AiClient.Response();
            StringBuilder fallback = fullText.length() > 0 ? fullText : deltas;
            r.content = (result.text.length() > 0 ? result.text : fallback).toString();
            r.toolCalls.addAll(result.calls.values());
            if (r.content.trim().isEmpty() && r.toolCalls.isEmpty()) return invalid();
            r.finish = r.toolCalls.isEmpty() ? "stop" : "tool_calls";
            r.promptTokens = tokens(response, "usage.input_tokens");
            r.completionTokens = tokens(response, "usage.output_tokens");
            r.ok = true;
            return r;
        }

        private static int tokens(Object response, String path) {
            List<Object> values = Json.select(response, path);
            return !values.isEmpty() && values.get(0) instanceof Number ? ((Number) values.get(0)).intValue() : 0;
        }
    }

    private static boolean completed(Map<?, ?> item) {
        return !item.containsKey("status") || "completed".equals(item.get("status"));
    }

    private static final class Output {
        final StringBuilder text = new StringBuilder();
        final Map<String, AiClient.ToolCall> calls = new LinkedHashMap<>();

        boolean collect(Iterable<?> items) {
            for (Object raw : items) {
                if (!(raw instanceof Map)) return false;
                Map<?, ?> item = (Map<?, ?>) raw;
                if (!completed(item)) return false;
                if ("function_call".equals(item.get("type"))) {
                    if (item.containsKey("namespace") && !NAMESPACE.equals(item.get("namespace"))) return false;
                    AiClient.ToolCall t = new AiClient.ToolCall();
                    t.id = string(item.get("call_id"));
                    t.name = string(item.get("name"));
                    t.arguments = string(item.get("arguments"));
                    if (!t.id.matches("[a-zA-Z0-9_-]{1,256}") || !t.name.matches("[a-zA-Z0-9_-]{1,64}")
                            || !(parse(t.arguments) instanceof Map) || calls.put(t.id, t) != null) return false;
                } else if ("message".equals(item.get("type"))) {
                    for (Object part : Json.select(item, "content[]")) {
                        if (!(part instanceof Map)) return false;
                        Map<?, ?> p = (Map<?, ?>) part;
                        if ("output_text".equals(p.get("type"))) text.append(string(p.get("text")));
                        if ("refusal".equals(p.get("type"))) text.append(string(p.get("refusal")));
                    }
                }
            }
            return true;
        }
    }

    /** HTTP 和 SSE 共用白名单：即使 code 或 message 中有敏感内容也不透传。 */
    public static AiClient.Response error(int httpStatus, String json) {
        return mappedError(httpStatus, parseObject(json));
    }

    private static AiClient.Response mappedError(int status, Map<?, ?> event) {
        Object resp = event.get("response");
        Object err = event.get("error");
        if (err == null && resp instanceof Map) err = ((Map<?, ?>) resp).get("error");
        Map<?, ?> fields = err instanceof Map ? (Map<?, ?>) err : event;
        String code = string(fields.get("code"));
        if (code.isEmpty()) code = string(fields.get("type"));
        switch (code) {
            case "subscription_sharing_usage_limit_exceeded":
                AiClient.Response r = failure(code, "已达到 ChatGPT 订阅共享的用量上限，请查看 ChatGPT 用量或稍后再试。");
                r.usageLimited = true;
                return r;
            case "subscription_sharing_usage_unavailable":
                return failure(code, "暂时无法确认 ChatGPT 订阅额度，请稍后重试。");
            case "subscription_sharing_user_not_eligible":
                return failure(code, "当前 ChatGPT 账号不符合订阅共享条件，请检查套餐或切换账号。");
            case "subscription_sharing_unsupported_capability":
            case "subscription_sharing_route_not_supported":
                return failure(code, "ChatGPT 订阅暂不支持该模型或请求功能，请检查模型和请求设置。");
            case "subscription_sharing_invalid_user":
                return failure(code, "无法确认 ChatGPT 账号身份，请检查当前账号与授权。");
            case "chatpass_v2_scope_not_authorized":
                return failure(code, "当前授权不含所需权限，请检查 ChatGPT 订阅共享授权范围。");
            case "chatpass_v2_invalid_authorization_context":
                return failure(code, "无法验证 ChatGPT 授权，请检查授权设置或稍后重试。");
            case "subscription_sharing_user_unavailable":
                return failure(code, "暂时无法确认 ChatGPT 账号状态，请稍后重试。");
            case "context_length_exceeded":
                return failure(code, "对话内容过长，请缩短输入或新建对话。");
            case "model_not_found":
                return failure(code, "当前模型不可用，请刷新模型列表并重新选择。");
            case "rate_limit_exceeded":
                return failure(code, "请求过于频繁，请稍后重试。");
        }
        switch (status) {
            case 401: return failure("unauthorized", "ChatGPT 身份验证失败，请检查登录状态和授权。");
            case 403: return failure("forbidden", "当前账号无权使用此功能，请检查订阅与授权。");
            case 429: return failure("rate_limit_exceeded", "请求过于频繁，请稍后重试。");
            case 400: return failure("bad_request", "ChatGPT 请求无效，请检查模型和输入内容。");
            default: return failure("request_failed", "ChatGPT 请求失败，请稍后重试。");
        }
    }

    private static AiClient.Response failure(String code, String message) {
        AiClient.Response r = new AiClient.Response();
        r.errorCode = code;
        r.error = message;
        return r;
    }

    private static String string(Object v) {
        return v instanceof String ? (String) v : "";
    }

    private static Map<?, ?> parseObject(String json) {
        Object value = parse(json);
        return value instanceof Map ? (Map<?, ?>) value : Collections.emptyMap();
    }

    private static final Pattern NUMBER = Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");

    /** Json 对数字和字符串中的控制字符较宽松。预检这些词法边界，并限制递归解析深度。 */
    private static Object parse(String json) {
        if (json == null) return null;
        boolean quoted = false;
        int depth = 0, keys = 0;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') quoted = !quoted;
            else if (quoted) {
                if (c < 0x20) return null;
                if (c == '\\' && ++i < json.length() && json.charAt(i) == 'u') {
                    if (i + 4 >= json.length()) return null;
                    for (int j = 0; j < 4; j++) {
                        if ("0123456789abcdefABCDEF".indexOf(json.charAt(++i)) < 0) return null;
                    }
                }
            } else if (c == '{' || c == '[') {
                if (++depth > 64) return null;
            } else if (c == '}' || c == ']') depth--;
            else if (c == ':') keys++;
            else if (c == '+' || c == '.') return null;
            else if (c == '-' || (c >= '0' && c <= '9')) {
                Matcher m = NUMBER.matcher(json).region(i, json.length());
                if (!m.lookingAt() || (m.end() < json.length() && ",]} \r\n\t".indexOf(json.charAt(m.end())) < 0)) return null;
                i = m.end() - 1;
            }
        }
        try {
            Object value = Json.parse(json);
            return keyCount(value) == keys ? value : null;
        } catch (IllegalArgumentException ignored) {
            return null; // 不把解析异常（可能包含原文）传入日志或界面。
        }
    }

    /** Json 用 Map 保存对象，重名键会覆盖；用解析前后的键数差拒绝歧义参数。 */
    private static int keyCount(Object value) {
        int count = 0;
        if (value instanceof Map) {
            for (Object child : ((Map<?, ?>) value).values()) count += 1 + keyCount(child);
        } else if (value instanceof List) {
            for (Object child : (List<?>) value) count += keyCount(child);
        } else if (value instanceof Double && !Double.isFinite((Double) value)) {
            throw new IllegalArgumentException();
        }
        return count;
    }
}
