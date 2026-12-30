package com.freereader.android.core.finder;

import com.freereader.android.core.util.Json;
import com.freereader.android.core.util.JsonOut;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 找书 Agent 的消息列表（纯 Java，JVM 可断言）。把一次找书过程记成会话流，交互参考两块：
 *  - DeepSeek Harness 的会话/工具卡片：每个工具调用是一张默认折叠的卡片行，标题是「人类可读的动作」（打开网页 /
 *    点击链接…），展开看参数与结果摘要；失败/中断显式标注；一次 turn 里连续的工具调用归进一个可折叠的步骤组，
 *    折叠时标题汇总「打开网页 ×1、点击链接 ×2」；模型文字与思考单独成行，流程折叠不影响它显示。
 *  - Codex CLI 的紧凑转录：用户输入一行（> 前缀 / 气泡），步骤头一行，组内工具行用 └ 缩进引导，结果摘要紧跟其后。
 *
 * 折叠规则：新步骤开始时自动折叠上一个已完成的步骤组（用户手动展开过的组保持展开）；当前步骤始终展开；
 * 结束时（finish/give_up/error）收起当前步骤并给仍在跑的工具行标「已中断」。
 * Android 层（finder/TranscriptAdapter）只负责画，不在这里。
 */
public final class AgentTranscript {

    public static final int KIND_USER = 1;      // 用户输入
    public static final int KIND_STEP = 2;      // 步骤组头（可折叠）
    public static final int KIND_TOOL = 3;      // 工具调用卡片（可展开）
    public static final int KIND_ASSISTANT = 4; // 模型文字 / 思考
    public static final int KIND_RESULT = 5;    // 最终结果（候选 / 没找到 / 出错）
    public static final int KIND_NOTICE = 6;    // 状态提示（交回页面、登录交接等）

    public static final int STATE_RUNNING = 0;
    public static final int STATE_OK = 1;
    public static final int STATE_FAIL = 2;
    public static final int STATE_STOPPED = 3;

    /** 消息行。不同 kind 用其中一部分字段。 */
    public static final class Row {
        public int id;
        public int kind;
        public int step;
        public String title = "";
        public String text = "";
        public String toolName = "";
        public String args = "";
        public String result = "";
        public int state = STATE_OK;
        public int group;            // STEP：= 自身 id；TOOL：所属 STEP 的 id（多轮聊天同一步号不会互相串）
        public boolean expanded;     // TOOL：详情展开；STEP：组内工具行可见
        public boolean userToggled;  // 用户手动点过折叠 → 不自动折叠
        public boolean current;      // STEP：正在进行的步骤
        public final List<Candidate> candidates = new ArrayList<>();
        /** 用户消息附带的图片（data URL，仅内存显示用；不写进会话文件，重新打开时从消息的 image_files 侧存恢复）。 */
        public final List<String> images = new ArrayList<>();
    }

    private static final int MAX_ROWS = 800;

    private final List<Row> rows = new ArrayList<>();
    private Row currentStep;
    private Row runningTool;
    private int nextId = 1;

    // ---------- 写入 ----------

    public void clear() {
        rows.clear();
        currentStep = null;
        runningTool = null;
        nextId = 1;
    }

    public Row user(String text) {
        Row r = add(KIND_USER);
        r.text = text == null ? "" : text.trim();
        return r;
    }

    /** 一个模型步骤开始：开一个新步骤组，并折叠上一个步骤组（用户展开过的除外）。同一步重复调用无副作用。 */
    public Row beginStep(int step) {
        if (currentStep != null && currentStep.step == step) return currentStep;
        if (currentStep != null) {
            currentStep.current = false;
            if (!currentStep.userToggled) currentStep.expanded = false;
        }
        stopRunningTool();
        Row r = add(KIND_STEP);
        r.step = step;
        r.group = r.id;
        r.title = "第 " + step + " 步";
        r.current = true;
        r.expanded = true;
        currentStep = r;
        return r;
    }

    /** 模型返回的文字内容（不是纯工具调用时会有）。 */
    public Row assistant(int step, String content) {
        if (content == null || content.trim().isEmpty()) return null;
        Row r = add(KIND_ASSISTANT);
        r.step = step;
        r.text = content.trim();
        return r;
    }

    /** 模型思考（reasoning_content）：可折叠一行；新思考开始时自动折叠之前所有的思考。 */
    public Row reasoning(int step, String reasoning) {
        if (reasoning == null || reasoning.trim().isEmpty()) return null;
        for (Row x : rows) {
            if (x.kind == KIND_ASSISTANT && isThought(x)) x.expanded = false; // 上一次思考自动折叠
        }
        Row r = add(KIND_ASSISTANT);
        r.step = step;
        r.title = "思考";
        r.text = reasoning.trim();
        r.expanded = true;
        return r;
    }

