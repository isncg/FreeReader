package com.freereader.android.finder;

import com.freereader.android.core.util.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.HttpsURLConnection;

/** Sign in with ChatGPT 开源客户端。调用方负责外部浏览器、加密存储及按身份串行刷新。 */
public final class ChatGptOAuth {
    private ChatGptOAuth() {}

    static final String ISSUER = "https://auth.openai.com";
    private static final String TOKEN = ISSUER + "/api/accounts/oauth/token";
    private static final String REVOKE = ISSUER + "/api/accounts/oauth/revoke";
    private static final String JWKS = ISSUER + "/.well-known/jwks.json";
    private static final String DYNAMIC = "dynamic_agent_client";
    private static final String RESOURCE = "https://api.openai.com/v1";
    private static final String DIRECT = "chatgpt.tokens.use.direct";
    private static final String SCOPE = "openid profile email offline_access resource.invoke " + DIRECT;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 仅固定文案，禁止把原始异常、回调或服务端响应带给上层。 */
    public static class Failure extends IOException {
        private static final long serialVersionUID = 1L;
        Failure(String message) { super(message); }
    }

    public static final class Expired extends Failure {
        private static final long serialVersionUID = 1L;
        private Expired() { super("登录已失效，请重新登录"); }
    }

    public static final class Grant {
        public String clientId = "", subject = "", email = "", idToken = "";
        public String accessToken = "", refreshToken = "", scope = "";
        public long expiresAt;

        public boolean enabled() {
            return scope != null && (" " + scope + " ").contains(" " + DIRECT + " ");
        }
    }

    public static final class Login implements AutoCloseable {
        private final ChatGptOAuthCallback callback;
        private final String client, subject, state, nonce, verifier, url;
        private final long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
        private final AtomicBoolean started = new AtomicBoolean();
        private final FutureTask<Grant> task = new FutureTask<>(this::complete);
        private boolean foreground = true;

        public Login(String hostId, Grant previous) throws Exception {
            ChatGptOAuthCallback listener = null;
            try {
                if (hostId == null || hostId.trim().isEmpty()) throw new IOException();
                boolean returning = previous != null && !previous.clientId.isEmpty();
                subject = previous == null ? "" : previous.subject;
                client = returning ? previous.clientId : DYNAMIC;
                state = random();
                nonce = random();
                verifier = random();
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
                String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
                callback = listener = new ChatGptOAuthCallback();
                url = ISSUER + "/api/accounts/authorize?" + form("client_id", client, "ext_agent_host_id", hostId,
                        "response_type", "code", "redirect_uri", callback.redirect(), "resource", RESOURCE,
                        "scope", SCOPE, "state", state, "nonce", nonce, "code_challenge", challenge,
                        "code_challenge_method", "S256") + (!returning ? "&agent_name_hint=FreeReader"
                        : previous.enabled() ? "" : "&prompt=consent");
            } catch (Exception e) {
                if (listener != null) listener.close();
                throw new Failure("无法启动本机登录回调");
            }
        }

        public String url() { return url; }

        public synchronized void setForeground(boolean active) {
            foreground = active;
            if (active) notifyAll();
        }

        // 回环请求能到达不代表后台 UID 可以联网。只在回调线程等待，超时和取消由 await/close 中断。
        private synchronized void awaitForeground() throws InterruptedException {
            while (!foreground) wait();
        }

