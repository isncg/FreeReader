package com.freereader.android.core.finder;

import com.freereader.android.core.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 书源配置（sources.json 的一项）。kind: direct | pan | catalog。 */
public final class SourceDef {

    public static final String KIND_DIRECT = "direct";
    public static final String KIND_PAN = "pan";
    public static final String KIND_CATALOG = "catalog";

    public String id = "";
    public String name = "";
    public String kind = KIND_DIRECT;
    public boolean enabled = true;

    /** 搜索 URL 模板，{q} 换成 URL 编码后的关键词（仅 type=json 时使用）。 */
    public String searchUrl = "";
    public String searchType = "json";
    public String itemPath = "";
    public String titlePath = "";
    public String authorPath = "";
    public String formatsPath = "";
    public String idPath = "";
    public String langPath = "";

    /** formats 的 mime 里必须包含的子串（空 = 不限）。 */
    public String pick = "";
    /** 详情页 URL 模板，{id} 换成条目 id。 */
    public String pageTemplate = "";

    // 网盘（pan）用；F0 只解析不执行
    public final List<String> loginDomains = new ArrayList<>();
    public final List<String> downloadHosts = new ArrayList<>();
    public String ready = "";

    public static List<SourceDef> parse(String json) {
        List<SourceDef> out = new ArrayList<>();
        Object root;
        try {
            root = Json.parse(json);
        } catch (RuntimeException e) {
            return out;
        }
        if (!(root instanceof List)) return out;
        for (Object o : (List<?>) root) {
            if (!(o instanceof java.util.Map)) continue;
            SourceDef d = new SourceDef();
            d.id = Json.firstString(o, "id");
            d.name = Json.firstString(o, "name");
            String k = Json.firstString(o, "kind");
            d.kind = k.isEmpty() ? KIND_DIRECT : k.toLowerCase(Locale.ROOT);
            Object en = ((java.util.Map<?, ?>) o).get("enabled");
            d.enabled = !(en instanceof Boolean) || (Boolean) en;
            d.searchType = or(Json.firstString(o, "search.type"), "json");
            d.searchUrl = Json.firstString(o, "search.url");
            d.itemPath = Json.firstString(o, "search.map.item");
            d.titlePath = Json.firstString(o, "search.map.title");
            d.authorPath = Json.firstString(o, "search.map.author");
            d.formatsPath = Json.firstString(o, "search.map.formats");
            d.idPath = Json.firstString(o, "search.map.id");
            d.langPath = Json.firstString(o, "search.map.lang");
            d.pick = Json.firstString(o, "pick");
            d.pageTemplate = Json.firstString(o, "page");
            d.ready = Json.firstString(o, "ready");
            for (Object v : Json.select(o, "loginDomains[]")) {
                String s = Json.text(v);
                if (!s.isEmpty()) d.loginDomains.add(s);
            }
            for (Object v : Json.select(o, "downloadHosts[]")) {
                String s = Json.text(v);
                if (!s.isEmpty()) d.downloadHosts.add(s);
            }
            if (!d.id.isEmpty()) out.add(d);
        }
        return out;
    }

    private static String or(String v, String def) {
        return v == null || v.isEmpty() ? def : v;
    }

    /** 内置默认书源（assets/finder/sources.json 缺失时的兜底）。 */
    public static final String FALLBACK_JSON = "[{\"id\":\"gutenberg\",\"name\":\"Project Gutenberg\","
            + "\"kind\":\"direct\",\"enabled\":true,"
            + "\"search\":{\"type\":\"json\",\"url\":\"https://gutendex.com/books/?search={q}\","
            + "\"map\":{\"item\":\"results[]\",\"title\":\"title\",\"author\":\"authors[].name\","
            + "\"formats\":\"formats\",\"id\":\"id\",\"lang\":\"languages[]\"}},"
            + "\"pick\":\"text/plain\",\"page\":\"https://www.gutenberg.org/ebooks/{id}\"}]";
}
