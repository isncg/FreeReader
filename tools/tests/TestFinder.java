package com.freereader.android.core.tests;

import com.freereader.android.core.finder.BookQuery;
import com.freereader.android.core.finder.Candidate;
import com.freereader.android.core.finder.Dedupe;
import com.freereader.android.core.finder.FinderSearch;
import com.freereader.android.core.finder.JsonSearchSource;
import com.freereader.android.core.finder.QueryExpander;
import com.freereader.android.core.finder.Scorer;
import com.freereader.android.core.finder.SourceDef;
import com.freereader.android.core.finder.TaskState;
import com.freereader.android.core.finder.TitleCleaner;
import com.freereader.android.core.util.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

/** 找书 core 断言：JSON/清洗/查询/打分/去重/状态机/书源配置/真实快照端到端。 */
public final class TestFinder {

    private static final String[] TXT_ONLY = {"txt"};
    private static final String[] TXT_EPUB = {"txt", "epub"};

    private TestFinder() {
    }

    public static void run() {
        json();
        cleaner();
        query();
        expander();
        scorer();
        dedupe();
        taskState();
        sources();
        snapshot();
    }

    private static void json() {
        Object o = Json.parse("{\"a\":1,\"b\":[true,null,\"x\\u4e2d\\n\"],\"c\":{\"d\":-2.5},\"e\":1342}");
        check(o instanceof Map, "json object");
        eq(Json.firstString(o, "a"), "1", "json number to text");
        eq(Json.firstString(o, "b[]"), "true", "json array select");
        eq(Json.firstString(o, "c.d"), "-2.5", "json nested");
        eq(Json.firstString(o, "e"), "1342", "json id without .0");
        check(Json.select(o, "missing[]").isEmpty(), "json missing path empty");
        eq(Json.firstString(Json.parse("[{\"x\":\"1\"},{\"x\":\"2\"}]"), "[].x"), "1", "json root array");
        String body = "{\"results\":[{\"title\":\"A\",\"authors\":[{\"name\":\"P\"},{\"name\":\"Q\"}]},{\"title\":\"B\"}]}";
        eq(Json.firstString(body == null ? null : Json.parse(body), "results[].title"), "A", "json results[].title");
        eq(Json.select(Json.parse(body), "results[].authors[].name").size(), 2, "json nested array lift");
        boolean threw = false;
        try { Json.parse("{bad"); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "json malformed throws");
        check(Json.parse("") == null, "json empty -> null");
    }

    private static void cleaner() {
        String[] cases = {
                "《三体》全3册 PDF高清 百度网盘",
                "活着_余华_精校版.txt",
                "【完结】诡秘之主（精校版）.txt",
                "Harry Potter (Illustrated) [PDF]",
                "Pride and Prejudice",
                "红楼梦 曹雪芹 全本",
                "《百年孤独》[EPUB] 完整版",
                "The Great Gatsby (Unabridged) 高清版",
                "围城_钱钟书_扫描版.pdf",
                "盗墓笔记全集（未删减）TXT下载",
                "Dune (Dune Chronicles, Book 1)",
                "平凡的世界 全3卷 精校 典藏版",
                "人类简史[moBI]",
                "1984 - George Orwell - 校对版",
                "红楼梦 (中国古典文学读本丛书)",
                "小王子 插图版 中文版",
                "War and Peace, Volume 1",
                "献给阿尔吉侬的花束 百度网盘 资源",
                "C Primer Plus (6th Edition)",
                "鬼吹灯 合集 网盘 下载"
        };
        String[] want = {
                "三体",
                "活着 余华",
                "诡秘之主",
                "Harry Potter (Illustrated)",
                "Pride and Prejudice",
                "红楼梦 曹雪芹",
                "百年孤独",
                "The Great Gatsby (Unabridged)",
                "围城 钱钟书",
                "盗墓笔记全集",
                "Dune (Dune Chronicles, Book 1)",
                "平凡的世界",
                "人类简史",
                "1984 - George Orwell",
                "红楼梦 (中国古典文学读本丛书)",
                "小王子",
                "War and Peace, Volume 1",
                "献给阿尔吉侬的花束",
                "C Primer Plus (6th Edition)",
                "鬼吹灯"
        };
        for (int i = 0; i < cases.length; i++) {
            eq(TitleCleaner.clean(cases[i]), want[i], "clean[" + i + "] " + cases[i]);
        }
        eq(TitleCleaner.clean(""), "", "clean empty");
        eq(TitleCleaner.clean("精校版"), "精校版", "clean all-promo falls back to raw");
        eq(TitleCleaner.fold("Pride and Prejudice!"), "prideandprejudice", "fold");
    }

