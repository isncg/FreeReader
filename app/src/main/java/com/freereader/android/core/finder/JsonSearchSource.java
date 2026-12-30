package com.freereader.android.core.finder;

import com.freereader.android.core.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 通用 JSON 书源响应解析：按 SourceDef 的 map 路径从条目里取字段 → Candidate 列表。 */
public final class JsonSearchSource {

    private JsonSearchSource() {
    }

    public static List<Candidate> parse(SourceDef def, String body, String[] allowedExts) {
        List<Candidate> out = new ArrayList<>();
        Object root;
        try {
            root = Json.parse(body);
        } catch (RuntimeException e) {
            return out;
        }
        List<Object> items = Json.select(root, def.itemPath);
        for (Object item : items) {
            if (!(item instanceof Map)) continue;
            String titleRaw = Json.firstString(item, def.titlePath);
            if (titleRaw.isEmpty()) continue;
            String id = Json.firstString(item, def.idPath);
            String author = joinAuthors(Json.select(item, def.authorPath));
            String lang = Json.firstString(item, def.langPath);

            Object fmObj = first(Json.select(item, def.formatsPath));
            if (!(fmObj instanceof Map)) continue;
            // 每个允许的格式出一条候选；同一格式多个 mime（utf-8 / us-ascii）优先 utf-8
            Map<String, String> urlByExt = new LinkedHashMap<>();
            Map<String, Boolean> utf8ByExt = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) fmObj).entrySet()) {
                String m = String.valueOf(e.getKey()).toLowerCase(Locale.ROOT);
                String u = Json.text(e.getValue());
                String ext = extFor(m, u);
                if (ext.isEmpty() || !contains(allowedExts, ext)) continue;
                if (!def.pick.isEmpty() && !m.contains(def.pick.toLowerCase(Locale.ROOT))) continue;
                if (!u.startsWith("http://") && !u.startsWith("https://")) continue;
                boolean utf8 = m.contains("utf-8");
                Boolean cur = utf8ByExt.get(ext);
                if (cur == null || (utf8 && !cur)) {
                    urlByExt.put(ext, u);
                    utf8ByExt.put(ext, utf8);
                }
            }
            for (Map.Entry<String, String> e : urlByExt.entrySet()) {
                Candidate c = new Candidate();
                c.sourceId = def.id;
                c.sourceName = def.name;
                c.sourceKind = def.kind;
                c.itemId = id;
                c.titleRaw = titleRaw;
                c.title = TitleCleaner.clean(titleRaw);
                c.author = author;
                c.format = e.getKey();
                c.downloadUrl = e.getValue();
                c.lang = lang;
                c.pageUrl = def.pageTemplate.replace("{id}", id);
                out.add(c);
            }
        }
        return out;
    }

    private static Object first(List<Object> v) {
        return v.isEmpty() ? null : v.get(0);
    }

    private static String joinAuthors(List<Object> names) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Object o : names) {
            String s = Json.text(o);
            if (s.isEmpty()) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(s);
            if (++n >= 2) break;
        }
        return sb.toString();
    }

    public static boolean contains(String[] arr, String v) {
        if (arr == null) return false;
        for (String a : arr) if (a != null && a.equalsIgnoreCase(v)) return true;
        return false;
    }

    /** mime 或 URL 后缀 → 小写扩展名；未知返回 ""。 */
    public static String extFor(String mime, String url) {
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        String u = url == null ? "" : url.toLowerCase(Locale.ROOT);
        if (m.startsWith("text/plain")) return "txt";
        if (m.startsWith("application/epub+zip")) return "epub";
        if (m.startsWith("application/pdf")) return "pdf";
        if (m.startsWith("application/x-mobipocket")) return "mobi";
        if (m.startsWith("text/html") || m.startsWith("application/xhtml")) return "html";
        if (m.startsWith("text/rtf") || m.equals("application/rtf")) return "rtf";
        if (m.startsWith("text/")) return ""; // 未知 text 子类型不当 txt
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        if (u.endsWith(".txt.utf-8") || u.endsWith(".txt")) return "txt";
        if (u.endsWith(".epub")) return "epub";
        if (u.endsWith(".pdf")) return "pdf";
        if (u.endsWith(".mobi") || u.endsWith(".kf8")) return "mobi";
        if (u.endsWith(".html") || u.endsWith(".html.images")) return "html";
        return "";
    }
}
