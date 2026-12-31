package com.freereader.android.core.ai;

/** 每次任务的接入方式快照。订阅凭证始终留在独立适配器里。 */
public final class AiConfig {

    public String baseUrl = "https://api.deepseek.com";
    public String apiKey = "";
    public String model = "deepseek-flash";
    public AiClient.Subscription subscription;
    /** 默认单次找书最多工具步数：1 步 = 一次模型请求 + 一个工具调用（open/click/snapshot…）。
     *  一次搜索往往要 open 搜索页 + click 结果 + 翻页/回退，12 步几次搜索就用光 → 提到 40。 */
    public static final int DEFAULT_MAX_STEPS = 40;
    /** 摘抄/整书抄录任务的单轮步数上限：一页正文要 page_read → excerpt_page → 翻页，普通 40 步只够 5–8 页；放宽到 120（自动生效，无需用户改配置）。 */
    public static final int DEFAULT_MAX_STEPS_EXCERPT = 120;
    /** 单次找书最多工具步数。 */
    public int maxSteps = DEFAULT_MAX_STEPS;

    public boolean ready() {
        if (subscription != null) return subscription.ready();
        return apiKey != null && !apiKey.trim().isEmpty() && baseUrl != null && !baseUrl.trim().isEmpty();
    }

    /** 规范化出 chat/completions 地址：允许用户填 "https://host"、"https://host/v1" 或完整地址。 */
    public String endpoint() {
        String b = baseUrl == null ? "" : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (b.endsWith("/chat/completions")) return b;
        return b + "/chat/completions";
    }
}
