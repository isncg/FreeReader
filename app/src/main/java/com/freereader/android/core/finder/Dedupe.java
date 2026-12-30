package com.freereader.android.core.finder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 多源候选合并去重：键 = 折叠书名 + 折叠作者 + 格式；保留分高者并合并来源列表。 */
public final class Dedupe {

    private Dedupe() {
    }

    public static List<Candidate> merge(List<Candidate> in) {
        Map<String, Candidate> byKey = new LinkedHashMap<>();
        for (Candidate c : in) {
            if (c == null) continue;
            String key = TitleCleaner.fold(c.title) + "|" + firstAuthor(c.author) + "|" + c.format;
            Candidate cur = byKey.get(key);
            if (cur == null) {
                if (!c.sources.contains(c.sourceName)) c.sources.add(c.sourceName);
                byKey.put(key, c);
            } else {
                for (String s : c.sources) if (!cur.sources.contains(s)) cur.sources.add(s);
                if (!c.sourceName.isEmpty() && !cur.sources.contains(c.sourceName)) cur.sources.add(c.sourceName);
                if (c.score > cur.score) {
                    // 保留高分那份的 url/title，但来源列表要并起来
                    List<String> merged = new ArrayList<>(cur.sources);
                    for (String s : c.sources) if (!merged.contains(s)) merged.add(s);
                    c.sources.clear();
                    c.sources.addAll(merged);
                    byKey.put(key, c);
                }
            }
        }
        return new ArrayList<>(byKey.values());
    }

    private static String firstAuthor(String author) {
        return TitleCleaner.fold(author); // 同一作者的写法在同一书源内一致（Gutenberg: "Austen, Jane"）
    }
}
