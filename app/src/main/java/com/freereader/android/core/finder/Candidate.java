package com.freereader.android.core.finder;

import java.util.ArrayList;
import java.util.List;

/** 一个可下载的候选（书 + 格式 + 来源）。纯数据。 */
public final class Candidate {

    public String sourceId = "";
    public String sourceName = "";
    public String sourceKind = SourceDef.KIND_DIRECT;
    public String itemId = "";
    public String titleRaw = "";
    public String title = "";
    public String author = "";
    public String format = ""; // 小写扩展名，如 txt
    public long sizeBytes = -1;
    public String downloadUrl = "";
    public String pageUrl = "";
    public String lang = "";
    public boolean needsLogin;
    public int score;
    /** 去重后合并进同一候选的来源名。 */
    public final List<String> sources = new ArrayList<>();

    public String label() {
        String s = (author == null || author.isEmpty() ? "未知作者" : author)
                + " · " + (format.isEmpty() ? "?" : format.toUpperCase(java.util.Locale.ROOT))
                + " · " + (sourceName.isEmpty() ? "?" : sourceName)
                + " · " + score + " 分";
        if (needsLogin) s += " · 需登录";
        return s;
    }
}
