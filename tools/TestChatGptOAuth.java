package com.freereader.android.finder;

import com.freereader.android.core.util.JsonOut;
import com.freereader.android.finder.ChatGptOAuth.Failure;
import com.freereader.android.finder.ChatGptOAuth.Grant;
import com.freereader.android.finder.ChatGptOAuth.Login;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;

/** 独立 JVM 运行；回环用真实套接字，HTTPS 只允许本进程内的合成响应。 */
public final class TestChatGptOAuth {
    private static final String ISS = "https://auth.openai.com";
    private static final String CLIENT = "oaiapp_test";
    private static final String HOST = "urn:uuid:00000000-0000-4000-8000-000000000001";
    private static final String DIRECT = "chatgpt.tokens.use.direct";
    private static int checks;

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        checks++;
    }

    private static Map<String, String> params(String form) throws Exception {
        Map<String, String> m = new HashMap<>();
        for (String pair : form.split("&")) {
            String[] p = pair.split("=", 2);
            check(m.put(p[0], URLDecoder.decode(p[1], "UTF-8")) == null, "duplicate parameter");
        }
        return m;
    }

    private static void authorization() throws Exception {
        Grant old = new Grant();
        check(!old.enabled() && old.subject.isEmpty() && old.expiresAt == 0, "empty grant");
        old.clientId = CLIENT;
        old.subject = "reader";
        old.idToken = "not-for-browser";
        old.scope = "openid " + DIRECT + ".other";
        check(!old.enabled(), "exact permission");
        try (Login first = new Login(HOST, null); Login again = new Login(HOST, old)) {
            check(first.url().startsWith(ISS + "/api/accounts/authorize?"), "authorize endpoint");
            Map<String, String> p = params(URI.create(first.url()).getRawQuery());
            check("dynamic_agent_client".equals(p.get("client_id")) && "FreeReader".equals(p.get("agent_name_hint")), "register");
            check(HOST.equals(p.get("ext_agent_host_id")) && !p.containsKey("prompt"), "host");
            check(("openid profile email offline_access resource.invoke " + DIRECT).equals(p.get("scope")), "scope");
            check("https://api.openai.com/v1".equals(p.get("resource")) && "code".equals(p.get("response_type")), "resource");
            check("S256".equals(p.get("code_challenge_method")), "PKCE");
            URI uri = URI.create(p.get("redirect_uri"));
            check(uri.getPort() > 0 && ("http://127.0.0.1:" + uri.getPort() + "/auth/callback").equals(uri.toString()), "loopback");
            Map<String, String> q = params(URI.create(again.url()).getRawQuery());
            for (String key : new String[]{"state", "nonce", "code_challenge"}) {
                check(p.get(key).matches("[A-Za-z0-9_-]{43,}") && !p.get(key).equals(q.get(key)), "fresh random");
            }
            check(!again.url().contains(old.idToken) && !q.containsKey("id_token_hint"), "no ID hint");
            check(!q.containsKey("agent_name_hint") && CLIENT.equals(q.get("client_id")) && HOST.equals(q.get("ext_agent_host_id")), "reuse");
            check("consent".equals(q.get("prompt")), "reconsent");
        }
        old.scope = "openid " + DIRECT + " email";
        try (Login normal = new Login(HOST, old)) {
            check(old.enabled() && !normal.url().contains("prompt="), "ordinary sign-in");
        }
    }

    private static String visit(URI uri, String path, String query, String host) throws Exception {
        return visit(uri, "GET " + path + "?" + query + " HTTP/1.1\r\nHost: " + host + "\r\n\r\n");
    }

    private static String visit(URI uri, String req) throws Exception {
        try (Socket s = new Socket(uri.getHost(), uri.getPort())) {
            s.setSoTimeout(4000);
            s.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
            InputStream in = s.getInputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            for (int b; (b = in.read()) != -1;) bytes.write(b);
            return bytes.toString("UTF-8");
        }
    }

    private static FutureTask<Grant> start(Login login) {
        FutureTask<Grant> task = new FutureTask<>(login::await);
        Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
        return task;
    }

    private static String rejected(FutureTask<Grant> task) throws Exception {
        try {
            task.get(4, TimeUnit.SECONDS);
            throw new AssertionError("unexpected grant");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable f = e.getCause();
            check(f instanceof Failure && f.getCause() == null && !f.getMessage().contains("sensitive"), "safe failure");
            return f.getMessage();
        }
    }

    private static void callback() throws Exception {
        try (Login login = new Login(HOST, null)) {
            Map<String, String> p = params(URI.create(login.url()).getRawQuery());
            URI uri = URI.create(p.get("redirect_uri"));
            FutureTask<Grant> task = start(login);
            String query = "state=" + p.get("state") + "&code=sensitive";
            String host = uri.getAuthority();
            String path = uri.getPath();
            check(visit(uri, "/bad", query, host).startsWith("HTTP/1.1 400"), "path");
            check(visit(uri, path, query, "localhost").startsWith("HTTP/1.1 400"), "host");
            check(visit(uri, path, "state=wrong&code=x", host).startsWith("HTTP/1.1 400"), "state");
            check(visit(uri, path, query + "&%73tate=x", host).startsWith("HTTP/1.1 400"), "duplicate keys");
            String reply = visit(uri, path, "state=" + p.get("state") + "&error=access_denied&error_description=sensitive", host);
            check(reply.contains("切回") && reply.contains("no-store") && !reply.contains("sensitive"), "safe denial");
            rejected(task);
        }
        Login cancelled = new Login(HOST, null);
        FutureTask<Grant> task = start(cancelled);
        cancelled.close();
        rejected(task);
    }

    private static final String TOKEN = ISS + "/api/accounts/oauth/token";
    private static final String REVOKE = ISS + "/api/accounts/oauth/revoke";
    private static final String JWKS = ISS + "/.well-known/jwks.json";
    private static KeyPair key;
    private static String jwks;
    private static volatile int status = 200;
    private static volatile int keyStatus = 200;
    private static volatile Proxy expectedProxy;
    private static int revocations;
    private static volatile String response, endpoint, request;
    private static final CountDownLatch tokenStarted = new CountDownLatch(1);
    private static final CountDownLatch keysStarted = new CountDownLatch(1);
    private static volatile Login pauseAfterToken;
    private static int exchanges;

    private static final class Synthetic extends HttpsURLConnection {
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        Synthetic(URL url) { super(url); }
        public void connect() {}
        public void disconnect() {}
        public boolean usingProxy() { return false; }
        public String getCipherSuite() { return "test"; }
        public Certificate[] getLocalCertificates() { return null; }
        public Certificate[] getServerCertificates() { return null; }
        public OutputStream getOutputStream() { return body; }
        public int getResponseCode() throws IOException {
            String target = url.toString();
            if (getInstanceFollowRedirects() || getUseCaches()) throw new AssertionError("unsafe HTTPS");
            if ("https://api.openai.com/v1/models".equals(target) && "GET".equals(getRequestMethod())) {
                response = "{\"models\":[{\"slug\":\"sample\",\"visibility\":\"list\"}]}";
                return 200;
            }
            if ("https://api.openai.com/v1/responses".equals(target) && "POST".equals(getRequestMethod())) {
                response = "{\"error\":{\"code\":\"rate_limit_exceeded\"}}";
                return 429;
            }
            if (JWKS.equals(target) && "GET".equals(getRequestMethod())) {
                keysStarted.countDown();
                return keyStatus;
            }
            if (TOKEN.equals(target)) {
                exchanges++;
                if (pauseAfterToken != null) pauseAfterToken.setForeground(false);
                tokenStarted.countDown();
            }
            if ((!TOKEN.equals(target) && !REVOKE.equals(target)) || !"POST".equals(getRequestMethod())
                    || !getRequestProperty("Content-Type").startsWith("application/x-www-form-urlencoded")) {
                throw new AssertionError("unexpected request");
            }
            endpoint = target;
            if (REVOKE.equals(target)) revocations++;
            request = body.toString("UTF-8");
            return status;
        }
        public InputStream getInputStream() {
            return new ByteArrayInputStream((JWKS.equals(url.toString()) ? jwks : response).getBytes(StandardCharsets.UTF_8));
        }
        public InputStream getErrorStream() { return getInputStream(); }
    }

    private static String b64(byte[] data) { return Base64.getUrlEncoder().withoutPadding().encodeToString(data); }
    private static String number(BigInteger n) {
        byte[] b = n.toByteArray();
        return b64(b[0] == 0 ? Arrays.copyOfRange(b, 1, b.length) : b);
    }

    private static void offline() throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> "https".equals(protocol) ? new URLStreamHandler() {
            protected Synthetic openConnection(URL u) {
                check(expectedProxy == null, "必须显式使用 Android 当前固定代理");
                return new Synthetic(u);
            }
            protected Synthetic openConnection(URL u, Proxy proxy) {
                check(proxy.equals(expectedProxy), "代理必须匹配当前网络和排除规则");
                return new Synthetic(u);
            }
        } : null);
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        key = gen.generateKeyPair();
        RSAPublicKey pub = (RSAPublicKey) key.getPublic();
        jwks = "{\"keys\":[{\"kid\":\"k\",\"kty\":\"RSA\",\"alg\":\"RS256\",\"use\":\"sig\",\"n\":\""
                + number(pub.getModulus()) + "\",\"e\":\"" + number(pub.getPublicExponent()) + "\"}]}";
    }

    private static String jwt(String nonce, String fault) throws Exception {
        Map<String, Object> m = new HashMap<>();
        m.put("iss", ISS);
        m.put("sub", "reader");
        m.put("aud", Collections.singletonList(CLIENT));
        m.put("email", "reader@example.invalid");
        m.put("exp", System.currentTimeMillis() / 1000 + 600);
        if (nonce != null) m.put("nonce", nonce);
        if ("exp".equals(fault)) m.put("exp", 1);
        else if ("multi".equals(fault)) m.put("aud", Arrays.asList(CLIENT, "other"));
        else if (!fault.isEmpty()) m.put(fault, "sensitive");
        String header = "{\"alg\":\"RS256\",\"kid\":\"k\"}";
        if ("alg".equals(fault)) header = header.replace("RS256", "none");
        if ("kid".equals(fault)) header = header.replace("\"k\"", "\"unknown\"");
        String data = b64(header.getBytes(StandardCharsets.UTF_8)) + "." + b64(JsonOut.write(m).getBytes(StandardCharsets.UTF_8));
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(key.getPrivate());
        signer.update(data.getBytes(StandardCharsets.US_ASCII));
        byte[] sig = signer.sign();
        if ("signature".equals(fault)) sig[0] ^= 1;
        return data + "." + b64(sig);
    }

    private static Map<String, Object> tokens() {
        Map<String, Object> m = new HashMap<>();
        m.put("access_token", "access");
        m.put("refresh_token", "rotate+/");
        m.put("token_type", "Bearer");
        m.put("expires_in", 3600);
        return m;
    }

    private static Grant exchange(Grant previous, String fault) throws Exception {
        try (Login login = new Login(HOST, previous)) {
            Map<String, String> p = params(URI.create(login.url()).getRawQuery());
            URI uri = URI.create(p.get("redirect_uri"));
            Map<String, Object> m = tokens();
            String registration = previous == null && !"client".equals(fault) ? "&client_id=" + CLIENT : "";
            if ("swap".equals(fault)) registration = "&client_id=other";
            if ("dynamic".equals(fault)) registration = "&client_id=dynamic_agent_client";
            if ("issuer".equals(fault)) registration = "&iss=other";
            m.put("scope", "disabled".equals(fault) ? "openid" : "openid " + DIRECT);
            if ("disabled".equals(fault)) m.remove("refresh_token");
            m.put("id_token", jwt(p.get("nonce"), fault));
            response = JsonOut.write(m);
            boolean background = previous == null && fault.isEmpty();
            if (background) {
                login.setForeground(false);
                pauseAfterToken = login;
            }
            long before = System.currentTimeMillis();
            FutureTask<Grant> task = start(login);
            if (background) check(visit(uri, "\r\n\r\n").startsWith("HTTP/1.1 400"), "空请求不能中断后续授权回调");
            String reply = visit(uri, uri.getPath(), "state=" + p.get("state") + "&code=a%2Bb%26c&scope=" + DIRECT + registration, uri.getAuthority());
            check(reply.contains("切回") && !reply.contains("code="), "browser handoff");
            if (background) {
                check(!tokenStarted.await(250, TimeUnit.MILLISECONDS), "浏览器在前台时不能提前换取令牌");
                login.setForeground(true);
                check(tokenStarted.await(2, TimeUnit.SECONDS), "回前台后开始换取令牌");
                check(!keysStarted.await(250, TimeUnit.MILLISECONDS), "再次离开后暂停公钥请求");
                pauseAfterToken = null;
                login.setForeground(true);
                login.setForeground(true);
            }
            if (!fault.isEmpty() && !"disabled".equals(fault)) {
                rejected(task);
                return null;
            }
            Grant g = task.get(4, TimeUnit.SECONDS);
            if (background) check(exchanges == 1 && keysStarted.getCount() == 0, "恢复时不重放一次性授权码");
            Map<String, String> post = params(request);
            check(TOKEN.equals(endpoint) && "authorization_code".equals(post.get("grant_type")), "token endpoint");
            check(CLIENT.equals(post.get("client_id")) && uri.toString().equals(post.get("redirect_uri")), "exchange binding");
            check("a+b&c".equals(post.get("code")) && post.size() == 6 && p.get("resource").equals(post.get("resource")), "encoded form");
            String challenge = b64(MessageDigest.getInstance("SHA-256").digest(post.get("code_verifier").getBytes(StandardCharsets.US_ASCII)));
            check(challenge.equals(p.get("code_challenge")), "verifier");
            check(CLIENT.equals(g.clientId) && "reader".equals(g.subject) && "reader@example.invalid".equals(g.email), "verified identity");
            check(g.enabled() == fault.isEmpty() && "access".equals(g.accessToken), "consent and tokens");
            check((fault.isEmpty() ? "rotate+/" : "").equals(g.refreshToken), "optional offline consent");
            check(g.expiresAt >= before + 3600000 && g.expiresAt <= System.currentTimeMillis() + 3600000, "milliseconds");
            return g;
        }
    }

    private static void loginFailure(int http, String body, String reason, boolean keys) throws Exception {
        int before = exchanges;
        try (Login login = new Login(HOST, null)) {
            Map<String, String> p = params(URI.create(login.url()).getRawQuery());
            URI uri = URI.create(p.get("redirect_uri"));
            if (keys) {
                keyStatus = http;
                Map<String, Object> m = tokens();
                m.put("id_token", jwt(p.get("nonce"), ""));
                response = JsonOut.write(m);
            } else {
                status = http;
                response = body;
            }
            FutureTask<Grant> task = start(login);
            visit(uri, uri.getPath(), "state=" + p.get("state") + "&code=sensitive&client_id=" + CLIENT, uri.getAuthority());
            String error = rejected(task);
            check(error.contains(keys ? "获取验签公钥" : "换取登录令牌") && error.contains("HTTP " + http), "区分失败阶段和 HTTP 状态：" + error);
            check(error.contains(reason) && !error.contains(CLIENT) && !error.contains(p.get("state")), "只显示安全诊断");
            check(exchanges == before + 1, "请求失败不能重放授权码");
        } finally {
            status = keyStatus = 200;
        }
    }

    private static void cancelWhileBackgrounded() throws Exception {
        int before = exchanges;
        try (Login login = new Login(HOST, null)) {
            login.setForeground(false);
            Map<String, String> p = params(URI.create(login.url()).getRawQuery());
            URI uri = URI.create(p.get("redirect_uri"));
            FutureTask<Grant> task = start(login);
            String reply = visit(uri, uri.getPath(), "state=" + p.get("state") + "&code=test&client_id=" + CLIENT, uri.getAuthority());
            check(reply.contains("前台"), "回调提示切回应用");
            login.close();
            login.setForeground(true);
            rejected(task);
            check(exchanges == before, "取消后切回不能继续换票");
        }
    }

    private static void refreshFails(Grant old, boolean expired) throws Exception {
        try {
            ChatGptOAuth.refresh(old);
            throw new AssertionError("unexpected refresh");
        } catch (Failure e) {
            check((e instanceof ChatGptOAuth.Expired) == expired, "terminal refresh error");
            check(!e.getMessage().contains("sensitive") && e.getCause() == null, "redacted error");
        }
    }

    private static void renewal(Grant old) throws Exception {
        Map<String, Object> m = tokens();
        m.put("refresh_token", "new");
        m.put("access_token", "new-access");
        response = JsonOut.write(m);
        Grant g = ChatGptOAuth.refresh(old);
        Map<String, String> post = params(request);
        check(TOKEN.equals(endpoint) && post.size() == 4 && "refresh_token".equals(post.get("grant_type")), "refresh form");
        check(CLIENT.equals(post.get("client_id")) && "https://api.openai.com/v1".equals(post.get("resource"))
                && "rotate+/".equals(post.get("refresh_token")), "refresh binding");
        check(g != old && "new".equals(g.refreshToken) && "new-access".equals(g.accessToken)
                && "rotate+/".equals(old.refreshToken) && "access".equals(old.accessToken), "rotation without mutation");
        check(g.scope.equals(old.scope) && g.enabled() && g.idToken.equals(old.idToken) && g.email.equals(old.email)
                && g.subject.equals(old.subject), "preserve omitted fields");
        m.put("scope", "openid");
        m.put("id_token", jwt(null, ""));
        response = JsonOut.write(m);
        Grant updated = ChatGptOAuth.refresh(old);
        check(!updated.enabled() && updated.idToken.equals(m.get("id_token")), "refresh identity and permission");
        for (String fault : new String[]{"signature", "sub", "aud", "nonce", "exp"}) {
            m.put("id_token", jwt(null, fault));
            response = JsonOut.write(m);
            refreshFails(old, false);
        }
        m.remove("id_token");
        m.remove("refresh_token");
        response = JsonOut.write(m);
        refreshFails(old, false);
        status = 400;
        for (String error : new String[]{"invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired",
                "refresh_token_invalidated", "refresh_token_reused", "invalid_client", "sensitive"}) {
            response = "{\"error\":\"" + error + "\",\"error_description\":\"sensitive\"}";
            refreshFails(old, !error.equals("invalid_client") && !error.equals("sensitive"));
        }
        status = 401;
        response = "{\"error\":{\"code\":\"invalid_grant\",\"message\":\"sensitive\"}}";
        refreshFails(old, true);
        status = 503;
        refreshFails(old, false);
        check(!ChatGptOAuth.revoke(g), "unconfirmed revocation");
        check(revocations == 2, "retry transient revocation once");
        status = 202;
        check(!ChatGptOAuth.revoke(g), "pending revocation");
        check(revocations == 3, "do not repeat accepted request");
        status = 200;
        response = "";
        check(ChatGptOAuth.revoke(old), "empty HTTP 200");
        post = params(request);
        check(REVOKE.equals(endpoint) && post.size() == 3 && CLIENT.equals(post.get("client_id"))
                && "rotate+/".equals(post.get("token")) && "refresh_token".equals(post.get("token_type_hint")), "revoke form");
        check(!ChatGptOAuth.revoke(null) && !ChatGptOAuth.revoke(new Grant()), "missing session");
    }

    private static void proxyRouting() throws Exception {
        ChatGptApi api = new ChatGptApi();
        check(api.models("test").containsKey("sample"), "model list via proxy");
        // 不重启进程，切换代理并区分同源、子域和不匹配的排除项。
        String[] except = {"AUTH.OpenAI.com", "*.example.net", "apiXopenaiXcom"};
        ChatGptProxy.lookup = host -> ChatGptProxy.fixed(host, "proxy.invalid", 8889, except);
        expectedProxy = new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.invalid", 8889));
        try {
            api.infer("test", "{}");
            throw new AssertionError("expected 429");
        } catch (ChatGptApi.Failure e) {
            check("rate_limit_exceeded".equals(e.result.errorCode), "inference uses new proxy");
        }
        expectedProxy = Proxy.NO_PROXY;
        ChatGptProxy.open(new URL(ISS + "/")).disconnect();
        ChatGptProxy.open(new URL("https://sub.example.net/")).disconnect();
        check(ChatGptProxy.fixed("api.openai.com", "", 0, null) == null, "invalid proxy uses platform routing");
        ChatGptProxy.lookup = host -> null;
        expectedProxy = null;
        check(api.models("test").containsKey("sample"), "default/PAC routing");
    }

    public static void main(String[] args) throws Exception {
        offline();
        authorization();
        callback();
        expectedProxy = new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.invalid", 8888));
        ChatGptProxy.lookup = host -> ChatGptProxy.fixed(host, "proxy.invalid", 8888, null);
        Grant g = exchange(null, "");
        cancelWhileBackgrounded();
        loginFailure(400, "{\"error\":\"invalid_grant\",\"error_description\":\"sensitive\"}", "invalid_grant", false);
        loginFailure(403, "{\"error\":{\"code\":\"3p_delegated_access_policy_denied\",\"message\":\"sensitive\"}}", "管理员", false);
        loginFailure(401, "{\"error\":\"invalid_client_sensitive\"}", "HTTP 401", false);
        loginFailure(403, "<html>sensitive</html>", "HTTP 403", false);
        loginFailure(302, "", "重定向", false);
        loginFailure(429, "{", "频繁", false);
        loginFailure(503, "", "稍后", true);
        exchange(g, "disabled");
        exchange(null, "client");
        exchange(null, "dynamic");
        for (String fault : new String[]{"swap", "issuer", "signature", "kid", "alg", "iss", "sub", "aud", "multi", "azp", "exp", "nonce"}) {
            exchange(g, fault);
        }
        renewal(g);
        proxyRouting();
        System.out.println("TestChatGptOAuth OK: " + checks);
    }
}
