package com.freereader.android.core.tests;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.core.excerpt.ExcerptParts;
import com.freereader.android.core.finder.AgentPrompt;
import com.freereader.android.core.finder.AgentSession;
import com.freereader.android.core.finder.AgentTools;
import com.freereader.android.core.finder.BookQuery;
import com.freereader.android.core.finder.CandidateLinks;
import com.freereader.android.core.finder.PageCheck;
import com.freereader.android.core.finder.WebHooks;
import com.freereader.android.core.finder.ChatStore;
import com.freereader.android.core.finder.AgentTranscript;
import com.freereader.android.core.finder.DownloadCheck;
import com.freereader.android.core.finder.DownloadNames;
import com.freereader.android.core.finder.UserAgents;
import com.freereader.android.core.finder.Candidate;
import com.freereader.android.core.util.Json;
import com.freereader.android.core.util.JsonOut;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

/** 模型接入与找书 Agent 断言（纯 Java，transport 与浏览器用脚本化 mock）。 */
public final class TestAgent {

    private TestAgent() {
    }

    public static void run() {
        jsonOut();
        config();
        parse();
        chatTransport();
        tools();
        panDetect();
        candidateLinks();
        downloadNames();
        downloadCheck();
        imageInput();
        messageEditing();
        userAgents();
        preferences();
        passageLookup();
        autoExcerpt();
        scenarios();
    }