    private static void query() {
        BookQuery q = BookQuery.parse("  《红楼梦》 曹雪芹 ");
        eq(q.title, "红楼梦", "query book-title-marks");
        eq(q.author, "曹雪芹", "query author after marks");
        q = BookQuery.parse("作者：余华  活着");
        eq(q.author, "余华", "query author prefix");
        eq(q.title, "活着", "query title after author prefix");
        q = BookQuery.parse("978-7-02-000220-7");
        eq(q.isbn, "9787020002207", "query isbn");
        q = BookQuery.parse("Ｈａｒｒｙ　Ｐｏｔｔｅｒ");
        eq(q.title, "Harry Potter", "query fullwidth normalized");
        q = BookQuery.parse("");
        eq(q.title, "", "query empty");
        check(QueryExpander.keywords(q).isEmpty(), "expand empty");

        // 描述式需求：「想看什么样的书」而不是指定书名
        q = BookQuery.parse("想看轻松一点的悬疑小说");
        check(q.preference, "pref: want to read something");
        eq(q.title, "", "pref: no title");
        q = BookQuery.parse("类似《三体》的硬科幻");
        check(q.preference, "pref: similar to a book");
        eq(q.title, "三体", "pref: reference book kept");
        q = BookQuery.parse("有没有讲宋朝历史的好看的书");
        check(q.preference, "pref: anything about");
        q = BookQuery.parse("讲海洋生物的小说");
        check(q.preference, "pref: genre phrase");
        q = BookQuery.parse("books about dragons for beginners");
        check(q.preference, "pref en: books about");
        q = BookQuery.parse("something light for the commute");
        check(q.preference, "pref en: mood");
        q = BookQuery.parse("Pride and Prejudice");
        check(!q.preference && "Pride and Prejudice".equals(q.title), "not pref: plain en title");
        q = BookQuery.parse("The Lord of the Rings");
        check(!q.preference, "not pref: five word en title");
        q = BookQuery.parse("《红楼梦》 曹雪芹");
        check(!q.preference, "not pref: title marks");
        q = BookQuery.parse("978-7-02-000220-7");
        check(!q.preference, "not pref: isbn");
        q = BookQuery.parse("三国演义");
        check(!q.preference, "not pref: short cn title");
    }

