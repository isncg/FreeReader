package com.freereader.android.finder;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.core.ai.ChatGptResponses;
import com.freereader.android.finder.ChatGptOAuth.Grant;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 单账号。登录/退出使旧任务失效；换票串行，模型推理不占用凭证锁。 */
final class ChatGptSession {
    interface Store {
        boolean exists();
        Grant load() throws Exception;
        void save(Grant value) throws Exception;
        void clear() throws Exception;
    }

    private final Store store;
    private final ChatGptApi api;
    private volatile long generation;
    private volatile boolean available;
    private Grant grant;
    private Map<String, String> cachedModels = Collections.emptyMap();
    private long modelsUntil;

    ChatGptSession(Store store, ChatGptApi api) {
        this.store = store;
        this.api = api;
        available = store.exists();
    }

    synchronized Grant profile() throws Exception {
        if (grant == null && store.exists()) {
            grant = store.load();
            available = grant != null && grant.enabled() && !grant.accessToken.isEmpty();
        }
        return grant;
    }

    synchronized void connect(Grant value) throws Exception {
        Grant old = profile();
        if (old != null && (!old.subject.equals(value.subject) || !old.clientId.equals(value.clientId))) {
            throw new IOException("账号不匹配");
        }
        store.save(value);
        grant = value;
        cachedModels = Collections.emptyMap();
        available = value.enabled() && !value.accessToken.isEmpty();
        generation++;
    }

    synchronized boolean disconnect() throws Exception {
        try {
            Grant old = profile();
            available = false;
            return old != null && api.revoke(old);
        } catch (Exception e) {
            return false;
        } finally {
            available = false;
            generation++;
            grant = null;
            cachedModels = Collections.emptyMap();
            store.clear();
        }
    }

    /** 重新登录复用已校验的注册身份，绝不复用失效令牌。 */
    static Grant registration(Grant g) {
        Grant saved = new Grant();
        saved.clientId = g.clientId;
        saved.subject = g.subject;
        saved.email = g.email;
        return saved;
    }

    private static AiClient.Response failure(String message) {
        AiClient.Response r = new AiClient.Response();
        r.error = message;
        return r;
    }

    private synchronized Grant credential(long expected, Grant rejected) throws Exception {
        if (expected != generation || !available || profile() == null || !grant.enabled() || grant.accessToken.isEmpty()) {
            throw new ChatGptApi.Failure(failure("请在设置中重新授权 ChatGPT 订阅"));
        }
        // 另一个请求可能已经完成了本次 401 的刷新。轮换后的 refresh_token 必须先落盘。
        if (grant == rejected || grant.expiresAt <= System.currentTimeMillis() + 60000L) {
            if (grant.refreshToken.isEmpty()) throw new ChatGptApi.Unauthorized();
            Grant fresh = api.refresh(grant);
            if (!grant.subject.equals(fresh.subject) || !grant.clientId.equals(fresh.clientId)) {
                throw new ChatGptApi.Unauthorized();
            }
            store.save(fresh);
            grant = fresh;
            if (!fresh.enabled() || fresh.accessToken.isEmpty()) {
                available = false;
                throw new ChatGptApi.Unauthorized();
            }
        }
        return grant;
    }

    private synchronized Map<String, String> models(long expected, Grant current, boolean force) throws Exception {
        if (expected != generation || !available) throw new ChatGptApi.Unauthorized();
        if (force || cachedModels.isEmpty() || System.nanoTime() - modelsUntil >= 0) {
            cachedModels = Collections.unmodifiableMap(api.models(current.accessToken));
            modelsUntil = System.nanoTime() + 300_000_000_000L;
        }
        if (cachedModels.isEmpty()) throw new ChatGptApi.Failure(failure("当前账号没有可用的订阅模型，请检查授权和订阅状态"));
        return cachedModels;
    }

    private interface Call<T> { T run(Grant current) throws Exception; }

    private <T> T authorized(long expected, Call<T> call) throws ChatGptApi.Failure {
        try {
            Grant current = credential(expected, null);
            T result;
            try {
                result = call.run(current);
            } catch (ChatGptApi.Unauthorized first) {
                result = call.run(credential(expected, current));
            }
            if (expected != generation) throw new ChatGptApi.Unauthorized();
            return result;
        } catch (ChatGptApi.Unauthorized | ChatGptOAuth.Expired e) {
            synchronized (this) {
                if (generation == expected && grant != null) {
                    available = false;
                    generation++;
                    cachedModels = Collections.emptyMap();
                    grant = registration(grant);
                    try { store.save(grant); } catch (Exception saveError) {
                        try { store.clear(); } catch (Exception ignored) { }
                    }
                }
            }
            throw new ChatGptApi.Failure(failure("ChatGPT 授权已失效，请在设置中重新登录"));
        } catch (ChatGptApi.Failure e) {
            throw e;
        } catch (ChatGptOAuth.Failure e) {
            throw new ChatGptApi.Failure(failure(e.getMessage()));
        } catch (Exception e) {
            throw new ChatGptApi.Failure(failure("ChatGPT 请求失败，请检查网络或重新登录。未切换到 API Key"));
        }
    }

    Map<String, String> listModels() throws ChatGptApi.Failure {
        long expected = generation;
        return authorized(expected, g -> models(expected, g, true));
    }

    AiClient.Subscription bind() {
        final long expected = generation;
        return new AiClient.Subscription() {
            public boolean ready() { return available && expected == generation; }

            public AiClient.Response chat(String model, AiConfig.Effort effort, List<AiClient.Message> history,
                                          List<Map<String, Object>> tools) {
                try {
                    return authorized(expected, g -> {
                        Map<String, String> ids = models(expected, g, false);
                        String selected = model == null || model.isEmpty() ? ids.keySet().iterator().next() : model;
                        if (!ids.containsKey(selected)) return failure("已选模型不在订阅列表中，请在设置中重新选择");
                        String body = ChatGptResponses.body(selected, effort, history, tools);
                        if (!ready()) throw new ChatGptApi.Unauthorized();
                        return api.infer(g.accessToken, body);
                    });
                } catch (ChatGptApi.Failure e) {
                    return e.result;
                }
            }
        };
    }
}
