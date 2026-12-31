package com.freereader.android.finder;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** 仅处理一次匹配的回环重定向。乱入请求（如预连接、favicon、错误 state）不能消费登录。 */
final class ChatGptOAuthCallback implements Closeable {
    private static final String PATH = "/auth/callback";
    private final ServerSocket server;
    private final String host;
    private volatile Socket current;

    ChatGptOAuthCallback() throws IOException {
        server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        host = "127.0.0.1:" + server.getLocalPort();
    }

    String redirect() { return "http://" + host + PATH; }

    Map<String, String> receive(String state) throws IOException {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                current = socket;
                if (server.isClosed()) break;
                socket.setSoTimeout(2500);
                Map<String, String> params;
                try {
                    params = request(new BufferedInputStream(socket.getInputStream()));
                } catch (IOException | IllegalArgumentException e) {
                    continue;
                }
                boolean match = state.equals(params.get("state"));
                String code = params.get("code");
                boolean denied = params.containsKey("error");
                boolean valid = match && (denied || (code != null && !code.isEmpty()));
                // 仅提示切回，不回显任何参数，也不在验签之前声称登录成功。
                reply(socket, valid, denied);
                if (!valid) continue;
                if (denied) throw new ChatGptOAuth.Failure("登录已取消或未获授权");
                return params;
            } finally {
                current = null;
            }
        }
        throw new ChatGptOAuth.Failure("登录已取消");
    }

    private Map<String, String> request(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int tail = 0;
        while (tail != 0x0d0a0d0a) {
            int b = in.read();
            if (b < 0 || buf.size() >= 32768) throw new IOException();
            buf.write(b);
            tail = (tail << 8) | b;
        }
        String[] lines = buf.toString("US-ASCII").split("\r\n", -1);
        Map<String, String> params = new HashMap<>();
        String[] first = lines[0].split(" ", -1);
        if (first.length != 3 || !"GET".equals(first[0]) || !first[1].startsWith(PATH + "?")
                || !"HTTP/1.1".equals(first[2])) return params;
        String authority = null;
        for (int i = 1; i < lines.length; i++) {
            if (!lines[i].regionMatches(true, 0, "Host:", 0, 5)) continue;
            if (authority != null) return params;
            authority = lines[i].substring(5).trim();
        }
        if (!host.equals(authority)) return params;
        for (String pair : first[1].substring(PATH.length() + 1).split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) { params.clear(); break; }
            String key = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
            String value = URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
            if (params.put(key, value) != null) { params.clear(); break; }
        }
        return params;
    }

    private static void reply(Socket socket, boolean valid, boolean denied) {
        String status = valid ? "200 OK" : "400 Bad Request";
        String message = !valid ? "无效请求，请切回 FreeReader。"
                : denied ? "未获授权，请切回 FreeReader 查看提示。"
                : "已收到登录回调。请立即切回 FreeReader，并保持在前台以完成登录。";
        byte[] text = message.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + status + "\r\nContent-Type: text/plain; charset=utf-8\r\n"
                + "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n"
                + "Connection: close\r\nContent-Length: " + text.length + "\r\n\r\n";
        try {
            socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(text);
        } catch (IOException ignored) { /* 浏览器关闭不影响已收到的有效回调 */ }
    }

    @Override public void close() {
        try { server.close(); } catch (IOException ignored) {}
        Socket s = current;
        if (s != null) try { s.close(); } catch (IOException ignored) {}
    }
}
