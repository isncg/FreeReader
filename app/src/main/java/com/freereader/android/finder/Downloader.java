package com.freereader.android.finder;

import com.freereader.android.core.finder.CandidateLinks;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;

/**
 * 书文件下载：写 .part 临时文件；有大小上限与取消/暂停回调（在下载线程上）。
 * 若 dest 已有数据（上次暂停留下），会带 Range 续传；服务器不支持 Range（返回 200）时从头覆盖。
 */
public final class Downloader {

    public static final class TooLargeException extends IOException {
        public TooLargeException(String m) {
            super(m);
        }
    }

    public static final class CancelledException extends IOException {
        public CancelledException() {
            super("已取消");
        }
    }

    public interface Listener {
        void onProgress(long bytes, long total);

        boolean cancelled();
    }

    private Downloader() {
    }

    private static int port(URI uri) {
        if (uri.getPort() >= 0) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    /** 只转交同源网盘的 Cookie。公开托管/镜像一律匿名，解析有歧义也不带凭证。 */
    static boolean canSendCookie(String source, String target) {
        if (source == null || target == null) return false;
        try {
            URI a = URI.create(source), b = URI.create(target);
            String h = a.getHost();
            if (h == null || !h.equalsIgnoreCase(b.getHost()) || a.getRawUserInfo() != null
                    || b.getRawUserInfo() != null || port(a) != port(b)) return false;
            String scheme = a.getScheme();
            if (!("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    || !scheme.equalsIgnoreCase(b.getScheme())) return false;
            if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
            return !CandidateLinks.isPublicHost("https://" + h);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static String cookieFor(String source, String target, String cookie) {
        return cookie != null && !cookie.isEmpty() && canSendCookie(source, target) ? cookie : "";
    }

    /** 每跳重建请求，Range 保留；Cookie 首次跨源后永久丢弃，即便又跳回原站。 */
    private static HttpURLConnection open(String url, String cookie, long offset, Listener listener) throws IOException {
        URL current = new URL(url);
        for (int hop = 0; hop <= 10; hop++) {
            if (listener != null && listener.cancelled()) throw new CancelledException();
            if (!"http".equalsIgnoreCase(current.getProtocol()) && !"https".equalsIgnoreCase(current.getProtocol())) {
                throw new IOException("仅支持 HTTP(S) 下载");
            }
            cookie = cookieFor(url, current.toExternalForm(), cookie);
            HttpURLConnection c = (HttpURLConnection) current.openConnection();
            boolean keep = false;
            try {
                c.setConnectTimeout(Http.CONNECT_MS);
                c.setReadTimeout(30000);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent", Http.UA);
                c.setRequestProperty("Accept", "*/*");
                c.setRequestProperty("Accept-Encoding", "identity");
                if (!cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
                if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
                int code = c.getResponseCode();
                if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308) {
                    keep = true;
                    return c;
                }
                String location = c.getHeaderField("Location");
                if (location == null || location.trim().isEmpty()) throw new IOException("重定向缺少地址");
                location = location.trim();
                // 某些 URL 实现会把仅含查询串的 Location 解析到父目录，丢失签名对应的文件路径。
                current = location.startsWith("?")
                        ? new URL(current.getProtocol(), current.getHost(), current.getPort(), current.getPath() + location)
                        : new URL(current, location);
            } finally {
                if (!keep) c.disconnect();
            }
        }
        throw new IOException("重定向次数过多");
    }

    public static long download(String url, File dest, long maxBytes, Listener l) throws IOException {
        return download(url, null, dest, maxBytes, l);
    }

    /** cookieHeader 非空时带上 Cookie（网盘页面登录后的下载）。 */
    public static long download(String url, String cookieHeader, File dest, long maxBytes, Listener l)
            throws IOException {
        HttpURLConnection c = null;
        try {
            long existing = dest != null && dest.exists() ? dest.length() : 0;
            boolean useRange = existing > 0;
            int code = 0;
            long total = -1;
            long start = 0;
            boolean append = false;
            // 最多试两次：带 Range 续传失败（416/Content-Range 不符）就删掉旧片段从头下
            for (int attempt = 0; attempt < 2; attempt++) {
                c = open(url, cookieHeader, useRange ? existing : 0, l);
                code = c.getResponseCode();
                if (code == 416 && useRange) {
                    // 旧片段无法续传（可能文件已变/已下完）：删除片段从头下
                    c.disconnect();
                    c = null;
                    if (dest.exists()) dest.delete();
                    existing = 0;
                    useRange = false;
                    continue;
                }
                if (code == 206 && useRange && existing > 0) {
                    String cr = c.getHeaderField("Content-Range");
                    long pStart = existing;
                    long pTotal = -1;
                    if (cr != null) {
                        // bytes start-end/total
                        String s = cr.trim();
                        if (s.toLowerCase(java.util.Locale.ROOT).startsWith("bytes ")) s = s.substring(6).trim();
                        int dash = s.indexOf('-');
                        int slash = s.indexOf('/');
                        try {
                            if (dash > 0) pStart = Long.parseLong(s.substring(0, dash).trim());
                            if (slash >= 0) {
                                String t = s.substring(slash + 1).trim();
                                if (!t.equals("*")) pTotal = Long.parseLong(t);
                            }
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    if (pStart != existing) {
                        // 服务器给的范围对不上：放弃续传，从头下
                        c.disconnect();
                        c = null;
                        if (dest.exists()) dest.delete();
                        existing = 0;
                        useRange = false;
                        continue;
                    }
                    start = existing;
                    append = true;
                    long cl = c.getContentLengthLong();
                    total = pTotal > 0 ? pTotal : (cl > 0 ? existing + cl : -1);
                    if (total > maxBytes) throw new TooLargeException("文件太大 " + total + " 字节");
                    break;
                }
                if (code == 200) {
                    // 服务器忽略 Range（或本来就没有片段）：覆盖重下
                    start = 0;
                    append = false;
                    total = c.getContentLengthLong();
                    if (total > maxBytes) throw new TooLargeException("文件太大 " + total + " 字节");
                    break;
                }
                throw new IOException("HTTP " + code);
            }
            if (c == null) throw new IOException("HTTP " + code);
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("建目录失败");
            long got = start;
            long lastReport = -1;
            if (l != null && got > 0) {
                lastReport = got;
                l.onProgress(got, total);
            }
            try (InputStream in = c.getInputStream(); FileOutputStream fo = new FileOutputStream(dest, append)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (l != null && l.cancelled()) throw new CancelledException();
                    got += n;
                    if (got > maxBytes) throw new TooLargeException("文件太大（>" + maxBytes + " 字节）");
                    fo.write(buf, 0, n);
                    if (l != null && (lastReport < 0 || got - lastReport >= (1 << 16) || (total > 0 && got == total))) {
                        lastReport = got;
                        l.onProgress(got, total);
                    }
                }
            }
            if (total > 0 && got != total) throw new IOException("下载不完整 " + got + "/" + total);
            return got;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