    /** 是不是「思考」行（只有这类 assistant 行可折叠）。 */
    public static boolean isThought(Row r) {
        return r != null && r.kind == KIND_ASSISTANT && "思考".equals(r.title);
    }

    /** 一次工具调用开始（进行中）。 */
    public Row tool(int step, String name, String argsJson) {
        if (currentStep == null || currentStep.step != step) beginStep(step);
        stopRunningTool(); // 上一次调用如果还挂着（并行调用/异常），标已中断
        Row r = add(KIND_TOOL);
        r.step = step;
        r.group = currentStep == null ? 0 : currentStep.id;
        r.toolName = name == null ? "" : name;
        r.args = argsJson == null ? "" : argsJson;
        r.title = toolTitle(r.toolName, r.args);
        r.state = STATE_RUNNING;
        r.expanded = false;
        runningTool = r;
        return r;
    }

    /** 工具调用返回：更新最近一个匹配的运行中工具行；失败标红，结果留着给详情展开。 */
    public Row toolResult(int step, String name, String resultJson) {
        String rj = resultJson == null ? "" : resultJson;
        String nm = name == null ? "" : name;
        Row r = runningTool;
        if (r != null && !nm.isEmpty() && !nm.equals(r.toolName)) r = null;
        if (r == null) {
            for (int i = rows.size() - 1; i >= 0; i--) {
                Row x = rows.get(i);
                if (x.kind == KIND_TOOL && x.state == STATE_RUNNING && (nm.isEmpty() || nm.equals(x.toolName))) {
                    r = x;
                    break;
                }
            }
        }
        if (r == null) r = tool(step, nm, ""); // 没有对应调用（如登录交接后的孤立结果）
        r.result = rj;
        r.state = resultFailed(rj) ? STATE_FAIL : STATE_OK;
        if (runningTool == r) runningTool = null;
        return r;
    }

    /** 状态提示（居中一行）。连续相同的合并。 */
    public Row notice(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return null;
        for (int i = rows.size() - 1; i >= 0; i--) {
            Row x = rows.get(i);
            if (x.kind == KIND_NOTICE) {
                if (x.text.equals(t)) return x;
                break;
            }
            if (x.kind != KIND_NOTICE) break;
        }
        Row r = add(KIND_NOTICE);
        r.text = t;
        return r;
    }

    /** 找到候选。 */
    public Row finish(List<Candidate> cands, String note) {
        closeCurrent();
        Row r = add(KIND_RESULT);
        int n = cands == null ? 0 : cands.size();
        r.title = "找到 " + n + " 个候选";
        r.text = note == null ? "" : note.trim();
        if (cands != null) r.candidates.addAll(cands);
        r.state = STATE_OK;
        return r;
    }

    /** 直接回答用户（不找书）：最终结果行，标题「回答」。 */
    public Row answer(String text) {
        closeCurrent();
        Row r = add(KIND_RESULT);
        r.title = "回答";
        r.text = text == null ? "" : text.trim();
        r.state = STATE_OK;
        return r;
    }

    /** 没找到。 */
    public Row gaveUp(String reason) {
        closeCurrent();
        Row r = add(KIND_RESULT);
        r.title = "没找到";
        r.text = reason == null ? "" : reason.trim();
        r.state = STATE_STOPPED;
        return r;
    }

    /** 出错（模型/网络等）。 */
    public Row error(String message) {
        closeCurrent();
        Row r = add(KIND_RESULT);
        r.title = "出错";
        r.text = message == null ? "" : message.trim();
        r.state = STATE_FAIL;
        return r;
    }

    /** 从持久化的历史恢复一行（保持原 id，供 group 归属与折叠切换）。 */
    public Row restore(Row r) {
        if (r == null) return null;
        if (r.id <= 0) r.id = nextId;
        rows.add(r);
        if (r.id >= nextId) nextId = r.id + 1;
        if (r.kind == KIND_STEP && r.group == 0) r.group = r.id;
        while (rows.size() > MAX_ROWS) rows.remove(0);
        return r;
    }

