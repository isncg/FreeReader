package com.freereader.android.core.tests;

import com.freereader.android.core.finder.AgentTranscript;
import com.freereader.android.core.finder.Candidate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

/** 找书会话（消息列表）断言：标题/摘要/折叠/汇总/结果行，全部纯 Java。 */
public final class TestTranscript {

    private TestTranscript() {
    }

    public static void run() {
        titles();
        summaries();
        folding();
        thoughts();
        results();
        details();
    }

    private static void titles() {
        eq(AgentTranscript.toolTitle("open", "{\"url\":\"https://www.bing.com/search?q=三体\"}"),
                "打开 www.bing.com/search?q=三体", "title open strips scheme");
        eq(AgentTranscript.shortUrl("https://www.gutenberg.org/ebooks/1342.txt.utf-8"),
                "www.gutenberg.org/ebooks/1342.txt.utf-8", "shortUrl keeps path");
        eq(AgentTranscript.toolTitle("open", "{}"), "打开网页", "title open without url");
        eq(AgentTranscript.toolTitle("open", "not json"), "打开网页", "title open bad json");
        eq(AgentTranscript.toolTitle("click", "{\"index\":3}"), "点击链接 #3", "title click");
        eq(AgentTranscript.toolTitle("click_text", "{\"text\":\"下载 txt\"}"), "点击「下载 txt」", "title click_text");
        eq(AgentTranscript.toolTitle("back", "{}"), "返回上一页", "title back");
        eq(AgentTranscript.toolTitle("snapshot", "{}"), "读取页面", "title snapshot");
        eq(AgentTranscript.toolTitle("wait_login", "{}"), "等待用户登录", "title wait_login");
        eq(AgentTranscript.toolTitle("finish", "{\"candidates\":[{\"title\":\"a\",\"url\":\"https://a\"},"
                + "{\"title\":\"b\",\"url\":\"https://b\"}]}"), "提交候选（2 条）", "title finish counts");
        eq(AgentTranscript.toolTitle("finish", "{}"), "提交候选", "title finish empty");
        eq(AgentTranscript.toolTitle("give_up", "{\"reason\":\"x\"}"), "放弃找书", "title give_up");
        eq(AgentTranscript.toolTitle("weird_tool", "{}"), "调用 weird_tool", "title unknown tool");
        eq(AgentTranscript.activityLabel("open"), "打开网页", "activity open");
        eq(AgentTranscript.activityLabel("click_text"), "点击文字", "activity click_text");
        eq(AgentTranscript.activityLabel("x"), "x", "activity fallback");
    }

    private static void summaries() {
        eq(AgentTranscript.resultSummary("{\"error\":\"页面加载失败：timeout\"}"), "失败：页面加载失败：timeout",
                "summary error");
        eq(AgentTranscript.resultSummary("{\"ok\":false,\"error\":\"没有编号为 9 的链接\"}"), "失败：没有编号为 9 的链接",
                "summary ok false");
        eq(AgentTranscript.resultSummary("{\"ok\":true,\"message\":\"已记录 2 个候选，任务结束\"}"),
                "已记录 2 个候选，任务结束", "summary ok true");
        eq(AgentTranscript.resultSummary("{\"title\":\"红楼梦 - 搜索\",\"url\":\"https://www.bing.com/search?q=红楼梦\","
                        + "\"text\":\"正文一二三\",\"links\":[{\"i\":1,\"t\":\"a\",\"u\":\"https://a\"},"
                        + "{\"i\":2,\"t\":\"b\",\"u\":\"https://b\"}]}"),
                "《红楼梦 - 搜索》 · www.bing.com/search?q=红楼梦 · 正文 5 字 · 链接 2 条", "summary snapshot");
        eq(AgentTranscript.resultSummary("not json at all"), "not json at all", "summary plain text");
        eq(AgentTranscript.resultSummary(""), "（空）", "summary empty");
        check(AgentTranscript.resultFailed("{\"error\":\"x\"}"), "failed error key");
        check(AgentTranscript.resultFailed("{\"ok\":false}"), "failed ok false");
        check(!AgentTranscript.resultFailed("{\"ok\":true,\"message\":\"ok\"}"), "ok true not failed");
        check(!AgentTranscript.resultFailed("{\"title\":\"t\",\"url\":\"u\"}"), "snapshot not failed");
        check(!AgentTranscript.resultFailed(""), "empty not failed");
    }