        /** 单次等待，限时包含浏览器、换令牌及取公钥；调用方在工作线程执行。 */
        public Grant await() throws Exception {
            if (!started.compareAndSet(false, true)) throw new Failure("此次登录已使用");
            try {
                long left = deadline - System.nanoTime();
                if (left <= 0) throw new TimeoutException();
                Thread worker = new Thread(task, "oauth-callback");
                worker.setDaemon(true);
                worker.start();
                return task.get(left, TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                throw new Failure("登录超时，请重试");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Failure("登录已取消");
            } catch (CancellationException e) {
                throw new Failure("登录已取消");
            } catch (ExecutionException e) {
                if (e.getCause() instanceof Failure) throw (Failure) e.getCause();
                throw new Failure("登录失败，请重试");
            } finally {
                close();
            }
        }

        private Grant complete() throws Exception {
            Map<String, String> params;
            try { params = callback.receive(state); } finally { callback.close(); }
            if (params.containsKey("iss") && !ISSUER.equals(params.get("iss"))) throw new Failure("登录来源不符");
            // 首登必须用回调签发的 ID 换令牌；再次登录可省略 ID，但不可替换它。
            String issued = params.containsKey("client_id") ? required(params, "client_id") : client;
            if (DYNAMIC.equals(issued) || (!DYNAMIC.equals(client) && !client.equals(issued))) {
                throw new Failure("登录客户端不匹配，请重新登录");
            }
            awaitForeground();
            Map<?, ?> data = request(TOKEN, form("grant_type", "authorization_code", "client_id", issued,
                    "code", params.get("code"), "redirect_uri", callback.redirect(), "code_verifier", verifier,
                    "resource", RESOURCE));
            Grant g = tokens(data, issued);
            g.idToken = required(data, "id_token");
            awaitForeground();
            ChatGptOAuthOidc.verify(g, subject, nonce, request(JWKS, null));
            return g;
        }

        @Override public void close() {
            task.cancel(true);
            callback.close();
        }
    }

    /** 刷新令牌会轮换。不要自动重试；成功后调用方原子替换整个会话。 */
    public static Grant refresh(Grant old) throws Exception {
        try {
            if (old == null || old.clientId.isEmpty() || old.subject.isEmpty() || old.refreshToken.isEmpty()) {
                throw new Expired();
            }
            Map<?, ?> data = request(TOKEN, form("grant_type", "refresh_token", "client_id", old.clientId,
                    "refresh_token", old.refreshToken, "resource", RESOURCE), true);
            Grant g = tokens(data, old.clientId);
            if (g.refreshToken.isEmpty()) throw new Failure("未收到轮换凭证，请重新登录");
            if (!data.containsKey("scope")) g.scope = old.scope;
            g.subject = old.subject;
            g.email = old.email;
            g.idToken = old.idToken;
            if (data.containsKey("id_token")) {
                g.idToken = required(data, "id_token");
                ChatGptOAuthOidc.verify(g, old.subject, null, request(JWKS, null), old.idToken);
            }
            return g;
        } catch (Failure e) {
            throw e;
        } catch (Exception e) {
            throw new Failure("刷新登录状态失败，请重试");
        }
    }