    private static void expander() {
        List<String> k = QueryExpander.keywords(BookQuery.parse("《三体》 刘慈欣"));
        eq(k.size(), 2, "expand count");
        eq(k.get(0), "三体 刘慈欣", "expand title+author first");
        eq(k.get(1), "三体", "expand title second");
        k = QueryExpander.keywords(BookQuery.parse("Pride and Prejudice"));
        eq(k.size(), 1, "expand single");
        eq(k.get(0), "Pride and Prejudice", "expand single value");
        // 过长截断 ≤80
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 120; i++) sb.append('x');
        k = QueryExpander.keywords(BookQuery.parse(sb.toString()));
        check(k.get(0).length() <= 80, "expand truncates to 80");
        // 最多 3 组
        BookQuery q = new BookQuery();
        q.isbn = "9787020002207";
        q.title = "活着";
        q.author = "余华";
        q.text = "活着";
        eq(QueryExpander.keywords(q).size(), 3, "expand max 3");
    }

    private static void scorer() {
        BookQuery q = BookQuery.parse("Pride and Prejudice");
        Candidate c = cand("Pride and Prejudice", "Austen, Jane", "txt", "en", SourceDef.KIND_DIRECT);
        eq(Scorer.score(c, q, TXT_ONLY), 85, "score exact title (no author queried)");
        // author queried & matched
        BookQuery qa = BookQuery.parse("Pride and Prejudice 作者: Austen");
        eq(Scorer.score(c, qa, TXT_ONLY), 95, "score exact title + author match");
        // 作者不匹配
        Candidate other = cand("Pride and Prejudice", "Someone Else", "txt", "en", SourceDef.KIND_DIRECT);
        eq(Scorer.score(other, qa, TXT_ONLY), 75, "score author mismatch");
        // 不相关标题 < 阈值
        Candidate far = cand("Moby Dick", "Melville", "txt", "en", SourceDef.KIND_DIRECT);
        check(Scorer.score(far, q, TXT_ONLY) < Scorer.MIN_SCORE, "score unrelated below threshold ("
                + Scorer.score(far, q, TXT_ONLY) + ")");
        // 子标题包含：0.6+0.4*ratio
        float sim = Scorer.titleSim("Pride and Prejudice, a play", "Pride and Prejudice");
        double ratio = (double) TitleCleaner.fold("Pride and Prejudice").length()
                / TitleCleaner.fold("Pride and Prejudice, a play").length();
        TestUtil.near(sim, 0.6 + 0.4 * ratio, 0.001, "titleSim contains ratio");
        // 中文查询遇英文书 → 语言分 0（75）；中文书 85
        BookQuery cq = BookQuery.parse("《傲慢与偏见》");
        eq(Scorer.score(cand("傲慢与偏见", "奥斯丁", "txt", "en", SourceDef.KIND_DIRECT), cq, TXT_ONLY),
                40 + 10 + 10 + 5 + 10, "score cjk query with en lang loses 10");
        eq(Scorer.score(cand("傲慢与偏见", "奥斯丁", "txt", "zh", SourceDef.KIND_DIRECT), cq, TXT_ONLY),
                40 + 10 + 10 + 5 + 10 + 10, "score cjk query with zh lang");
        // 不相关标题直接 0 分（中性分不能把它顶过阈值）
        eq(Scorer.score(cand("Moby Dick", "Melville", "txt", "en", SourceDef.KIND_DIRECT), q, TXT_ONLY), 0,
                "score unrelated title is zero");
        // 不支持的格式 0 分
        eq(Scorer.score(cand("Pride and Prejudice", "Austen, Jane", "epub", "en", SourceDef.KIND_DIRECT), q, TXT_ONLY),
                75, "score unsupported format loses 10");
        // 网盘来源 6 分
        eq(Scorer.score(cand("Pride and Prejudice", "Austen, Jane", "txt", "en", SourceDef.KIND_PAN), q, TXT_ONLY),
                81, "score pan source");
        // 大小
        Candidate big = cand("Pride and Prejudice", "Austen, Jane", "txt", "en", SourceDef.KIND_DIRECT);
        big.sizeBytes = 70L * 1024 * 1024;
        eq(Scorer.score(big, q, TXT_ONLY), 80, "score too large loses size points");
        big.sizeBytes = 800 * 1024;
        eq(Scorer.score(big, q, TXT_ONLY), 90, "score known good size");
    }

    private static void dedupe() {
        List<Candidate> in = new ArrayList<>();
        Candidate a = cand("Pride and Prejudice", "Austen, Jane", "txt", "en", SourceDef.KIND_DIRECT);
        a.sourceName = "S1"; a.score = 70; a.sources.add("S1");
        Candidate b = cand("Pride and Prejudice", "Austen, Jane", "txt", "en", SourceDef.KIND_DIRECT);
        b.sourceName = "S2"; b.score = 80; b.sources.add("S2");
        Candidate c = cand("Pride and Prejudice", "Austen, Jane", "epub", "en", SourceDef.KIND_DIRECT);
        c.sourceName = "S1"; c.score = 90; c.sources.add("S1");
        in.addAll(Arrays.asList(a, b, c));
        List<Candidate> out = Dedupe.merge(in);
        eq(out.size(), 2, "dedupe by title|author|format");
        Candidate best = out.get(0).score == 90 ? out.get(0) : out.get(1);
        eq(best.format, "epub", "dedupe keeps epub separate");
        Candidate txt = out.get(0).format.equals("txt") ? out.get(0) : out.get(1);
        eq(txt.score, 80, "dedupe keeps higher score");
        eq(txt.sources.size(), 2, "dedupe merges sources");
        check(txt.sources.contains("S1") && txt.sources.contains("S2"), "dedupe source names");
    }

    private static void taskState() {
        check(TaskState.canGo(TaskState.QUEUED, TaskState.RESOLVING), "state queued->resolving");
        check(TaskState.canGo(TaskState.QUEUED, TaskState.NEED_LOGIN), "state queued->need_login");
        check(!TaskState.canGo(TaskState.QUEUED, TaskState.DOWNLOADING), "state queued !-> downloading");
        check(TaskState.canGo(TaskState.NEED_LOGIN, TaskState.RESOLVING), "state need_login->resolving");
        check(TaskState.canGo(TaskState.RESOLVING, TaskState.DOWNLOADING), "state resolving->downloading");
        check(TaskState.canGo(TaskState.DOWNLOADING, TaskState.VERIFYING), "state downloading->verifying");
        check(TaskState.canGo(TaskState.VERIFYING, TaskState.IMPORTED), "state verifying->imported");
        check(TaskState.canGo(TaskState.DOWNLOADING, TaskState.FAILED), "state downloading->failed");
        check(!TaskState.canGo(TaskState.IMPORTED, TaskState.FAILED), "state imported is terminal");
        check(!TaskState.canGo(TaskState.FAILED, TaskState.QUEUED), "state failed is terminal");
        check(TaskState.canGo(TaskState.QUEUED, TaskState.QUEUED), "state idempotent");
        check(TaskState.IMPORTED.terminal() && TaskState.FALLBACK_EXTERNAL.terminal(), "state terminal flags");
        eq(TaskState.FailCode.values().length, 11, "fail code count");
    }

    private static void sources() {
        List<SourceDef> builtin = SourceDef.parse(SourceDef.FALLBACK_JSON);
        eq(builtin.size(), 1, "fallback sources count");
        eq(builtin.get(0).id, "gutenberg", "fallback id");
        eq(builtin.get(0).itemPath, "results[]", "fallback map item");
        eq(builtin.get(0).pick, "text/plain", "fallback pick");
        String asset;
        try {
            asset = new String(Files.readAllBytes(Paths.get("app/src/main/assets/finder/sources.json")),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        List<SourceDef> a = SourceDef.parse(asset);
        eq(a.size(), 1, "asset sources count");
        eq(a.get(0).searchUrl, "https://gutendex.com/books/?search={q}", "asset search url");
        eq(a.get(0).pageTemplate, "https://www.gutenberg.org/ebooks/{id}", "asset page template");
        eq(a.get(0).authorPath, "authors[].name", "asset author path");
        check(a.get(0).enabled, "asset enabled");
        check(SourceDef.parse("not json").isEmpty(), "bad sources json empty");
    }

    private static void snapshot() {
        String body;
        try {
            body = new String(Files.readAllBytes(Paths.get("tools/fixtures/finder/gutendex-pride.json")),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        List<SourceDef> defs = SourceDef.parse(SourceDef.FALLBACK_JSON);

        // 原始解析：6 条结果都有 text/plain → 6 个 txt 候选
        List<Candidate> raw = JsonSearchSource.parse(defs.get(0), body, TXT_ONLY);
        eq(raw.size(), 6, "snapshot raw candidates");
        Candidate r0 = raw.get(0);
        eq(r0.title, "Pride and Prejudice", "snapshot title");
        eq(r0.author, "Austen, Jane", "snapshot author");
        eq(r0.format, "txt", "snapshot format");
        eq(r0.downloadUrl, "https://www.gutenberg.org/ebooks/1342.txt.utf-8", "snapshot download url");
        eq(r0.pageUrl, "https://www.gutenberg.org/ebooks/1342", "snapshot page url");
        eq(r0.lang, "en", "snapshot lang");
        check(!r0.needsLogin, "snapshot not login");
        // pick 留空时把所有允许格式都列出来（epub 用 .epub3.images 后缀，mime application/epub+zip）
        SourceDef anyPick = SourceDef.parse(SourceDef.FALLBACK_JSON.replace("\"pick\":\"text/plain\",", "")).get(0);
        List<Candidate> ep = JsonSearchSource.parse(anyPick, body, TXT_EPUB);
        boolean hasEpub = false, hasTxt = false;
        for (Candidate c : ep) { if (c.format.equals("epub")) hasEpub = true; if (c.format.equals("txt")) hasTxt = true; }
        check(hasEpub && hasTxt, "snapshot epub+txt formats");
        eq(JsonSearchSource.extFor("text/plain; charset=us-ascii", ""), "txt", "extFor us-ascii");
        eq(JsonSearchSource.extFor("application/octet-stream", "https://x/pg1342-h.zip"), "", "extFor zip unknown");

        // 端到端：搜索 → 打分 → 去重（1342/42671/26301/20686/20687 标题+作者相同 → 合一；37431 是剧本 → 另一个）
        final List<String> urls = new ArrayList<>();
        FinderSearch.Fetcher fetcher = url -> { urls.add(url); return body; };
        FinderSearch.Result res = FinderSearch.search(BookQuery.parse("Pride and Prejudice"), defs, TXT_ONLY, fetcher);
        eq(urls.size(), 1, "snapshot fetched once");
        eq(urls.get(0), "https://gutendex.com/books/?search=Pride%20and%20Prejudice", "snapshot search url encoded");
        eq(res.errors.size(), 0, "snapshot no errors");
        eq(res.candidates.size(), 2, "snapshot deduped candidates");
        Candidate top = res.candidates.get(0);
        eq(top.title, "Pride and Prejudice", "snapshot top title");
        eq(top.score, 85, "snapshot top score");
        check(res.candidates.get(1).title.startsWith("Pride and Prejudice, a play"), "snapshot second candidate");
        check(res.candidates.get(1).score < top.score, "snapshot sorted by score");
        eq(top.sources.size(), 1, "snapshot single source merged");

        // 有作者的关键词：第一组是 title+author，命中后不再多请求
        urls.clear();
        FinderSearch.search(BookQuery.parse("Pride and Prejudice 作者: Austen"), defs, TXT_ONLY, fetcher);
        eq(urls.get(0), "https://gutendex.com/books/?search=Pride%20and%20Prejudice%20Austen", "snapshot author keyword url");

        // 中文查询在英文快照上 → 全部低于阈值
        FinderSearch.Result cn = FinderSearch.search(BookQuery.parse("《傲慢与偏见》"), defs, TXT_ONLY, fetcher);
        eq(cn.candidates.size(), 0, "snapshot cjk query filtered");

        // 取响应失败 → 记录错误、不崩
        FinderSearch.Result bad = FinderSearch.search(BookQuery.parse("Pride and Prejudice"), defs, TXT_ONLY,
                url -> { throw new java.io.IOException("boom"); });
        eq(bad.candidates.size(), 0, "snapshot fetch error no candidates");
        check(bad.errors.size() >= 1 && bad.errors.get(0).contains("boom"), "snapshot fetch error recorded");

        // 关闭的书源不请求
        defs.get(0).enabled = false;
        urls.clear();
        FinderSearch.Result off = FinderSearch.search(BookQuery.parse("Pride and Prejudice"), defs, TXT_ONLY, fetcher);
        eq(off.candidates.size(), 0, "snapshot disabled source skipped");
        eq(urls.size(), 0, "snapshot disabled source not fetched");
    }

    private static Candidate cand(String title, String author, String fmt, String lang, String kind) {
        Candidate c = new Candidate();
        c.sourceId = "t";
        c.sourceName = "T";
        c.sourceKind = kind;
        c.titleRaw = title;
        c.title = TitleCleaner.clean(title);
        c.author = author;
        c.format = fmt;
        c.lang = lang;
        c.downloadUrl = "https://example.org/x." + fmt;
        return c;
    }
}
