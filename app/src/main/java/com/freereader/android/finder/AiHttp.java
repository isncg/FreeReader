package com.freereader.android.finder;

import com.freereader.android.core.ai.AiClient;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** AiClient.Transport 的 Android 实现：POST JSON（HttpURLConnection）。4xx/5xx 的 JSON 错误体照常返回给 parseResponse。 */
public final class AiHttp implements AiClient.Transport {

    private static final long MAX_RESP = 4L * 1024 * 1024;

    @Override
    public String post(String url, Map<String, String> headers, String body) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(180000); // 模型（思考模式）可能较慢
            c.setInstanceFollowRedirects(true);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("User-Agent", Http.UA);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    c.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            byte[] req = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(req.length);
            try (OutputStream os = c.getOutputStream()) {
                os.write(req);
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) throw new IOException("HTTP " + code);
            String text;
            try (InputStream is = in) {
                text = new String(Http.readCapped(is, MAX_RESP), StandardCharsets.UTF_8);
            }
            if (code >= 400 && !text.contains("\"error\"")) {
                throw new IOException("HTTP " + code + ": " + text.substring(0, Math.min(120, text.length())));
            }
            return text;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