    public static boolean revoke(Grant g) {
        try {
            if (g == null || g.clientId.isEmpty() || g.refreshToken.isEmpty()) return false;
            String body = form("client_id", g.clientId, "token", g.refreshToken, "token_type_hint", "refresh_token");
            try {
                request(REVOKE, body);
            } catch (RetryRevoke transientError) {
                // 只有撤销是幂等操作；不重放授权码或轮换令牌。
                Thread.sleep(500);
                request(REVOKE, body);
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static final class RetryRevoke extends Failure {
        private static final long serialVersionUID = 1L;
        RetryRevoke() { super("暂时无法撤销授权"); }
    }

    private static Grant tokens(Map<?, ?> data, String client) throws Failure {
        Grant g = new Grant();
        g.clientId = client;
        if (data.containsKey("client_id") && !client.equals(data.get("client_id"))) {
            throw new Failure("登录客户端不匹配，请重新登录");
        }
        g.accessToken = required(data, "access_token");
        // 初次授权可能未获离线权限；绝不从回调 URL 或请求的 scope 推断权限。
        if (data.containsKey("refresh_token")) g.refreshToken = required(data, "refresh_token");
        if (data.containsKey("scope")) {
            if (!(data.get("scope") instanceof String)) throw new Failure("授权范围无效");
            g.scope = (String) data.get("scope");
        }
        if (data.containsKey("token_type") && !"Bearer".equalsIgnoreCase(required(data, "token_type"))) {
            throw new Failure("登录令牌类型无效");
        }
        Object seconds = data.get("expires_in");
        long now = System.currentTimeMillis();
        if (!(seconds instanceof Long) || (long) seconds <= 0 || (long) seconds > (Long.MAX_VALUE - now) / 1000) {
            throw new Failure("登录令牌有效期不正确");
        }
        g.expiresAt = now + (long) seconds * 1000;
        return g;
    }

    static String required(Map<?, ?> data, String key) throws Failure {
        Object value = data.get(key);
        if (!(value instanceof String) || ((String) value).trim().isEmpty()) throw new Failure("登录信息不完整");
        return (String) value;
    }

    private static String random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String form(String... pairs) throws IOException {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < pairs.length; i += 2) {
            if (i > 0) out.append('&');
            out.append(pairs[i]).append('=').append(URLEncoder.encode(pairs[i + 1], "UTF-8"));
        }
        return out.toString();
    }

    // 只访问本类固定的官方端点。禁止重定向、缓存及用通用 HTTP 错误拼接响应体。
    private static Map<?, ?> request(String endpoint, String body) throws Failure {
        return request(endpoint, body, false);
    }

    private static Map<?, ?> request(String endpoint, String body, boolean refreshing) throws Failure {
        HttpsURLConnection c = null;
        String stage = JWKS.equals(endpoint) ? "获取验签公钥" : refreshing ? "刷新授权" : "换取登录令牌";
        try {
            if (Thread.currentThread().isInterrupted()) throw new Failure("操作已取消");
            c = ChatGptProxy.open(new URL(endpoint));
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                c.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
            }
            int status = c.getResponseCode();
            if (REVOKE.equals(endpoint)) {
                if (status == 200) return null;
                if (status >= 500 && status < 600) throw new RetryRevoke();
                throw new Failure("撤销授权失败");
            }
            if (status != 200) throw httpFailure(c, stage, status, refreshing);
            return read(c.getInputStream());
        } catch (Failure e) {
            throw e;
        } catch (Exception e) {
            if (REVOKE.equals(endpoint) && e instanceof IOException) throw new RetryRevoke();
            throw new Failure(stage + "失败：无法连接登录服务，请检查网络和系统代理后重试");
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // 仅展示已知错误码；网关可能返回 HTML、空响应或含授权数据的错误详情。
    private static Failure httpFailure(HttpsURLConnection c, String stage, int status, boolean refreshing) {
        String prefix = stage + "失败（HTTP " + status;
        if (status >= 300 && status < 400) return new Failure(prefix + "）：已阻止重定向，请检查网络和系统代理");
        if (status == 407) return new Failure(prefix + "）：系统代理要求身份验证");
        if (status == 429) return new Failure(prefix + "）：请求过于频繁，请稍后重试");
        if (status >= 500) return new Failure(prefix + "）：服务暂时不可用，请稍后重试");
        Object code = null;
        try {
            InputStream error = c.getErrorStream();
            if (error != null) {
                Map<?, ?> data = read(error);
                code = data.get("error");
                if (code instanceof Map) code = ((Map<?, ?>) code).get("code");
                if (code == null) code = data.get("code");
            }
        } catch (IOException | RuntimeException ignored) {} // 错误体不可读时仍保留状态码
        if (refreshing && (status == 400 || status == 401)
                && ("invalid_grant".equals(code) || "invalid_refresh_token".equals(code)
                || "token_expired".equals(code) || "refresh_token_expired".equals(code)
                || "refresh_token_invalidated".equals(code) || "refresh_token_reused".equals(code))) {
            return new Expired();
        }
        switch (code instanceof String ? (String) code : "") {
            case "invalid_grant":
                return new Failure(prefix + " · invalid_grant）：授权无效或已过期，请重新登录并在回调后立即切回应用");
            case "3p_delegated_access_policy_denied":
                return new Failure(prefix + " · 3p_delegated_access_policy_denied）：请联系管理员检查开源应用访问权限");
            case "invalid_client": case "unauthorized_client": case "invalid_request":
            case "unsupported_grant_type": case "invalid_scope": case "invalid_target": case "access_denied":
            case "unsupported_country_region_territory":
                return new Failure(prefix + " · " + code + "）：服务拒绝了授权请求");
            default:
                return new Failure(prefix + "），请稍后重试");
        }
    }

    private static Map<?, ?> read(InputStream stream) throws IOException {
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) != -1;) {
                if (out.size() + n > 256 * 1024) throw new Failure("登录响应过大");
                out.write(buf, 0, n);
            }
            Object json = Json.parse(out.toString("UTF-8"));
            if (json instanceof Map) return (Map<?, ?>) json;
        } catch (IllegalArgumentException | StackOverflowError ignored) {}
        throw new Failure("登录响应格式错误");
    }
}
