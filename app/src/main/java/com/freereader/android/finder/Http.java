package com.freereader.android.finder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** finder 包的网络层（全工程唯一发网请求的地方）。HttpURLConnection，跟随重定向。 */
public final class Http {

    public static final int CONNECT_MS = 8000;
    public static final int READ_MS = 20000;
    public static final String UA = "Mozilla/5.0 (Linux; Android 14) FreeReader";

    private Http() {
    }

    public static String getString(String url, long maxBytes) throws IOException {
        return new String(getBytes(url, maxBytes), StandardCharsets.UTF_8);
    }

    public static byte[] getBytes(String url, long maxBytes) throws IOException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "*/*");
            c.setRequestProperty("Accept-Encoding", "identity"); // 不要 gzip，省得自己解压
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            long len = c.getContentLengthLong();
            if (len > maxBytes) throw new IOException("响应过大 " + len + " 字节");
            try (InputStream in = c.getInputStream()) {
                return readCapped(in, maxBytes);
            }
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static byte[] readCapped(InputStream in, long maxBytes) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(1 << 15);
        byte[] buf = new byte[1 << 15];
        int n;
        long total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) throw new IOException("响应过大（>" + maxBytes + " 字节）");
            bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }
}
