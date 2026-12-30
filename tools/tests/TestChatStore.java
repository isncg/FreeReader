package com.freereader.android.core.tests;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.core.finder.AgentTranscript;
import com.freereader.android.core.finder.Candidate;
import com.freereader.android.core.finder.ChatStore;
import com.freereader.android.core.finder.ChatTitle;
import com.freereader.android.core.util.JsonOut;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

/** 对话历史（ChatStore / ChatTitle / AgentTranscript 恢复）断言：真写临时目录的 JSON 文件。 */
public final class TestChatStore {

    private TestChatStore() {
    }

    public static void run() {
        File dir = new File(System.getProperty("java.io.tmpdir", "/tmp"),
                "fr-chatstore-" + System.nanoTime());
        try {
            roundtrip(dir);
            metaAndDelete(dir);
            prune(dir);
            corrupt(dir);
            titles();
            restore();
        } finally {
            rmrf(dir);
        }
    }

    private static void roundtrip(File dir) {
        ChatStore store = new ChatStore(new File(dir, "chats"));
        String id = store.newId();
        check(id.matches("\\d+"), "id is numeric");
        check(!store.newId().isEmpty(), "newId works");

        ChatStore.Session s = new ChatStore.Session();
        s.id = id;
        s.title = "找《三体》txt";
        s.createdAt = 1000L;
        s.updatedAt = 2000L;
        s.turns = 1;
        s.messages.add(AiClient.Message.system("系统提示"));
        s.messages.add(AiClient.Message.user("三体 刘慈欣"));
        AiClient.ToolCall tc = new AiClient.ToolCall();
        tc.id = "call_1";
        tc.name = "open";
        tc.arguments = "{\"url\":\"https://example.org/search?q=三体\"}";
        s.messages.add(AiClient.Message.assistant("我先打开必应", "先想一想", Arrays.asList(tc)));
        s.messages.add(AiClient.Message.tool("call_1", "open",
                "{\"title\":\"bing\",\"url\":\"https://example.org/search?q=三体\",\"text\":\"abc\",\"links\":[]}"));

        AgentTranscript tr = new AgentTranscript();
        tr.user("三体 刘慈欣");
        tr.beginStep(1);
        tr.tool(1, "open", "{\"url\":\"https://example.org/search?q=三体\"}");
        tr.toolResult(1, "open", "{\"title\":\"bing\",\"url\":\"https://example.org/search?q=三体\",\"text\":\"abc\",\"links\":[]}");
        Candidate c = new Candidate();
        c.title = "三体";
        c.author = "刘慈欣";
        c.format = "txt";
        c.downloadUrl = "https://example.org/3body.txt";
        c.needsLogin = false;
        c.sourceName = "AI 浏览器";
        tr.finish(Arrays.asList(c), "找到 1 个候选\n带换行的说明");
        s.rows.addAll(tr.rows());

        check(store.save(s), "save ok");
        check(new File(store.dir(), id + ".json").isFile(), "session file written");
        check(new File(store.dir(), "index.json").isFile(), "index written");

        ChatStore.Session back = store.load(id);
        check(back != null, "load ok");
        eq(back.id, id, "roundtrip id");
        eq(back.title, "找《三体》txt", "roundtrip title");
        eq(back.createdAt, 1000L, "roundtrip createdAt");
        eq(back.turns, 1, "roundtrip turns");
        eq(back.messages.size(), 4, "roundtrip messages");
        eq(back.messages.get(1).role, "user", "roundtrip user role");
        eq(back.messages.get(1).content, "三体 刘慈欣", "roundtrip user content");
        AiClient.Message am = back.messages.get(2);
        eq(am.role, "assistant", "roundtrip assistant role");
        eq(am.content, "我先打开必应", "roundtrip assistant content");
        eq(am.reasoning, "先想一想", "roundtrip reasoning (thinking mode needs it)");
        eq(am.toolCalls.size(), 1, "roundtrip tool_calls count");
        eq(am.toolCalls.get(0).id, "call_1", "roundtrip tool call id");
        eq(am.toolCalls.get(0).name, "open", "roundtrip tool call name");
        eq(am.toolCalls.get(0).arguments, tc.arguments, "roundtrip tool call arguments");
        AiClient.Message tm = back.messages.get(3);
        eq(tm.role, "tool", "roundtrip tool role");
        eq(tm.toolCallId, "call_1", "roundtrip tool_call_id");
        eq(tm.toolName, "open", "roundtrip tool name");
        check(tm.content.contains("\"title\":\"bing\""), "roundtrip tool content");

        eq(back.rows.size(), tr.size(), "roundtrip rows count");
        AgentTranscript.Row step = null;
        AgentTranscript.Row tool = null;
        AgentTranscript.Row result = null;
        for (AgentTranscript.Row r : back.rows) {
            if (r.kind == AgentTranscript.KIND_STEP) step = r;
            if (r.kind == AgentTranscript.KIND_TOOL) tool = r;
            if (r.kind == AgentTranscript.KIND_RESULT) result = r;
        }
        check(step != null && step.group == step.id, "roundtrip step group");
        check(tool != null && tool.group == step.id, "roundtrip tool group points to step");
        check(tool != null && tool.result.contains("bing") && tool.state == AgentTranscript.STATE_OK, "roundtrip tool result");
        check(result != null && result.candidates.size() == 1, "roundtrip candidates");
        eq(result.candidates.get(0).title, "三体", "roundtrip candidate title");
        eq(result.candidates.get(0).format, "txt", "roundtrip candidate format");
        eq(result.candidates.get(0).downloadUrl, "https://example.org/3body.txt", "roundtrip candidate url");
        check(!result.candidates.get(0).needsLogin, "roundtrip candidate login flag");
        eq(result.text, "找到 1 个候选\n带换行的说明", "roundtrip multiline result text");

        // 恢复进新的 AgentTranscript：能继续折叠/展开，group 关系不坏
        AgentTranscript live = new AgentTranscript();
        for (AgentTranscript.Row r : back.rows) live.restore(r);
        live.finishRestore();
        check(live.size() == back.rows.size(), "restore count");
        check(live.toggle(step.id), "restored step toggles");
        int toolsVisible = 0;
        for (AgentTranscript.Row r : live.visibleRows()) {
            if (r.kind == AgentTranscript.KIND_TOOL) toolsVisible++;
        }
        eq(toolsVisible, 1, "restored step expands its tools");
        // 恢复出来的对话还能再接着追加新步骤
        live.beginStep(2);
        eq(live.stepTitle(live.rows().get(live.rows().size() - 1)), "第 2 步 · 请求模型…", "restored transcript can continue");
    }

