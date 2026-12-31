package com.freereader.android.core.tests;

import com.freereader.android.core.ai.AiClient.Message;
import com.freereader.android.core.ai.AiClient.Response;
import com.freereader.android.core.ai.AiClient.ToolCall;
import com.freereader.android.core.ai.ChatGptResponses;
import com.freereader.android.core.finder.AgentTools;
import com.freereader.android.core.util.Json;
import com.freereader.android.core.util.JsonOut;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

/** 订阅 Responses 协议：仅使用内存样本，不需要账号或网络。 */
public final class TestChatGptResponses {
    public static void run() {
        history();
        errors();
        stream();
        calls();
    }

    private static Map<String, Object> call(String id, String name, String args) {
        return new LinkedHashMap<>(Map.of("type", "function_call", "status", "completed", "namespace", "freereader",
                "call_id", id, "id", "fc_" + id, "name", name, "arguments", args));
    }

    private static void calls() {
        String args = "{\"url\":\"https://example.org/书\"}";
        Map<String, Object> a = call("call_a", "open", args);
        Map<String, Object> b = call("call_b", "snapshot", "{}");
        String both = done(1, b) + done(0, a);
        for (String sse : List.of(both + completed(), completed(a, b), both + completed(a, b))) {
            Response r = read(sse);
            check(r.ok && "tool_calls".equals(r.finish), "完整的并行工具调用");
            eq(r.toolCalls.size(), 2, "每个工具只接收一次");
            if (r.toolCalls.size() == 2) {
                eq(r.toolCalls.get(0).id, "call_a", "按输出顺序，使用 call_id 而非 item.id");
                eq(r.toolCalls.get(0).arguments, args, "参数原样保留");
                eq(r.toolCalls.get(1).name, "snapshot", "工具名不加命名空间前缀");
            }
        }
        failed(read(both), "仅有 done，缺 completed");
        failed(read(both + data(Map.of("type", "response.failed", "response", Map.of("error", Map.of("message", "PRIVATE"))))), "工具后失败");
        String started = data(Map.of("type", "response.output_item.added", "output_index", 0, "item",
                Map.of("type", "function_call", "call_id", "call_a", "id", "fc_call_a", "name", "open", "arguments", "")))
                + data(Map.of("type", "response.function_call_arguments.done", "item_id", "fc_call_a", "arguments", args));
        failed(read(started + completed()), "仅有参数完成");
        failed(read(started + completed(b)), "并行中有一项未完成");
        check(read(started + completed(a)).ok, "最终快照可单独补齐调用");
        failed(read(completed(a, a)), "重复 call_id");
        failed(read(done(0, a) + completed(call("call_a", "open", "{}"))), "冲突的最终参数");
        for (String key : List.of("name", "call_id", "arguments")) {
            Map<String, Object> bad = new LinkedHashMap<>(a);
            bad.remove(key);
            failed(read(completed(b, bad)), "缺少 " + key);
        }
        for (String key : List.of("namespace", "status", "call_id", "name")) {
            Map<String, Object> bad = new LinkedHashMap<>(a);
            bad.put(key, key.equals("status") ? "in_progress" : "! PRIVATE");
            failed(read(done(0, bad) + completed()), "无效 " + key);
        }
        for (Object value : List.of("", "[1]", "null", "{", "{\"q\":+3}", "{\"q\":\"\n\"}",
                "{\"q\":1e309}", "{\"q\":\"\\u+123\"}", "{\"q\":1,\"q\":2}", Map.of())) {
            Map<String, Object> bad = new LinkedHashMap<>(a);
            bad.put("arguments", value);
            failed(read(completed(b, bad)), "畸形参数必须拒绝整组");
        }
    }

