package com.freereader.android.core.excerpt;

/**
 * 一条在线摘抄（纯数据）：正文 + 出处（书名 / 作者 / 页面标题 / 网址 / 网站）+ 备注 + 时间。
 * 阅读主链路不联网；摘抄来自「找书」页内置浏览器里用户自己选中的公开网页文字。
 */
public final class Excerpt {
    public String id = "";
    public String text = "";        // 摘抄正文（已规范化，长度 ≤ ExcerptRules.MAX_CHARS）
    public String note = "";        // 备注 / 感想（可选）
    public String bookTitle = "";   // 书名（用户填或会话标题）
    public String author = "";      // 作者（可选）
    public String pageTitle = "";   // 网页标题（document.title）
    public String url = "";         // 页面网址
    public String site = "";         // 网站（网址 host）
    public String session = "";      // 摘抄任务/会话标签（不同会话的文件互相区分；老数据为空）
    public long createdAt;
    public long updatedAt;
}