    private static void folding() {
        AgentTranscript tr = new AgentTranscript();
        tr.user("三体 刘慈欣");
        AgentTranscript.Row s1 = tr.beginStep(1);
        tr.tool(1, "open", "{\"url\":\"https://www.bing.com/search?q=x\"}");
        tr.toolResult(1, "open", "{\"title\":\"bing\",\"url\":\"https://www.bing.com/search?q=x\",\"text\":\"abc\",\"links\":[]}");
        tr.tool(1, "click_text", "{\"text\":\"下载\"}");
        tr.toolResult(1, "click_text", "{\"ok\":false,\"error\":\"没有文字包含该字符串的链接/按钮\"}");
        check(s1.expanded, "step1 open while current");
        eq(tr.toolTitle("click_text", "{\"text\":\"下载\"}"), "点击「下载」", "step titles intact");
        eq(tr.stepTitle(s1), "第 1 步 · 打开网页、点击文字 · 失败 1 · 进行中", "step summary running with failure");

        // 新步骤：自动折叠上一个
        AgentTranscript.Row s2 = tr.beginStep(2);
        check(!s1.expanded && !s1.current, "step1 auto collapsed");
        check(s2.expanded && s2.current, "step2 open");
        List<AgentTranscript.Row> vis = tr.visibleRows();
        // 不显示「第 N 步」轮次组头：user + 2 个工具行（各组头都在数据里但不画）
        eq(vis.size(), 3, "visible rows: user + 2 tools (no step headers)");
        boolean anyStep = false;
        for (AgentTranscript.Row r : vis) if (r.kind == AgentTranscript.KIND_STEP) anyStep = true;
        check(!anyStep, "step headers hidden from visible rows");

        // 模型文字/思考始终显示
        tr.assistant(2, "这本书在 Gutenberg 有。");
        tr.reasoning(2, "先搜 gutendex");
        eq(tr.visibleRows().size(), 5, "assistant rows always visible");

        // 工具行可点开详情（不影响是否显示）
        AgentTranscript.Row tool0 = tr.rows().get(2);
        check(tr.toggle(tool0.id), "tool row expands");
        check(tool0.expanded && AgentTranscript.detail(tool0).startsWith("参数："), "tool detail available");
        check(tr.toggle(tool0.id) == false && !tool0.expanded, "tool row collapses again");
        AgentTranscript.Row s3 = tr.beginStep(3);
        check(!s1.expanded, "previous step stays collapsed in data");
        check(!s2.expanded, "step2 collapsed by step3");
        check(tr.stepTitle(s2).endsWith("无操作"), "empty step title");
        tr.tool(3, "snapshot", "{}");
        tr.toolResult(3, "snapshot", "{\"ok\":true,\"message\":\"x\"}");
        tr.tool(3, "snapshot", "{}");
        tr.toolResult(3, "snapshot", "{\"ok\":true,\"message\":\"x\"}");
        eq(tr.stepTitle(s3), "第 3 步 · 读取页面 ×2 · 进行中", "step summary counts repeats");

        // 同一步重复 beginStep 幂等
        int before = tr.size();
        tr.beginStep(3);
        eq(tr.size(), before, "beginStep same step idempotent");
    }

    /** 思考行：可折叠；新思考开始时上一次自动折叠（用户展开过的也折叠）。 */
    private static void thoughts() {
        AgentTranscript tr = new AgentTranscript();
        tr.user("x");
        tr.beginStep(1);
        AgentTranscript.Row t1 = tr.reasoning(1, "先搜 gutendex");
        check(t1 != null && AgentTranscript.isThought(t1) && t1.expanded, "first thought expanded");
        AgentTranscript.Row t2 = tr.reasoning(1, "没有结果，改搜必应");
        check(!t1.expanded, "previous thought auto-collapsed");
        check(t2 != null && t2.expanded, "new thought expanded");
        check(tr.toggle(t1.id), "tap expands old thought");
        check(t1.expanded && t1.userToggled, "old thought expanded by user");
        AgentTranscript.Row t3 = tr.reasoning(1, "再换个关键词");
        check(!t1.expanded && !t2.expanded && t3.expanded, "new thought collapses all previous");
        check(!tr.toggle(t3.id) && !t3.expanded, "new thought can be collapsed by tap");
        AgentTranscript.Row plain = tr.assistant(1, "这本书在 Gutenberg 有。");
        check(plain != null && !AgentTranscript.isThought(plain), "assistant text is not a thought");
        check(!tr.toggle(plain.id), "plain assistant row not foldable");

        int shown = 0;
        for (AgentTranscript.Row r : tr.visibleRows()) if (AgentTranscript.isThought(r)) shown++;
        eq(shown, 3, "thought rows stay visible when collapsed");
        check(tr.reasoning(1, "   ") == null, "blank reasoning ignored");
        check(tr.reasoning(1, null) == null, "null reasoning ignored");
        // 多次思考跨步骤也折叠
        tr.beginStep(2);
        AgentTranscript.Row t4 = tr.reasoning(2, "第二步的想法");
        check(!t3.expanded && t4.expanded, "thoughts collapse across steps too");
    }

