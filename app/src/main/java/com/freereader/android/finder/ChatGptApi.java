package com.freereader.android.finder;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.ChatGptResponses;
import com.freereader.android.core.util.Json;
import com.freereader.android.finder.ChatGptOAuth.Grant;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** 只允许官方订阅的两个资源端点。不复用用户配置、网盘 Cookie 或重定向。 */
class ChatGptApi {
    static final class Unauthorized extends IOException { }

    static final class Failure extends IOException {
        final AiClient.Response result;
        Failure(AiClient.Response result) {
            super(result.error);
            this.result = result;
        }
    }

    public Grant refresh(Grant old) throws Exception {
        return ChatGptOAuth.refresh(old);
    }

    public boolean revoke(Grant g) {
        return ChatGptOAuth.revoke(g);
    }

    private static HttpURLConnection request(String token, String body) throws IOException {
        if (token == null || token.isEmpty()) throw new Unauthorized();
        boolean stream = body != null;
        URL url = new URL(stream ? "https://api.openai.com/v1/responses" : "https://api.openai.com/v1/models");
        HttpURLConnection c = ChatGptProxy.open(url);
        try {
            c.setConnectTimeout(10000);
            c.setReadTimeout(stream ? 180000 : 20000);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Accept", stream ? "text/event-stream" : "application/json");
            if (stream) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "application/json");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
            }
            int status = c.getResponseCode();
            if (status == 401) throw new Unauthorized();
            if (status != 200) {
                String text = "";
                try (InputStream in = c.getErrorStream()) {
                    if (in != null) text = new String(Http.readCapped(in, 65536), StandardCharsets.UTF_8);
                }
                throw new Failure(ChatGptResponses.error(status, text));
            }
            return c;
        } catch (IOException | RuntimeException e) {
            c.disconnect();
            throw e;
        }
    }

    public Map<String, String> models(String token) throws IOException {
        HttpURLConnection c = request(token, null);
        try (InputStream in = c.getInputStream()) {
            return modelIds(new String(Http.readCapped(in, 1024 * 1024), StandardCharsets.UTF_8));
        } finally {
            c.disconnect();
        }
    }

    /** 订阅返回 models 而非普通 API 的 data；授权列表之外的型号不可选。 */
    static Map<String, String> modelIds(String json) {
        Map<String, String> ids = new LinkedHashMap<>();
        for (Object item : Json.select(Json.parse(json), "models[]")) {
            if (!(item instanceof Map) || !"list".equals(((Map<?, ?>) item).get("visibility"))) continue;
            Object slug = ((Map<?, ?>) item).get("slug");
            if (!(slug instanceof String) || ((String) slug).trim().isEmpty()) continue;
            String id = ((String) slug).trim();
            String label = Json.firstString(item, "display_name");
            ids.putIfAbsent(id, label.isEmpty() ? id : label);
        }
        return ids;
    }

    public AiClient.Response infer(String token, String body) throws IOException {
        HttpURLConnection c = request(token, body);
        try (InputStream in = c.getInputStream()) {
            return ChatGptResponses.read(in);
        } finally {
            c.disconnect();
        }
    }
}
