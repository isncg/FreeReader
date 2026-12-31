package com.freereader.android.finder;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.core.util.Json;
import com.freereader.android.finder.ChatGptOAuth.Grant;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;

/** 合成账号与本地测试传输，不读取本机凭证，不访问网络。 */
public final class TestChatGptSession {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    static Grant grant(String subject, String scope, long expiry) {
        Grant g = new Grant();
        g.clientId = "client";
        g.subject = subject;
        g.scope = scope;
        g.accessToken = "sample";
        g.refreshToken = "rotate";
        g.expiresAt = expiry;
        return g;
    }

    static class Memory implements ChatGptSession.Store {
        Grant g;
        public Grant load() { return g; }
        public void save(Grant value) { g = value; }
        public void clear() { g = null; }
        public boolean exists() { return g != null; }
    }

    static class Api extends ChatGptApi {
        int refreshes, lists, posts, reject;
        boolean revoked, fail;
        String chosen;
        public Map<String, String> models(String token) {
            lists++;
            Map<String, String> ids = new LinkedHashMap<>();
            ids.put("plan-one", "First");
            ids.put("plan-two", "Second");
            return ids;
        }
        public Grant refresh(Grant g) {
            refreshes++;
            Grant fresh = grant(g.subject, g.scope, Long.MAX_VALUE);
            fresh.refreshToken = "new-" + refreshes;
            return fresh;
        }
        public boolean revoke(Grant g) { revoked = true; return false; }
        public AiClient.Response infer(String access, String body) throws IOException {
            posts++;
            chosen = body;
            if (fail) throw new IOException("secret-error");
            if (reject-- > 0) throw new Unauthorized();
            AiClient.Response result = new AiClient.Response();
            result.ok = true;
            return result;
        }
    }

    static AiClient.Response ping(AiClient.Subscription s, String model) {
        return s.chat(model, AiConfig.Effort.DEFAULT, List.of(AiClient.Message.user("Hello")), null);
    }

    public static void main(String[] args) throws Exception {
        var ids = ChatGptApi.modelIds("{\"models\":[{\"slug\":\"hidden\",\"visibility\":\"hide\"},"
                + "{\"slug\":\"m2\",\"display_name\":\"Model Two\",\"visibility\":\"list\"},"
                + "{\"slug\":\"m2\",\"display_name\":\"Duplicate\",\"visibility\":\"list\"},"
                + "{\"slug\":\"m1\",\"visibility\":\"list\"},{\"slug\":\"missing\"}],\"data\":[{\"id\":\"api-only\"}]}");
        check(List.copyOf(ids.keySet()).equals(List.of("m2", "m1")), "订阅只使用 models 中的可见模型");
        check("Model Two".equals(ids.get("m2")) && "m1".equals(ids.get("m1")), "显示名称独立于请求标识");
        Memory store = new Memory();
        Api api = new Api() {
            @Override public boolean revoke(Grant previous) {
                check(previous == store.g, "先请求撤销当前凭证，再清除本机记录");
                return super.revoke(previous);
            }
        };
        ChatGptSession session = new ChatGptSession(store, api);
        check(!session.bind().ready(), "未登录");
        session.connect(grant("u", "openid email", Long.MAX_VALUE));
        check(!session.bind().ready() && !ping(session.bind(), "").ok && api.lists == 0, "仅身份授权不能推理");
        String scope = "openid chatgpt.tokens.use.direct";
        ChatGptSession offline = new ChatGptSession(new Memory(), new ChatGptApi() {
            @Override public Grant refresh(Grant g) throws ChatGptOAuth.Failure {
                throw new ChatGptOAuth.Failure("刷新授权失败（HTTP 503）：服务暂时不可用，请稍后重试");
            }
        });
        offline.connect(grant("u", scope, 1));
        check(ping(offline.bind(), "").error.contains("刷新授权失败（HTTP 503）") && offline.bind().ready(),
                "保留安全的刷新诊断，临时错误不清除登录");
        session.connect(grant("u", scope, 1));
        AiClient.Subscription s = session.bind();
        check(s.ready() && ping(s, "").ok && api.chosen.contains("plan-one"), "自动选择实际模型");
        check(!((Map<?, ?>) Json.parse(api.chosen)).containsKey("reasoning"), "订阅默认不传推理参数");
        check(api.refreshes == 1 && store.g.refreshToken.equals("new-1"), "先刷新并保存轮换凭证");
        check(ping(s, "plan-two").ok && api.chosen.contains("plan-two") && api.lists == 1, "选模型和本次授权列表缓存");
        check(!ping(s, "unknown").ok && api.posts == 2, "无权限的型号不能擅自替换或调用");
        api.reject = 1;
        check(ping(s, "").ok && api.posts == 4 && api.refreshes == 2, "401 只补一次刷新");
        AiConfig cfg = new AiConfig();
        cfg.subscription = s;
        cfg.model = "plan-two";
        cfg.reasoningEffort = AiConfig.Effort.XHIGH;
        check(AiClient.ping(cfg, null).ok, "订阅测试连接");
        Map<?, ?> request = (Map<?, ?>) Json.parse(api.chosen);
        check("xhigh".equals(Json.firstString(request, "reasoning.effort")) && !request.containsKey("reasoning_effort"),
                "订阅请求用嵌套推理等级");
        api.fail = true;
        check(!ping(s, "").error.contains("secret-error"), "不返回异常原文");
        api.fail = false;
        check(!session.disconnect() && api.revoked && store.g == null && !s.ready(), "撤销失败仍须本机退出");
        session.connect(grant("v", scope, Long.MAX_VALUE));
        check(!s.ready() && !ping(s, "").ok && ping(session.bind(), "").ok, "旧会话不能借新用户的订阅");
        api.reject = 2;
        int n = api.refreshes;
        check(!ping(session.bind(), "").ok && api.refreshes == n + 1, "持续 401 不循环刷新");
        check(store.g.clientId.equals("client") && store.g.subject.equals("v") && store.g.accessToken.isEmpty()
                && store.g.refreshToken.isEmpty() && store.g.idToken.isEmpty(), "失效只保留注册身份，重启不再用失效的凭证");
        Memory m = new Memory();
        Api concurrent = new Api();
        ChatGptSession another = new ChatGptSession(m, concurrent);
        another.connect(grant("same", scope, 1));
        CountDownLatch start = new CountDownLatch(1);
        FutureTask<Boolean> one = new FutureTask<>(() -> { start.await(); return ping(another.bind(), "").ok; });
        FutureTask<Boolean> two = new FutureTask<>(() -> { start.await(); return ping(another.bind(), "").ok; });
        new Thread(one).start(); new Thread(two).start(); start.countDown();
        check(one.get() && two.get() && concurrent.refreshes == 1, "标题与主任务共享刷新");
        System.out.println("ChatGPT session OK");
    }
}
