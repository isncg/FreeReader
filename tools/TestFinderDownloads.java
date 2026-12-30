package com.freereader.android.finder;

import com.freereader.android.core.finder.CandidateLinks;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** 独立 JVM 测试（JDK 17，-sourcepath app/src/main/java）；只访问回环。参数为测试临时目录。 */
public final class TestFinderDownloads {
    private static final String COOKIE = "test=private";
    private static final List<String> seen = new CopyOnWriteArrayList<>();

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void retry() {
        String drive = "https://drive.example/download?token=a";
        String github = "https://github.com/a/b/raw/main/book.txt";
        String cdn = CandidateLinks.rawDownloadUrl(github);
        check(cdn != null, "GitHub 转镜像");
        check(Downloader.canSendCookie(drive, "https://DRIVE.example:443/other"), "同源默认端口");
        check(!Downloader.canSendCookie(github, cdn), "GitHub 转镜像不带原 Cookie");
        for (String other : List.of("http://drive.example/file", "https://drive.example:444/file",
                "https://other.drive.example/file", "https://drive.example@evil.example/file", "not a url")) {
            check(!Downloader.canSendCookie(drive, other), "跨源或无效 URL");
        }
        check(COOKIE.equals(new DownloadJobs.Retry(drive, COOKIE, "", "").cookie), "保留网盘 Cookie");
        for (String mirror : CandidateLinks.downloadCandidates(cdn)) {
            check("".equals(new DownloadJobs.Retry(mirror, COOKIE, "", "").cookie), "镜像重试不保留 Cookie");
        }
    }

    private static String address(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void handle(HttpExchange x, HttpServer a, HttpServer b) throws IOException {
        try (x) {
            String path = x.getRequestURI().getPath();
            String range = x.getRequestHeaders().getFirst("Range");
            seen.add(path + ":" + x.getRequestHeaders().getFirst("Cookie") + ":" + range);
            String location = switch (path) {
                case "/same" -> "book";
                case "/cross" -> address(b) + "/cdn";
                case "/cdn" -> address(a) + "/book";
                case "/permanent" -> "/book";
                case "/query" -> x.getRequestURI().getRawQuery() == null ? "?token=test" : null;
                case "/moved" -> "//" + a.getAddress().getHostString() + ":" + a.getAddress().getPort() + "/book";
                case "/loop" -> "/loop";
                case "/bad" -> "file:///book";
                default -> null;
            };
            if (location != null) {
                x.getResponseHeaders().set("Location", location);
                int status = switch (path) {
                    case "/permanent" -> 308;
                    case "/cdn" -> 307;
                    case "/query" -> 303;
                    case "/moved" -> 301;
                    default -> 302;
                };
                x.sendResponseHeaders(status, -1);
            } else if ("bytes=1-".equals(range)) {
                x.getResponseHeaders().set("Content-Range", "bytes 1-2/3");
                x.sendResponseHeaders(206, 2);
                x.getResponseBody().write(new byte[]{2, 3});
            } else if (range != null) {
                x.sendResponseHeaders(416, -1);
            } else {
                x.sendResponseHeaders(200, 3);
                x.getResponseBody().write(new byte[]{1, 2, 3});
            }
        }
    }

    private static void redirects(Path dir) throws IOException {
        HttpServer a = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpServer b = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Path file = Files.createTempFile(dir, "download", ".part");
        try {
            for (HttpServer s : List.of(a, b)) {
                s.createContext("/", x -> handle(x, a, b));
                s.start();
            }
            for (String path : List.of("same", "cross", "permanent", "moved", "query")) {
                seen.clear();
                Files.write(file, new byte[]{1});
                Downloader.download(address(a) + "/" + path, COOKIE, file.toFile(), 3, null);
                check(java.util.Arrays.equals(new byte[]{1, 2, 3}, Files.readAllBytes(file)), "续传内容");
                String end = path.equals("query") ? "/query" : "/book";
                List<String> want = path.equals("cross")
                        ? List.of("/cross:" + COOKIE + ":bytes=1-", "/cdn:null:bytes=1-", "/book:null:bytes=1-")
                        : List.of("/" + path + ":" + COOKIE + ":bytes=1-", end + ":" + COOKIE + ":bytes=1-");
                check(seen.equals(want), path + " redirect " + seen);
            }
            seen.clear();
            Downloader.download(address(a) + "/same", file.toFile(), 3, null);
            check(seen.equals(List.of("/same:null:bytes=3-", "/book:null:bytes=3-", "/same:null:null", "/book:null:null")),
                    "416 后重新下载 " + seen);
            for (String path : List.of("bad", "loop")) {
                try {
                    Downloader.download(address(a) + "/" + path, file.toFile(), 3, null);
                    throw new AssertionError(path);
                } catch (IOException expected) { /* 非 HTTP / 重定向过多 */ }
            }
        } finally {
            a.stop(0);
            b.stop(0);
            Files.deleteIfExists(file);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || "direct".equals(args[1])) {
            check(new DownloadJobs.Retry("https://drive.example/file.txt", null, "", "").cookie.isEmpty(), "直链重试");
        }
        if (args.length < 2 || "retry".equals(args[1])) retry();
        if (args.length < 2 || "redirects".equals(args[1])) redirects(Path.of(args[0]));
        System.out.println("Finder downloads OK");
    }
}