package com.freereader.android.finder;

import android.content.Context;

import com.freereader.android.core.excerpt.Excerpt;
import com.freereader.android.core.excerpt.ExcerptEditor;
import com.freereader.android.core.excerpt.ExcerptMarkdown;
import com.freereader.android.core.excerpt.ExcerptPage;
import com.freereader.android.core.excerpt.ExcerptParts;
import com.freereader.android.core.excerpt.ExcerptReview;
import com.freereader.android.core.excerpt.ExcerptRules;
import com.freereader.android.core.excerpt.ExcerptStore;
import com.freereader.android.core.finder.AgentSession;
import com.freereader.android.core.util.Json;
import com.freereader.android.core.util.JsonOut;
import com.freereader.android.diag.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 自动摘抄的落盘实现（AgentSession.ExcerptSink）：模型调用 excerpt 工具时，
 * 从当前页面快照补齐 页面标题/网址/网站，写入本地摘抄本并重写「下载/FreeReader/摘抄/<书名或标题>-摘抄.md」
 * （文件自动注明出处与版权声明）。没有用户界面：全程由 AI 在阅读在线页面时自动触发。
 * 另提供 read_excerpts（review 摘抄文件内容）与 edit_excerpt（跨页续写/改写/删除条目）。
 */
public final class AgentExcerpts implements AgentSession.ExcerptSink {

    /** 提供当前页面快照 JSON 与完整正文（Android 侧由 WebBrowser 提供）。 */
    public interface PageSource {
        String snapshotJson();

        /** 当前页面完整正文（不截断；excerpt_page 直接从这里切片写分段文件，不经过模型上下文）。 */
        default String fullText() {
            return "";
        }
    }

    /** 当前会话 id 来源（FinderActivity 的 chatId；不同会话的摘抄/抄录文件互相区分）。 */
    public interface SessionSource {
        String sessionId();
    }

    private final Context ctx;
    private final ExcerptStore legacyStore;
    private final File excerptsBase;
    private final File partsBase;
    private final PageSource page;
    private final SessionSource session;

    public AgentExcerpts(Context ctx, ExcerptStore store, PageSource page) {
        this(ctx, store, page, null);
    }

    public AgentExcerpts(Context ctx, ExcerptStore store, PageSource page, SessionSource session) {
        this.ctx = ctx.getApplicationContext();
        this.legacyStore = store;
        this.excerptsBase = new File(this.ctx.getFilesDir(), "excerpts");
        this.partsBase = new File(excerptsBase, "parts");
        this.page = page;
        this.session = session;
    }