    private static void metaAndDelete(File dir) {
        ChatStore store = new ChatStore(new File(dir, "chats2"));
        ChatStore.Session a = new ChatStore.Session();
        a.id = store.newId();
        a.title = "旧对话";
        a.createdAt = 10;
        a.updatedAt = 10;
        a.turns = 1;
        check(store.save(a), "save a");
        ChatStore.Session b = new ChatStore.Session();
        b.id = store.newId();
        b.title = "新对话";
        b.createdAt = 20;
        b.updatedAt = 20;
        b.turns = 2;
        check(store.save(b), "save b");

        List<ChatStore.Session> list = store.list();
        eq(list.size(), 2, "list size");
        eq(list.get(0).title, "新对话", "list sorted newest first");
        eq(list.get(1).title, "旧对话", "list oldest last");
        eq(list.get(0).turns, 2, "list meta turns");
        check(list.get(0).messages.isEmpty() && list.get(0).rows.isEmpty(), "list only metadata");

        // 更新标题：list 里标题和时间跟着变，顺序变到最前
        a.title = "改过的标题";
        a.updatedAt = 30;
        check(store.save(a), "save a update");
        list = store.list();
        eq(list.size(), 2, "list size after update (no dup)");
        eq(list.get(0).title, "改过的标题", "updated title at top");
        eq(list.get(0).id, a.id, "updated id at top");

        store.delete(a.id);
        list = store.list();
        eq(list.size(), 1, "delete removes from index");
        eq(list.get(0).id, b.id, "delete keeps other");
        check(store.load(a.id) == null, "deleted session not loadable");
        check(store.load("../etc/passwd") == null, "load rejects path traversal");
        check(store.load("nope") == null, "load missing returns null");
    }

    private static void prune(File dir) {
        ChatStore store = new ChatStore(new File(dir, "chats3"));
        for (int i = 0; i < ChatStore.MAX_SESSIONS + 3; i++) {
            ChatStore.Session s = new ChatStore.Session();
            s.id = store.newId();
            s.title = "t" + i;
            s.updatedAt = 1000 + i;
            s.createdAt = 1000 + i;
            check(store.save(s), "prune save " + i);
        }
        List<ChatStore.Session> list = store.list();
        eq(list.size(), ChatStore.MAX_SESSIONS, "pruned to MAX_SESSIONS");
        eq(list.get(0).title, "t" + (ChatStore.MAX_SESSIONS + 2), "newest survives");
        File[] files = store.dir().listFiles();
        int json = 0;
        for (File f : files) if (f.getName().endsWith(".json") && !f.getName().equals("index.json")) json++;
        eq(json, ChatStore.MAX_SESSIONS, "old session files deleted");
    }