    private static void results() {
        AgentTranscript tr = new AgentTranscript();
        tr.user("红楼梦");
        tr.beginStep(1);
        tr.tool(1, "open", "{\"url\":\"https://example.org/\"}");
        tr.notice("打开网盘页 pan.baidu.com，登录后点【继续】");
        tr.notice("打开网盘页 pan.baidu.com，登录后点【继续】");
        int notices = 0;
        for (AgentTranscript.Row r : tr.rows()) if (r.kind == AgentTranscript.KIND_NOTICE) notices++;
        eq(notices, 1, "consecutive duplicate notice merged");

        Candidate c = new Candidate();
        c.title = "红楼梦";
        c.author = "曹雪芹";
        c.format = "txt";
        c.downloadUrl = "https://example.org/hlm.txt";
        AgentTranscript.Row res = tr.finish(Arrays.asList(c), "找到直链");
        eq(res.kind, AgentTranscript.KIND_RESULT, "finish row kind");
        eq(res.title, "找到 1 个候选", "finish title");
        eq(res.candidates.size(), 1, "finish candidates");
        eq(res.text, "找到直链", "finish note");
        // 未返回的工具行被标已中断，当前步骤收起
        boolean stopped = false;
        for (AgentTranscript.Row r : tr.rows()) {
            if (r.kind == AgentTranscript.KIND_TOOL) stopped = r.state == AgentTranscript.STATE_STOPPED;
        }
        check(stopped, "running tool stopped on finish");
        eq(tr.visibleRows().get(tr.visibleRows().size() - 1).kind, AgentTranscript.KIND_RESULT, "result last");

        // 多轮聊天：同一会话里第二轮又从第 1 步开始，组号不能和上一轮串
        AgentTranscript.Row u2 = tr.user("换一本轻松点的悬疑");
        eq(u2.kind, AgentTranscript.KIND_USER, "second turn user row");
        AgentTranscript.Row s2b = tr.beginStep(1);
        check(s2b.id != tr.rows().get(1).id && s2b.group == s2b.id && tr.rows().get(1).group != s2b.group,
                "second turn step row is new with own group");
        eq(tr.stepTitle(s2b), "第 1 步 · 请求模型…", "second turn step summary independent");
        tr.tool(1, "open", "{\"url\":\"https://www.bing.com/search?q=mystery\"}");
        tr.toolResult(1, "open", "{\"title\":\"bing\",\"url\":\"https://www.bing.com/search?q=mystery\",\"text\":\"zz\",\"links\":[]}");
        eq(tr.stepTitle(s2b), "第 1 步 · 打开网页 · 进行中", "second turn counts only own tools");
        int stepRows = 0;
        int toolRows = 0;
        for (AgentTranscript.Row r : tr.visibleRows()) {
            if (r.kind == AgentTranscript.KIND_STEP) stepRows++;
            if (r.kind == AgentTranscript.KIND_TOOL) toolRows++;
        }
        eq(stepRows, 0, "no step headers in visible rows");
        eq(toolRows, 2, "tools from both turns visible");

        AgentTranscript tr2 = new AgentTranscript();
        tr2.user("x");
        AgentTranscript.Row ans = tr2.answer("鲁迅的小说集有《呐喊》《彷徨》。");
        eq(ans.kind, AgentTranscript.KIND_RESULT, "answer row kind result");
        eq(ans.title, "回答", "answer row title");
        eq(ans.text, "鲁迅的小说集有《呐喊》《彷徨》。", "answer row text");
        eq(ans.state, AgentTranscript.STATE_OK, "answer row state ok");
        check(tr2.visibleRows().contains(ans), "answer row visible");
        // soft 错误（如“对话里没有可搜的图片”）：工具行不标失败，摘要只显示说明
        check(!AgentTranscript.resultFailed("{\"error\":\"对话里没有图片可搜\",\"soft\":true}"), "soft error not failed");
        check(AgentTranscript.resultFailed("{\"error\":\"页面加载失败\"}"), "hard error failed");
        String softSum = AgentTranscript.resultSummary("{\"error\":\"对话里没有图片可搜\",\"soft\":true}");
        check(!softSum.startsWith("失败") && softSum.contains("没有图片"), "soft error summary plain: " + softSum);
        // truncateFrom：编辑用户消息重发时删掉该行及之后的所有行
        AgentTranscript tr3 = new AgentTranscript();
        AgentTranscript.Row u1 = tr3.user("第一句");
        check(u1.images.isEmpty(), "user row images default empty");
        u1.images.add("data:image/jpeg;base64,AAAA");
        eq(u1.images.size(), 1, "user row images mutable");
        tr3.beginStep(1);
        AgentTranscript.Row trow = tr3.tool(1, "open", "{}");
        AgentTranscript.Row u2t = tr3.user("第二句");
        tr3.beginStep(2);
        tr3.tool(2, "answer", "{}");
        check(tr3.truncateFrom(u2t.id), "truncate: finds row");
        eq(tr3.size(), 3, "truncate: keeps rows before target (user1+step+tool)");
        eq(tr3.rows().get(0).id, u1.id, "truncate: first row kept");
        eq(tr3.rows().get(2).id, trow.id, "truncate: previous tool row kept");
        AgentTranscript.Row u2b = tr3.user("改后的第二句");
        check(u2b.id > u2t.id, "truncate: new row gets fresh id");
        check(!tr3.truncateFrom(99999), "truncate: missing row false");
        eq(tr3.size(), 4, "truncate: missing row no change");
        AgentTranscript.Row g = tr2.gaveUp("只有付费");
        eq(g.title, "没找到", "gave_up title");
        eq(g.state, AgentTranscript.STATE_STOPPED, "gave_up state");
        AgentTranscript.Row e = tr2.error("connect refused");
        eq(e.title, "出错", "error title");
        eq(e.state, AgentTranscript.STATE_FAIL, "error state");
        eq(e.text, "connect refused", "error text");

        tr2.clear();
        eq(tr2.size(), 0, "clear empties");
    }