    /** 当前会话原始 id（取不到为空）。 */
    private String sid() {
        try {
            String s = session == null ? "" : session.sessionId();
            return s == null ? "" : s.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 当前会话的任务标签（写进文件名/头部，如 20261229-211000；无会话为空）。 */
    private String sessionTag() {
        return ExcerptRules.sessionTag(sid());
    }

    /** 当前会话的短摘抄存储：每个会话一个 excerpts/sessions/<key>/excerpts.json；无会话/老数据用 legacyStore。 */
    private ExcerptStore store() {
        String k = ExcerptRules.sessionKey(sid());
        if ("default".equals(k)) return legacyStore;
        return new ExcerptStore(new File(new File(excerptsBase, "sessions"), k));
    }

    /** 当前会话的分段抄录存储：parts/<会话>/<书名>/；访问某本书时顺手把旧版未分会话的分段搬进当前会话。 */
    private ExcerptParts parts(String book) {
        String k = ExcerptRules.sessionKey(sid());
        File root = new File(partsBase, k);
        if (!"default".equals(k) && book != null && !book.trim().isEmpty()) {
            ExcerptParts.adoptLegacy(partsBase, root, ExcerptRules.cleanTitle(book));
        }
        return new ExcerptParts(root);
    }

    /** 当前页面快照里的 title/url（{title, url}，取不到为空串）。 */
    private String[] pageInfo() {
        String pageTitle = "", url = "";
        try {
            String snap = page == null ? null : page.snapshotJson();
            if (snap != null && !snap.isEmpty()) {
                Object o = Json.parse(snap);
                pageTitle = Json.firstString(o, "title");
                url = Json.firstString(o, "url");
            }
        } catch (Throwable ignored) {
        }
        return new String[]{pageTitle == null ? "" : pageTitle.trim(), url == null ? "" : url.trim()};
    }

    @Override
    public String save(String text, String book, String author, String note) {
        String norm = ExcerptRules.normalize(text);
        String problem = ExcerptRules.validate(norm);
        if (!problem.isEmpty()) return err(problem);

        String pageTitle = "", url = "";
        try {
            String snap = page == null ? null : page.snapshotJson();
            if (snap != null && !snap.isEmpty()) {
                Object o = Json.parse(snap);
                pageTitle = Json.firstString(o, "title");
                url = Json.firstString(o, "url");
            }
        } catch (Throwable ignored) {
        }

        Excerpt e = new Excerpt();
        e.text = norm;
        e.note = ExcerptRules.normalize(note == null ? "" : note);
        e.bookTitle = book == null ? "" : book.trim();
        e.author = author == null ? "" : author.trim();
        e.pageTitle = pageTitle == null ? "" : pageTitle.trim();
        e.url = url == null ? "" : url.trim();
        e.site = ExcerptRules.siteOf(e.url);
        e.session = sessionTag();
        e.createdAt = System.currentTimeMillis();

        ExcerptStore st = store();
        Excerpt dup = st.findByText(ExcerptRules.sourceKey(e), norm);
        if (dup != null) {
            Log.line("excerpt", "AI 摘抄 重复跳过 书=《" + e.bookTitle + "》 host=" + e.site);
            return ok("这句已经摘抄过，未重复保存：" + ExcerptMarkdown.exportFileName(dup, st.list()));
        }

        if (!st.add(e)) return err("保存摘抄失败");
        String path;
        try {
            path = ExcerptExporter.exportSource(ctx, st.list(), e);
        } catch (Throwable t) {
            Log.line("excerpt", "AI 摘抄 导出失败 " + Log.stack(t));
            return ok("已记入摘抄本（导出文件失败：" + t.getMessage() + "）");
        }
        Log.line("excerpt", "AI 摘抄 ok 字数=" + norm.length() + " 书=《" + e.bookTitle + "》 host=" + e.site + " path=" + path);
        return ok("已摘抄 " + norm.length() + " 字到本地：" + path);
    }

    /** 查看摘抄文件（review 文件内容）：selector 为空列全部文件；带书名看条目与 Markdown；index>=1 单条。 */
    @Override
    public String review(String selector, int index) {
        try {
            return ExcerptReview.readJson(store().list(), selector, index);
        } catch (Throwable t) {
            Log.line("excerpt", "AI 摘抄查看失败 " + Log.stack(t));
            return err("查看摘抄失败：" + t.getMessage());
        }
    }

    /** 编辑某份摘抄文件的第 index 条（append 续抄 / text 改写 / note 改备注 / delete 删除），并同步导出文件。 */
    @Override
    public String edit(String selector, int index, String text, String append, String note, boolean delete) {
        try {
            ExcerptStore st = store();
            ExcerptEditor.Result r = ExcerptEditor.apply(st, selector, index, text, append, note, delete);
            if (!r.ok) return err(r.error);
            List<Excerpt> after = st.list();
            String path = "";
            String exportErr = "";
            try {
                if (r.deleted) {
                    ExcerptExporter.syncAfterDelete(ctx, after, r.entry);
                } else {
                    Excerpt first = null;
                    String key = ExcerptRules.sourceKey(r.entry);
                    for (Excerpt x : after) {
                        if (ExcerptRules.sourceKey(x).equals(key)) {
                            first = x;
                            break;
                        }
                    }
                    if (first != null) path = ExcerptExporter.exportSource(ctx, after, first);
                }
            } catch (Throwable t) {
                exportErr = String.valueOf(t.getMessage());
            }
            Log.line("excerpt", "AI 摘抄编辑 " + (r.deleted ? "删除" : "修改") + " 书=《" + ExcerptRules.cleanTitle(r.entry.bookTitle)
                    + "》 #" + index + " 剩余=" + r.remaining + (exportErr.isEmpty() ? "" : " err=" + exportErr));
            StringBuilder msg = new StringBuilder();
            msg.append(r.deleted ? "已删除第 " : "已更新第 ").append(index).append(" 条（《")
                    .append(ExcerptRules.cleanTitle(r.entry.bookTitle)).append("》现共 ").append(r.remaining).append(" 条");
            if (!exportErr.isEmpty()) msg.append("，导出文件失败：").append(exportErr);
            else if (!path.isEmpty()) msg.append("，文件：").append(path);
            msg.append("）。可调用 read_excerpts 复核文件内容。");
            return ok(msg.toString());
        } catch (Throwable t) {
            Log.line("excerpt", "AI 摘抄编辑失败 " + Log.stack(t));
            return err("编辑摘抄失败：" + t.getMessage());
        }
    }

    // ---------- 整书分段抄录（excerpt_page / excerpt_part / excerpt_status / excerpt_merge） ----------

    /** 读取当前页面正文的带编号段落（给 AI 判断哪些段是书籍正文，跳过导航/广告/目录行）。 */
    @Override
    public String readPage(int from, int count) {
        try {
            String text = page == null ? "" : page.fullText();
            if (text == null) text = "";
            if (text.isEmpty()) return err("当前页面没有可读取的正文（先 open 打开阅读页）");
            List<ExcerptPage.Para> paras = ExcerptPage.split(text, 600);
            String[] info = pageInfo();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", true);
            m.put("title", info[0]);
            m.put("url", info[1]);
            m.put("pageChars", text.length());
            m.put("paraTotal", paras.size());
            List<Object> arr = new ArrayList<>();
            if (paras.isEmpty()) {
                m.put("from", 1);
                m.put("to", 0);
                m.put("nextFrom", 0);
                m.put("done", true);
                m.put("paragraphs", arr);
                m.put("message", "页面没有可读的段落");
                return JsonOut.write(m);
            }
            int f = Math.max(1, Math.min(from, paras.size()));
            int cnt = Math.max(1, Math.min(count, 40));
            int budget = 2200;
            int used = 0;
            int last = f - 1;
            for (int i = f; i <= paras.size() && arr.size() < cnt; i++) {
                ExcerptPage.Para p = paras.get(i - 1);
                if (!arr.isEmpty() && used + p.text.length() > budget) break;
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("n", p.n);
                pm.put("chars", p.end - p.start);
                pm.put("text", p.text);
                arr.add(pm);
                used += p.text.length();
                last = i;
            }
            boolean done = last >= paras.size();
            m.put("from", f);
            m.put("to", last);
            m.put("nextFrom", done ? 0 : last + 1);
            m.put("done", done);
            m.put("paragraphs", arr);
            m.put("hint", "用 excerpt_page(book, from=要抄的起始段, to=要抄的结束段) 让系统原样抄正文段（跳过导航/广告/目录行）；"
                    + "抄完后对应段落文本会自动从上下文移除，只留抽取记录；本批没读完用 page_read(from=nextFrom) 继续");
            Log.line("excerpt", "AI 分段抄录 page_read 段=" + f + "–" + last + "/" + paras.size() + " 字数=" + used);
            return JsonOut.write(m);
        } catch (Throwable t) {
            Log.line("excerpt", "AI 分段抄录 page_read 失败 " + Log.stack(t));
            return err("读取页面段落失败：" + t.getMessage());
        }
    }

    /** AI 判定正文后按段落区间原样抄录：把页面第 from..to 段（含两端）的原文写进下一分段。 */
    @Override
    public String copyPageParas(String book, String author, int from, int to) {
        try {
            String b = ExcerptRules.cleanTitle(book);
            if (b.isEmpty()) return err("缺少 book（书名）");
            String text = page == null ? "" : page.fullText();
            if (text == null) text = "";
            if (text.isEmpty()) return err("当前页面没有可抄录的正文（先 open 打开阅读页，再调用 excerpt_page）");
            List<ExcerptPage.Para> paras = ExcerptPage.split(text, 600);
            if (paras.isEmpty()) return err("当前页面没有可抄录的段落");
            if (from < 1 || to < from || to > paras.size()) {
                return err("段号越界：from=" + from + " to=" + to + "（当前页共 " + paras.size() + " 段，先用 page_read 看段号）");
            }
            String slice = ExcerptPage.slice(paras, text, from, to);
            if (slice == null || slice.trim().isEmpty()) return err("所选段落为空");
            int startOffset = paras.get(from - 1).start;
            int endOffset = paras.get(to - 1).end;
            String[] info = pageInfo();
            String pageTitle = info[0], url = info[1];
            ExcerptParts ps = parts(b);
            for (ExcerptParts.PartMeta p : ps.parts(b)) {
                if ("page".equals(p.kind) && p.offset == startOffset && !url.isEmpty() && p.url.equals(url)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("ok", true);
                    m.put("book", b);
                    m.put("skipped", true);
                    m.put("seq", p.seq);
                    m.put("from", from);
                    m.put("to", to);
                    m.put("paraTotal", paras.size());
                    m.put("message", "从第 " + from + " 段起的内容已经抄过（第 " + p.seq + " 段，当时抄到 offset "
                            + (p.offset + p.chars) + "），已跳过重复；请用 page_read 看后面的段落（或换下一页）");
                    return JsonOut.write(m);
                }
            }
            List<ExcerptParts.PartMeta> added = ps.appendAuto(b, author, slice, pageTitle, url, ExcerptRules.siteOf(url), "page", startOffset);
            ExcerptParts.PartMeta p = added.get(0);
            ExcerptParts.PartMeta lastP = added.get(added.size() - 1);
            ExcerptParts.Notebook nb = ps.load(b);
            String seqRange = added.size() == 1 ? String.valueOf(p.seq) : p.seq + "–" + lastP.seq;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", true);
            m.put("book", b);
            m.put("seq", p.seq);
            m.put("seqFrom", p.seq);
            m.put("seqTo", lastP.seq);
            m.put("addedParts", added.size());
            m.put("chars", slice.length());
            m.put("from", from);
            m.put("to", to);
            m.put("paraTotal", paras.size());
            m.put("offset", startOffset);
            m.put("endOffset", endOffset);
            m.put("parts", nb == null ? 0 : nb.parts.size());
            m.put("totalChars", nb == null ? 0 : nb.totalChars());
            m.put("message", "已抄录第 " + seqRange + " 段（原页第 " + ExcerptPage.range(from, to) + " 段，共 " + slice.length()
                    + " 字" + (added.size() > 1 ? "；超过单段 " + ExcerptParts.MAX_PART_CHARS + " 字，已自动拆成 " + added.size() + " 段" : "")
                    + "）到《" + b + "》，累计 " + m.get("parts") + " 段 " + m.get("totalChars") + " 字；"
                    + "这段的页面文本已从上下文移除；继续 page_read(from=" + (to + 1) + ") 看后面段落，或打开下一页");
            Log.line("excerpt", "AI 分段抄录 page(段落) 书=《" + b + "》 seq=" + seqRange + "(+" + added.size() + ") 段=" + from + "–" + to
                    + "/" + paras.size() + " chars=" + slice.length() + " offset=" + startOffset + " host=" + p.site);
            return JsonOut.write(m);
        } catch (Throwable t) {
            Log.line("excerpt", "AI 分段抄录 page(段落) 失败 " + Log.stack(t));
            return err("抄录页面失败：" + t.getMessage());
        }
    }

    /** 把当前页面正文 [offset, offset+length) 直接抄进该书的下一分段（正文不经过模型）。 */
    @Override
    public String copyPage(String book, String author, int offset, int length) {
        try {
            String b = ExcerptRules.cleanTitle(book);
            if (b.isEmpty()) return err("缺少 book（书名）");
            int len = length <= 0 ? ExcerptParts.DEFAULT_PAGE_CHUNK : Math.min(length, ExcerptParts.MAX_PART_CHARS);
            int off = Math.max(0, offset);
            String text = page == null ? "" : page.fullText();
            if (text == null) text = "";
            if (text.isEmpty()) return err("当前页面没有可抄录的正文（先 open 打开阅读页，再调用 excerpt_page）");
            int total = text.length();
            String[] info = pageInfo();
            String pageTitle = info[0], url = info[1];
            if (off >= total) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ok", true);
                m.put("book", b);
                m.put("skipped", true);
                m.put("pageChars", total);
                m.put("pageDone", true);
                m.put("nextOffset", total);
                m.put("message", "offset=" + off + " 已到页面末尾（本页共 " + total + " 字），无需再抄；打开下一页继续或调用 excerpt_merge 合并");
                return JsonOut.write(m);
            }
            int end = Math.min(total, off + len);
            String slice = text.substring(off, end);
            if (slice.trim().isEmpty()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ok", true);
                m.put("book", b);
                m.put("skipped", true);
                m.put("pageChars", total);
                m.put("nextOffset", end);
                m.put("pageDone", end >= total);
                m.put("message", "这段是空白，没有存分段；接着用 offset=" + end + " 继续");
                return JsonOut.write(m);
            }
            // 防重复：同一页同一 offset 已经抄过 → 跳过并指回 nextOffset（避免上下文压缩后模型从 0 重抄）
            ExcerptParts ps = parts(b);
            List<ExcerptParts.PartMeta> existing = ps.parts(b);
            for (ExcerptParts.PartMeta p : existing) {
                if ("page".equals(p.kind) && p.offset == off && !url.isEmpty() && p.url.equals(url)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("ok", true);
                    m.put("book", b);
                    m.put("skipped", true);
                    m.put("seq", p.seq);
                    m.put("nextOffset", p.offset + p.chars);
                    m.put("pageDone", p.offset + p.chars >= total);
                    m.put("pageChars", total);
                    m.put("message", "该起点已经抄过（第 " + p.seq + " 段），已跳过重复；继续请用 offset=nextOffset");
                    return JsonOut.write(m);
                }
            }
            ExcerptParts.PartMeta p = ps.append(b, author, slice, pageTitle, url, ExcerptRules.siteOf(url), "page", off);
            ExcerptParts.Notebook nb = ps.load(b);
            boolean done = end >= total;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", true);
            m.put("book", b);
            m.put("seq", p.seq);
            m.put("chars", p.chars);
            m.put("parts", nb == null ? 0 : nb.parts.size());
            m.put("totalChars", nb == null ? 0 : nb.totalChars());
            m.put("pageChars", total);
            m.put("nextOffset", end);
            m.put("pageDone", done);
            m.put("message", "已抄录第 " + p.seq + " 段（" + p.chars + " 字）到《" + b + "》，本页剩余 " + (total - end) + " 字"
                    + (done ? "（本页已抄完，请打开下一页继续，或调用 excerpt_merge 合并）" : "；接着用 offset=" + end + " 继续抄"));
            Log.line("excerpt", "AI 分段抄录 page 书=《" + b + "》 seq=" + p.seq + " chars=" + p.chars + " offset=" + off
                    + " pageChars=" + total + " host=" + p.site);
            return JsonOut.write(m);
        } catch (Throwable t) {
            Log.line("excerpt", "AI 分段抄录 page 失败 " + Log.stack(t));
            return err("抄录页面失败：" + t.getMessage());
        }
    }

    /** 手动分段：把模型给的一段文字存进下一分段；超过 MAX_PART_CHARS 自动拆成多段（不报错）。 */
    @Override
    public String addPart(String book, String author, String text) {
        try {
            String b = ExcerptRules.cleanTitle(book);
            if (b.isEmpty()) return err("缺少 book（书名）");
            if (text == null || text.trim().isEmpty()) return err("分段内容为空");
            String[] info = pageInfo();
            ExcerptParts ps = parts(b);
            List<ExcerptParts.PartMeta> added = ps.appendAuto(b, author, text, info[0], info[1],
                    ExcerptRules.siteOf(info[1]), "text", 0);
            ExcerptParts.PartMeta p = added.get(0);
            ExcerptParts.PartMeta lastP = added.get(added.size() - 1);
            int addedChars = 0;
            for (ExcerptParts.PartMeta x : added) addedChars += x.chars;
            ExcerptParts.Notebook nb = ps.load(b);
            String seqRange = added.size() == 1 ? String.valueOf(p.seq) : p.seq + "–" + lastP.seq;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", true);
            m.put("book", b);
            m.put("seq", p.seq);
            m.put("seqFrom", p.seq);
            m.put("seqTo", lastP.seq);
            m.put("addedParts", added.size());
            m.put("chars", addedChars);
            m.put("parts", nb == null ? 0 : nb.parts.size());
            m.put("totalChars", nb == null ? 0 : nb.totalChars());
            m.put("message", "已存第 " + seqRange + " 段（" + addedChars + " 字"
                    + (added.size() > 1 ? "；超过单段 " + ExcerptParts.MAX_PART_CHARS + " 字，已自动拆成 " + added.size() + " 段" : "")
                    + "）到《" + b + "》，累计 " + m.get("parts") + " 段 " + m.get("totalChars")
                    + " 字；继续下一段或调用 excerpt_merge 校验合并");
            Log.line("excerpt", "AI 分段抄录 part 书=《" + b + "》 seq=" + seqRange + "(+" + added.size() + ") chars=" + addedChars);
            return JsonOut.write(m);
        } catch (Throwable t) {
            Log.line("excerpt", "AI 分段抄录 part 失败 " + Log.stack(t));
            return err("保存分段失败：" + t.getMessage());
        }
    }

    @Override
    public String partsStatus(String book) {
        try {
            String b = ExcerptRules.cleanTitle(book);
            if (b.isEmpty()) return ExcerptParts.listJson(new ExcerptParts(new File(partsBase, ExcerptRules.sessionKey(sid()))));
            return ExcerptParts.statusJson(parts(b), b);
        } catch (Throwable t) {
            Log.line("excerpt", "AI 分段抄录进度失败 " + Log.stack(t));
            return err("查看分段进度失败：" + t.getMessage());
        }
    }

    /** 校验分段齐全后合并成整书抄录 Markdown（下载/FreeReader/摘抄/<书名>-抄录.md）。 */
    @Override
    public String mergeParts(String book, int expectedChars, int expectedParts) {
        try {
            String b = ExcerptRules.cleanTitle(book);
            if (b.isEmpty()) return err("缺少 book（书名）");
            ExcerptParts ps = parts(b);
            ExcerptParts.MergeResult r = ps.merge(b, expectedChars, expectedParts);
            if (!r.ok) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ok", false);
                m.put("error", r.error);
                m.put("book", b);
                if (!r.missing.isEmpty()) m.put("missing", new ArrayList<Object>(r.missing));
                return JsonOut.write(m);
            }
            String path = "";
            String exportErr = "";
            try {
                ExcerptParts.Notebook nb = ps.load(b);
                path = ExcerptExporter.exportBookCopy(ctx, nb, ps.parts(b), r.text, sessionTag());
            } catch (Throwable t) {
                exportErr = String.valueOf(t.getMessage());
                Log.line("excerpt", "AI 分段抄录导出失败 " + Log.stack(t));
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", true);
            m.put("book", b);
            m.put("parts", r.parts);
            m.put("chars", r.chars);
            if (!path.isEmpty()) m.put("file", path);
            StringBuilder msg = new StringBuilder();
            msg.append("已校验 ").append(r.parts).append(" 段齐全（共 ").append(r.chars).append(" 字）并合并");
            if (!exportErr.isEmpty()) msg.append("（导出文件失败：").append(exportErr).append("）");
            else msg.append("到 ").append(path).append("（这是手机存储里的真实路径；也可在书架「导入」里选中这个 .md 文件，加入书架用纯文本阅读）");
            m.put("message", msg.toString());
            Log.line("excerpt", "AI 分段抄录 merge 书=《" + b + "》 段=" + r.parts + " 字=" + r.chars + " path=" + path
                    + (exportErr.isEmpty() ? "" : " err=" + exportErr));
            return JsonOut.write(m);
        } catch (Throwable t) {
            Log.line("excerpt", "AI 分段抄录合并失败 " + Log.stack(t));
            return err("合并失败：" + t.getMessage());
        }
    }

    private static String ok(String msg) {
        return "{\"ok\":true,\"message\":" + JsonOut.quote(msg) + "}";
    }

    private static String err(String msg) {
        return "{\"ok\":false,\"error\":" + JsonOut.quote(msg) + "}";
    }
}
