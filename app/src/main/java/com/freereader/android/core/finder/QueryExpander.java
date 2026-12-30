package com.freereader.android.core.finder;

import java.util.ArrayList;
import java.util.List;

/** BookQuery → 搜索关键词（≤3 组，按特异性排序）。F1 可换成 AI 版，接口不变。 */
public final class QueryExpander {

    public static final int MAX_KEYWORDS = 3;

    private QueryExpander() {
    }

    public static List<String> keywords(BookQuery q) {
        List<String> out = new ArrayList<>();
        if (q == null) return out;
        String title = q.title == null ? "" : q.title.trim();
        String author = q.author == null ? "" : q.author.trim();
        if (!q.isbn.isEmpty()) add(out, q.isbn);
        if (!title.isEmpty() && !author.isEmpty()) add(out, title + " " + author);
        if (!title.isEmpty()) add(out, title);
        if (title.isEmpty() && !q.text.isEmpty()) add(out, q.text);
        if (out.isEmpty() && !q.text.isEmpty()) add(out, q.text);
        return out;
    }

    private static void add(List<String> out, String k) {
        k = k.trim();
        if (k.isEmpty() || out.size() >= MAX_KEYWORDS) return;
        if (k.length() > 80) k = k.substring(0, 80).trim();
        for (String e : out) if (e.equalsIgnoreCase(k)) return;
        out.add(k);
    }
}