    private static Response read(String sse) {
        try {
            return ChatGptResponses.read(new ByteArrayInputStream(sse.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static String data(Object event) {
        return "data: " + JsonOut.write(event) + "\n\n";
    }

    private static String completed(Object... output) {
        return data(Map.of("type", "response.completed", "response", Map.of("status", "completed",
                "output", List.of(output), "usage", Map.of("input_tokens", 50, "output_tokens", 7))));
    }

    private static String done(int index, Object item) {
        return data(Map.of("type", "response.output_item.done", "output_index", index, "item", item));
    }

    private static void stream() {
        String deltas = "\uFEFF: ping\r\n\r\nevent: response.output_text.delta\r\ndata: {\"type\":\"response.output_text.delta\",\r\n"
                + "data: \"delta\":\" 书\"}\r\n\r\n" + data(Map.of("type", "response.output_text.delta", "delta", " 名\n"));
        Response r = read(deltas + completed());
        check(r.ok && "stop".equals(r.finish), "接到 completed 才返回内容");
        eq(r.content, " 书 名\n", "SSE 注释、CRLF、多行 data、增量空白保真");
        eq(r.promptTokens, 50, "输入 token");
        eq(r.completionTokens, 7, "输出 token");
        String textDone = data(Map.of("type", "response.output_text.done", "text", "终稿"));
        eq(read(textDone + completed()).content, "终稿", "无增量时使用完整文本事件");
        failed(read(textDone), "完整文本也必须等待 completed");
        Object msg = Map.of("type", "message", "role", "assistant", "content", List.of(
                Map.of("type", "output_text", "text", "最终"), Map.of("type", "output_text", "text", " 文本")));
        eq(read(deltas + done(0, msg) + completed()).content, "最终 文本", "done 取代草稿");
        r = read(deltas + done(0, msg) + completed(msg, Map.of("type", "reasoning", "summary", "PRIVATE")));
        eq(r.content, "最终 文本", "completed 不叠加重复内容");
        eq(r.reasoning, "", "不收集推理");
        failed(read(deltas), "仅增量后断流");
        failed(read(deltas + "data: [DONE]\n\n"), "非 Responses 结束标志");
        failed(read(deltas + "data: {PRIVATE\n\n" + completed()), "损坏的事件");
        failed(read(deltas + data(Map.of("type", "response.incomplete", "response", Map.of("status", "incomplete")))
                + completed()), "不完整事件不可被后续成功覆盖");
        failed(read(deltas + data(Map.of("type", "response.completed", "response", Map.of("status", "failed")))), "矛盾状态");
        failed(read(completed()), "无输出");
        failed(read(":" + "z".repeat(5 * 1024 * 1024) + "\n\n" + completed(msg)), "超大无换行流");
        for (String event : List.of(data(Map.of("type", "error", "code", LIMIT, "message", "PRIVATE")),
                data(Map.of("error", Map.of("code", LIMIT, "message", "PRIVATE"))),
                data(Map.of("type", "response.error", "error", Map.of("code", LIMIT))),
                data(Map.of("type", "response.completed", "error", Map.of("code", LIMIT), "response", Map.of("output", List.of(msg)))),
                data(Map.of("type", "response.failed", "response", Map.of("error", Map.of("code", LIMIT, "message", "PRIVATE")))))) {
            r = read(deltas + event + completed());
            failed(r, "流内额度错误");
            check(r.usageLimited && LIMIT.equals(r.errorCode), "流内额度错误沿用 HTTP 映射");
        }
    }

    private static final String LIMIT = "subscription_sharing_usage_limit_exceeded";
    private static final String UNAVAILABLE = "subscription_sharing_usage_unavailable";

    private static void failed(Response r, String what) {
        check(!r.ok && r.toolCalls.isEmpty() && r.content.isEmpty() && r.reasoning.isEmpty(), what + " 不提交输出");
        check(!r.error.isEmpty() && !(r.error + r.errorCode).contains("PRIVATE"), what + " 固定提示，不泄露原文或令牌");
    }

    private static void errors() {
        for (String code : List.of(LIMIT, UNAVAILABLE, "subscription_sharing_user_not_eligible",
                "subscription_sharing_unsupported_capability", "subscription_sharing_route_not_supported",
                "subscription_sharing_invalid_user", "subscription_sharing_user_unavailable",
                "chatpass_v2_scope_not_authorized", "chatpass_v2_invalid_authorization_context")) {
            Response r = ChatGptResponses.error(400, JsonOut.write(Map.of("error",
                    Map.of("code", code, "message", "Bearer PRIVATE", "param", "PRIVATE"))));
            failed(r, code);
            eq(r.errorCode, code, "保留已知结构码");
            check(r.usageLimited == LIMIT.equals(code), "只在明确超限时暂停请求");
            if (r.usageLimited) check(!r.error.contains("已用完") && r.error.contains("用量"), "不推断整份订阅耗尽，引导查看用量");
            check(!r.error.contains("重新登录"), "权限或身份校验失败不等同于确认撤销登录");
        }
        for (int status : new int[]{400, 401, 403, 429, 503}) {
            Response r = ChatGptResponses.error(status, "{\"detail\":\"PRIVATE " + LIMIT + "\"}");
            failed(r, "非结构化错误");
            check(!r.usageLimited, "不根据状态码或自由文本猜测超限");
        }
        failed(ChatGptResponses.error(502, "<html>PRIVATE"), "非 JSON 错误页");
        failed(ChatGptResponses.error(400, "{\"error\":{\"code\":\"PRIVATE\"}}"), "未知错误码");
        failed(ChatGptResponses.error(503, null), "空错误体");
    }

    private static void history() {
        String image = "data:image/png;base64,AA==";
        ToolCall a = new ToolCall(), b = new ToolCall();
        a.id = "call_a";
        a.name = "open";
        a.arguments = "{\"url\":\"https://example.org\"}";
        b.id = "call_b";
        b.name = "snapshot";
        List<Message> messages = List.of(Message.system("规则一"), Message.user("找书"),
                Message.assistant("先查一下", "绝不回传", List.of(a, b)),
                Message.tool(b.id, b.name, "结果乙"), Message.tool(a.id, a.name, "结果甲"),
                Message.assistant("已找到", "绝不回传", null), Message.system("规则二"),
                Message.user("看封面", List.of(image, "https://example.org/cover.jpg")));
        List<Map<String, Object>> tools = AgentTools.definitions();
        String original = JsonOut.write(tools);
        String raw = ChatGptResponses.body("chosen-model", messages, tools);
        Map<?, ?> req = (Map<?, ?>) Json.parse(raw);
        eq(Json.firstString(req, "model"), "chosen-model", "使用所选模型");
        check(Boolean.TRUE.equals(req.get("stream")) && Boolean.FALSE.equals(req.get("store")), "只流式、不存储");
        check(!raw.contains("绝不回传") && !raw.contains("reasoning") && !raw.contains("previous_response_id")
                && !req.containsKey("messages"), "不带旧协议推理、消息或服务器会话");
        String rules = Json.firstString(req, "instructions");
        check(rules.startsWith("规则一") && rules.endsWith("规则二"), "系统消息依次合为 instructions");
        List<Object> input = Json.select(req, "input[]");
        eq(input.size(), 8, "保留多轮历史，系统消息不进 input");
        eq(Json.firstString(input.get(0), "content"), "找书", "首轮用户文本");
        eq(Json.firstString(input.get(1), "role"), "assistant", "工具前的助手消息");
        eq(Json.firstString(input.get(1), "content"), "先查一下", "助手文本");
        eq(Json.firstString(req, "tools[].type"), "namespace", "外层工具为命名空间");
        String ns = Json.firstString(req, "tools[].name");
        check(!ns.isEmpty(), "命名空间非空");
        List<Object> functions = Json.select(req, "tools[].tools[]");
        eq(functions.size(), tools.size(), "所有本地函数均映射");
        Map<?, ?> fn = (Map<?, ?>) functions.get(0);
        check("function".equals(fn.get("type")) && "open".equals(fn.get("name"))
                && Boolean.FALSE.equals(fn.get("strict")) && !fn.containsKey("function"), "函数扁平化且明确非严格");
        eq(Json.firstString(fn, "parameters.required[]"), "url", "保留参数结构");
        eq(JsonOut.write(tools), original, "不能修改其他供应商共用的工具定义");
        eq(Json.firstString(input.get(2), "type"), "function_call", "历史函数调用");
        eq(Json.firstString(input.get(2), "arguments"), a.arguments, "参数保留为 JSON 字符串");
        eq(Json.firstString(input.get(2), "namespace"), ns, "历史与声明同命名空间");
        eq(Json.firstString(input.get(3), "call_id"), b.id, "并行调用 ID");
        eq(Json.firstString(input.get(4), "type"), "function_call_output", "历史函数结果");
        eq(Json.firstString(input.get(4), "call_id"), b.id, "结果按 call_id 对应");
        eq(Json.firstString(input.get(5), "output"), "结果甲", "保留工具输出");
        eq(Json.firstString(input.get(6), "content"), "已找到", "第二轮助手文本");
        eq(Json.select(input.get(7), "content[].image_url").size(), 2, "多图");
        eq(Json.firstString(input.get(7), "content[].image_url"), image, "图片为直接 URL 字符串");
        eq(Json.firstString(input.get(7), "content[].text"), "看封面", "图片附文");
        check(raw.contains("\"input_image\"") && raw.contains("\"input_text\""), "多模态类型");
        Object simple = Json.parse(ChatGptResponses.body("m", List.of(Message.user("测试")), null));
        check(Json.select(simple, "tools").isEmpty() && Json.select(simple, "input[]").size() == 1, "无工具请求");
    }
}