    private static void details() {
        AgentTranscript tr = new AgentTranscript();
        tr.user("x");
        tr.beginStep(1);
        AgentTranscript.Row tool = tr.tool(1, "finish",
                "{\"candidates\":[{\"title\":\"a\",\"url\":\"https://a.txt\"}],\"note\":\"ok\"}");
        eq(AgentTranscript.detail(tool), "参数：candidates: 1 条\nnote: ok\n结果：（进行中…）", "detail running");
        tr.toolResult(1, "finish", "{\"ok\":true,\"message\":\"已记录 1 个候选，任务结束\"}");
        eq(tool.state, AgentTranscript.STATE_OK, "tool ok state");
        String d = AgentTranscript.detail(tool);
        check(d.startsWith("参数：candidates: 1 条"), "detail args");
        check(d.contains("结果：已记录 1 个候选，任务结束"), "detail summary");
        check(d.contains("原文：{\"ok\":true"), "detail keeps raw result");

        AgentTranscript.Row open = tr.tool(1, "open", "{\"url\":\"https://x.org/a\"}");
        check(AgentTranscript.detail(open).contains("url: https://x.org/a"), "detail url arg");
        // 孤立工具结果（没有对应调用）也会落一行
        AgentTranscript.Row orphan = tr.toolResult(1, "snapshot", "{\"title\":\"t\"}");
        check(orphan != null && orphan.kind == AgentTranscript.KIND_TOOL, "orphan tool result row");
        // 失败工具
        tr.tool(1, "click", "{\"index\":2}");
        tr.toolResult(1, "click", "{\"error\":\"没有编号为 2 的链接\"}");
        int failed = 0;
        List<AgentTranscript.Row> all = new ArrayList<>(tr.rows());
        for (AgentTranscript.Row r : all) if (r.kind == AgentTranscript.KIND_TOOL && r.state == AgentTranscript.STATE_FAIL) failed++;
        eq(failed, 1, "failed tool counted");
        eq(tr.stepTitle(tr.rows().get(1)), "第 1 步 · 提交候选、打开网页、读取页面、点击链接 · 失败 1 · 进行中",
                "step summary groups activities");
    }
}
