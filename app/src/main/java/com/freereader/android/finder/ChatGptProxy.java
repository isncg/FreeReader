package com.freereader.android.finder;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

/** 仅用于订阅 HTTPS，不改进程的 ProxySelector，也不处理回环回调。 */
final class ChatGptProxy {
    private ChatGptProxy() {}

    // 缓存查询方法而非代理地址，网络切换后下一个请求重新取值。
    static volatile Function<String, Proxy> lookup = host -> null;

    static HttpsURLConnection open(URL url) throws IOException {
        Proxy route = lookup.apply(url.getHost());
        // PAC 交给系统按完整 URL 选择路由。指定了固定代理则不在失败后尝试直连。
        return (HttpsURLConnection) (route == null ? url.openConnection() : url.openConnection(route));
    }

    static Proxy fixed(String target, String host, int port, String[] exclusions) {
        if (host == null || host.trim().isEmpty() || port < 1 || port > 65535) return null;
        String domain = target.toLowerCase(Locale.ROOT);
        if (exclusions != null) for (String entry : exclusions) {
            if (entry == null || entry.trim().isEmpty()) continue;
            String rule = entry.trim().toLowerCase(Locale.ROOT);
            if (domain.matches(Pattern.quote(rule).replace("*", "\\E.*\\Q"))) return Proxy.NO_PROXY;
        }
        return new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host.trim(), port));
    }
}