    private static void jsonOut() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("s", "引号\" 换行\n 中文\\ \u0001");
        m.put("n", 12);
        m.put("b", true);
        m.put("arr", Arrays.asList("a", null, 3));
        String w = JsonOut.write(m);
        Map<?, ?> back = (Map<?, ?>) Json.parse(w);
        eq(String.valueOf(back.get("s")), String.valueOf(m.get("s")), "jsonout roundtrip string");
        eq(Json.firstString(back, "n"), "12", "jsonout number");
        eq(Json.firstString(back, "arr[]"), "a", "jsonout array");
        eq(JsonOut.quote("a"), "\"a\"", "quote simple");
    }

    private static void config() {
        AiConfig c = new AiConfig();
        eq(c.endpoint(), "https://api.deepseek.com/chat/completions", "endpoint default");
        c.baseUrl = "https://api.deepseek.com/v1/";
        eq(c.endpoint(), "https://api.deepseek.com/v1/chat/completions", "endpoint /v1/");
        c.baseUrl = "https://x.test/v1/chat/completions";
        eq(c.endpoint(), "https://x.test/v1/chat/completions", "endpoint already full");
        check(!c.ready(), "not ready without key");
        c.apiKey = "k";
        check(c.ready(), "ready with key");
        // 步数上限：12 步几次浏览器搜索就用光 → 默认 40，且提示词里的步数与常量一致
        check(AiConfig.DEFAULT_MAX_STEPS >= 30, "default maxSteps raised");
        eq(c.maxSteps, AiConfig.DEFAULT_MAX_STEPS, "config default maxSteps");
        check(AgentPrompt.SYSTEM.contains("最多 " + AiConfig.DEFAULT_MAX_STEPS + " 步"), "prompt states max steps");
        check(!AgentPrompt.SYSTEM.contains("最多 12 步"), "prompt no stale 12-step limit");
    }

    private static void parse() {
        AiClient.Response r = AiClient.parseResponse(respJson("", "思考中", "tool_calls",
                Arrays.asList("{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"open\",\"arguments\":\"{\\\"url\\\":\\\"https://a.test\\\"}\"}}")));
        check(r.ok, "parse ok");
        eq(r.reasoning, "思考中", "parse reasoning");
        eq(r.toolCalls.size(), 1, "parse tool_calls size");
        eq(r.toolCalls.get(0).name, "open", "parse tool name");
        eq(r.toolCalls.get(0).id, "call_1", "parse tool id");
        eq(Json.firstString(Json.parse(r.toolCalls.get(0).arguments), "url"), "https://a.test", "parse tool args");
        eq(r.finish, "tool_calls", "parse finish");
        eq(r.promptTokens, 11, "parse usage");
        eq(r.completionTokens, 7, "parse usage out");

        AiClient.Response plain = AiClient.parseResponse(respTextJson("完成"));
        check(plain.ok, "parse text ok");
        eq(plain.content, "完成", "parse text content");
        check(plain.toolCalls.isEmpty(), "parse text no tools");

        AiClient.Response err = AiClient.parseResponse("{\"error\":{\"message\":\"bad key\",\"type\":\"auth\"}}");
        check(!err.ok, "parse api error not ok");
        eq(err.error, "bad key", "parse api error msg");
        AiClient.Response html = AiClient.parseResponse("<html>blocked</html>");
        check(!html.ok && html.error.contains("不是 JSON"), "parse html error");
        check(!AiClient.parseResponse("").ok, "parse empty error");
        check(!AiClient.parseResponse("{\"choices\":[]}").ok, "parse no choices error");
    }

    private static void chatTransport() {
        final List<String> bodies = new ArrayList<>();
        final List<String> urls = new ArrayList<>();
        final List<Map<String, String>> headers = new ArrayList<>();
        AiClient.Transport t = (url, h, body) -> {
            urls.add(url);
            headers.add(h);
            bodies.add(body);
            return respTextJson("pong");
        };
        AiConfig cfg = new AiConfig();
        cfg.apiKey = "sk-test";
        List<AiClient.Message> h = new ArrayList<>();
        h.add(AiClient.Message.system("sys"));
        h.add(AiClient.Message.user("hi"));
        AiClient.Response r = AiClient.chat(cfg, h, AgentTools.definitions(), t);
        check(r.ok, "chat ok");
        eq(r.content, "pong", "chat content");
        eq(urls.get(0), "https://api.deepseek.com/chat/completions", "chat url");
        eq(headers.get(0).get("Authorization"), "Bearer sk-test", "chat auth header");
        Map<?, ?> req = (Map<?, ?>) Json.parse(bodies.get(0));
        eq(Json.firstString(req, "model"), "deepseek-flash", "chat body model");
        eq(Json.select(req, "messages[]").size(), 2, "chat body messages");
        eq(Json.select(req, "tools[]").size(), 18, "chat body tools");
        eq(Json.firstString(req, "tool_choice"), "auto", "chat body tool_choice");
        check(!req.containsKey("reasoning_effort"), "默认不覆盖模型的推理等级");

        // assistant 消息必须带 reasoning_content 回传（DeepSeek thinking 模式要求）
        List<AiClient.Message> h2 = new ArrayList<>();
        h2.add(AiClient.Message.user("go"));
        AiClient.ToolCall tc = new AiClient.ToolCall();
        tc.id = "c1";
        tc.name = "open";
        tc.arguments = "{\"url\":\"https://a.test\"}";
        h2.add(AiClient.Message.assistant("", "想一下", Arrays.asList(tc)));
        h2.add(AiClient.Message.tool("c1", "open", "{\"ok\":true}"));
        cfg.reasoningEffort = AiConfig.Effort.HIGH;
        AiClient.chat(cfg, h2, AgentTools.definitions(), t);
        Map<?, ?> req2 = (Map<?, ?>) Json.parse(bodies.get(1));
        eq(Json.firstString(req2, "reasoning_effort"), "high", "工具调用后仍使用选定推理等级");
        check(!req2.containsKey("reasoning"), "兼容 API 不用 Responses 的嵌套参数");
        List<Object> sent = Json.select(req2, "messages[]");
        eq(sent.size(), 3, "chat echoes messages count");
        eq(Json.firstString(sent.get(1), "reasoning_content"), "想一下", "chat echoes reasoning_content");
        List<Object> sentCalls = Json.select(sent.get(1), "tool_calls[]");
        eq(sentCalls.size(), 1, "chat echoes tool_calls size");
        eq(Json.firstString(sentCalls.get(0), "function.name"), "open", "chat echoes tool name");
        eq(Json.firstString(sent.get(2), "tool_call_id"), "c1", "chat tool message id");
        eq(Json.firstString(sent.get(2), "role"), "tool", "chat tool message role");

        // 未配 key 不发请求
        AiConfig empty = new AiConfig();
        check(!AiClient.chat(empty, h, null, t).ok, "chat not ready");
        eq(bodies.size(), 2, "chat not ready no transport call");

        // transport 异常 → error
        AiClient.Transport boom = (url, hd, body) -> { throw new java.io.IOException("timeout"); };
        AiClient.Response bad = AiClient.chat(cfg, h, null, boom);
        check(!bad.ok && bad.error.contains("timeout"), "chat transport error");

        check(AiClient.ping(cfg, t).ok, "ping ok");
        eq(urls.size(), 3, "ping called transport");
        for (String id : new String[]{"none", "minimal", "low", "medium", "high", "xhigh", "max"}) {
            cfg.reasoningEffort = AiConfig.Effort.fromId(id);
            AiClient.ping(cfg, t);
            eq(Json.firstString(Json.parse(bodies.get(bodies.size() - 1)), "reasoning_effort"), id, "测试连接推理等级 " + id);
        }
        cfg.reasoningEffort = AiConfig.Effort.fromId("unknown");
        AiClient.ping(cfg, t);
        check(!((Map<?, ?>) Json.parse(bodies.get(bodies.size() - 1))).containsKey("reasoning_effort"), "未知配置回到模型默认");
    }

    private static void tools() {
        List<Map<String, Object>> defs = AgentTools.definitions();
        eq(defs.size(), 18, "tools count");
        List<String> names = new ArrayList<>();
        for (Map<String, Object> d : defs) names.add(Json.firstString(d, "function.name"));
        check(names.containsAll(Arrays.asList("open", "click", "click_text", "back", "snapshot", "wait_login",
                "image_search", "excerpt", "read_excerpts", "edit_excerpt", "page_read", "excerpt_page", "excerpt_part",
                "excerpt_status", "excerpt_merge", "finish", "answer", "give_up")), "tools names");
        Map<String, Object> finish = defs.get(6);
        eq(Json.firstString(finish, "function.name"), "finish", "finish tool position");
        check(Json.firstString(finish, "function.parameters.properties.candidates.items.properties.format.description")
                .contains("不要写「其他」"), "finish candidates schema");
        check(AgentPrompt.SYSTEM.contains("bing.com") && AgentPrompt.SYSTEM.contains("wait_login")
                && AgentPrompt.SYSTEM.contains("不要用"), "prompt rules present");
        check(AgentPrompt.SYSTEM.contains("切换 UA") && AgentPrompt.SYSTEM.contains("打开 App"), "prompt handles app-download pages");
        check(AgentPrompt.SYSTEM.contains("并行"), "prompt allows parallel tool calls");
        check(AgentPrompt.SYSTEM.contains("zip/gz 压缩包") && AgentPrompt.SYSTEM.contains("自动解压"),
                "prompt mentions zip/gz archive auto-extract");
        String goal = AgentPrompt.userGoal(BookQuery.parse("《三体》 刘慈欣"), "《三体》 刘慈欣");
        check(goal.contains("书名：三体") && goal.contains("作者：刘慈欣"), "prompt user goal");
    }

    private static void panDetect() {
        check(AgentPrompt.looksLikePan("https://pan.baidu.com/s/1abc"), "pan baidu");
        check(AgentPrompt.looksLikePan("https://pan.quark.cn/s/xyz"), "pan quark");
        check(AgentPrompt.looksLikePan("https://www.123pan.com/s/abc"), "pan 123");
        check(!AgentPrompt.looksLikePan("https://www.gutenberg.org/ebooks/1342.txt.utf-8"), "pan gutenberg no");
        check(!AgentPrompt.looksLikePan(null), "pan null");
    }

    private static void candidateLinks() {
        String[] ok = {"txt"};
        // 「其他」是占位词 → 归一化成空，再按 URL 猜
        eq(CandidateLinks.normalizeFormat("其他", "https://book.douban.com/subject/1/"), "", "format other + page url → empty");
        eq(CandidateLinks.normalizeFormat("其它", "https://example.org/a.txt"), "txt", "format other + txt url → txt");
        eq(CandidateLinks.normalizeFormat("EPUB", "https://x.org/a"), "epub", "format kept lowercased");
        eq(CandidateLinks.normalizeFormat(".TXT", ""), "txt", "leading dot stripped");
        eq(CandidateLinks.normalizeFormat("", "https://www.gutenberg.org/files/1342/1342-0.txt"), "txt", "guess txt");
        eq(CandidateLinks.normalizeFormat("", "https://www.gutenberg.org/ebooks/1342.txt.utf-8"), "txt", "guess txt.utf-8");
        eq(CandidateLinks.normalizeFormat("", "https://x.org/a.pdf?dl=1#top"), "pdf", "guess ignores query and hash");
        eq(CandidateLinks.normalizeFormat("other", "https://x.org/a.epub"), "epub", "english placeholder");
        eq(CandidateLinks.normalizeFormat("unknown", "https://x.org/books/"), "", "unknown placeholder");

        // 点击动作：txt 下载；网盘/网页/未知格式打开页面；明确的 pdf/epub 才判不支持
        eq(CandidateLinks.actionFor("txt", "https://x.org/a.txt", false, ok), CandidateLinks.ACT_DOWNLOAD, "action txt download");
        eq(CandidateLinks.actionFor("", "https://x.org/a.txt", false, ok), CandidateLinks.ACT_DOWNLOAD, "action empty+txt url download");
        eq(CandidateLinks.actionFor("其他", "https://book.douban.com/subject/1/", false, ok),
                CandidateLinks.ACT_PAGE, "action 其他 page → open page");
        eq(CandidateLinks.actionFor("其他", "https://pan.quark.cn/s/abc", false, ok),
                CandidateLinks.ACT_PAGE, "action 其他 share url → open page");
        eq(CandidateLinks.actionFor("", "https://example.org/book/123", false, ok),
                CandidateLinks.ACT_PAGE, "action page url → open page");
        eq(CandidateLinks.actionFor("epub", "https://pan.baidu.com/s/1x", true, ok),
                CandidateLinks.ACT_PAGE, "action needsLogin wins");
        eq(CandidateLinks.actionFor("pdf", "https://x.org/a.pdf", false, ok),
                CandidateLinks.ACT_UNSUPPORTED, "action pdf unsupported");
        eq(CandidateLinks.actionFor("epub", "https://x.org/a.epub", false, ok),
                CandidateLinks.ACT_UNSUPPORTED, "action epub unsupported");
        eq(CandidateLinks.actionFor("其他", "https://x.org/a.pdf", false, ok),
                CandidateLinks.ACT_UNSUPPORTED, "action 其他 + pdf url unsupported");
        // 传入的可下载后缀列表里含 zip（BookFormats.acceptedExt()）时，zip 候选直接下载而不是判不支持
        eq(CandidateLinks.actionFor("zip", "https://x.org/a.zip", false, new String[]{"txt", "zip", "gz"}),
                CandidateLinks.ACT_DOWNLOAD, "action zip download when archive accepted");
        eq(CandidateLinks.actionFor("rar", "https://x.org/a.rar", false, new String[]{"txt", "zip", "gz"}),
                CandidateLinks.ACT_UNSUPPORTED, "action rar still unsupported");
        check(CandidateLinks.isFileExt("cbz") && !CandidateLinks.isFileExt("php") && !CandidateLinks.isFileExt(""),
                "file ext detection");

        // 代码托管站（GitHub）不需要登录 → 不走登录交接；文件页换成 jsDelivr 直链直接下载
        check(CandidateLinks.isPublicHost("https://github.com/VeejaLiu/ScienceFictionCollection"), "public github");
        check(CandidateLinks.isPublicHost("https://raw.githubusercontent.com/o/r/main/a.txt"), "public raw github");
        check(CandidateLinks.isPublicHost("https://cdn.jsdelivr.net/gh/o/r@main/a.txt"), "public jsdelivr");
        check(!CandidateLinks.isPublicHost("https://pan.baidu.com/s/1x"), "pan not public host");
        check(!CandidateLinks.isPublicHost("https://notgithub.com/a/b"), "suffix trick not public host");
        check(!CandidateLinks.isPublicHost("https://book.douban.com/subject/1/"), "douban not public host");
        eq(CandidateLinks.directDownloadUrl(
                        "https://github.com/o/r/blob/master/001%20-%20x/%5B2001%5D%E3%80%8A%E4%B9%A1.txt?plain=1"),
                "https://cdn.jsdelivr.net/gh/o/r@master/001%20-%20x/%5B2001%5D%E3%80%8A%E4%B9%A1.txt",
                "github blob → jsdelivr");
        eq(CandidateLinks.directDownloadUrl("https://github.com/o/r/raw/main/a.txt"),
                "https://cdn.jsdelivr.net/gh/o/r@main/a.txt", "github raw page → jsdelivr");
        eq(CandidateLinks.directDownloadUrl("https://raw.githubusercontent.com/o/r/main/a.txt"),
                "https://cdn.jsdelivr.net/gh/o/r@main/a.txt", "raw host → jsdelivr");
        eq(CandidateLinks.directDownloadUrl("https://cdn.jsdelivr.net/gh/o/r@main/a.txt"),
                "https://cdn.jsdelivr.net/gh/o/r@main/a.txt", "jsdelivr direct kept");
        eq(CandidateLinks.directDownloadUrl("https://github.com/o/r/tree/master/001%20-%20x"), null,
                "github tree dir is still a page");
        eq(CandidateLinks.directDownloadUrl("https://github.com/o/r"), null, "github repo root is a page");
        eq(CandidateLinks.directDownloadUrl("https://github.com/o/r/blob/main/LICENSE"), null,
                "github blob without book ext stays a page");
        eq(CandidateLinks.actionFor("", CandidateLinks.directDownloadUrl("https://github.com/o/r/blob/main/x/书.txt"),
                false, ok), CandidateLinks.ACT_DOWNLOAD, "github txt blob turns into download");
        eq(CandidateLinks.actionFor("", "https://github.com/o/r/tree/master/001", false, ok),
                CandidateLinks.ACT_PAGE, "github tree still opens page");
        // 页面内点「Raw / Download raw file」才拦截下载；点文件名（/blob/ 查看页）仍是页面
        eq(CandidateLinks.rawDownloadUrl("https://github.com/o/r/raw/master/%E4%B9%A6.txt"),
                "https://cdn.jsdelivr.net/gh/o/r@master/%E4%B9%A6.txt", "raw page url converted");
        eq(CandidateLinks.rawDownloadUrl("https://raw.githubusercontent.com/o/r/master/%E4%B9%A6.txt"),
                "https://cdn.jsdelivr.net/gh/o/r@master/%E4%B9%A6.txt", "raw host converted");
        eq(CandidateLinks.rawDownloadUrl("https://github.com/o/r/blob/master/%E4%B9%A6.txt"), null,
                "blob page not intercepted as download");
        eq(CandidateLinks.rawDownloadUrl("https://github.com/o/r/tree/master/d"), null, "tree not intercepted");
        // 新版 Raw 链接带 refs/heads（或 refs/tags）前缀
        eq(CandidateLinks.rawDownloadUrl("https://github.com/octocat/Hello-World/raw/refs/heads/master/%E4%B9%A6.txt"),
                "https://cdn.jsdelivr.net/gh/octocat/Hello-World@master/%E4%B9%A6.txt", "raw refs/heads converted");
        eq(CandidateLinks.rawDownloadUrl("https://github.com/o/r/raw/refs/tags/v1.2/%E4%B9%A6.txt"),
                "https://cdn.jsdelivr.net/gh/o/r@v1.2/%E4%B9%A6.txt", "raw refs/tags converted");
        eq(CandidateLinks.rawDownloadUrl("https://raw.githubusercontent.com/o/r/refs/heads/master/a.txt"),
                "https://cdn.jsdelivr.net/gh/o/r@master/a.txt", "raw host refs/heads converted");
        eq(CandidateLinks.rawDownloadUrl("https://github.com/o/r/raw/refs/heads/master/README"), null,
                "raw refs/heads without book ext stays page");
        check(CandidateLinks.isDirectDownloadUrl("https://cdn.jsdelivr.net/gh/o/r@master/a.txt"),
                "jsdelivr direct is download url");
        check(CandidateLinks.isDirectDownloadUrl("https://github.com/o/r/raw/refs/heads/master/a.txt"),
                "github raw is download url");
        check(!CandidateLinks.isDirectDownloadUrl("https://github.com/o/r/blob/master/a.txt"),
                "github blob is not download url");
        check(!CandidateLinks.isDirectDownloadUrl("https://www.bing.com/search?q=a"), "bing not download url");
        // 打开页面结果判定：错误 / 空白页都要报出来，别一律提示「页面已就绪」
        eq(PageCheck.openProblem("{\"title\":\"GitHub\",\"text\":\"文件列表\",\"links\":[]}"), "", "normal page ok");
        eq(PageCheck.openProblem("{\"error\":\"页面加载失败：net::ERR_CONNECTION_TIMED_OUT\"}"),
                "页面加载失败：net::ERR_CONNECTION_TIMED_OUT", "error passed through");
        eq(PageCheck.openProblem("{\"title\":\"\",\"text\":\"\",\"links\":[]}"),
                "页面是空白的（可能网络不稳，内容没加载出来）", "blank page detected");
        eq(PageCheck.openProblem("{\"title\":\"\",\"text\":\"   \"}"),
                "页面是空白的（可能网络不稳，内容没加载出来）", "whitespace page detected");
        eq(PageCheck.openProblem("{\"title\":\"GitHub\",\"text\":\"\"}"), "", "title only page ok");
        eq(PageCheck.openProblem(""), "没有取到页面内容", "empty result");
        eq(PageCheck.openProblem(null), "没有取到页面内容", "null result");
        eq(PageCheck.openProblem("not json"), "页面返回无法解析", "garbage result");
        // jsDelivr 镜像备用地址
        java.util.List<String> jsd = CandidateLinks.downloadCandidates(
                "https://cdn.jsdelivr.net/gh/o/r@master/a.txt");
        eq(jsd.size(), 4, "jsdelivr has 4 mirrors");
        eq(jsd.get(0), "https://cdn.jsdelivr.net/gh/o/r@master/a.txt", "original first");
        eq(jsd.get(1), "https://fastly.jsdelivr.net/gh/o/r@master/a.txt", "fastly mirror");
        eq(jsd.get(2), "https://testingcf.jsdelivr.net/gh/o/r@master/a.txt", "testingcf mirror");
        eq(jsd.get(3), "https://gcore.jsdelivr.net/gh/o/r@master/a.txt", "gcore mirror");
        eq(CandidateLinks.downloadCandidates("https://x.org/a.txt").size(), 1, "non jsdelivr single url");
        eq(CandidateLinks.downloadCandidates("https://testingcf.jsdelivr.net/gh/o/r@m/a.txt").get(0),
                "https://testingcf.jsdelivr.net/gh/o/r@m/a.txt", "testingcf first kept");
        eq(CandidateLinks.downloadCandidates("").size(), 0, "empty url no candidates");
        // GitHub 下载按钮钩子脚本：内容必须含关键选择器与 raw 跳转（JS 语法由 node --check 另外验过）
        String hook = WebHooks.GITHUB_DL_HOOK_JS;
        check(hook.contains("download-raw"), "hook matches github download button");
        check(hook.contains("download raw file"), "hook matches aria label");
        check(hook.contains("blob") && hook.contains("/raw/"), "hook maps blob page to raw url");
        check(hook.contains("addEventListener('click'") && hook.contains(",true)"), "hook uses capture listener");
        check(hook.contains("preventDefault") && hook.contains("stopImmediatePropagation"), "hook stops page handler");
        check(hook.contains("location.href=u"), "hook navigates to raw url");
        check(hook.contains("__FR") && hook.contains("download(u)"), "hook prefers js bridge");
        check(hook.contains("fr-dl hit"), "hook logs hits for diagnostics");
        check(hook.contains("[role=\"menuitem\"]"), "hook matches menu items");
        check(hook.contains("/^download\\b/i"), "hook matches menu item text Download");
        check(hook.contains("/^raw$/i"), "hook matches Raw link text");
        check(hook.contains("split(/\\s+/)"), "hook collapses whitespace with single-escape regex");
        check(!hook.contains("\\\\"), "hook has no double-escaped regex");
        check(hook.contains("__frAuto"), "hook skips during agent automation");
        int parens = 0;
        for (char c : hook.toCharArray()) {
            if (c == '(') parens++;
            else if (c == ')') parens--;
        }
        eq(parens, 0, "hook parens balanced");
    }

    private static void downloadNames() {
        // 真实日志里的百度网盘脏名
        String dirty = "%E4%B8%89%E4%BD%93%E5%85%A8%E9%9B%86%EF%BC%88%E5%85%A8%E4%B8%89%E5%86%8C%EF%BC%89"
                + "_%E5%88%98%E6%85%88%E6%AC%A3.txt;filename*=UTF-8''%E4%B8%89%E4%BD%93%E5%85%A8%E9%9B%86%EF%BC%88"
                + "%E5%85%A8%E4%B8%89%E5%86%8C%EF%BC%89_%E5%88%98%E6%85%88%E6%AC%A3.txt";
        eq(DownloadNames.cleanName(dirty, "https://xafj-cm11.baidupcs.com/file/x?x=1"),
                "三体全集（全三册）_刘慈欣.txt", "clean baidu dirty name");
        eq(DownloadNames.cleanName("attachment; filename=\"a.epub\"", "https://x.org/d"),
                "a.epub", "clean quoted disposition");
        eq(DownloadNames.cleanName("attachment; filename*=UTF-8''%E4%B8%89%E4%BD%93.epub", "https://x.org/d"),
                "三体.epub", "clean rfc5987 disposition");
        eq(DownloadNames.cleanName("book.txt", "https://x.org/d"), "book.txt", "plain name kept");
        eq(DownloadNames.cleanName("", "https://x.org/files/%E4%B9%A6.txt?token=1"),
                "书.txt", "empty name falls back to url");
        eq(DownloadNames.cleanName("", "https://x.org/files/%E4%B9%A6.txt?token=1#frag"),
                "书.txt", "fallback strips fragment");
        eq(DownloadNames.cleanName("../../etc/passwd", ""), "passwd", "clean strips directories");
        eq(DownloadNames.cleanName("a+b%20c.txt", ""), "a+b c.txt", "decode keeps plus");
        eq(DownloadNames.cleanName("%E4%B9%A6.txt%3Bfilename%3Dx", "https://x.org/y"),
                "书.txt", "decoded name cut at semicolon");
        eq(DownloadNames.cleanName("..", "https://x.org/real.epub"), "real.epub", "dot name falls back url");
        eq(DownloadNames.cleanName("  %E4%B9%A6.txt  ", ""), "书.txt", "trims whitespace");
    }

    private static void downloadCheck() {
        // 解析模型返回的 JSON（含 ```json 包裹）
        DownloadCheck.Result r = DownloadCheck.parse(
                "```json\n{\"ok\":true,\"title\":\"三体\",\"author\":\"刘慈欣\",\"format\":\"txt\","
                        + "\"summary\":\"科幻小说三部曲\",\"reason\":\"\"}\n```");
        check(r != null && r.ok, "check parse ok");
        eq(r.title, "三体", "check parse title");
        eq(r.author, "刘慈欣", "check parse author");
        eq(r.format, "TXT", "check parse format upper");
        eq(r.summary, "科幻小说三部曲", "check parse summary");
        check(r.aiUsed, "check parse aiUsed");
        // 不通过
        DownloadCheck.Result bad = DownloadCheck.parse("{\"ok\":false,\"reason\":\"只有目录没有正文\"}");
        check(bad != null && !bad.ok, "check parse fail ok");
        eq(bad.reason, "只有目录没有正文", "check parse fail reason");
        check(bad.title.isEmpty() && bad.author.isEmpty(), "check parse fail blanks");
        // 不合法
        check(DownloadCheck.parse("不是 JSON") == null, "check parse garbage null");
        check(DownloadCheck.parse("{\"title\":\"x\"}") == null, "check parse missing ok null");
        check(DownloadCheck.parse("") == null, "check parse empty null");
        check(DownloadCheck.parse(null) == null, "check parse null null");
        check(DownloadCheck.parse("{\"ok\":\"true\",\"title\":\"书\"}") != null, "check parse string ok accepted");
        // 规则兜底
        DownloadCheck.Result fb = DownloadCheck.fallback("三体", "三体全集_刘慈欣.txt", "三体全集", "刘慈欣",
                2735843, 904000, "书名：三体\n作者：刘慈欣\n\n文革如火如荼地进行", true);
        check(fb.ok && !fb.aiUsed, "check fallback ok rule");
        eq(fb.title, "三体全集", "check fallback meta title");
        eq(fb.author, "刘慈欣", "check fallback meta author");
        eq(fb.format, "TXT", "check fallback format");
        check(fb.summary.contains("90.4 万"), "check fallback summary chars: " + fb.summary);
        check(fb.summary.contains("文革如火如荼"), "check fallback summary excerpt: " + fb.summary);
        check(!fb.summary.contains("书名"), "check fallback summary strips meta");
        DownloadCheck.Result fb2 = DownloadCheck.fallback("x", "某本书.txt", "", "", 1000, 50, "正文", true);
        eq(fb2.title, "某本书", "check fallback title from file name");
        DownloadCheck.Result fbBad = DownloadCheck.fallback("x", "a.txt", "", "", 0, 0, "", false);
        check(!fbBad.ok && !fbBad.reason.isEmpty(), "check fallback not verified");
        // 无模型 → verify 返回兜底
        DownloadCheck.Result v = DownloadCheck.verify(null, null, "三体", "a.txt", 100, 10, "正文", "书", "", true);
        check(v.ok && !v.aiUsed, "check verify no cfg → fallback");
        // 报告
        String rep = DownloadCheck.report(r, "三体.txt", 2735843, 904000);
        check(rep.contains("下载成功：三体.txt"), "check report success: " + rep);
        check(rep.contains("TXT") && rep.contains("2.6 MB") && rep.contains("90.4 万"), "check report fmt/size: " + rep);
        check(rep.contains("AI 核验：通过"), "check report ai passed: " + rep);
        check(rep.contains("科幻小说三部曲"), "check report summary: " + rep);
        String repRule = DownloadCheck.report(fb, "三体.txt", 2735843, 904000);
        check(repRule.contains("AI 核验：通过（规则核验"), "check report fallback note: " + repRule);
        String repBad = DownloadCheck.report(bad, "a.txt", 1000, 20);
        check(repBad.contains("未通过") && repBad.contains("只有目录没有正文"), "check report failed: " + repBad);
        // 提示词
        String prompt = DownloadCheck.userPrompt("想看轻松悬疑", "a.txt", 1000, 500, "很长的正文".repeat(200));
        check(prompt.contains("想看轻松悬疑") && prompt.contains("a.txt") && prompt.contains("500"), "check prompt fields");
        check(prompt.length() < 1200, "check prompt excerpt capped: " + prompt.length());
        // 改名清洗
        eq(DownloadCheck.sanitizeTitle("  a/b:c*?  ", "回退"), "a b c", "check sanitize illegal chars");
        eq(DownloadCheck.sanitizeTitle("", "回退"), "回退", "check sanitize empty → fallback");
        eq(DownloadCheck.sanitizeTitle("   ", ""), "未命名", "check sanitize blank both");
        eq(DownloadCheck.sanitizeTitle("x".repeat(80), "f").length(), DownloadCheck.MAX_TITLE, "check sanitize max len");
        eq(DownloadCheck.sanitizeTitle("...三体...", "f"), "三体", "check sanitize trims dots");
    }

    private static void imageInput() {
        // 多模态消息序列化：content 变数组（image_url + text）
        List<String> imgs = java.util.Collections.singletonList("data:image/png;base64,AAAA");
        AiClient.Message um = AiClient.Message.user("这是什么书", imgs);
        Map<String, Object> w = um.toWire();
        check(w.get("content") instanceof List, "image wire content is array");
        String wj = JsonOut.write(w);
        check(wj.contains("\"type\":\"image_url\""), "image wire has image_url type");
        check(wj.contains("\"url\":\"data:image/png;base64,AAAA\""), "image wire carries data url");
        check(wj.contains("\"type\":\"text\"") && wj.contains("这是什么书"), "image wire has text part");
        check(um.hasImages(), "image message hasImages");
        check(!JsonOut.write(AiClient.Message.user("x").toWire()).contains("image_url"), "plain message no array");
        check(AiClient.Message.user("x", null).images.isEmpty(), "null images ignored");
        // 提示词：图片理解规则 + withImage 说明（带/不带文字）
        check(AgentPrompt.SYSTEM.contains("书封面") && AgentPrompt.SYSTEM.contains("纯白")
                && AgentPrompt.SYSTEM.contains("即兴"), "prompt has image rules");
        check(AgentPrompt.withImage("base", 1, "").contains("没有配文字"), "withImage notes no text");
        check(!AgentPrompt.withImage("base", 1, "找这本书").contains("没有配文字"), "withImage with text");
        check(AgentPrompt.withImage("base", 2, "x").contains("2 张图片"), "withImage count");
        // turn 带图片：请求里有 image_url，用户消息提示「用户发来 1 张图片」
        AiConfig cfg = new AiConfig();
        cfg.apiKey = "k";
        BookQuery q = BookQuery.parse("");
        ScriptTransport ti = new ScriptTransport(toolResp("i1", "answer",
                "{\"text\":\"封面看起来是《三体》，想找它的 txt 吗？\"}"));
        AgentSession.Outcome oi = AgentSession.turn(new AgentSession.Chat(), q, "", null, imgs, cfg,
                new MockBrowser(), ti, null);
        eq(oi.status, "ANSWERED", "image turn answered");
        check(ti.bodies.get(0).contains("image_url") && ti.bodies.get(0).contains("data:image/png;base64,AAAA"),
                "image turn body carries image");
        check(ti.bodies.get(0).contains("用户发来 1 张图片") && ti.bodies.get(0).contains("没有配文字"),
                "image turn prompt explains image-only input");
        check(ti.bodies.get(0).contains("纯白") && ti.bodies.get(0).contains("不要猜书名"),
                "image turn prompt ambiguity rule present");
        // 带文字+图片
        ScriptTransport ti2 = new ScriptTransport(toolResp("i2", "answer", "{\"text\":\"好的\"}"));
        AgentSession.turn(new AgentSession.Chat(), q, "帮我找这本书", null, imgs, cfg, new MockBrowser(), ti2, null);
        check(ti2.bodies.get(0).contains("帮我找这本书") && !ti2.bodies.get(0).contains("没有配文字"),
                "image with text turn");
        // 纯文字 turn 仍是字符串 content
        ScriptTransport tp = new ScriptTransport(toolResp("t1", "answer", "{\"text\":\"hi\"}"));
        AgentSession.turn(new AgentSession.Chat(), q, "鲁迅写过哪些书", null, cfg, new MockBrowser(), tp, null);
        check(tp.bodies.get(0).contains("\"content\":\"") && !tp.bodies.get(0).contains("image_url"),
                "no-image turn uses string content");
        // 图片线索要去搜：提示词要求先搜再判断；脚本化流程 open 搜索 → answer
        check(AgentPrompt.SYSTEM.contains("第一步优先调用 image_search"), "prompt: image_search first");
        check(AgentPrompt.SYSTEM.contains("把图片本体拿去以图搜图"), "prompt: search image itself");
        check(AgentPrompt.SYSTEM.contains("搜索结果") && AgentPrompt.SYSTEM.contains("再**把从图片里读到的线索拿去 open 文字搜索**"),
                "prompt: text search after image search as clue");
        check(AgentPrompt.withImage("b", 1, "").contains("先调用 image_search"), "withImage tells image_search first");
        ScriptTransport ts = new ScriptTransport(
                toolResp("s1", "open", "{\"url\":\"https://www.bing.com/search?q=三体+刘慈欣\"}"),
                toolResp("s2", "answer", "{\"text\":\"封面是《三体》，作者刘慈欣。\"}"));
        MockBrowser bs = new MockBrowser();
        bs.snapshots.add("{\"title\":\"bing\",\"url\":\"https://www.bing.com/search?q=三体+刘慈欣\","
                + "\"text\":\"三体 刘慈欣 小说\",\"links\":[]}");
        AgentSession.Outcome os = AgentSession.turn(new AgentSession.Chat(), q, "", null, imgs, cfg, bs, ts, null);
        eq(os.status, "ANSWERED", "image+search answered");
        eq(os.steps, 2, "image+search two steps");
        eq(bs.opened.size(), 1, "image+search opened search");
        check(bs.opened.get(0).contains("bing.com/search"), "image+search opens search engine");
        check(ts.bodies.get(1).contains("三体 刘慈欣 小说"), "image+search result fed back to model");
        // 图片本体直接以图搜图：优先 image_search，返回的结果页快照回传模型，然后 answer
        check(AgentPrompt.SYSTEM.contains("image_search") && AgentPrompt.SYSTEM.contains("以图搜图"), "prompt: image_search tool");
        check(AgentPrompt.withImage("b", 1, "").contains("image_search"), "withImage tells to image_search first");
        ScriptTransport tis = new ScriptTransport(
                toolResp("ir1", "image_search", "{}"),
                toolResp("ir2", "answer", "{\"text\":\"这是《三体》的封面。\"}"));
        MockBrowser bis = new MockBrowser();
        AgentSession.Outcome ois = AgentSession.turn(new AgentSession.Chat(), q, "", null, imgs, cfg, bis, tis, null);
        eq(ois.status, "ANSWERED", "image_search flow answered");
        eq(ois.steps, 2, "image_search flow two steps");
        eq(bis.imageSearchCalls, 1, "image_search called once");
        check(tis.bodies.get(1).contains("识别结果：三体"), "image_search result fed back to model");
        // 默认实现（不支持识图的环境）返回 error JSON 给模型，不会炸
        try {
            String defRes = new AgentSession.Browser() {
                public String open(String url) { return "{}"; }
                public String click(int index) { return "{}"; }
                public String clickText(String text) { return "{}"; }
                public String back() { return "{}"; }
                public String snapshot() { return "{}"; }
                public void waitLogin() { }
            }.imageSearch(0);
            check(defRes.contains("error"), "browser default imageSearch errors: " + defRes);
        } catch (Throwable t) {
            check(false, "default imageSearch threw " + t);
        }
        // image_search 可指定历史图片序号：{"index":2} 原样传给 Browser（0/缺省 = 最新一张）
        ScriptTransport tix = new ScriptTransport(
                toolResp("ix1", "image_search", "{\"index\":2}"),
                toolResp("ix2", "answer", "{\"text\":\"第 2 张图片看起来是……\"}"));
        MockBrowser bix = new MockBrowser();
        AgentSession.Outcome oix = AgentSession.turn(new AgentSession.Chat(), q, "搜一下我刚才发的那张图片", null,
                imgs, cfg, bix, tix, null);
        eq(oix.status, "ANSWERED", "image_search index answered");
        eq(bix.imageSearchCalls, 1, "image_search index called");
        eq(bix.lastImageIndex, 2, "image_search index passed through");
        check(AgentPrompt.SYSTEM.contains("按对话里图片出现顺序传 index"), "prompt: history image index hint");
        check(AgentPrompt.SYSTEM.contains("不要再调用 image_search"), "prompt: no retry when image missing");
        check(AgentPrompt.SYSTEM.contains("也不要用 open 去搜索别的文字内容"), "prompt: no pivot to web search");
        check(AgentPrompt.SYSTEM.contains("直接调用 answer 如实报告结果"), "prompt: report directly via answer");
        check(AgentPrompt.SYSTEM.contains("请重新发一张图片"), "prompt: ask user resend image");
        boolean hasIndexParam = false;
        for (Map<String, Object> def : AgentTools.definitions()) {
            Map<?, ?> f = (Map<?, ?>) ((Map<?, ?>) def).get("function");
            if ("image_search".equals(String.valueOf(f.get("name")))) {
                Map<?, ?> params = (Map<?, ?>) f.get("parameters");
                Map<?, ?> props = (Map<?, ?>) params.get("properties");
                hasIndexParam = props != null && props.containsKey("index");
                Object req = params.get("required");
                check(req == null || !String.valueOf(req).contains("index"), "image_search index optional");
            }
        }
        check(hasIndexParam, "image_search schema has index");
        // 旧图片不随历史消息重复发给模型（省 token），但 imageFiles 引用保留
        ScriptTransport t2 = new ScriptTransport(toolResp("t2a", "answer", "{\"text\":\"ok\"}"));
        AgentSession.Chat chat2 = new AgentSession.Chat();
        AgentSession.turn(chat2, q, "", null, imgs, cfg, new MockBrowser(),
                new ScriptTransport(toolResp("h1", "answer", "{\"text\":\"first\"}")), null);
        AgentSession.turn(chat2, q, "再说说", null, cfg, new MockBrowser(), t2, null);
        check(t2.bodies.get(0).contains("用户的新消息：再说说"), "second turn sent");
        check(!t2.bodies.get(0).contains("image_url"), "older turn images dropped from later requests");
        // 持久化：图片 base64 不进会话文件，只记张数；侧存 img/<id>/1.jpg 可再取回
        try {
            java.io.File dir = new java.io.File(System.getProperty("java.io.tmpdir"), "fr-chat-img-" + System.nanoTime());
            ChatStore cs = new ChatStore(dir);
            ChatStore.Session s = new ChatStore.Session();
            s.id = "img1";
            s.title = "看图";
            s.messages.add(AiClient.Message.system("sys"));
            String tiny = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(new byte[]{1, 2, 3, 4});
            s.messages.add(AiClient.Message.user("这是什么书", java.util.Collections.singletonList(tiny)));
            boolean saved = cs.save(s);
            check(saved, "image chat save");
            java.io.File f = new java.io.File(dir, "img1.json");
            String txt = new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8);
            check(!txt.contains("AQIDBA"), "image chat file has no base64");
            check(txt.contains("image_files"), "image chat stores side file refs");
            java.io.File side = new java.io.File(new java.io.File(new java.io.File(dir, "img"), "img1"), "1.jpg");
            check(side.isFile(), "side image file written");
            ChatStore.Session back = cs.load("img1");
            check(back != null && back.messages.size() == 2, "image chat reload count");
            eq(back.messages.get(1).content, "这是什么书", "image chat reload content");
            check(back.messages.get(1).images.isEmpty(), "image chat reload drops inline images");
            eq(back.messages.get(1).imageFiles.size(), 1, "image chat reload keeps imageFiles");
            eq(back.messages.get(1).imageFiles.get(0), "1.jpg", "image chat imageFiles name");
            String du = cs.imageDataUrl("img1", "1.jpg");
            check(du.startsWith("data:image/") && du.endsWith("AQIDBA=="), "image chat side image readable back: " + du);
            check(cs.imageDataUrl("img1", "../img1.json").isEmpty(), "image chat rejects path traversal");
            // 用户气泡的图片只在内存里画：行的 images 不写进会话文件，重开清空（由消息侧存恢复）
            ChatStore.Session s3 = new ChatStore.Session();
            s3.id = "img3";
            AgentTranscript.Row ur = new AgentTranscript.Row();
            ur.id = 1;
            ur.kind = AgentTranscript.KIND_USER;
            ur.text = "看图";
            ur.images.add(tiny);
            s3.rows.add(ur);
            check(cs.save(s3), "row image session save");
            String t3 = new String(java.nio.file.Files.readAllBytes(new java.io.File(dir, "img3.json").toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
            check(!t3.contains("AQIDBA"), "row images not persisted");
            ChatStore.Session b3 = cs.load("img3");
            check(b3 != null && b3.rows.size() == 1 && b3.rows.get(0).images.isEmpty(), "row images empty after reload");
            cs.delete("img1");
            check(!side.exists(), "image chat delete removes images");
            // 旧消息 images 被清掉但 imageFiles 仍在 → 再存不会丢引用、也不重复写文件
            ChatStore.Session s2 = new ChatStore.Session();
            s2.id = "img2";
            AiClient.Message m2 = AiClient.Message.user("看图2", java.util.Collections.singletonList(tiny));
            s2.messages.add(m2);
            cs.save(s2);
            m2.images.clear();
            check(cs.save(s2), "image chat resave without inline images ok");
            ChatStore.Session back2 = cs.load("img2");
            check(back2 != null && back2.messages.get(0).imageFiles.size() == 1, "image chat refs survive image clearing");
        } catch (Throwable t) {
            check(false, "image chat persistence threw " + t);
        }
    }

    private static void messageEditing() {
        // 内部 user 消息（bootstrap / 请继续 提醒）标 internal：编辑消息重发、按序号找历史消息时跳过
        AiConfig cfg = new AiConfig();
        cfg.apiKey = "k";
        BookQuery q = BookQuery.parse("三体");
        AgentSession.Chat chatI = new AgentSession.Chat();
        // 用「空回复」（没内容也没工具调用）触发一次「请继续」nudge，验证 internal 标记；文字回复不再触发 nudge
        ScriptTransport ti0 = new ScriptTransport(textResp(""),
                toolResp("n1", "answer", "{\"text\":\"ok\"}"));
        AgentSession.turn(chatI, q, "问题", "用户已在浏览器页面完成操作（bootstrap）", cfg,
                new MockBrowser(), ti0, null);
        int userMsgs = 0, internalMsgs = 0, realMsgs = 0;
        for (AiClient.Message m : chatI.history) {
            if (!"user".equals(m.role)) continue;
            userMsgs++;
            if (m.internal) internalMsgs++;
            else realMsgs++;
        }
        eq(userMsgs, 3, "internal: real + bootstrap + nudge");
        eq(internalMsgs, 2, "internal: bootstrap & nudge flagged");
        eq(realMsgs, 1, "internal: one real user message");
        check(!ti0.bodies.get(0).contains("\"internal\""), "internal flag not sent to model");
        // ChatStore 持久化 internal 标记
        try {
            java.io.File dir = new java.io.File(System.getProperty("java.io.tmpdir"), "fr-chat-int-" + System.nanoTime());
            ChatStore cs = new ChatStore(dir);
            ChatStore.Session s = new ChatStore.Session();
            s.id = "i1";
            s.messages.addAll(chatI.history);
            check(cs.save(s), "internal chat save");
            ChatStore.Session back = cs.load("i1");
            int backInternal = 0;
            for (AiClient.Message m : back.messages) if (m.internal) backInternal++;
            eq(backInternal, 2, "internal flag roundtrip");
            dir.delete();
        } catch (Throwable t) {
            check(false, "internal chat persistence threw " + t);
        }
    }

    private static void userAgents() {
        eq(UserAgents.resolve(UserAgents.MODE_MOBILE, "ignored"), UserAgents.MOBILE, "ua mobile default");
        eq(UserAgents.resolve(null, null), UserAgents.MOBILE, "ua null falls back mobile");
        eq(UserAgents.resolve("weird", "x"), UserAgents.MOBILE, "ua unknown falls back mobile");
        String desk = UserAgents.resolve(UserAgents.MODE_DESKTOP, "");
        check(desk.contains("Windows NT") && !desk.contains("Mobile"), "ua desktop is desktop chrome");
        eq(UserAgents.resolve(UserAgents.MODE_CUSTOM, "  MyUA/1.0 "), "MyUA/1.0", "ua custom trimmed");
        eq(UserAgents.resolve(UserAgents.MODE_CUSTOM, "   "), UserAgents.MOBILE, "ua blank custom falls back mobile");
        eq(UserAgents.label(UserAgents.MODE_MOBILE), "手机（Android Chrome）", "ua label mobile");
        eq(UserAgents.label(UserAgents.MODE_DESKTOP), "桌面（Windows Chrome）", "ua label desktop");
        eq(UserAgents.label(UserAgents.MODE_CUSTOM), "自定义", "ua label custom");
    }

    private static void passageLookup() {
        check(AgentPrompt.SYSTEM.contains("先与用户正常对话"), "prompt: passage lookup converse first");
        check(AgentPrompt.SYSTEM.contains("诗词") && AgentPrompt.SYSTEM.contains("引文"), "prompt: poetry/quote examples");
        check(AgentPrompt.SYSTEM.contains("不要进入找书下载流程") && AgentPrompt.SYSTEM.contains("下载意图"), "prompt: wait for explicit download intent");
        check(AgentPrompt.SYSTEM.contains("问一句「需要帮你找这本书的可下载文本吗？」"), "prompt: asks whether to download");

        check(AgentPrompt.looksLikePassageQuery("落霞与孤鹜齐飞，秋水共长天一色"), "passage: classical couplet");
        check(AgentPrompt.looksLikePassageQuery("这句出自哪本书"), "passage: source question");
        check(AgentPrompt.looksLikePassageQuery("“人生若只如初见”"), "passage: quoted line");
        check(!AgentPrompt.looksLikePassageQuery("三体"), "passage: short title no");
        check(!AgentPrompt.looksLikePassageQuery("《三体》"), "passage: book marks no");
        check(!AgentPrompt.looksLikePassageQuery("Pride and Prejudice"), "passage: english title no");
        check(AgentPrompt.looksLikePassageQuery("The quick brown fox jumps over the lazy dog"), "passage: long english sentence");

        check(AgentPrompt.looksLikeDownloadConfirm("要"), "confirm: 要");
        check(AgentPrompt.looksLikeDownloadConfirm("下载吧"), "confirm: 下载吧");
        check(AgentPrompt.looksLikeDownloadConfirm("帮我找一下这本书的 txt"), "confirm: find this book txt");
        check(AgentPrompt.looksLikeDownloadConfirm("那帮我找 txt"), "confirm: then find txt");
        check(!AgentPrompt.looksLikeDownloadConfirm("红楼梦"), "confirm: title no");
        check(!AgentPrompt.looksLikeDownloadConfirm("三体"), "confirm: bare title no");
        check(!AgentPrompt.looksLikeDownloadConfirm("换一本轻松点的"), "confirm: preference follow-up no");

        BookQuery q = BookQuery.parse("落霞与孤鹜齐飞");
        String goal = AgentPrompt.userGoal(q, "落霞与孤鹜齐飞");
        check(goal.contains("像一句诗词/引文/书中片段") || goal.contains("诗词/引文"), "passage goal hint");
        check(goal.contains("按规则 C") && goal.contains("answer") && goal.contains("正常对话"), "passage goal answer first");
        check(goal.contains("不要进入找书下载流程") && !goal.contains("请开始搜索"), "passage goal not download first");
        String qgoal = AgentPrompt.userGoal(q, "这句出自哪本书");
        check(qgoal.contains("按规则 C") && qgoal.contains("不要进入找书下载流程"), "source question goal rule C");
        String fup = AgentPrompt.followUp(q, "这句出自哪本书");
        check(fup.contains("按规则 C") && fup.contains("answer") && fup.contains("不要进入找书下载流程")
                && fup.contains("不要 finish"), "passage followUp rule C");
        String yes = AgentPrompt.followUp(q, "要");
        check(yes.contains("承接上一轮") && yes.contains("开始搜索可下载来源并 finish"), "confirm followUp starts download");
        check(!yes.contains("可能的书名"), "confirm followUp no bogus title line");
        String find = AgentPrompt.followUp(q, "帮我找一下这本书的 txt");
        check(find.contains("承接上一轮") && find.contains("开始搜索"), "find followUp starts download");
        // 明确书名的正常找书不受影响
        String normal = AgentPrompt.userGoal(BookQuery.parse("《三体》 刘慈欣"), "《三体》 刘慈欣");
        check(normal.contains("书名：三体") && normal.contains("请开始搜索"), "explicit book still search flow");
    }

    private static void autoExcerpt() {
        check(AgentPrompt.SYSTEM.contains("excerpt") && AgentPrompt.SYSTEM.contains("自动摘抄"), "prompt: auto excerpt rule");
        check(AgentPrompt.SYSTEM.contains("没有用户界面"), "prompt: excerpt has no UI");
        check(AgentPrompt.SYSTEM.contains("尊重版权") && AgentPrompt.SYSTEM.contains("整章/整页照抄"),
                "prompt: excerpt copyright limits");
        check(AgentPrompt.SYSTEM.contains("Download/FreeReader/摘抄/"), "prompt: excerpt local path");
        check(!AgentPrompt.SYSTEM.contains("下载/FreeReader/摘抄"), "prompt: no confusing relative 下载/ path");
        check(AgentPrompt.SYSTEM.contains("绝对路径") && AgentPrompt.SYSTEM.contains("书架「导入」"),
                "prompt: report absolute path + import hint");
        check(AgentPrompt.SYSTEM.contains("不同会话") && AgentPrompt.SYSTEM.contains("会话时间标签"),
                "prompt: per-session excerpt files");
        boolean hasExcerptTool = false;
        for (Map<String, Object> d : AgentTools.definitions()) {
            if (!"excerpt".equals(Json.firstString(d, "function.name"))) continue;
            hasExcerptTool = true;
            check(Json.firstString(d, "function.parameters.properties.text.description").contains("600"),
                    "excerpt schema text limit");
            check(Json.firstString(d, "function.description").contains("不需要用户界面"), "excerpt tool no UI");
            List<Object> required = Json.select(d, "function.parameters.required[]");
            check(required.contains("text"), "excerpt requires text");
        }
        check(hasExcerptTool, "excerpt tool defined");

        check(AgentPrompt.looksLikeExcerptRequest("帮我摘抄这句"), "excerpt request: 摘抄");
        check(AgentPrompt.looksLikeExcerptRequest("把这段摘录下来"), "excerpt request: 摘录");
        check(AgentPrompt.looksLikeExcerptRequest("收藏这句"), "excerpt request: 收藏");
        check(!AgentPrompt.looksLikeExcerptRequest("三体"), "excerpt request: title no");
        check(!AgentPrompt.looksLikeExcerptRequest("下载这本书"), "excerpt request: download no");
        check(!AgentPrompt.looksLikeExcerptRequest(""), "excerpt request: empty no");
        check(AgentPrompt.excerptHint().contains("excerpt") && AgentPrompt.excerptHint().contains("600"),
                "excerpt hint names tool and limit");

        AiConfig cfg = new AiConfig();
        cfg.apiKey = "k";
        final List<String> saved = new ArrayList<>();
        AgentSession.ExcerptSink sink = (text, book, author, note) -> {
            saved.add(text + "|" + book + "|" + author + "|" + note);
            return "{\"ok\":true,\"message\":\"已摘抄\"}";
        };
        // 阅读正文页 → 模型自己调用 excerpt 摘抄 → answer 收尾
        ScriptTransport t = new ScriptTransport(
                toolResp("c1", "open", "{\"url\":\"https://www.shuge.org/ebook/san-ti/\"}"),
                toolResp("c2", "excerpt", "{\"text\":\"夜色如墨，风从窗缝里钻进来。\",\"book\":\"三体\",\"author\":\"刘慈欣\",\"note\":\"开篇\"}"),
                toolResp("c3", "answer", "{\"text\":\"已摘抄 1 段到本地（Download/FreeReader/摘抄/）。\"}"));
        MockBrowser b = new MockBrowser();
        b.snapshots.add("{\"title\":\"三体 - 书格\",\"url\":\"https://www.shuge.org/ebook/san-ti/\",\"text\":\"夜色如墨。\",\"links\":[]}");
        AgentSession.Outcome o = AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, b, t, null, sink);
        eq(o.status, "ANSWERED", "excerpt scenario status");
        eq(saved.size(), 1, "excerpt sink called once");
        eq(saved.get(0), "夜色如墨，风从窗缝里钻进来。|三体|刘慈欣|开篇", "excerpt sink args");
        check(t.bodies.get(1).contains("excerpt") && t.bodies.get(1).contains("已摘抄"),
                "excerpt tool call and result in history");

        // 没有 sink（不支持摘抄）时给模型错误，不崩
        ScriptTransport t2 = new ScriptTransport(
                toolResp("c1", "excerpt", "{\"text\":\"短句\"}"),
                toolResp("c2", "answer", "{\"text\":\"好\"}"));
        AgentSession.Outcome o2 = AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, new MockBrowser(), t2, null);
        eq(o2.status, "ANSWERED", "excerpt without sink still finishes");
        check(t2.bodies.get(1).contains("不支持摘抄"), "excerpt without sink error to model");

        // 超长摘抄被拒（尊重版权，sink 不被调用）
        final int[] calls = {0};
        AgentSession.ExcerptSink sink2 = (text, book, author, note) -> {
            calls[0]++;
            return "{\"ok\":true}";
        };
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 700; i++) big.append('字');
        ScriptTransport t3 = new ScriptTransport(
                toolResp("c1", "excerpt", "{\"text\":\"" + big + "\"}"),
                toolResp("c2", "answer", "{\"text\":\"太长了\"}"));
        AgentSession.Outcome o3 = AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, new MockBrowser(), t3, null, sink2);
        eq(o3.status, "ANSWERED", "overlong excerpt continues");
        eq(calls[0], 0, "overlong excerpt rejected before sink");
        check(t3.bodies.get(1).contains("最多 600 字"), "overlong excerpt error states limit");

        // 空 text 被拒
        ScriptTransport t3b = new ScriptTransport(
                toolResp("c1", "excerpt", "{\"text\":\"  \"}"),
                toolResp("c2", "answer", "{\"text\":\"空\"}"));
        AgentSession.Outcome o3b = AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, new MockBrowser(), t3b, null, sink2);
        eq(o3b.status, "ANSWERED", "empty excerpt continues");
        eq(calls[0], 0, "empty excerpt rejected before sink");

        // 用户要求摘抄时，用户消息带规则 D 提示
        ScriptTransport t4 = new ScriptTransport(toolResp("c1", "answer", "{\"text\":\"好\"}"));
        AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("帮我摘抄《三体》这段"), "帮我摘抄《三体》这段",
                null, null, cfg, new MockBrowser(), t4, null, sink);
        check(t4.bodies.get(0).contains("按规则 D") && t4.bodies.get(0).contains("excerpt"),
                "excerpt request adds hint to user message");

        // 普通找书消息不带摘抄提示
        ScriptTransport t5 = new ScriptTransport(toolResp("c1", "answer", "{\"text\":\"好\"}"));
        AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("《三体》 刘慈欣"), "《三体》 刘慈欣",
                null, null, cfg, new MockBrowser(), t5, null, sink);
        check(!t5.bodies.get(0).contains("按规则 D"), "normal book message has no excerpt hint");

        // 摘抄工具行标题
        eq(AgentTranscript.activityLabel("excerpt"), "摘抄到本地", "transcript activity label");
        check(AgentTranscript.toolTitle("excerpt", "{\"text\":\"夜色如墨，风从窗缝里钻进来。\",\"book\":\"三体\"}")
                .contains("摘抄「") && AgentTranscript.toolTitle("excerpt", "{\"text\":\"夜色如墨，风从窗缝里钻进来。\",\"book\":\"三体\"}")
                .contains("《三体》"), "transcript tool title");

        // 续抄/编辑/回看（第二版：原文分散多页）
        check(AgentPrompt.SYSTEM.contains("read_excerpts") && AgentPrompt.SYSTEM.contains("edit_excerpt"),
                "prompt: review/edit tools listed");
        check(AgentPrompt.SYSTEM.contains("按书名归到同一份") && AgentPrompt.SYSTEM.contains("append"),
                "prompt: book grouping + append continuation");
        check(AgentPrompt.SYSTEM.contains("review 文件内容") && AgentPrompt.SYSTEM.contains("delete=true"),
                "prompt: review + delete");
        eq(AgentTranscript.activityLabel("read_excerpts"), "回看摘抄文件", "transcript read label");
        eq(AgentTranscript.activityLabel("edit_excerpt"), "编辑摘抄文件", "transcript edit label");
        eq(AgentTranscript.toolTitle("read_excerpts", "{}"), "列出摘抄文件", "transcript read title list");
        check(AgentTranscript.toolTitle("read_excerpts", "{\"book\":\"三体\",\"index\":2}").contains("回看《三体》")
                && AgentTranscript.toolTitle("read_excerpts", "{\"book\":\"三体\",\"index\":2}").contains("#2"),
                "transcript read title one");
        check(AgentTranscript.toolTitle("edit_excerpt", "{\"book\":\"三体\",\"index\":1,\"append\":\"x\"}")
                .equals("编辑摘抄 #1 · 《三体》"), "transcript edit title");
        check(AgentTranscript.toolTitle("edit_excerpt", "{\"book\":\"三体\",\"index\":1,\"delete\":true}")
                .equals("删除摘抄 #1 · 《三体》"), "transcript delete title");

        final List<String> reviewed = new ArrayList<>();
        final List<String> edited = new ArrayList<>();
        AgentSession.ExcerptSink sink3 = new AgentSession.ExcerptSink() {
            @Override
            public String save(String text, String book, String author, String note) {
                return "{\"ok\":true,\"message\":\"已摘抄\"}";
            }

            @Override
            public String review(String selector, int index) {
                reviewed.add(selector + "|" + index);
                return "{\"ok\":true,\"file\":\"三体-摘抄.md\",\"count\":1,\"entries\":[{\"index\":1,\"text\":\"第一页的半句\"}]}";
            }

            @Override
            public String edit(String selector, int index, String text, String append, String note, boolean delete) {
                edited.add(selector + "|" + index + "|" + text + "|" + append + "|" + note + "|" + delete);
                return "{\"ok\":true,\"message\":\"已更新第 " + index + " 条\"}";
            }
        };
        // 脚本：excerpt 摘第一页 → edit_excerpt append 接第二页 → read_excerpts 回看 → answer
        ScriptTransport t6 = new ScriptTransport(
                toolResp("e1", "excerpt", "{\"text\":\"第一页的半句\",\"book\":\"三体\"}"),
                toolResp("e2", "edit_excerpt", "{\"book\":\"三体\",\"index\":1,\"append\":\"，第二页的续句。\"}"),
                toolResp("e3", "read_excerpts", "{\"book\":\"三体\"}"),
                toolResp("e4", "answer", "{\"text\":\"已摘抄并续写 1 段到本地。\"}"));
        AgentSession.Outcome o6 = AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, new MockBrowser(), t6, null, sink3);
        eq(o6.status, "ANSWERED", "edit scenario status");
        eq(edited.size(), 1, "edit sink called once");
        eq(edited.get(0), "三体|1||，第二页的续句。||false", "edit sink args");
        eq(reviewed.size(), 1, "review sink called once");
        eq(reviewed.get(0), "三体|0", "review sink args");
        check(t6.bodies.get(3).contains("三体-摘抄.md") && t6.bodies.get(3).contains("第一页的半句"),
                "review result returned to model");
        check(t6.bodies.get(2).contains("已更新第 1 条"), "edit result returned to model");

        // 参数校验：缺 book / index / 空修改 / text 超长 都直接报错，不调用 sink
        final int[] editCalls = {0};
        AgentSession.ExcerptSink sink4 = new AgentSession.ExcerptSink() {
            @Override
            public String save(String text, String book, String author, String note) {
                return "{\"ok\":true}";
            }

            @Override
            public String edit(String selector, int index, String text, String append, String note, boolean delete) {
                editCalls[0]++;
                return "{\"ok\":true}";
            }
        };
        ScriptTransport t7 = new ScriptTransport(
                toolResp("x1", "edit_excerpt", "{\"index\":1,\"append\":\"x\"}"),
                toolResp("x2", "edit_excerpt", "{\"book\":\"三体\"}"),
                toolResp("x3", "edit_excerpt", "{\"book\":\"三体\",\"index\":1}"),
                toolResp("x4", "edit_excerpt", "{\"book\":\"三体\",\"index\":1,\"text\":\"" + big + "\"}"),
                toolResp("x5", "answer", "{\"text\":\"好\"}"));
        AgentSession.Outcome o7 = AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, new MockBrowser(), t7, null, sink4);
        eq(o7.status, "ANSWERED", "edit validation continues");
        eq(editCalls[0], 0, "invalid edit never reaches sink");
        check(t7.bodies.get(1).contains("缺少 book"), "edit missing book error");
        check(t7.bodies.get(2).contains("index 必须是正整数"), "edit bad index error");
        check(t7.bodies.get(3).contains("没有要修改的内容"), "edit empty change error");
        check(t7.bodies.get(4).contains("最多 600 字"), "edit overlong text error");

        // 没传 sink 时 read_excerpts / edit_excerpt 也返回错误
        ScriptTransport t8 = new ScriptTransport(
                toolResp("r1", "read_excerpts", "{}"),
                toolResp("r2", "edit_excerpt", "{\"book\":\"三体\",\"index\":1,\"note\":\"x\"}"),
                toolResp("r3", "answer", "{\"text\":\"好\"}"));
        AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, new MockBrowser(), t8, null);
        check(t8.bodies.get(1).contains("不支持摘抄"), "read without sink error");
        check(t8.bodies.get(2).contains("不支持摘抄"), "edit without sink error");

        // 用户要摘抄时提示里提到续抄/回看工具
        check(AgentPrompt.excerptHint().contains("edit_excerpt") && AgentPrompt.excerptHint().contains("read_excerpts"),
                "excerpt hint mentions edit/review");

        excerptParts(cfg);
    }

    /** 整书分段抄录（page_read / excerpt_page / excerpt_part / excerpt_status / excerpt_merge）+ 上下文压缩/剔除。 */
    private static void excerptParts(AiConfig cfg) {
        check(AgentPrompt.SYSTEM.contains("excerpt_page") && AgentPrompt.SYSTEM.contains("excerpt_status")
                && AgentPrompt.SYSTEM.contains("excerpt_merge") && AgentPrompt.SYSTEM.contains("excerpt_part")
                && AgentPrompt.SYSTEM.contains("page_read"),
                "prompt: segmented copy tools listed");
        check(AgentPrompt.SYSTEM.contains("整书/长文抄录") && AgentPrompt.SYSTEM.contains("分段抄录"),
                "prompt: whole-book segmented rule");
        check(AgentPrompt.SYSTEM.contains("你负责判断哪些是书籍正文")
                && AgentPrompt.SYSTEM.contains("系统负责原样抄原文"), "prompt: AI judges / system copies");
        check(AgentPrompt.SYSTEM.contains("pageDone") && AgentPrompt.SYSTEM.contains("nextOffset")
                && AgentPrompt.SYSTEM.contains("<书名>-抄录.md"), "prompt: copy loop + merged file");
        check(AgentPrompt.SYSTEM.contains("不耗输出 token") && AgentPrompt.SYSTEM.contains("从上下文移除")
                && AgentPrompt.SYSTEM.contains("不会耗尽上下文"), "prompt: context eviction guidance");

        boolean hasPage = false, hasPart = false, hasStatus = false, hasMerge = false, hasPageRead = false;
        for (Map<String, Object> d : AgentTools.definitions()) {
            String n = Json.firstString(d, "function.name");
            if ("excerpt_page".equals(n)) {
                hasPage = true;
                check(Json.firstString(d, "function.parameters.properties.book.description").contains("书"),
                        "excerpt_page book param");
                check(Json.select(d, "function.parameters.required[]").contains("book"), "excerpt_page requires book");
                check(Json.firstString(d, "function.description").contains("不占上下文"),
                        "excerpt_page describes context saving");
                check(Json.firstString(d, "function.parameters.properties.from.description").contains("段"),
                        "excerpt_page from paragraph param");
            }
            if ("page_read".equals(n)) {
                hasPageRead = true;
                check(Json.firstString(d, "function.description").contains("excerpt_page"),
                        "page_read points to excerpt_page");
                check(Json.firstString(d, "function.description").contains("从上下文移除"),
                        "page_read mentions eviction");
            }
            if ("excerpt_part".equals(n)) {
                hasPart = true;
                check(Json.firstString(d, "function.description").contains("3000")
                        && Json.firstString(d, "function.description").contains("自动拆成多段"),
                        "excerpt_part mentions 3000 auto-split");
                check(Json.select(d, "function.parameters.required[]").contains("text"), "excerpt_part requires text");
            }
            if ("excerpt_status".equals(n)) hasStatus = true;
            if ("excerpt_merge".equals(n)) {
                hasMerge = true;
                check(Json.select(d, "function.parameters.required[]").contains("book"), "excerpt_merge requires book");
            }
        }
        check(hasPage && hasPart && hasStatus && hasMerge && hasPageRead, "segmented copy tools defined");

        eq(AgentTranscript.activityLabel("excerpt_page"), "分段抄录页面", "transcript excerpt_page label");
        eq(AgentTranscript.activityLabel("page_read"), "读取页面段落", "transcript page_read label");
        eq(AgentTranscript.activityLabel("excerpt_part"), "分段摘抄存储", "transcript excerpt_part label");
        eq(AgentTranscript.activityLabel("excerpt_status"), "查看抄录进度", "transcript excerpt_status label");
        eq(AgentTranscript.activityLabel("excerpt_merge"), "合并抄录分段", "transcript excerpt_merge label");
        eq(AgentTranscript.toolTitle("excerpt_page", "{\"book\":\"三体\",\"offset\":0}"), "抄录《三体》 @0",
                "transcript excerpt_page title");
        eq(AgentTranscript.toolTitle("excerpt_page", "{\"book\":\"三体\",\"from\":2,\"to\":9}"), "抄录《三体》第 2–9 段",
                "transcript excerpt_page para title");
        eq(AgentTranscript.toolTitle("excerpt_page", "{\"book\":\"三体\",\"from\":2}"), "抄录《三体》第 2 段",
                "transcript excerpt_page single para title");
        eq(AgentTranscript.toolTitle("page_read", "{}"), "读取页面段落 #1", "transcript page_read title");
        eq(AgentTranscript.toolTitle("page_read", "{\"from\":21,\"count\":10}"), "读取页面段落 #21（10 段）",
                "transcript page_read from/count title");
        check(AgentTranscript.toolTitle("excerpt_part", "{\"book\":\"三体\",\"text\":\"一二三\"}")
                .contains("分段摘抄《三体》") && AgentTranscript.toolTitle("excerpt_part", "{\"book\":\"三体\",\"text\":\"一二三\"}")
                .contains("3 字"), "transcript excerpt_part title");
        eq(AgentTranscript.toolTitle("excerpt_status", "{}"), "列出分段抄录", "transcript excerpt_status list title");
        eq(AgentTranscript.toolTitle("excerpt_status", "{\"book\":\"三体\"}"), "查看《三体》分段进度",
                "transcript excerpt_status title");
        eq(AgentTranscript.toolTitle("excerpt_merge", "{\"book\":\"三体\"}"), "合并《三体》抄录分段",
                "transcript excerpt_merge title");

        // 脚本化分段流程：open 阅读页 → excerpt_page ×2 → excerpt_status → excerpt_merge → answer
        final List<String> calls = new ArrayList<>();
        AgentSession.ExcerptSink sink = new AgentSession.ExcerptSink() {
            @Override
            public String save(String text, String book, String author, String note) {
                return "{\"ok\":true}";
            }

            @Override
            public String copyPage(String book, String author, int offset, int length) {
                calls.add("copyPage|" + book + "|" + author + "|" + offset + "|" + length);
                return "{\"ok\":true,\"seq\":" + (offset == 0 ? 1 : 2) + ",\"nextOffset\":" + (offset + length)
                        + ",\"pageDone\":" + (offset > 0) + "}";
            }

            @Override
            public String addPart(String book, String author, String text) {
                calls.add("addPart|" + book + "|" + author + "|" + text.length());
                return "{\"ok\":true,\"seq\":1}";
            }

            @Override
            public String partsStatus(String book) {
                calls.add("status|" + book);
                return "{\"ok\":true,\"book\":\"三体\",\"parts\":2,\"complete\":true,\"missing\":[]}";
            }

            @Override
            public String mergeParts(String book, int expectedChars, int expectedParts) {
                calls.add("merge|" + book + "|" + expectedChars + "|" + expectedParts);
                return "{\"ok\":true,\"book\":\"三体\",\"parts\":2,\"chars\":3000,\"file\":\"Download/FreeReader/摘抄/三体-抄录.md\"}";
            }
        };
        ScriptTransport t = new ScriptTransport(
                toolResp("p1", "open", "{\"url\":\"https://www.shuge.org/read/1\"}"),
                toolResp("p2", "excerpt_page", "{\"book\":\"三体\",\"author\":\"刘慈欣\",\"offset\":0}"),
                toolResp("p3", "excerpt_page", "{\"book\":\"三体\",\"offset\":1500,\"length\":2000}"),
                toolResp("p4", "excerpt_status", "{\"book\":\"三体\"}"),
                toolResp("p5", "excerpt_merge", "{\"book\":\"三体\",\"expected_parts\":2}"),
                toolResp("p6", "answer", "{\"text\":\"已分段抄录 2 段并合并\"}"));
        MockBrowser b = new MockBrowser();
        b.snapshots.add("{\"title\":\"三体 在线阅读\",\"url\":\"https://www.shuge.org/read/1\",\"text\":\"正文\",\"links\":[]}");
        AgentSession.Outcome o = AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, b, t, null, sink);
        eq(o.status, "ANSWERED", "copy flow status");
        eq(calls.size(), 4, "copy flow sink calls");
        eq(calls.get(0), "copyPage|三体|刘慈欣|0|1500", "copyPage default length 1500");
        eq(calls.get(1), "copyPage|三体||1500|2000", "copyPage explicit offset/length");
        eq(calls.get(2), "status|三体", "partsStatus called");
        eq(calls.get(3), "merge|三体|0|2", "mergeParts expected_parts");
        check(t.bodies.get(3).contains("pageDone") && t.bodies.get(3).contains("nextOffset"),
                "copy result returned to model");

        // 参数校验：缺 book / 负 offset / 空 text / 超长 text / merge 缺 book 都在 dispatch 就报错，不调 sink
        final int[] sinkCalls = {0};
        AgentSession.ExcerptSink sink2 = new AgentSession.ExcerptSink() {
            @Override
            public String save(String text, String book, String author, String note) {
                return "{\"ok\":true}";
            }

            @Override
            public String copyPage(String book, String author, int offset, int length) {
                sinkCalls[0]++;
                return "{\"ok\":true}";
            }

            @Override
            public String addPart(String book, String author, String text) {
                sinkCalls[0]++;
                return "{\"ok\":true}";
            }

            @Override
            public String partsStatus(String book) {
                sinkCalls[0]++;
                return "{\"ok\":true}";
            }

            @Override
            public String mergeParts(String book, int expectedChars, int expectedParts) {
                sinkCalls[0]++;
                return "{\"ok\":true}";
            }
        };
        StringBuilder longPart = new StringBuilder();
        for (int i = 0; i <= ExcerptParts.MAX_PART_CHARS; i++) longPart.append('字');
        ScriptTransport tv = new ScriptTransport(
                toolResp("v1", "excerpt_page", "{\"offset\":0}"),
                toolResp("v2", "excerpt_page", "{\"book\":\"三体\",\"offset\":-5}"),
                toolResp("v3", "excerpt_part", "{\"book\":\"三体\",\"text\":\"  \"}"),
                toolResp("v4", "excerpt_part", "{\"book\":\"三体\",\"text\":\"" + longPart + "\"}"),
                toolResp("v5", "excerpt_merge", "{}"),
                toolResp("v6", "answer", "{\"text\":\"好\"}"));
        AgentSession.Outcome ov = AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, new MockBrowser(), tv, null, sink2);
        eq(ov.status, "ANSWERED", "copy validation continues");
        eq(sinkCalls[0], 1, "invalid copy args never reach sink; overlong excerpt_part passes through (sink splits)");
        check(tv.bodies.get(1).contains("缺少 book"), "excerpt_page missing book error");
        check(tv.bodies.get(2).contains("offset 不能为负"), "excerpt_page negative offset error");
        check(tv.bodies.get(3).contains("缺少 text"), "excerpt_part empty text error");
        check(tv.bodies.get(4).contains("\\\"ok\\\":true"), "overlong excerpt_part accepted (not rejected)");
        check(!tv.bodies.get(5).contains("拆成多段分次"), "no overlong rejection leaked to model");
        check(tv.bodies.get(5).contains("缺少 book"), "excerpt_merge missing book error");

        // 没传 sink：4 个新工具都返回不支持
        ScriptTransport tn = new ScriptTransport(
                toolResp("n1", "excerpt_page", "{\"book\":\"三体\"}"),
                toolResp("n2", "excerpt_part", "{\"book\":\"三体\",\"text\":\"短\"}"),
                toolResp("n3", "excerpt_status", "{}"),
                toolResp("n4", "excerpt_merge", "{\"book\":\"三体\"}"),
                toolResp("n5", "answer", "{\"text\":\"好\"}"));
        AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, new MockBrowser(), tn, null);
        check(tn.bodies.get(1).contains("不支持"), "excerpt_page without sink error");
        check(tn.bodies.get(2).contains("不支持"), "excerpt_part without sink error");
        check(tn.bodies.get(3).contains("不支持"), "excerpt_status without sink error");
        check(tn.bodies.get(4).contains("不支持"), "excerpt_merge without sink error");

        // 上下文保护：大段正文参数（excerpt_part text）执行成功后从历史里替换为占位摘要；
        // 失败时保留原文（模型要据此修正重试）
        StringBuilder bigText = new StringBuilder("MARKER_");
        for (int i = 0; i < 500; i++) bigText.append("文字");
        check(bigText.length() > 500, "big excerpt_part text prepared");
        AgentSession.Chat chatC = new AgentSession.Chat();
        ScriptTransport tc = new ScriptTransport(
                toolResp("c1", "excerpt_part", "{\"book\":\"三体\",\"text\":\"" + bigText + "\"}"),
                toolResp("c2", "answer", "{\"text\":\"已保存\"}"));
        AgentSession.ExcerptSink sinkC = new AgentSession.ExcerptSink() {
            @Override
            public String save(String text, String book, String author, String note) {
                return "{\"ok\":true}";
            }

            @Override
            public String addPart(String book, String author, String text) {
                return "{\"ok\":true,\"message\":\"已存第 1 段\"}";
            }
        };
        AgentSession.Outcome oc = AgentSession.turn(chatC, BookQuery.parse("三体"), "三体",
                null, null, cfg, new MockBrowser(), tc, null, sinkC);
        eq(oc.status, "ANSWERED", "compaction flow status");
        check(tc.bodies.get(1).contains("已存第 1 段"), "part result returned to model");
        check(!tc.bodies.get(1).contains("MARKER_"), "large excerpt_part text compacted out of history");
        check(tc.bodies.get(1).contains("上下文里已省略"), "compaction placeholder in history");
        int largeArgs = 0;
        for (AiClient.Message m : chatC.history) {
            for (AiClient.ToolCall call : m.toolCalls) {
                if (call.arguments != null && call.arguments.length() > 400) largeArgs++;
            }
        }
        eq(largeArgs, 0, "history tool args compacted");

        AgentSession.Chat chatE = new AgentSession.Chat();
        ScriptTransport te = new ScriptTransport(
                toolResp("e1", "excerpt_part", "{\"book\":\"三体\",\"text\":\"" + bigText + "\"}"),
                toolResp("e2", "answer", "{\"text\":\"好\"}"));
        AgentSession.ExcerptSink sinkE = new AgentSession.ExcerptSink() {
            @Override
            public String save(String text, String book, String author, String note) {
                return "{\"ok\":true}";
            }

            @Override
            public String addPart(String book, String author, String text) {
                return "{\"ok\":false,\"error\":\"保存失败\"}";
            }
        };
        AgentSession.turn(chatE, BookQuery.parse("三体"), "三体", null, null, cfg, new MockBrowser(), te, null, sinkE);
        check(te.bodies.get(1).contains("MARKER_"), "failed part keeps text in history for retry");

        // 方案 B：AI 用 page_read 看段落判定正文 → excerpt_page(from,to) 系统原样抄原文；
        // 抄录成功后 page_read 段落文本 + 快照正文从历史移除（只剩抽取记录），但不影响翻页链接
        final List<String> paraCalls = new ArrayList<>();
        AgentSession.ExcerptSink paraSink = new AgentSession.ExcerptSink() {
            @Override
            public String save(String text, String book, String author, String note) {
                return "{\"ok\":true}";
            }

            @Override
            public String readPage(int from, int count) {
                paraCalls.add("read|" + from + "|" + count);
                return "{\"ok\":true,\"paraTotal\":20,\"from\":" + from + ",\"to\":" + from + ",\"nextFrom\":" + (from + 1)
                        + ",\"done\":false,\"paragraphs\":[{\"n\":" + from + ",\"chars\":24,"
                        + "\"text\":\"PARA_TEXT_MARKER 站点导航 首页 分类\"}]}";
            }

            @Override
            public String copyPageParas(String book, String author, int from, int to) {
                paraCalls.add("copy|" + book + "|" + author + "|" + from + "|" + to);
                return "{\"ok\":true,\"book\":\"三体\",\"seq\":1,\"chars\":20,\"from\":" + from + ",\"to\":" + to + "}";
            }
        };
        AgentSession.Chat chatEv = new AgentSession.Chat();
        ScriptTransport tEv = new ScriptTransport(
                toolResp("o1", "open", "{\"url\":\"https://www.shuge.org/read/1\"}"),
                toolResp("r1", "page_read", "{\"from\":1,\"count\":20}"),
                toolResp("e1", "excerpt_page", "{\"book\":\"三体\",\"from\":2,\"to\":3}"),
                toolResp("e2", "answer", "{\"text\":\"已抄\"}"));
        MockBrowser bEv = new MockBrowser();
        bEv.snapshots.add("{\"title\":\"三体\",\"url\":\"https://www.shuge.org/read/1\",\"text\":\"SNAP_BODY_MARKER 页面摘要正文\","
                + "\"links\":[{\"i\":1,\"t\":\"下一页\",\"u\":\"https://www.shuge.org/read/2\"}]}");
        AgentSession.Outcome oEv = AgentSession.turn(chatEv, BookQuery.parse("三体"), "三体",
                null, null, cfg, bEv, tEv, null, paraSink);
        eq(oEv.status, "ANSWERED", "para flow status");
        eq(paraCalls.size(), 2, "para flow sink calls");
        eq(paraCalls.get(0), "read|1|20", "page_read args");
        eq(paraCalls.get(1), "copy|三体||2|3", "copyPageParas args");
        String bodyAfterCopy = tEv.bodies.get(3);
        check(!bodyAfterCopy.contains("PARA_TEXT_MARKER"), "page_read paragraph text evicted from context after copy");
        check(!bodyAfterCopy.contains("SNAP_BODY_MARKER"), "snapshot page text evicted from context after copy");
        check(bodyAfterCopy.contains("evicted"), "eviction record present in history");
        check(bodyAfterCopy.contains("\\\"seq\\\":1"), "excerpt record (seq/chars) kept in history");
        check(bodyAfterCopy.contains("下一页") && bodyAfterCopy.contains("shuge.org/read/2"),
                "snapshot links kept after eviction");

        // 跳过/失败不剔除（内容没存下来，模型还要用这段文本）
        AgentSession.ExcerptSink skipSink = new AgentSession.ExcerptSink() {
            @Override
            public String save(String text, String book, String author, String note) {
                return "{\"ok\":true}";
            }

            @Override
            public String readPage(int from, int count) {
                return "{\"ok\":true,\"paraTotal\":20,\"paragraphs\":[{\"n\":1,\"text\":\"PARA_TEXT_MARKER 没抄成的正文\"}]}";
            }

            @Override
            public String copyPageParas(String book, String author, int from, int to) {
                return "{\"ok\":true,\"skipped\":true,\"seq\":1,\"message\":\"已经抄过\"}";
            }
        };
        ScriptTransport tSkip = new ScriptTransport(
                toolResp("r1", "page_read", "{}"),
                toolResp("e1", "excerpt_page", "{\"book\":\"三体\",\"from\":1,\"to\":1}"),
                toolResp("e2", "answer", "{\"text\":\"好\"}"));
        AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, new MockBrowser(), tSkip, null, skipSink);
        check(tSkip.bodies.get(2).contains("PARA_TEXT_MARKER"), "skipped copy does not evict page_read text");

        // page_read 参数默认值/上限 + excerpt_page to<from 校验
        final List<String> readArgs = new ArrayList<>();
        AgentSession.ExcerptSink readSink = new AgentSession.ExcerptSink() {
            @Override
            public String save(String text, String book, String author, String note) {
                return "{\"ok\":true}";
            }

            @Override
            public String readPage(int from, int count) {
                readArgs.add(from + "|" + count);
                return "{\"ok\":true}";
            }
        };
        ScriptTransport tr = new ScriptTransport(
                toolResp("r1", "page_read", "{\"from\":0,\"count\":100}"),
                toolResp("r2", "page_read", "{}"),
                toolResp("e1", "excerpt_page", "{\"book\":\"三体\",\"from\":5,\"to\":2}"),
                toolResp("e2", "answer", "{\"text\":\"好\"}"));
        final int[] copyCalls = {0};
        AgentSession.ExcerptSink badRangeSink = new AgentSession.ExcerptSink() {
            @Override
            public String save(String text, String book, String author, String note) {
                return "{\"ok\":true}";
            }

            @Override
            public String readPage(int from, int count) {
                readArgs.add(from + "|" + count);
                return "{\"ok\":true}";
            }

            @Override
            public String copyPageParas(String book, String author, int from, int to) {
                copyCalls[0]++;
                return "{\"ok\":true}";
            }
        };
        AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"), "三体",
                null, null, cfg, new MockBrowser(), tr, null, badRangeSink);
        eq(readArgs.size(), 2, "page_read called twice");
        eq(readArgs.get(0), "1|40", "page_read defaults: from 1, count clamped to 40");
        eq(readArgs.get(1), "1|20", "page_read defaults: from 1, count 20");
        eq(copyCalls[0], 0, "to<from rejected before sink");
        check(tr.bodies.get(3).contains("to 不能小于 from"), "to<from error message");

        // 摘抄任务步数上限自动放宽 + 到上限 PAUSED（不再报错），提示回「继续」接着抄
        check(AgentPrompt.SYSTEM.contains("摘抄/整书抄录任务最多 " + AiConfig.DEFAULT_MAX_STEPS_EXCERPT + " 步"),
                "prompt: excerpt step budget");
        check(AgentPrompt.looksLikeContinue("继续") && AgentPrompt.looksLikeContinue("继续抄，不找可下载版")
                && AgentPrompt.looksLikeContinue("接着抄"), "looksLikeContinue true");
        check(!AgentPrompt.looksLikeContinue("三体") && !AgentPrompt.looksLikeContinue("帮我找三体"),
                "looksLikeContinue false on normal");
        String contPrompt = AgentPrompt.followUp(BookQuery.parse("继续抄，不找可下载版"), "继续抄，不找可下载版");
        check(contPrompt.contains("excerpt_status") && contPrompt.contains("不要从第一页重头抄"),
                "followUp: continue excerpt hint");
        AiConfig cfgD = new AiConfig();
        AgentSession.Chat chatEx = new AgentSession.Chat();
        check(!AgentSession.isExcerptChat(chatEx), "fresh chat not excerpt");
        AiClient.ToolCall tcEx = new AiClient.ToolCall();
        tcEx.name = "excerpt_page";
        chatEx.history.add(AiClient.Message.assistant("", "", java.util.Collections.singletonList(tcEx)));
        check(AgentSession.isExcerptChat(chatEx), "isExcerptChat detects excerpt tool");
        eq(AgentSession.effectiveMaxSteps(cfgD.maxSteps, "帮我摘抄这句", new AgentSession.Chat(), true),
                AiConfig.DEFAULT_MAX_STEPS_EXCERPT, "effectiveMaxSteps: excerpt request → 120");
        eq(AgentSession.effectiveMaxSteps(cfgD.maxSteps, "继续", chatEx, true),
                AiConfig.DEFAULT_MAX_STEPS_EXCERPT, "effectiveMaxSteps: excerpt chat + 继续 → 120");
        eq(AgentSession.effectiveMaxSteps(cfgD.maxSteps, "《三体》", new AgentSession.Chat(), true),
                AiConfig.DEFAULT_MAX_STEPS, "effectiveMaxSteps: normal task stays 40");
        eq(AgentSession.effectiveMaxSteps(cfgD.maxSteps, "帮我摘抄", new AgentSession.Chat(), false),
                AiConfig.DEFAULT_MAX_STEPS, "effectiveMaxSteps: no sink stays 40");
        eq(AgentSession.effectiveMaxSteps(200, "帮我摘抄", new AgentSession.Chat(), true), 200,
                "effectiveMaxSteps: explicit larger config respected");

        // 默认 cfg（40）下摘抄任务自动跑到 120 步仍没做完 → PAUSED（不是 ERROR），消息含进度和「继续」
        final int[] pauseCalls = {0};
        AgentSession.ExcerptSink pauseSink = new AgentSession.ExcerptSink() {
            @Override
            public String save(String text, String book, String author, String note) {
                return "{\"ok\":true}";
            }

            @Override
            public String copyPage(String book, String author, int offset, int length) {
                pauseCalls[0]++;
                return "{\"ok\":true,\"book\":\"三体\",\"seq\":" + pauseCalls[0] + ",\"parts\":" + pauseCalls[0]
                        + ",\"totalChars\":" + (pauseCalls[0] * 1500) + "}";
            }
        };
        List<String> many = new ArrayList<>();
        for (int i = 0; i < AiConfig.DEFAULT_MAX_STEPS_EXCERPT + 3; i++) {
            many.add(toolResp("p" + i, "excerpt_page", "{\"book\":\"三体\",\"offset\":" + (i * 1500) + "}"));
        }
        ScriptTransport tPause = new ScriptTransport(many.toArray(new String[0]));
        AiConfig cfgPause = new AiConfig();
        cfgPause.apiKey = "k";
        AgentSession.Outcome oPause = AgentSession.turn(new AgentSession.Chat(), BookQuery.parse("三体"),
                "帮我把三体整本抄录下来", null, null, cfgPause, new MockBrowser(), tPause, null, pauseSink);
        eq(oPause.status, "PAUSED", "excerpt step limit → PAUSED");
        eq(oPause.error, "", "PAUSED has no error");
        eq(oPause.steps, AiConfig.DEFAULT_MAX_STEPS_EXCERPT, "PAUSED at 120 steps (auto raised from 40)");
        check(oPause.answer.contains("120") && oPause.answer.contains("《三体》")
                && oPause.answer.contains("已抄 " + AiConfig.DEFAULT_MAX_STEPS_EXCERPT + " 段")
                && oPause.answer.contains("回复「继续」") && oPause.answer.contains("不会重头抄"),
                "PAUSED message shows progress + continue hint got=" + oPause.answer);
        check(oPause.trace.contains("step limit -> PAUSED (excerpt task)"), "PAUSED trace");
    }

    private static void preferences() {
        String prefText = "想看轻松一点的悬疑小说";
        BookQuery pq = BookQuery.parse(prefText);
        check(pq.preference, "pref query parsed");
        String g = AgentPrompt.userGoal(pq, prefText);
        check(g.contains("想看什么样的书"), "pref goal wording");
        check(!g.contains("书名："), "pref goal has no title line");
        check(AgentPrompt.SYSTEM.contains("找书需求"), "prompt rule 0 for preference queries");
        String g2 = AgentPrompt.userGoal(BookQuery.parse("类似《三体》的科幻"), "类似《三体》的科幻");
        check(g2.contains("参考书：三体"), "pref goal keeps reference book");
        check(AgentPrompt.followUp(BookQuery.parse("换一本明朝历史"), "换一本明朝历史").contains("参考书")
                || AgentPrompt.followUp(BookQuery.parse("换一本明朝历史"), "换一本明朝历史").contains("新需求"),
                "followUp pref wording");
        check(AgentPrompt.followUp(BookQuery.parse("红楼梦"), "红楼梦").contains("用户的新消息：红楼梦"),
                "followUp plain wording");

        // 多轮聊天：同一个 Chat 第二轮带上一轮历史 + 用 followUp 措辞
        AiConfig cfg = new AiConfig();
        cfg.apiKey = "k";
        BookQuery q = BookQuery.parse("三体");
        AgentSession.Chat chat = new AgentSession.Chat();
        ScriptTransport t1 = new ScriptTransport(toolResp("c1", "finish",
                "{\"candidates\":[{\"title\":\"书\",\"url\":\"https://x.test/a.txt\"}]}"));
        AgentSession.Outcome o1 = AgentSession.turn(chat, q, "三体", null, cfg, new MockBrowser(), t1, null);
        eq(o1.status, "DONE", "chat turn1 done");
        check(t1.bodies.get(0).contains("用户的输入：三体"), "turn1 body uses userGoal");
        int sizeAfter1 = chat.size();
        check(chat.hasTurns() && sizeAfter1 > 2, "chat history kept");
        ScriptTransport t2 = new ScriptTransport(toolResp("c2", "finish",
                "{\"candidates\":[{\"title\":\"书2\",\"url\":\"https://x.test/b.txt\"}]}"));
        AgentSession.Outcome o2 = AgentSession.turn(chat, BookQuery.parse("红楼梦"), "红楼梦", null,
                cfg, new MockBrowser(), t2, null);
        eq(o2.status, "DONE", "chat turn2 done");
        check(chat.size() > sizeAfter1, "chat history grows");
        check(t2.bodies.get(0).contains("用户的新消息：红楼梦"), "turn2 body uses followUp");
        check(t2.bodies.get(0).contains("a.txt"), "turn2 body carries previous turn result");
        // 独立 run() 仍是全新会话，不会看到别处的历史
        ScriptTransport t3 = new ScriptTransport(toolResp("c3", "give_up", "{\"reason\":\"x\"}"));
        AgentSession.run(q, "三体", cfg, new MockBrowser(), t3, null);
        check(t3.bodies.get(0).contains("用户的输入：三体") && !t3.bodies.get(0).contains("a.txt"),
                "plain run starts fresh chat");
        chat.reset();
        eq(chat.size(), 0, "chat reset");
        check(!chat.hasTurns(), "chat reset hasTurns false");
    }

    private static void scenarios() {
        AiConfig cfg = new AiConfig();
        cfg.apiKey = "k";
        BookQuery q = BookQuery.parse("三体 刘慈欣");

        // A. open → finish
        ScriptTransport t = new ScriptTransport(
                toolResp("c1", "open", "{\"url\":\"https://www.bing.com/search?q=三体 刘慈欣 txt\"}"),
                toolResp("c2", "finish", "{\"candidates\":[{\"title\":\"《三体》全3册 txt\",\"author\":\"刘慈欣\","
                        + "\"url\":\"https://example.org/3body.txt\",\"format\":\"txt\"},"
                        + "{\"title\":\"三体 epub\",\"url\":\"https://pan.baidu.com/s/1abc\"},"
                        + "{\"title\":\"重复\",\"url\":\"https://example.org/3body.txt\"}],"
                        + "\"note\":\"找到 txt 直链和网盘页\"}"));
        MockBrowser b = new MockBrowser();
        b.snapshots.add("{\"title\":\"bing\",\"url\":\"https://www.bing.com/search?q=x\",\"text\":\"...\",\"links\":[]}");
        AgentSession.Outcome o = AgentSession.run(q, "三体 刘慈欣", cfg, b, t, null);
        eq(o.status, "DONE", "A status");
        eq(o.steps, 2, "A steps");
        eq(o.candidates.size(), 2, "A candidates");
        eq(o.candidates.get(0).title, "三体", "A title cleaned");
        eq(o.candidates.get(0).format, "txt", "A format");
        check(!o.candidates.get(0).needsLogin, "A direct");
        eq(o.candidates.get(1).format, "", "A unknown format stays empty");
        check(o.candidates.get(1).needsLogin, "A pan needs login");
        eq(o.note, "找到 txt 直链和网盘页", "A note");
        eq(b.opened.size(), 1, "A browser opened once");
        check(b.opened.get(0).startsWith("https://www.bing.com/search?q="), "A opened bing");
        check(t.bodies.get(0).contains("三体"), "A goal sent to model");
        check(t.bodies.get(1).contains("\"role\":\"tool\"") && t.bodies.get(1).contains("c1"), "A tool result sent back");
        check(t.bodies.get(1).contains("reasoning_content"), "A reasoning echoed");

        // B. wait_login 被调用
        ScriptTransport t2 = new ScriptTransport(
                toolResp("c1", "open", "{\"url\":\"https://pan.baidu.com/s/1abc\"}"),
                toolResp("c2", "wait_login", "{}"),
                toolResp("c3", "finish", "{\"candidates\":[{\"title\":\"三体\",\"url\":\"https://pan.baidu.com/s/1abc\"}]}"));
        MockBrowser b2 = new MockBrowser();
        b2.snapshots.add("{\"title\":\"百度网盘\",\"url\":\"https://pan.baidu.com/s/1abc\",\"text\":\"请登录\",\"links\":[]}");
        b2.snapshots.add("{\"title\":\"百度网盘\",\"url\":\"https://pan.baidu.com/s/1abc\",\"text\":\"文件列表\",\"links\":[]}");
        AgentSession.Outcome o2 = AgentSession.run(q, "三体", cfg, b2, t2, new AgentSession.Listener() {
            @Override
            public void onStep(int step, String message) {
            }

            @Override
            public void onTool(String name, String summary) {
            }
        });
        eq(o2.status, "DONE", "B status");
        eq(b2.waitLoginCalls, 1, "B wait_login handed to user");
        eq(o2.candidates.get(0).format, "", "B unknown format stays empty");
        check(t2.bodies.get(2).contains("文件列表"), "B post-login snapshot returned to model");

        // C. give_up
        ScriptTransport t3 = new ScriptTransport(toolResp("c1", "give_up", "{\"reason\":\"只有付费/无资源\"}"));
        AgentSession.Outcome o3 = AgentSession.run(q, "三体", cfg, new MockBrowser(), t3, null);
        eq(o3.status, "GAVE_UP", "C status");
        eq(o3.note, "只有付费/无资源", "C note");

        // D. 模型空回复（没内容也没工具调用）→ 提示后继续
        ScriptTransport t4 = new ScriptTransport(textResp(""), toolResp("c2", "finish",
                "{\"candidates\":[{\"title\":\"书\",\"url\":\"https://x.test/a.txt\"}]}"));
        AgentSession.Outcome o4 = AgentSession.run(q, "书", cfg, new MockBrowser(), t4, null);
        eq(o4.status, "DONE", "D status");
        eq(o4.steps, 2, "D steps");
        check(t4.bodies.get(1).contains("请继续"), "D nudge sent");

        // D2. 模型直接用文字回复/提问（不调工具）→ 本轮结束交还用户，绝不自动发「请继续」
        ScriptTransport t4b = new ScriptTransport(textResp("你想找哪一本？告诉我书名或作者。"));
        AgentSession.Outcome o4b = AgentSession.run(q, "书", cfg, new MockBrowser(), t4b, null);
        eq(o4b.status, "ANSWERED", "D2 text reply status");
        eq(o4b.answer, "你想找哪一本？告诉我书名或作者。", "D2 model text is the reply");
        check(o4b.answeredInline, "D2 answeredInline flag");
        eq(o4b.steps, 1, "D2 stops after one model call");
        eq(t4b.bodies.size(), 1, "D2 no automatic continue request sent to model");

        // D3. 连续空回复有上限：不会无限刷「请继续」
        ScriptTransport t4c = new ScriptTransport(textResp(""), textResp(""), textResp(""), textResp(""));
        AgentSession.Outcome o4c = AgentSession.run(q, "书", cfg, new MockBrowser(), t4c, null);
        eq(o4c.status, "ERROR", "D3 repeated empty replies end with error");
        check(o4c.error.contains("空回复") && o4c.error.contains(String.valueOf(AgentSession.MAX_EMPTY_NUDGES + 1)),
                "D3 error mentions empty replies");
        eq(o4c.steps, AgentSession.MAX_EMPTY_NUDGES + 1, "D3 bounded steps");
        eq(t4c.bodies.size(), AgentSession.MAX_EMPTY_NUDGES + 1, "D3 bounded model calls");

        // D6. finish_reason=length（输出被截断）→ 自动续写并拼接（对齐 Claude Code/Codex 的 max_tokens 处理）
        ScriptTransport t4f = new ScriptTransport(
                respJson("前半句。", "想", "length", Arrays.asList()),
                respJson("后半句。", "想", "stop", Arrays.asList()));
        AgentSession.Outcome o4f = AgentSession.run(q, "书", cfg, new MockBrowser(), t4f, null);
        eq(o4f.status, "ANSWERED", "D6 length continuation status");
        eq(o4f.answer, "前半句。后半句。", "D6 concatenated answer");
        eq(o4f.steps, 2, "D6 steps");
        check(t4f.bodies.get(1).contains("被截断"), "D6 length nudge sent");

        // D7. 续写有上限：连续 length 到上限就接受现有内容，不无限续写
        ScriptTransport t4g = new ScriptTransport(
                respJson("a", "想", "length", Arrays.asList()),
                respJson("b", "想", "length", Arrays.asList()),
                respJson("c", "想", "length", Arrays.asList()),
                respJson("d", "想", "stop", Arrays.asList()));
        AgentSession.Outcome o4g = AgentSession.run(q, "书", cfg, new MockBrowser(), t4g, null);
        eq(o4g.status, "ANSWERED", "D7 length bounded status");
        eq(o4g.answer, "abc", "D7 bounded continuation stops");
        eq(o4g.steps, 3, "D7 steps");

        // D8. 拒绝/内容过滤（没有正文）→ 直接报错，不用 nudge 绕
        ScriptTransport t4h = new ScriptTransport(respJson("", "想", "content_filter", Arrays.asList()));
        AgentSession.Outcome o4h = AgentSession.run(q, "书", cfg, new MockBrowser(), t4h, null);
        eq(o4h.status, "ERROR", "D8 content_filter error");
        check(o4h.error.contains("拒绝或内容被过滤"), "D8 error message");
        eq(t4h.bodies.size(), 1, "D8 no nudge after refusal");

        // D9. 空回复 nudge 文案给出路：能回答就直接输出文字 / 用 answer，完不成就 give_up
        check(AgentSession.EMPTY_NUDGE.contains("直接输出文字") && AgentSession.EMPTY_NUDGE.contains("answer")
                && AgentSession.EMPTY_NUDGE.contains("give_up"), "D9 empty nudge wording");

        // D4. 中途空一次会被 nudge，之后工具调用正常；文字回复轮次结束；answer 工具回答 answeredInline=false
        ScriptTransport t4d = new ScriptTransport(textResp("那我先不找了。"));
        AgentSession.Outcome o4d = AgentSession.turn(new AgentSession.Chat(), q, "书", null, null, cfg,
                new MockBrowser(), t4d, null);
        eq(o4d.status, "ANSWERED", "D4 text reply answered");
        check(o4d.answeredInline, "D4 inline flag set");
        ScriptTransport t4e = new ScriptTransport(toolResp("a1", "answer", "{\"text\":\"这是回答\"}"));
        AgentSession.Outcome o4e = AgentSession.turn(new AgentSession.Chat(), q, "书", null, null, cfg,
                new MockBrowser(), t4e, null);
        eq(o4e.status, "ANSWERED", "D5 answer tool answered");
        check(!o4e.answeredInline, "D5 answer tool not inline");
        eq(o4e.answer, "这是回答", "D5 answer text");

        // E. 步数上限
        cfg.maxSteps = 2;
        final String openCall = toolResp("cx", "open", "{\"url\":\"https://x.test/\"}");
        ScriptTransport t5 = new ScriptTransport(openCall, openCall, openCall);
        MockBrowser b5 = new MockBrowser();
        b5.repeatLast = true;
        b5.lastSnapshot = "{\"title\":\"t\",\"url\":\"https://x.test/\",\"text\":\"x\",\"links\":[]}";
        AgentSession.Outcome o5 = AgentSession.run(q, "书", cfg, b5, t5, null);
        eq(o5.status, "ERROR", "E status");
        check(o5.error.contains("最大步数"), "E error message");
        eq(o5.steps, 2, "E steps limit");
        cfg.maxSteps = AiConfig.DEFAULT_MAX_STEPS;

        // F. API 报错
        AiClient.Transport boom = (url, h, body) -> { throw new java.io.IOException("connect refused"); };
        AgentSession.Outcome o6 = AgentSession.run(q, "书", cfg, new MockBrowser(), boom, null);
        eq(o6.status, "ERROR", "F status");
        check(o6.error.contains("connect refused"), "F error propagated");

        // G. finish 候选为空 → 回错误继续；非法参数/未知工具 → 错误 JSON
        ScriptTransport t7 = new ScriptTransport(
                toolResp("c1", "finish", "{\"candidates\":[]}"),
                toolResp("c2", "click", "{\"index\":\"abc\"}"),
                toolResp("c3", "no_such_tool", "{}"),
                toolResp("c4", "open", "{\"url\":\"ftp://x\"}"),
                toolResp("c5", "finish", "{\"candidates\":[{\"title\":\"书\",\"url\":\"https://x.test/a.txt\"}]}"));
        MockBrowser b7 = new MockBrowser();
        AgentSession.Outcome o7 = AgentSession.run(q, "书", cfg, b7, t7, null);
        eq(o7.status, "DONE", "G status");
        eq(o7.steps, 5, "G steps");
        eq(b7.opened.size(), 0, "G invalid open not dispatched");
        check(t7.bodies.get(1).contains("candidates 为空"), "G empty candidates error to model");
        check(t7.bodies.get(2).contains("index 必须是正整数"), "G bad index error to model");
        check(t7.bodies.get(3).contains("未知工具"), "G unknown tool error to model");
        check(t7.bodies.get(4).contains("http(s)"), "G bad url error to model");

        // H. click / click_text / back / snapshot 分发
        ScriptTransport t8 = new ScriptTransport(
                toolResp("c1", "click", "{\"index\":2}"),
                toolResp("c2", "click_text", "{\"text\":\"下载\"}"),
                toolResp("c3", "back", "{}"),
                toolResp("c4", "snapshot", "{}"),
                toolResp("c5", "finish", "{\"candidates\":[{\"title\":\"书\",\"url\":\"https://x.test/a.txt\"}]}"));
        MockBrowser b8 = new MockBrowser();
        AgentSession.Outcome o8 = AgentSession.run(q, "书", cfg, b8, t8, null);
        eq(o8.status, "DONE", "H status");
        eq(b8.clicked.size(), 1, "H click count");
        eq(b8.clicked.get(0), "2", "H click index");
        eq(b8.clickedTexts.size(), 1, "H click_text count");
        eq(b8.clickedTexts.get(0), "下载", "H click_text value");
        eq(b8.backCalls, 1, "H back");
        check(b8.snapshotCalls >= 1, "H snapshot");

        // Q. 只是提问（不找下载）：answer 直接回答，1 步结束，不开浏览器、无候选
        ScriptTransport tq = new ScriptTransport(toolResp("cq", "answer",
                "{\"text\":\"鲁迅的小说集有《呐喊》《彷徨》《故事新编》，散文诗集《野草》。\"}"));
        MockBrowser bq = new MockBrowser();
        AgentSession.Outcome oq = AgentSession.run(q, "鲁迅写过哪些书", cfg, bq, tq, null);
        eq(oq.status, "ANSWERED", "Q status");
        eq(oq.steps, 1, "Q one step");
        check(oq.answer.contains("《呐喊》"), "Q answer text");
        check(oq.candidates.isEmpty(), "Q no candidates");
        eq(bq.opened.size(), 0, "Q browser not opened");
        check(tq.bodies.get(0).contains("answer"), "Q goal mentions answer");
        // Q2. answer 空文本 → 报错给模型，下一轮还能再答
        ScriptTransport tq2 = new ScriptTransport(toolResp("cq1", "answer", "{\"text\":\"\"}"),
                toolResp("cq2", "answer", "{\"text\":\"《呐喊》是鲁迅的小说集。\"}"));
        AgentSession.Outcome oq2 = AgentSession.run(q, "呐喊为什么值得阅读", cfg, new MockBrowser(), tq2, null);
        eq(oq2.status, "ANSWERED", "Q2 status");
        eq(oq2.steps, 2, "Q2 retry step");
        check(tq2.bodies.get(1).contains("缺少 text"), "Q2 empty answer error");
        eq(oq2.answer, "《呐喊》是鲁迅的小说集。", "Q2 answer text");
        boolean hasAnswerTool = false;
        for (Map<String, Object> def : AgentTools.definitions()) {
            Map<?, ?> f = (Map<?, ?>) ((Map<?, ?>) def).get("function");
            if ("answer".equals(String.valueOf(f.get("name")))) hasAnswerTool = true;
        }
        check(hasAnswerTool, "Q answer tool defined");
        check(AgentPrompt.SYSTEM.contains("鲁迅写过哪些书"), "Q prompt has question examples");
        check(AgentPrompt.SYSTEM.contains("answer(text)"), "Q prompt tells model to use answer");
        check(AgentPrompt.userGoal(q, "鲁迅写过哪些书").contains("answer"), "Q userGoal hints answer");
        check(AgentPrompt.followUp(q, "这句话出自哪本书").contains("answer"), "Q followUp hints answer");
        // Q3. 提问后再要下载：同一 Chat 两轮，answer 之后 finish 仍可用
        ScriptTransport tq3 = new ScriptTransport(
                toolResp("a1", "answer", "{\"text\":\"《呐喊》值得读，因为……\"}"),
                toolResp("a2", "finish", "{\"candidates\":[{\"title\":\"呐喊\",\"url\":\"https://x.test/nahan.txt\"}]}"));
        AgentSession.Chat chatq = new AgentSession.Chat();
        AgentSession.Outcome qa = AgentSession.turn(chatq, q, "呐喊为什么值得阅读", null, cfg, new MockBrowser(), tq3, null);
        eq(qa.status, "ANSWERED", "Q3 first turn answered");
        AgentSession.Outcome qb = AgentSession.turn(chatq, q, "那帮我找 txt", null, cfg, new MockBrowser(),
                new ScriptTransport(toolResp("a3", "finish",
                        "{\"candidates\":[{\"title\":\"呐喊\",\"url\":\"https://x.test/nahan.txt\"}]}")), null);
        eq(qb.status, "DONE", "Q3 second turn done");
        eq(qb.candidates.size(), 1, "Q3 candidate");

        // I. 消息列表事件：onStepStart / onAssistant / onToolCall / onToolResult 顺序与内容
        ScriptTransport t9 = new ScriptTransport(
                respJson("我先打开必应搜一下", "先想一步", "tool_calls",
                        Arrays.asList("{\"id\":\"c1\",\"type\":\"function\",\"function\":{\"name\":\"open\","
                                + "\"arguments\":\"{\\\"url\\\":\\\"https://www.bing.com/search?q=x\\\"}\"}}")),
                toolResp("c2", "finish", "{\"candidates\":[{\"title\":\"书\",\"url\":\"https://x.test/a.txt\"}]}"));
        MockBrowser b9 = new MockBrowser();
        b9.snapshots.add("{\"title\":\"bing\",\"url\":\"https://www.bing.com/search?q=x\",\"text\":\"abc\",\"links\":[]}");
        final List<String> events = new ArrayList<>();
        AgentSession.Outcome o9 = AgentSession.run(q, "书", cfg, b9, t9, new AgentSession.Listener() {
            @Override
            public void onStep(int step, String msg) {
            }

            @Override
            public void onTool(String name, String summary) {
            }

            @Override
            public void onStepStart(int step) {
                events.add("S" + step);
            }

            @Override
            public void onAssistant(int step, String content, String reasoning) {
                events.add("A" + step + ":" + content + "/" + reasoning);
            }

            @Override
            public void onToolCall(int step, String name, String args) {
                events.add("C" + step + ":" + name + ":" + args.length());
            }

            @Override
            public void onToolResult(int step, String name, String args, String result) {
                events.add("R" + step + ":" + name + ":" + result.length());
            }
        });
        eq(o9.status, "DONE", "I status");
        eq(events.size(), 8, "I event count");
        eq(events.get(0), "S1", "I step1 start first");
        eq(events.get(1), "A1:我先打开必应搜一下/先想一步", "I assistant text + reasoning");
        check(events.get(2).startsWith("C1:open:"), "I tool call after assistant");
        check(events.get(3).startsWith("R1:open:") && !events.get(3).equals("R1:open:0"), "I tool result with payload");
        eq(events.get(4), "S2", "I step2 start");
        eq(events.get(5), "A2:/先想一步", "I empty assistant content still fires");
        check(events.get(6).startsWith("C2:finish:"), "I finish tool call");
        check(events.get(7).startsWith("R2:finish:") && !events.get(7).equals("R2:finish:0"), "I finish tool result");

        // J. 一轮并行多个调用：一条回复里两个 open，同一 step 依次执行，下一轮 finish
        String tcOpen = "{\"id\":\"%s\",\"type\":\"function\",\"function\":{\"name\":\"open\","
                + "\"arguments\":\"{\\\"url\\\":\\\"%s\\\"}\"}}";
        ScriptTransport t10 = new ScriptTransport(
                respJson("先并行搜三个关键词", "并行", "tool_calls", Arrays.asList(
                        String.format(tcOpen, "j1", "https://www.bing.com/search?q=a"),
                        String.format(tcOpen, "j2", "https://www.bing.com/search?q=b"),
                        String.format(tcOpen, "j3", "https://www.bing.com/search?q=c"))),
                toolResp("j4", "finish", "{\"candidates\":[{\"title\":\"书\",\"url\":\"https://x.test/a.txt\"}]}"));
        MockBrowser b10 = new MockBrowser();
        b10.snapshots.add("{\"title\":\"s1\",\"url\":\"https://www.bing.com/search?q=a\",\"text\":\"aaa\",\"links\":[]}");
        b10.snapshots.add("{\"title\":\"s2\",\"url\":\"https://www.bing.com/search?q=b\",\"text\":\"bbb\",\"links\":[]}");
        b10.snapshots.add("{\"title\":\"s3\",\"url\":\"https://www.bing.com/search?q=c\",\"text\":\"ccc\",\"links\":[]}");
        final List<String> ev10 = new ArrayList<>();
        AgentSession.Outcome o10 = AgentSession.run(q, "书", cfg, b10, t10, new AgentSession.Listener() {
            @Override
            public void onStep(int step, String msg) {
            }

            @Override
            public void onTool(String name, String summary) {
            }

            @Override
            public void onStepStart(int step) {
                ev10.add("S" + step);
            }

            @Override
            public void onToolCall(int step, String name, String args) {
                ev10.add("C" + step + ":" + name);
            }

            @Override
            public void onToolResult(int step, String name, String args, String result) {
                ev10.add("R" + step + ":" + name + ":" + (result.contains("aaa") || result.contains("bbb")
                        || result.contains("ccc") ? "ok" : "?"));
            }
        });
        eq(o10.status, "DONE", "J status");
        eq(o10.steps, 2, "J parallel calls consumed one step");
        eq(b10.opened.size(), 3, "J three opens executed");
        eq(b10.opened.get(0), "https://www.bing.com/search?q=a", "J open order 0");
        eq(b10.opened.get(2), "https://www.bing.com/search?q=c", "J open order 2");
        eq(ev10.size(), 10, "J events: 3 calls+3 results in one step then step2 + finish");
        eq(ev10.get(0), "S1", "J step1 start");
        eq(ev10.get(1), "C1:open", "J call1");
        eq(ev10.get(3), "C1:open", "J call2 same step");
        eq(ev10.get(5), "C1:open", "J call3 same step");
        eq(ev10.get(2), "R1:open:ok", "J result1 after call1");
        eq(ev10.get(7), "S2", "J step2 after batch");
        eq(ev10.get(8), "C2:finish", "J finish in step2");
        check(t10.bodies.get(1).contains("\"tool_call_id\":\"j1\"") && t10.bodies.get(1).contains("\"tool_call_id\":\"j2\"")
                && t10.bodies.get(1).contains("\"tool_call_id\":\"j3\""), "J all three tool results sent back");
        check(t10.bodies.get(1).contains("bbb") && t10.bodies.get(1).contains("ccc"), "J each call gets own snapshot");

        // K. 单轮调用数上限：超过 MAX_CALLS_PER_STEP 的调用不执行但仍有配对 tool 消息
        List<String> many = new ArrayList<>();
        for (int i = 0; i < AgentSession.MAX_CALLS_PER_STEP + 2; i++) {
            many.add(String.format(tcOpen, "k" + i, "https://www.bing.com/search?q=" + i));
        }
        ScriptTransport t11 = new ScriptTransport(
                respJson("", "", "tool_calls", many),
                toolResp("k99", "finish", "{\"candidates\":[{\"title\":\"书\",\"url\":\"https://x.test/a.txt\"}]}"));
        MockBrowser b11 = new MockBrowser();
        AgentSession.Outcome o11 = AgentSession.run(q, "书", cfg, b11, t11, null);
        eq(o11.status, "DONE", "K status");
        eq(b11.opened.size(), AgentSession.MAX_CALLS_PER_STEP, "K capped executions");
        String bodyNext = t11.bodies.get(1);
        check(bodyNext.contains("单轮最多 " + AgentSession.MAX_CALLS_PER_STEP), "K cap error returned to model");
        check(bodyNext.contains("\"tool_call_id\":\"k" + AgentSession.MAX_CALLS_PER_STEP + "\"")
                && bodyNext.contains("\"tool_call_id\":\"k" + (AgentSession.MAX_CALLS_PER_STEP + 1) + "\""),
                "K skipped calls still paired with tool messages");

        // L. finish 同轮里还有未执行的调用：也要回配对的 tool 消息，多轮下一轮请求才合法
        AgentSession.Chat chat2 = new AgentSession.Chat();
        ScriptTransport t12 = new ScriptTransport(
                respJson("", "", "tool_calls", Arrays.asList(
                        "{\"id\":\"l1\",\"type\":\"function\",\"function\":{\"name\":\"finish\","
                                + "\"arguments\":\"{\\\"candidates\\\":[{\\\"title\\\":\\\"书\\\","
                                + "\\\"url\\\":\\\"https://x.test/a.txt\\\"}]}\"}}",
                        String.format(tcOpen, "l2", "https://www.bing.com/search?q=late"))));
        MockBrowser b12 = new MockBrowser();
        AgentSession.Outcome o12 = AgentSession.turn(chat2, q, "书", null, cfg, b12, t12, null);
        eq(o12.status, "DONE", "L status");
        eq(b12.opened.size(), 0, "L call after finish not executed");
        ScriptTransport t13 = new ScriptTransport(toolResp("l3", "give_up", "{\"reason\":\"x\"}"));
        AgentSession.turn(chat2, BookQuery.parse("别的"), "别的", null, cfg, new MockBrowser(), t13, null);
        check(t13.bodies.get(0).contains("\"tool_call_id\":\"l2\"") && t13.bodies.get(0).contains("未执行"),
                "L post-finish call got paired tool message");

        // M. finish 里 format=「其他」的网页候选 → 归一化为空（点击时当页面打开，不再报“不支持 其他 格式”）
        ScriptTransport t14 = new ScriptTransport(toolResp("m1", "finish",
                "{\"candidates\":[{\"title\":\"《红楼梦》\",\"url\":\"https://book.douban.com/subject/1/\","
                        + "\"format\":\"其他\"}]}"));
        AgentSession.Outcome o14 = AgentSession.run(q, "红楼梦", cfg, new MockBrowser(), t14, null);
        eq(o14.candidates.size(), 1, "M one candidate");
        eq(o14.candidates.get(0).format, "", "M 其他 normalized to empty");
        eq(o14.candidates.get(0).downloadUrl, "https://book.douban.com/subject/1/", "M url kept");
    }

    // ---------- 脚本化 mock ----------

    static final class ScriptTransport implements AiClient.Transport {
        final Deque<String> queue = new ArrayDeque<>();
        final List<String> bodies = new ArrayList<>();

        ScriptTransport(String... responses) {
            queue.addAll(Arrays.asList(responses));
        }

        @Override
        public String post(String url, Map<String, String> headers, String body) throws Exception {
            bodies.add(body);
            if (queue.isEmpty()) throw new java.io.IOException("script exhausted");
            return queue.poll();
        }
    }

    static final class MockBrowser implements AgentSession.Browser {
        final List<String> snapshots = new ArrayList<>();
        final List<String> opened = new ArrayList<>();
        final List<String> clicked = new ArrayList<>();
        final List<String> clickedTexts = new ArrayList<>();
        int backCalls;
        int snapshotCalls;
        int waitLoginCalls;
        int imageSearchCalls;
        int lastImageIndex = -99;
        String imageSearchResult = "{\"title\":\"百度识图\",\"url\":\"https://graph.baidu.com/s?x\",\"text\":\"识别结果：三体 刘慈欣\",\"links\":[]}";
        boolean repeatLast;
        String lastSnapshot = "{\"title\":\"t\",\"url\":\"https://x.test/\",\"text\":\"x\",\"links\":[]}";

        private String next() {
            if (!snapshots.isEmpty()) return snapshots.remove(0);
            return lastSnapshot;
        }

        @Override
        public String open(String url) {
            opened.add(url);
            lastSnapshot = next();
            return lastSnapshot;
        }

        @Override
        public String click(int index) {
            clicked.add(String.valueOf(index));
            lastSnapshot = next();
            return lastSnapshot;
        }

        @Override
        public String clickText(String text) {
            clickedTexts.add(text);
            lastSnapshot = next();
            return lastSnapshot;
        }

        @Override
        public String imageSearch(int imageIndex) {
            imageSearchCalls++;
            lastImageIndex = imageIndex;
            lastSnapshot = imageSearchResult;
            return lastSnapshot;
        }

        @Override
        public String back() {
            backCalls++;
            lastSnapshot = next();
            return lastSnapshot;
        }

        @Override
        public String snapshot() {
            snapshotCalls++;
            lastSnapshot = next();
            return lastSnapshot;
        }

        @Override
        public void waitLogin() {
            waitLoginCalls++;
            lastSnapshot = next();
        }
    }

    private static String respTextJson(String content) {
        return "{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":"
                + JsonOut.quote(content) + "},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":3}}";
    }

    private static String textResp(String content) {
        return respTextJson(content);
    }

    private static String toolResp(String id, String name, String args) {
        return respJson("", "先想一步", "tool_calls", Arrays.asList("{\"id\":" + JsonOut.quote(id)
                + ",\"type\":\"function\",\"function\":{\"name\":" + JsonOut.quote(name)
                + ",\"arguments\":" + JsonOut.quote(args) + "}}"));
    }

    private static String respJson(String content, String reasoning, String finish, List<String> toolCalls) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":")
                .append(JsonOut.quote(content));
        if (!reasoning.isEmpty()) sb.append(",\"reasoning_content\":").append(JsonOut.quote(reasoning));
        if (!toolCalls.isEmpty()) {
            sb.append(",\"tool_calls\":[");
            for (int i = 0; i < toolCalls.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(toolCalls.get(i));
            }
            sb.append(']');
        }
        sb.append("},\"finish_reason\":").append(JsonOut.quote(finish)).append("}],")
                .append("\"usage\":{\"prompt_tokens\":11,\"completion_tokens\":7}}");
        return sb.toString();
    }
}