    private static void corrupt(File dir) {
        ChatStore store = new ChatStore(new File(dir, "chats4"));
        ChatStore.Session s = new ChatStore.Session();
        s.id = "bad1";
        s.title = "坏文件";
        check(store.save(s), "save corrupt target");
        try {
            FileOutputStream out = new FileOutputStream(new File(store.dir(), "bad1.json"));
            out.write("not a json {{{".getBytes(StandardCharsets.UTF_8));
            out.close();
        } catch (Exception e) {
            check(false, "write corrupt: " + e);
        }
        check(store.load("bad1") == null, "corrupt session returns null");
        eq(store.list().size(), 1, "index still lists corrupt session");
        // id 清洗：只允许字母数字 - _
        eq(ChatStore.safeId("a-b_1"), "a-b_1", "safeId keeps ok chars");
        eq(ChatStore.safeId("../x y"), "xy", "safeId strips traversal");
    }

    private static void titles() {
        eq(ChatTitle.clean("《三体》找书", "兜底"), "三体找书", "clean strips book marks");
        eq(ChatTitle.clean("标题：「轻松悬疑小说」", "兜底"), "轻松悬疑小说", "clean strips label and quotes");
        eq(ChatTitle.clean("第一行\n第二行", "兜底"), "第一行", "clean takes first line");
        eq(ChatTitle.clean("", "兜底标题"), "兜底标题", "clean empty uses fallback");
        eq(ChatTitle.clean("一二三四五六七八九十一二三四五六七八", "兜底").length(), ChatStore.MAX_TITLE_CHARS,
                "clean truncates to max length");
        eq(ChatTitle.fallback("想看轻松一点的悬疑小说，最好有中文译本"), "想看轻松一点的悬疑小说，最好有…", "fallback truncates");
        eq(ChatTitle.fallback("   "), "新对话", "fallback empty");

        List<AiClient.Message> hist = new ArrayList<>();
        hist.add(AiClient.Message.system("sys"));
        hist.add(AiClient.Message.user("三体 刘慈欣"));
        hist.add(AiClient.Message.assistant("", "", null));
        hist.add(AiClient.Message.tool("c1", "open", "{\"title\":\"bing\"}"));
        hist.add(AiClient.Message.user("请继续：调用工具（open/click…）；找到则调用 finish"));
        hist.add(AiClient.Message.tool("c2", "finish", "{\"ok\":true,\"message\":\"已记录 1 个候选\"}"));
        hist.add(AiClient.Message.user("换一本轻松点的"));
        String up = ChatTitle.userPrompt(hist);
        check(up.contains("用户：三体 刘慈欣"), "title prompt has user message");
        check(up.contains("用户：换一本轻松点的"), "title prompt has follow-up");
        check(!up.contains("请继续"), "title prompt skips nudge messages");
        check(up.contains("结果：{\"ok\":true"), "title prompt includes finish result");

        AiConfig cfg = new AiConfig();
        cfg.apiKey = "k";
        AiClient.Transport mock = (url, headers, body) -> {
            check(body.contains("系统") || body.contains("标题") || body.contains("找书助手"), "title request body sane");
            return "{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":"
                    + JsonOut.quote("「轻松悬疑小说」") + "},\"finish_reason\":\"stop\"}],\"usage\":{}}";
        };
        // 对话里书名明确（三体 刘慈欣）→ 直接用书名当会话名，不调模型
        final int[] calls = {0};
        AiClient.Transport shouldNotCall = (url, headers, body) -> {
            calls[0]++;
            return "{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"AI标题\"}}]}";
        };
        eq(ChatTitle.generate(cfg, hist, "三体 刘慈欣", shouldNotCall), "三体",
                "generate uses explicit book title without AI");
        eq(calls[0], 0, "explicit title skips AI call");
        // 偏好式描述（没有明确书名）→ 才让 AI 概括
        List<AiClient.Message> prefHist = new ArrayList<>();
        prefHist.add(AiClient.Message.user("想看轻松一点的悬疑小说"));
        prefHist.add(AiClient.Message.user("换一本轻松点的"));
        eq(ChatTitle.generate(cfg, prefHist, "换一本轻松点的", mock), "轻松悬疑小说",
                "generate cleans AI title for preference");
        AiConfig noKey = new AiConfig();
        eq(ChatTitle.generate(noKey, prefHist, "换一本轻松点的", mock), "换一本轻松点的",
                "generate fallback without key");
        // 明确书名判定
        eq(ChatTitle.explicitTitle("三体"), "三体", "explicit: bare title");
        eq(ChatTitle.explicitTitle("《三体》"), "三体", "explicit: book marks");
        eq(ChatTitle.explicitTitle("帮我找《三体》txt"), "三体", "explicit: request with book marks");
        eq(ChatTitle.explicitTitle("三体 txt"), "三体", "explicit: title + format");
        eq(ChatTitle.explicitTitle("三体 刘慈欣"), "三体", "explicit: title + author → title");
        eq(ChatTitle.explicitTitle("红楼梦 曹雪芹"), "红楼梦", "explicit: title + author2 → title");
        eq(ChatTitle.explicitTitle("帮我找三体"), "三体", "explicit: request prefix stripped");
        eq(ChatTitle.explicitTitle("找一本三体"), "三体", "explicit: find-a-book prefix stripped");
        eq(ChatTitle.explicitTitle("书名：红楼梦"), "红楼梦", "explicit: label");
        eq(ChatTitle.explicitTitle("想看三体"), "三体", "explicit: want-to-read + title");
        eq(ChatTitle.explicitTitle("我想看三体"), "三体", "explicit: I want to read + title");
        eq(ChatTitle.explicitTitle("想看轻松悬疑小说"), "", "explicit: preference none");
        eq(ChatTitle.explicitTitle("类似《三体》的科幻"), "", "explicit: reference book not explicit");
        eq(ChatTitle.explicitTitle("鲁迅写过哪些书"), "", "explicit: question none");
        eq(ChatTitle.explicitTitle("《三体》为什么值得读"), "三体", "explicit: book question still title");
        eq(ChatTitle.explicitTitle("换一本轻松点的"), "", "explicit: follow-up none");
        eq(ChatTitle.explicitTitle(""), "", "explicit: empty");
        // 历史里最后一条明确书名生效；后续偏好追问不覆盖
        List<AiClient.Message> multi = new ArrayList<>();
        multi.add(AiClient.Message.user("三体"));
        multi.add(AiClient.Message.user("换一本轻松点的"));
        eq(ChatTitle.generate(cfg, multi, "换一本轻松点的", shouldNotCall), "三体",
                "explicit title from history survives follow-up");
        multi.add(AiClient.Message.user("算了找《红楼梦》"));
        eq(ChatTitle.generate(cfg, multi, "算了找《红楼梦》", shouldNotCall), "红楼梦",
                "later explicit title wins");
        AiClient.Transport boom = (url, headers, body) -> {
            throw new java.io.IOException("net down");
        };
        eq(ChatTitle.generate(cfg, prefHist, "换一本轻松点的", boom), "换一本轻松点的", "generate fallback on transport error");
    }

