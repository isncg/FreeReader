package com.freereader.android.core.tests;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.core.finder.AgentSession;
import com.freereader.android.core.finder.BookQuery;
import com.freereader.android.core.finder.ChatTitle;
import com.freereader.android.core.finder.DownloadCheck;

import java.util.List;
import java.util.Map;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

public final class TestSubscription {
    private static final class Plan implements AiClient.Subscription {
        boolean connected;
        boolean limit;
        int calls;
        public boolean ready() { return connected; }
        public AiClient.Response chat(String model, AiConfig.Effort effort, List<AiClient.Message> history,
                                      List<Map<String, Object>> tools) {
            calls++;
            eq(model, "plan-a", "订阅选择的模型");
            check(effort == AiConfig.Effort.LOW, "订阅各类请求沿用所选推理等级");
            AiClient.Response r = new AiClient.Response();
            if (limit) {
                r.usageLimited = true;
                r.error = "ChatGPT 额度已用尽";
            } else {
                r.ok = true;
                r.content = "可用";
            }
            return r;
        }
    }

    public static void run() {
        AiConfig c = new AiConfig();
        Plan plan = new Plan();
        c.subscription = plan;
        c.model = "plan-a";
        c.reasoningEffort = AiConfig.Effort.LOW;
        AiClient.Transport noApi = (url, headers, body) -> { throw new AssertionError("不应请求 API Key 服务"); };
        c.apiKey = "test-only";
        check(!c.ready(), "订阅未登录，不能以已有 Key 代替授权");
        check(!AiClient.ping(c, noApi).ok, "未登录拒绝测试");
        eq(plan.calls, 0, "未登录不发请求");
        c.apiKey = c.baseUrl = "";
        plan.connected = true;
        check(c.ready(), "订阅不需要 Key 或自定义地址");
        check(AiClient.ping(c, noApi).ok, "测试连接走订阅");
        ChatTitle.generate(c, List.of(AiClient.Message.user("推荐几本探险小说？")), "推荐几本探险小说？", noApi);
        DownloadCheck.verify(c, noApi, "需求", "test.txt", 512, 120, "内容", "", "", true);
        eq(plan.calls, 3, "标题、下载核验也走订阅");
        plan.limit = true;
        AgentSession.Chat chat = new AgentSession.Chat();
        AgentSession.Outcome o = AgentSession.turn(chat, BookQuery.parse("找书"), "找书", null, c, null, noApi, null);
        eq(o.status, "PAUSED", "额度耗尽暂停");
        check(o.usageLimited && o.answer.contains("额度") && o.answer.contains("继续"), "额度暂停说明");
        eq(plan.calls, 4, "不循环重试");
        plan.limit = false;
        o = AgentSession.turn(chat, BookQuery.parse("继续"), "继续", null, c, null, noApi, null);
        eq(o.status, "ANSWERED", "原对话可接着处理");
        check(chat.history.get(1).content.contains("找书"), "保留暂停前的用户意图");
        c.subscription = null;
        check(!c.ready(), "切回 API 后仍需要独立的 Key");
    }
}
