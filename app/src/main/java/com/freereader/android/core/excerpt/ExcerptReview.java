package com.freereader.android.core.excerpt;

import com.freereader.android.core.util.JsonOut;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 摘抄文件的查看 / 回看（纯 Java，给 AI 的 read_excerpts 工具用）：没有用户界面，
 * AI 在续抄或编辑前先用它列出所有摘抄文件，或读取某份文件的条目编号与内容（review 文件内容）。
 */
public final class ExcerptReview {

    private ExcerptReview() {
    }

    /** 单个条目 JSON 体积预算（工具结果整体会被截到 6000 字，留余量）。 */
    static final int ENTRY_BUDGET = 4200;
    static final int MARKDOWN_BUDGET = 2400;

    /** 某个来源的全部条目，按时间正序（= 导出文件里的顺序，index 从 1 开始）；all 为空时只返回 target。 */
    public static List<Excerpt> entriesOf(List<Excerpt> all, Excerpt target) {
        List<Excerpt> out = new ArrayList<>();
        String key = ExcerptRules.sourceKey(target);
        if (all != null) {
            for (Excerpt e : all) {
                if (e != null && ExcerptRules.sourceKey(e).equals(key)) out.add(e);
            }
        }
        if (out.isEmpty()) out.add(target);
        Collections.sort(out, new Comparator<Excerpt>() {
            @Override
            public int compare(Excerpt a, Excerpt b) {
                int c = Long.compare(a.createdAt, b.createdAt);
                return c != 0 ? c : a.id.compareTo(b.id);
            }
        });
        return out;
    }

    /** 按书名/文件名/网址/页面标题找来源（先精确再包含）；找不到返回 null。 */
    public static Excerpt findSource(List<Excerpt> all, String selector) {
        String q = selector == null ? "" : selector.trim();
        if (q == null || q.isEmpty() || all == null) return null;
        String clean = ExcerptRules.cleanTitle(q);
        // 精确：文件名 / 书名 / 网址 / 页面标题
        for (Excerpt e : all) {
            if (e == null) continue;
            if (ExcerptRules.fileName(e).equals(q)) return e;
            if (ExcerptRules.fileName(e).equals(clean + "-摘抄.md")) return e;
            if (!ExcerptRules.cleanTitle(e.bookTitle).isEmpty() && ExcerptRules.cleanTitle(e.bookTitle).equals(clean)) return e;
            if (!e.url.isEmpty() && e.url.equals(q)) return e;
            if (!e.pageTitle.isEmpty() && e.pageTitle.equals(q)) return e;
        }
        // 包含匹配
        for (Excerpt e : all) {
            if (e == null) continue;
            if (!e.bookTitle.isEmpty() && e.bookTitle.contains(clean)) return e;
            if (ExcerptRules.fileName(e).contains(q)) return e;
            if (!e.url.isEmpty() && e.url.contains(q)) return e;
            if (!e.pageTitle.isEmpty() && e.pageTitle.contains(q)) return e;
        }
        return null;
    }