    private static void restore() {
        AgentTranscript tr = new AgentTranscript();
        tr.user("x");
        tr.beginStep(1);
        tr.tool(1, "open", "{\"url\":\"https://x.org\"}");
        tr.tool(1, "snapshot", "{}");
        AgentTranscript.Row runningStep = tr.rows().get(1);
        AgentTranscript.Row runningTool = tr.rows().get(3);
        check(runningStep.current && runningTool.state == AgentTranscript.STATE_RUNNING, "mid-run state before restore");

        // 模拟“跑到一半被抓去落盘，然后重新打开”
        AgentTranscript re = new AgentTranscript();
        for (AgentTranscript.Row r : tr.rows()) {
            AgentTranscript.Row copy = new AgentTranscript.Row();
            copy.id = r.id;
            copy.kind = r.kind;
            copy.step = r.step;
            copy.group = r.group;
            copy.title = r.title;
            copy.text = r.text;
            copy.toolName = r.toolName;
            copy.args = r.args;
            copy.result = r.result;
            copy.state = r.state;
            copy.expanded = r.expanded;
            copy.userToggled = r.userToggled;
            copy.current = r.current;
            re.restore(copy);
        }
        re.finishRestore();
        AgentTranscript.Row rs = re.rows().get(1);
        AgentTranscript.Row rt = re.rows().get(3);
        check(!rs.current, "restore clears current step");
        eq(rt.state, AgentTranscript.STATE_STOPPED, "restore marks running tool stopped");
        eq(re.rows().get(2).state, AgentTranscript.STATE_STOPPED, "all running tools stopped on restore");
    }

    private static void rmrf(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) rmrf(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
