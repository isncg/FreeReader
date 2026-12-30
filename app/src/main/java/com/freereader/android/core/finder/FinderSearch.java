package com.freereader.android.core.finder;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 找书搜索编排（纯 Java）：展开关键词 → 逐源取响应（由 Fetcher 提供，Android 层用 HTTP，JVM 测试用快照）
 * → 解析候选 → 打分 → 阈值过滤 → 去重排序。
 */
public final class FinderSearch {

    public interface Fetcher {
        String get(String url) throws Exception;
    }

    public static final class Result {
        public final List<Candidate> candidates = new ArrayList<>();
        public final List<String> errors = new ArrayList<>();
        public int fetchedSources;
    }

    private FinderSearch() {
    }

    public static Result search(BookQuery q, List<SourceDef> sources, String[] allowedExts, Fetcher fetcher) {
        Result res = new Result();
        List<String> keywords = QueryExpander.keywords(q);
        if (keywords.isEmpty() || sources == null) return res;
        List<Candidate> all = new ArrayList<>();
        for (SourceDef def : sources) {
            if (def == null || !def.enabled) continue;
            if (!SourceDef.KIND_DIRECT.equals(def.kind) && !SourceDef.KIND_CATALOG.equals(def.kind)) continue;
            if (!"json".equalsIgnoreCase(def.searchType) || def.searchUrl.isEmpty()) continue;
            List<Candidate> got = new ArrayList<>();
            String err = null;
            for (String kw : keywords) {
                String url = def.searchUrl.replace("{q}", enc(kw));
                try {
                    String body = fetcher.get(url);
                    if (body == null) continue;
                    got = JsonSearchSource.parse(def, body, allowedExts);
                    res.fetchedSources++;
                    if (!got.isEmpty()) break;
                } catch (Exception e) {
                    err = def.id + ": " + e.getClass().getSimpleName() + " " + e.getMessage();
                }
            }
            if (err != null && got.isEmpty()) res.errors.add(err);
            all.addAll(got);
        }
        for (Candidate c : all) {
            c.score = Scorer.score(c, q, allowedExts);
        }
        List<Candidate> passed = new ArrayList<>();
        for (Candidate c : all) if (c.score >= Scorer.MIN_SCORE) passed.add(c);
        List<Candidate> merged = Dedupe.merge(passed);
        merged.sort(new Comparator<Candidate>() {
            @Override
            public int compare(Candidate a, Candidate b) {
                if (a.score != b.score) return b.score - a.score;
                int t = a.title.compareToIgnoreCase(b.title);
                if (t != 0) return t;
                return a.format.compareTo(b.format);
            }
        });
        res.candidates.addAll(merged);
        return res;
    }

    public static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }
}