    /** 全部摘抄文件清单（每个来源一项）。 */
    public static String listJson(List<Excerpt> all) {
        Map<String, List<Excerpt>> groups = new LinkedHashMap<>();
        List<Excerpt> src = all == null ? new ArrayList<Excerpt>() : all;
        for (Excerpt e : src) {
            if (e == null) continue;
            String k = ExcerptRules.sourceKey(e);
            List<Excerpt> g = groups.get(k);
            if (g == null) {
                g = new ArrayList<>();
                groups.put(k, g);
            }
            g.add(e);
        }
        List<Object> files = new ArrayList<>();
        for (List<Excerpt> g : groups.values()) {
            List<Excerpt> asc = new ArrayList<>(g);
            Collections.sort(asc, new Comparator<Excerpt>() {
                @Override
                public int compare(Excerpt a, Excerpt b) {
                    int c = Long.compare(a.createdAt, b.createdAt);
                    return c != 0 ? c : a.id.compareTo(b.id);
                }
            });
            Excerpt first = asc.get(0);
            Excerpt last = asc.get(asc.size() - 1);
            int chars = 0;
            Set<String> urls = new LinkedHashSet<>();
            for (Excerpt e : asc) {
                chars += ExcerptRules.normalize(e.text).length();
                if (e.url != null && !e.url.trim().isEmpty()) urls.add(e.url.trim());
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("file", ExcerptMarkdown.exportFileName(first, all));
            m.put("book", ExcerptRules.cleanTitle(first.bookTitle));
            m.put("author", first.author == null ? "" : first.author);
            m.put("count", asc.size());
            m.put("chars", chars);
            m.put("urls", new ArrayList<Object>(urls));
            long updated = first.createdAt;
            for (Excerpt e : asc) if (e.updatedAt > updated) updated = e.updatedAt;
            m.put("updatedAt", ExcerptMarkdown.fmt(updated > 0 ? updated : last.createdAt));
            files.add(m);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ok", true);
        root.put("total", files.size());
        root.put("files", files);
        root.put("hint", files.isEmpty()
                ? "还没有摘抄文件。"
                : "要看某份文件的条目与内容请调用 read_excerpts(book=书名或文件名)。");
        return JsonOut.write(root);
    }

    /**
     * 查看摘抄文件：selector 为空 → 列文件清单；index <= 0 → 该文件全部条目（按体积预算截断，带 shown/count）；
     * index >= 1 → 只看第 index 条（完整正文）。
     */
    public static String readJson(List<Excerpt> all, String selector, int index) {
        String sel = selector == null ? "" : selector.trim();
        if (sel.isEmpty()) return listJson(all);
        Excerpt ref = findSource(all, sel);
        if (ref == null) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("ok", false);
            err.put("error", "没有找到匹配的摘抄文件：" + sel + "（可先调用 read_excerpts 不带参数列出全部文件）");
            return JsonOut.write(err);
        }
        List<Excerpt> asc = entriesOf(all, ref);
        String file = ExcerptMarkdown.exportFileName(ref, all);
        if (index >= 1) {
            Map<String, Object> root = new LinkedHashMap<>();
            if (index > asc.size()) {
                root.put("ok", false);
                root.put("error", "第 " + index + " 条不存在（" + file + " 共 " + asc.size() + " 条）");
                return JsonOut.write(root);
            }
            root.put("ok", true);
            root.put("file", file);
            root.put("book", ExcerptRules.cleanTitle(ref.bookTitle));
            root.put("author", ref.author == null ? "" : ref.author);
            root.put("count", asc.size());
            root.put("index", index);
            root.put("entry", entryMap(asc.get(index - 1), index));
            return JsonOut.write(root);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ok", true);
        root.put("file", file);
        root.put("book", ExcerptRules.cleanTitle(ref.bookTitle));
        root.put("author", ref.author == null ? "" : ref.author);
        root.put("count", asc.size());
        List<Object> entries = new ArrayList<>();
        for (int i = 0; i < asc.size(); i++) {
            entries.add(entryMap(asc.get(i), i + 1));
            if (JsonOut.write(entries).length() > ENTRY_BUDGET) {
                entries.remove(entries.size() - 1);
                break;
            }
        }
        root.put("shown", entries.size());
        root.put("entries", entries);
        if (entries.size() < asc.size()) {
            root.put("note", "条目较多只列出前 " + entries.size() + " 条；可用 read_excerpts(book, index) 单独读后面的条目。");
        }
        String md = ExcerptMarkdown.render(ref, all, ExcerptMarkdown.fmt(System.currentTimeMillis()));
        if (md.length() > MARKDOWN_BUDGET) {
            md = md.substring(0, MARKDOWN_BUDGET) + "\n…（文件内容较长已截断；完整内容见 entries 或下载目录里的文件）";
        }
        root.put("markdown", md);
        return JsonOut.write(root);
    }

    private static Map<String, Object> entryMap(Excerpt e, int index) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("index", index);
        m.put("chars", ExcerptRules.normalize(e.text).length());
        m.put("time", ExcerptMarkdown.fmt(e.createdAt));
        m.put("pageTitle", e.pageTitle == null ? "" : e.pageTitle);
        m.put("url", e.url == null ? "" : e.url);
        m.put("text", ExcerptRules.normalize(e.text));
        if (e.note != null && !e.note.trim().isEmpty()) m.put("note", ExcerptRules.normalize(e.note));
        return m;
    }
}