    /** 删掉指定行以及它之后的所有行（用户消息重新编辑重发用）；找不到返回 false。 */
    public boolean truncateFrom(int rowId) {
        int at = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).id == rowId) {
                at = i;
                break;
            }
        }
        if (at < 0) return false;
        while (rows.size() > at) rows.remove(rows.size() - 1);
        currentStep = null;
        runningTool = null;
        for (Row r : rows) {
            if (r.kind == KIND_STEP) r.current = false;
        }
        return true;
    }

    /** 历史恢复完的收尾：上次没跑完的步骤/工具标成已中断（历史里不存在“进行中”）。 */
    public void finishRestore() {
        for (Row r : rows) {
            if (r.kind == KIND_STEP) r.current = false;
            if (r.kind == KIND_TOOL && r.state == STATE_RUNNING) r.state = STATE_STOPPED;
        }
        currentStep = null;
        runningTool = null;
    }

    /** 用户点了一行：切换折叠状态。返回切换后的 expanded。 */
    public boolean toggle(int rowId) {
        Row r = find(rowId);
        if (r == null) return false;
        if (r.kind != KIND_STEP && r.kind != KIND_TOOL && !isThought(r)) return r.expanded;
        r.expanded = !r.expanded;
        r.userToggled = true;
        return r.expanded;
    }

    // ---------- 读取 ----------

    public int size() {
        return rows.size();
    }

    public List<Row> rows() {
        return rows;
    }

    public Row find(int id) {
        for (Row r : rows) if (r.id == id) return r;
        return null;
    }

    /** 实际要画出来的行：不显示「第 N 步」这类轮次组头，工具行直接平铺（各自可点开详情）；其它行始终可见。 */
    public List<Row> visibleRows() {
        List<Row> out = new ArrayList<>(rows.size());
        for (Row r : rows) {
            if (r.kind == KIND_STEP) continue;
            out.add(r);
        }
        return out;
    }

    /** 步骤组标题：`第 N 步 · 打开网页 ×1、点击链接 ×2 · 失败 1 · 进行中`。 */
    public String stepTitle(Row stepRow) {
        if (stepRow == null || stepRow.kind != KIND_STEP) return "";
        Map<String, Integer> counts = new LinkedHashMap<>();
        int total = 0;
        int failed = 0;
        for (Row r : rows) {
            if (r.kind != KIND_TOOL || r.group != stepRow.group) continue;
            String lab = activityLabel(r.toolName);
            if (lab.isEmpty()) continue;
            Integer old = counts.get(lab);
            counts.put(lab, old == null ? 1 : old + 1);
            total++;
            if (r.state == STATE_FAIL) failed++;
        }
        StringBuilder sb = new StringBuilder("第 ").append(stepRow.step).append(" 步");
        if (total == 0) {
            sb.append(stepRow.current ? " · 请求模型…" : " · 无操作");
            return sb.toString();
        }
        sb.append(" · ");
        boolean first = true;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (!first) sb.append("、");
            first = false;
            sb.append(e.getKey());
            if (e.getValue() > 1) sb.append(" ×").append(e.getValue());
        }
        if (failed > 0) sb.append(" · 失败 ").append(failed);
        if (stepRow.current) sb.append(" · 进行中");
        return sb.toString();
    }

    /** 工具卡片展开后的详情文本：参数 + 结果摘要（+ 结果原文片段）。 */
    public static String detail(Row r) {
        if (r == null || r.kind != KIND_TOOL) return "";
        StringBuilder sb = new StringBuilder();
        String args = prettyArgs(r.toolName, r.args);
        if (!args.isEmpty()) sb.append("参数：").append(args).append("\n");
        if (r.state == STATE_RUNNING) {
            sb.append("结果：（进行中…）");
        } else if (r.state == STATE_STOPPED) {
            sb.append("结果：（已中断）");
        } else {
            sb.append("结果：").append(resultSummary(r.result));
            String raw = compact(r.result, 700);
            if (!raw.isEmpty() && !raw.equals(resultSummary(r.result))) {
                sb.append("\n原文：").append(raw);
            }
        }
        return sb.toString();
    }

    // ---------- 文案（静态，测试可直接断言） ----------

    /** 工具的活动名（步骤组汇总用）：`打开网页` / `点击链接` / … */
    public static String activityLabel(String name) {
        String n = name == null ? "" : name;
        switch (n) {
            case "open": return "打开网页";
            case "click": return "点击链接";
            case "click_text": return "点击文字";
            case "back": return "返回上一页";
            case "snapshot": return "读取页面";
            case "wait_login": return "等待登录";
            case "finish": return "提交候选";
            case "give_up": return "放弃";
            case "excerpt": return "摘抄到本地";
            case "read_excerpts": return "回看摘抄文件";
            case "edit_excerpt": return "编辑摘抄文件";
            case "excerpt_page": return "分段抄录页面";
            case "page_read": return "读取页面段落";
            case "excerpt_part": return "分段摘抄存储";
            case "excerpt_status": return "查看抄录进度";
            case "excerpt_merge": return "合并抄录分段";
            default: return n.isEmpty() ? "" : n;
        }
    }

    /** 工具行标题：动作 + 关键参数（Codex 式一行看懂做了什么）。 */
    public static String toolTitle(String name, String argsJson) {
        Map<?, ?> args = parseMap(argsJson);
        String n = name == null ? "" : name;
        switch (n) {
            case "open": {
                String u = str(args.get("url"));
                return u.isEmpty() ? "打开网页" : "打开 " + shortUrl(u);
            }
            case "click": {
                String i = str(args.get("index"));
                return i.isEmpty() ? "点击链接" : "点击链接 #" + i;
            }
            case "click_text": {
                String t = str(args.get("text"));
                return t.isEmpty() ? "点击文字" : "点击「" + shorten(t, 24) + "」";
            }
            case "back": return "返回上一页";
            case "snapshot": return "读取页面";
            case "wait_login": return "等待用户登录";
            case "finish": {
                int n2 = Json.select(args, "candidates[]").size();
                return n2 > 0 ? "提交候选（" + n2 + " 条）" : "提交候选";
            }
            case "give_up": return "放弃找书";
            case "excerpt": {
                String t = str(args.get("text"));
                String b = str(args.get("book"));
                String head = t.isEmpty() ? "摘抄到本地" : "摘抄「" + shorten(t, 18) + "」";
                return b.isEmpty() ? head : head + " · 《" + shorten(b, 16) + "》";
            }
            case "read_excerpts": {
                String b = str(args.get("book"));
                String idx = str(args.get("index"));
                if (b.isEmpty()) return "列出摘抄文件";
                return "回看《" + shorten(b, 16) + "》摘抄" + (idx.isEmpty() || "0".equals(idx) ? "" : " #" + idx);
            }
            case "edit_excerpt": {
                String b = str(args.get("book"));
                String idx = str(args.get("index"));
                String act = "true".equals(str(args.get("delete"))) ? "删除摘抄" : "编辑摘抄";
                String head = act + " #" + idx;
                return b.isEmpty() ? head : head + " · 《" + shorten(b, 16) + "》";
            }
            case "page_read": {
                String f = str(args.get("from"));
                String c = str(args.get("count"));
                StringBuilder sb = new StringBuilder("读取页面段落 #").append(f.isEmpty() ? "1" : f);
                if (!c.isEmpty()) sb.append("（").append(c).append(" 段）");
                return sb.toString();
            }
            case "excerpt_page": {
                String b = str(args.get("book"));
                String f = str(args.get("from"));
                String t = str(args.get("to"));
                if (!f.isEmpty()) {
                    String seg = f.equals(t) || t.isEmpty() ? f : f + "–" + t;
                    return (b.isEmpty() ? "抄录页面" : "抄录《" + shorten(b, 16) + "》") + "第 " + seg + " 段";
                }
                String off = str(args.get("offset"));
                String len = str(args.get("length"));
                StringBuilder sb = new StringBuilder(b.isEmpty() ? "抄录页面片段" : "抄录《" + shorten(b, 16) + "》");
                if (!off.isEmpty() || !len.isEmpty()) {
                    sb.append(" @").append(off.isEmpty() ? "0" : off);
                    if (!len.isEmpty()) sb.append(" ").append(len).append(" 字");
                }
                return sb.toString();
            }
            case "excerpt_part": {
                String b = str(args.get("book"));
                String t = str(args.get("text"));
                return (b.isEmpty() ? "分段摘抄" : "分段摘抄《" + shorten(b, 16) + "》") + "（" + t.length() + " 字）";
            }
            case "excerpt_status": {
                String b = str(args.get("book"));
                return b.isEmpty() ? "列出分段抄录" : "查看《" + shorten(b, 16) + "》分段进度";
            }
            case "excerpt_merge": {
                String b = str(args.get("book"));
                return b.isEmpty() ? "合并抄录分段" : "合并《" + shorten(b, 16) + "》抄录分段";
            }
            default: return n.isEmpty() ? "工具调用" : "调用 " + n;
        }
    }

    /** 展开后的参数：`url: https://…` 一行一个（candidates 这类长数组只报条数）。 */
    public static String prettyArgs(String name, String argsJson) {
        Map<?, ?> args = parseMap(argsJson);
        if (args.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<?, ?> e : args.entrySet()) {
            String k = String.valueOf(e.getKey());
            Object v = e.getValue();
            String val;
            if (v instanceof List) {
                val = ((List<?>) v).size() + " 条";
            } else if (v instanceof Map) {
                val = JsonOut.write(v);
            } else {
                val = str(v);
            }
            if (val.isEmpty()) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(k).append(": ").append(shorten(val, 200));
        }
        return sb.toString();
    }

    /** 结果摘要：失败原因 / 页面快照（标题 + 正文与链接规模）/ ok 消息 / 原始片段。 */
    public static String resultSummary(String resultJson) {
        if (resultJson == null || resultJson.trim().isEmpty()) return "（空）";
        Object parsed = parse(resultJson);
        if (!(parsed instanceof Map)) return shorten(compact(resultJson, 300), 120);
        Map<?, ?> m = (Map<?, ?>) parsed;
        String error = firstString(m, "error");
        if (!error.isEmpty()) {
            // soft=true：不是真失败（例如“对话里没有可搜的图片”），只显示说明不标失败
            if ("true".equals(firstString(m, "soft"))) return shorten(compact(error, 200), 120);
            return "失败：" + shorten(compact(error, 200), 120);
        }
        String ok = firstString(m, "ok");
        if ("false".equals(ok)) {
            String e2 = firstString(m, "error");
            return "失败：" + (e2.isEmpty() ? "未知错误" : shorten(compact(e2, 200), 120));
        }
        if ("true".equals(ok)) {
            String msg = firstString(m, "message");
            return shorten(compact(msg.isEmpty() ? "完成" : msg, 200), 120);
        }
        String title = firstString(m, "title");
        String url = firstString(m, "url");
        String text = firstString(m, "text");
        int links = Json.select(m, "links[]").size();
        if (!title.isEmpty() || !url.isEmpty() || !text.isEmpty() || links > 0) {
            StringBuilder sb = new StringBuilder();
            if (!title.isEmpty()) sb.append("《").append(shorten(title, 40)).append("》");
            if (!url.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(shortUrl(url));
            }
            if (!text.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append("正文 ").append(text.length()).append(" 字");
            }
            if (links > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append("链接 ").append(links).append(" 条");
            }
            return sb.toString();
        }
        return shorten(compact(resultJson, 300), 120);
    }

    /** 结果是否算失败（有 error 字段或 ok=false）。 */
    public static boolean resultFailed(String resultJson) {
        Object parsed = parse(resultJson);
        if (!(parsed instanceof Map)) return false;
        Map<?, ?> m = (Map<?, ?>) parsed;
        if ("true".equals(firstString(m, "soft"))) return false; // 软错误：说明性提示，不标失败
        if (!firstString(m, "error").isEmpty()) return true;
        return "false".equals(firstString(m, "ok"));
    }

    /** 去掉协议头、留 host+路径，过长截断（标题里用）。 */
    public static String shortUrl(String url) {
        String u = url == null ? "" : url.trim();
        int p = u.indexOf("://");
        if (p >= 0) u = u.substring(p + 3);
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return shorten(u, 48);
    }

    public static String shorten(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    /** 把 JSON 里空白压掉并截断（详情/摘要里用）。 */
    public static String compact(String s, int max) {
        if (s == null) return "";
        String t = s.replace("\r", " ").replace("\n", " ").replaceAll("[ \\t]{2,}", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    // ---------- 内部 ----------

    private void closeCurrent() {
        stopRunningTool();
        if (currentStep != null) {
            currentStep.current = false;
            if (!currentStep.userToggled) currentStep.expanded = false;
            currentStep = null;
        }
    }

    private void stopRunningTool() {
        if (runningTool != null) {
            if (runningTool.state == STATE_RUNNING) runningTool.state = STATE_STOPPED;
            runningTool = null;
        }
    }

    private Row add(int kind) {
        Row r = new Row();
        r.id = nextId++;
        r.kind = kind;
        rows.add(r);
        while (rows.size() > MAX_ROWS) rows.remove(0);
        return r;
    }

    private static Map<?, ?> parseMap(String json) {
        Object o = parse(json);
        if (o instanceof Map) return (Map<?, ?>) o;
        return new LinkedHashMap<String, Object>();
    }

    private static Object parse(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            return Json.parse(json);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String firstString(Map<?, ?> m, String key) {
        Object v = m.get(key);
        String t = Json.text(v);
        return t == null ? "" : t.trim();
    }

    private static String str(Object o) {
        if (o == null) return "";
        String t = Json.text(o);
        if (t != null) return t.trim();
        return String.valueOf(o).trim();
    }
}
