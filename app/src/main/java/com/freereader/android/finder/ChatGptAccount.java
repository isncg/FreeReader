package com.freereader.android.finder;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.ProxyInfo;
import android.net.Uri;

import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.finder.ChatGptOAuth.Grant;
import com.freereader.android.store.Prefs;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 设置与找书共享账号；界面只接触授权地址、状态和模型名，不接触令牌。 */
public final class ChatGptAccount {
    public static final String USAGE_URL = "https://chatgpt.com/settings/usage";
    private static ChatGptAccount instance;
    private final ChatGptVault vault;
    private final ChatGptSession session;

    private ChatGptAccount(Context ctx) {
        Context app = ctx.getApplicationContext();
        ConnectivityManager network = app.getSystemService(ConnectivityManager.class);
        ChatGptProxy.lookup = target -> {
            if (network == null) return null;
            ProxyInfo info;
            try {
                info = network.getDefaultProxy();
            } catch (SecurityException denied) {
                return null; // 系统不允许查询时沿用平台的 URL 代理选择器
            }
            if (info == null) return null;
            Uri pac = info.getPacFileUrl();
            if (pac != null && !Uri.EMPTY.equals(pac)) return null;
            return ChatGptProxy.fixed(target, info.getHost(), info.getPort(), info.getExclusionList());
        };
        vault = new ChatGptVault(app);
        session = new ChatGptSession(vault, new ChatGptApi());
    }

    public static synchronized ChatGptAccount get(Context ctx) {
        if (instance == null) instance = new ChatGptAccount(ctx);
        return instance;
    }

    public static AiConfig config(Context ctx, Prefs prefs) {
        AiConfig cfg = new AiConfig();
        boolean subscription = prefs.useChatGpt();
        cfg.reasoningEffort = prefs.aiReasoningEffort(subscription);
        if (subscription) {
            cfg.baseUrl = "";
            cfg.subscription = get(ctx).session.bind();
            cfg.model = prefs.chatGptModel();
        } else {
            cfg.baseUrl = prefs.aiEndpoint();
            cfg.apiKey = prefs.aiKey();
            cfg.model = prefs.aiModel();
        }
        return cfg;
    }

    public static final class Status {
        public final boolean signedIn, enabled;
        public final String label;
        public final String registrationId;
        public final List<Registration> saved = new ArrayList<>();

        private Status(boolean signedIn, boolean enabled, String label, String registrationId) {
            this.signedIn = signedIn;
            this.enabled = enabled;
            this.label = label;
            this.registrationId = registrationId;
        }
    }

    public static final class Registration {
        private final Grant identity;
        public final String label;

        private Registration(Grant identity) {
            this.identity = identity;
            label = (identity.email.isEmpty() ? "ChatGPT" : identity.email) + " · "
                    + ChatGptVault.registrationId(identity).substring(0, 8);
        }
    }

    public String forget() {
        try {
            synchronized (session) { vault.forget(); }
            return "已清除记住的账号";
        } catch (Exception e) {
            return "未能清除本机账号记录";
        }
    }

    /** 在设置页的 worker 调用，读取加密记录，不联网。 */
    public Status status() {
        try {
            Grant g = session.profile();
            if (g == null) {
                Status status = new Status(false, false, "尚未登录 ChatGPT", "");
                for (Grant entry : vault.remembered()) {
                    status.saved.add(new Registration(entry));
                }
                return status;
            }
            boolean enabled = session.bind().ready();
            String identity = new Registration(g).label;
            return new Status(true, enabled, "账号：" + identity + "\n" + (enabled ? "已授权使用订阅额度"
                    : g.accessToken.isEmpty() ? "授权已过期，请重新登录" : "未授权使用订阅额度，请重新授权或检查套餐"),
                    ChatGptVault.registrationId(g));
        } catch (Exception e) {
            return new Status(true, false, "无法读取登录信息，请先退出登录再重新授权", "");
        }
    }

    public Map<String, String> models() throws Exception {
        return session.listModels();
    }

    public String logout() {
        try {
            return session.disconnect() ? "已退出登录并撤销授权" : "已清除本机授权。未确认远端撤销，请到 ChatGPT 的应用设置检查连接";
        } catch (Exception e) {
            return "未能确认退出，请重新检查本机状态和 ChatGPT 的应用设置";
        }
    }

    public static String describe(Exception e) {
        if (e instanceof ChatGptApi.Failure || e instanceof ChatGptOAuth.Failure) return e.getMessage();
        if (e instanceof java.net.SocketTimeoutException) return "连接超时，请重试";
        if (e instanceof java.io.IOException) return "连接失败，请检查手机能否访问 OpenAI";
        return "未能完成授权，请重试或清除本机登录后再试";
    }

    public final class Authorization {
        private volatile boolean cancelled;
        private volatile ChatGptOAuth.Login current;

        public void setForeground(boolean active) {
            ChatGptOAuth.Login login = current;
            if (login != null) login.setForeground(active);
        }

        public void cancel() {
            cancelled = true;
            ChatGptOAuth.Login login = current;
            if (login != null) login.close();
        }

        public String run(Registration saved, Consumer<String> openBrowser) {
            try {
                Grant previous = session.profile();
                if (cancelled) return "已取消登录";
                Grant registration = saved == null ? previous : saved.identity;
                try (ChatGptOAuth.Login flow = new ChatGptOAuth.Login(vault.hostId(), registration)) {
                    current = flow;
                    if (cancelled) return "已取消登录";
                    openBrowser.accept(flow.url());
                    Grant next = flow.await();
                    if (cancelled || Thread.currentThread().isInterrupted()) return "已取消登录";
                    synchronized (session) {
                        if (cancelled || session.profile() != previous) return "账号状态已变化，请重新登录";
                        vault.remember(next);
                        session.connect(next);
                    }
                    return next.enabled() ? "登录成功，可选择模型或测试连接" : "已登录，但没有获得使用订阅额度的权限";
                }
            } catch (Exception e) {
                return cancelled ? "已取消登录" : describe(e);
            } finally {
                current = null;
            }
        }
    }
}
