package com.freereader.android.core.finder;

import com.freereader.android.core.util.Json;

/**
 * 判断「打开页面」的结果是不是真的打开了（纯 Java，JVM 可断言）。
 * browser.open() 返回快照 JSON：出错时带 error 字段；页面空白（网络不稳/脚本没跑）时 title 和 text 都为空。
 * 以前不管结果如何都提示「页面已就绪」，用户看到空白页还以为是 App 卡了。
 */
public final class PageCheck {

    private PageCheck() {
    }

    /** 返回空串表示页面正常；否则返回给用户看的原因（例如「页面加载失败：net::ERR_CONNECTION_TIMED_OUT」）。 */
    public static String openProblem(String snapshotJson) {
        if (snapshotJson == null || snapshotJson.trim().isEmpty()) return "没有取到页面内容";
        try {
            Object o = Json.parse(snapshotJson);
            if (!(o instanceof java.util.Map)) return "页面返回格式异常";
            String err = Json.firstString(o, "error");
            if (err != null && !err.trim().isEmpty()) return err.trim();
            String title = Json.firstString(o, "title");
            String text = Json.firstString(o, "text");
            boolean noTitle = title == null || title.trim().isEmpty();
            boolean noText = text == null || text.trim().isEmpty();
            if (noTitle && noText) return "页面是空白的（可能网络不稳，内容没加载出来）";
            return "";
        } catch (RuntimeException e) {
            return "页面返回无法解析";
        }
    }
}
