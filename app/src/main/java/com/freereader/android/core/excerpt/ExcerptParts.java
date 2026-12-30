package com.freereader.android.core.excerpt;

import com.freereader.android.core.util.Json;
import com.freereader.android.core.util.JsonOut;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 分段摘抄 / 整书抄录的本地存储（纯 Java，java.io）。一本书一个"分段笔记本"目录：
 *   <root>/<bookKey>/meta.json  元数据（书名/作者/各段信息/是否已合并）
 *   <root>/<bookKey>/001.txt    第 1 段正文（每段单独一个文件，分段存储）
 *   ...
 *   <root>/<bookKey>/merged.txt 校验分段齐全后合并的全文
 * 每段最多 MAX_PART_CHARS 字：模型一次发不完十几万字的书，就一段一段存，最后校验 1..N 连续齐全再合并。
 */
public final class ExcerptParts {

    /** 单段最多字数（模型一次工具调用能安全发出的量级；整书分多段存）。 */
    public static final int MAX_PART_CHARS = 3000;
    /** excerpt_page 不传 length 时的默认抄录长度。 */
    public static final int DEFAULT_PAGE_CHUNK = 1500;

    private final File root;

    public ExcerptParts(File root) {
        this.root = root;
    }

    public static final class PartMeta {
        public int seq;
        public int chars;
        public String pageTitle = "";
        public String url = "";
        public String site = "";
        public String kind = "text"; // page = 从网页正文按偏移直接抄；text = 模型给的一段文字
        public int offset;           // page 段在该页正文里的起始偏移（text 段为 0）
        public long createdAt;
    }

    public static final class Notebook {
        public String book = "";
        public String author = "";
        public long createdAt;
        public long updatedAt;
        public long mergedAt;
        public int mergedChars;
        public final List<PartMeta> parts = new ArrayList<>();

        public int maxSeq() {
            int m = 0;
            for (PartMeta p : parts) if (p.seq > m) m = p.seq;
            return m;
        }

        public int totalChars() {
            int n = 0;
            for (PartMeta p : parts) n += p.chars;
            return n;
        }

        public List<Integer> missingSeqs() {
            List<Integer> miss = new ArrayList<>();
            Set<Integer> have = new HashSet<>();
            for (PartMeta p : parts) have.add(p.seq);
            int max = maxSeq();
            for (int i = 1; i <= max; i++) if (!have.contains(i)) miss.add(i);
            return miss;
        }

        public boolean complete() {
            return !parts.isEmpty() && missingSeqs().isEmpty();
        }
    }

    public static final class MergeResult {
        public boolean ok;
        public String error = "";
        public String book = "";
        public int parts;
        public int chars;
        public String text = "";
        public final List<Integer> missing = new ArrayList<>();
    }

    /** 文件名用的书键（去书名号 + 文件名清洗）。 */
    public static String bookKey(String book) {
        String t = ExcerptRules.cleanTitle(book);
        String safe = ExcerptRules.sanitizeFileName(t, 40);
        return safe.isEmpty() ? "untitled" : safe;
    }

    /** 校验一段文字能否存为分段；返回错误说明，空串 = 通过。 */
    public static String partTextProblem(String text) {
        if (text == null || text.trim().isEmpty()) return "分段内容为空";
        if (text.length() > MAX_PART_CHARS) {
            return "单段最多 " + MAX_PART_CHARS + " 字（当前 " + text.length() + " 字），请拆成多段分次存";
        }
        return "";
    }

    /**
     * 把过长文字切成多块（每块 ≤ maxChars，不丢字符）：优先在换行处切，其次标点/空格，兜底硬切。
     * 用于「一次选了很多段 / 一次性给了长文」时自动拆成多段存储，而不是报错。
     */
    public static List<String> splitChunks(String text, int maxChars) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        int max = Math.max(50, maxChars);
        int len = text.length();
        int pos = 0;
        while (pos < len) {
            int end = Math.min(len, pos + max);
            if (end < len) {
                int cut = -1;
                for (int i = end - 1; i > pos + max / 2; i--) {
                    if (text.charAt(i) == '\n') {
                        cut = i + 1;
                        break;
                    }
                }
                if (cut < 0) {
                    for (int i = end - 1; i > pos + max / 2; i--) {
                        char c = text.charAt(i);
                        if ("。！？；!?;，,、 ".indexOf(c) >= 0) {
                            cut = i + 1;
                            break;
                        }
                    }
                }
                if (cut > pos) end = cut;
                else end = ExcerptPage.boundary(text, end);
            }
            out.add(text.substring(pos, end));
            pos = end;
        }
        return out;
    }

    /**
     * 旧版本把整书分段存在 parts/<书名>/（不分会话）；新版本按会话分目录 parts/<会话>/<书名>/。
     * 访问某本书时若当前会话目录里还没有、而旧的未分会话目录里有，就把旧目录搬进当前会话（一次性，保留数据）。
     */
    public static void adoptLegacy(File legacyRoot, File sessionRoot, String book) {
        try {
            if (legacyRoot == null || sessionRoot == null || book == null) return;
            if (legacyRoot.getCanonicalPath().equals(sessionRoot.getCanonicalPath())) return;
            String key = bookKey(book);
            if (key.isEmpty()) return;
            File src = new File(legacyRoot, key);
            File dst = new File(sessionRoot, key);
            if (!src.isDirectory() || dst.exists()) return;
            File parent = dst.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return;
            if (src.renameTo(dst)) return;
            if (copyTree(src, dst)) deleteTree(src);
        } catch (Throwable ignored) {
        }
    }

    private static boolean copyTree(File src, File dst) {
        File[] kids = src.listFiles();
        if (kids == null) return false;
        if (!dst.isDirectory() && !dst.mkdirs()) return false;
        boolean ok = true;
        for (File f : kids) {
            File t = new File(dst, f.getName());
            if (f.isDirectory()) {
                if (!copyTree(f, t)) ok = false;
            } else {
                try (java.io.InputStream in = new java.io.FileInputStream(f);
                     java.io.OutputStream out = new java.io.FileOutputStream(t)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                } catch (Throwable e) {
                    ok = false;
                }
            }
        }
        return ok;
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) {
            if (k.isDirectory()) deleteTree(k);
            else k.delete();
        }
        f.delete();
    }

    private File bookDir(String book) {
        return new File(root, bookKey(book));
    }

    private File metaFile(String book) {
        return new File(bookDir(book), "meta.json");
    }

    private File partFile(String book, int seq) {
        return new File(bookDir(book), String.format(Locale.US, "%03d.txt", seq));
    }

    private File mergedFile(String book) {
        return new File(bookDir(book), "merged.txt");
    }

    /** 读取一本书的分段笔记本；没有返回 null。 */
    public Notebook load(String book) {
        String clean = ExcerptRules.cleanTitle(book);
        if (clean.isEmpty()) return null;
        File f = metaFile(clean);
        if (!f.isFile()) return null;
        try {
            Object o = Json.parse(readText(f));
            if (!(o instanceof Map)) return null;
            Map<?, ?> m = (Map<?, ?>) o;
            Notebook nb = new Notebook();
            nb.book = Json.firstString(m, "book");
            if (nb.book.isEmpty()) nb.book = clean;
            nb.book = ExcerptRules.cleanTitle(nb.book);
            nb.author = Json.firstString(m, "author");
            nb.createdAt = (long) num(m.get("createdAt"));
            nb.updatedAt = (long) num(m.get("updatedAt"));
            nb.mergedAt = (long) num(m.get("mergedAt"));
            nb.mergedChars = (int) num(m.get("mergedChars"));
            for (Object po : Json.select(m, "parts[]")) {
                if (!(po instanceof Map)) continue;
                Map<?, ?> pm = (Map<?, ?>) po;
                PartMeta p = new PartMeta();
                p.seq = (int) num(pm.get("seq"));
                p.chars = (int) num(pm.get("chars"));
                p.pageTitle = Json.firstString(pm, "pageTitle");
                p.url = Json.firstString(pm, "url");
                p.site = Json.firstString(pm, "site");
                String kind = Json.firstString(pm, "kind");
                p.kind = kind.isEmpty() ? "text" : kind;
                p.offset = (int) num(pm.get("offset"));
                p.createdAt = (long) num(pm.get("createdAt"));
                if (p.seq > 0) nb.parts.add(p);
            }
            sortParts(nb.parts);
            return nb;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 所有分段笔记本（按更新时间倒序）。 */
    public List<Notebook> notebooks() {
        List<Notebook> out = new ArrayList<>();
        File[] dirs = root.listFiles();
        if (dirs == null) return out;
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            File mf = new File(d, "meta.json");
            if (!mf.isFile()) continue;
            Notebook nb = load(d.getName());
            if (nb != null && !nb.parts.isEmpty()) out.add(nb);
        }
        Collections.sort(out, new Comparator<Notebook>() {
            @Override
            public int compare(Notebook a, Notebook b) {
                return Long.compare(b.updatedAt, a.updatedAt);
            }
        });
        return out;
    }

    public List<PartMeta> parts(String book) {
        Notebook nb = load(book);
        return nb == null ? new ArrayList<PartMeta>() : nb.parts;
    }

    public int nextSeq(String book) {
        Notebook nb = load(book);
        return nb == null ? 1 : nb.maxSeq() + 1;
    }

    public int totalChars(String book) {
        Notebook nb = load(book);
        return nb == null ? 0 : nb.totalChars();
    }

    public boolean complete(String book) {
        Notebook nb = load(book);
        return nb != null && nb.complete();
    }

    public List<Integer> missing(String book) {
        Notebook nb = load(book);
        return nb == null ? new ArrayList<Integer>() : nb.missingSeqs();
    }

    /** 读到第 seq 段正文；文件不在返回 null。 */
    public String readPart(String book, int seq) {
        File f = partFile(ExcerptRules.cleanTitle(book), seq);
        if (!f.isFile()) return null;
        try {
            return readText(f);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 追加任意长度的一段文字：超过 MAX_PART_CHARS 时自动按 splitChunks 切成多段依次存储（不报错），
     * 返回本次新增的分段列表（seq 连续）。kind=page 时各段 offset 连续，合并时仍无缝拼接。
     */
    public List<PartMeta> appendAuto(String book, String author, String text, String pageTitle, String url, String site,
                                     String kind, int offset) throws IOException {
        String t = text == null ? "" : text;
        t = t.replace("\r\n", "\n").replace('\r', '\n');
        if ("text".equals(kind)) t = ExcerptRules.normalize(t);
        if (t.trim().isEmpty()) throw new IllegalArgumentException("分段内容为空");
        List<PartMeta> added = new ArrayList<>();
        int pagePos = offset;
        for (String chunk : splitChunks(t, MAX_PART_CHARS)) {
            if (chunk.trim().isEmpty() && "text".equals(kind)) continue;
            if (chunk.isEmpty()) continue;
            int off = "page".equals(kind) ? pagePos : 0;
            PartMeta p = append(book, author, chunk, pageTitle, url, site, kind, off);
            added.add(p);
            if ("page".equals(kind)) pagePos += chunk.length();
        }
        if (added.isEmpty()) throw new IllegalArgumentException("分段内容为空");
        return added;
    }

    /**
     * 新增一个分段（seq 自动顺延）。kind=page 时保留原样（按页偏移切片，拼接时无缝）；
     * kind=text 时做常规规范化。写文件 + 更新 meta；之前合并过的标记会被清掉（需要重新合并）。
     */
    public PartMeta append(String book, String author, String text, String pageTitle, String url, String site,
                           String kind, int offset) throws IOException {
        String clean = ExcerptRules.cleanTitle(book);
        if (clean.isEmpty()) throw new IllegalArgumentException("缺少书名");
        if (text == null) text = "";
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        if ("text".equals(kind)) text = ExcerptRules.normalize(text);
        String problem = partTextProblem(text);
        if (!problem.isEmpty()) throw new IllegalArgumentException(problem);

        Notebook nb = load(clean);
        if (nb == null) {
            nb = new Notebook();
            nb.book = clean;
            nb.createdAt = System.currentTimeMillis();
        }
        String a = author == null ? "" : author.trim();
        if (!a.isEmpty()) nb.author = a;
        long now = System.currentTimeMillis();
        PartMeta p = new PartMeta();
        p.seq = nb.maxSeq() + 1;
        p.chars = text.length();
        p.pageTitle = pageTitle == null ? "" : pageTitle.trim();
        p.url = url == null ? "" : url.trim();
        p.site = (site == null || site.isEmpty()) ? ExcerptRules.siteOf(p.url) : site.trim();
        p.kind = "page".equals(kind) ? "page" : "text";
        p.offset = "page".equals(p.kind) ? Math.max(0, offset) : 0;
        p.createdAt = now;

        File dir = bookDir(clean);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("mkdirs failed " + dir);
        writeText(partFile(clean, p.seq), text);
        nb.parts.add(p);
        nb.updatedAt = now;
        nb.mergedAt = 0;
        nb.mergedChars = 0;
        saveMeta(clean, nb);
        return p;
    }

    /**
     * 校验分段齐全（seq 1..N 连续、无缺段、段文件都在）后按顺序合并写 merged.txt。
     * 同一页相邻的 page 片段（同 url 且 offset 连续）无缝拼接；其它分段之间用空行分隔。
     */
    public MergeResult merge(String book, int expectedChars, int expectedParts) {
        MergeResult r = new MergeResult();
        String clean = ExcerptRules.cleanTitle(book);
        r.book = clean;
        if (clean.isEmpty()) {
            r.error = "缺少书名";
            return r;
        }
        Notebook nb = load(clean);
        if (nb == null || nb.parts.isEmpty()) {
            r.error = "这本书还没有分段抄录（先用 excerpt_page 抄页面正文，或 excerpt_part 分段保存）";
            return r;
        }
        List<Integer> miss = nb.missingSeqs();
        if (!miss.isEmpty()) {
            r.missing.addAll(miss);
            r.error = "分段不全：缺第 " + joinInts(miss) + " 段（已存 " + nb.parts.size() + " 段），请先补齐再合并";
            return r;
        }
        int count = nb.parts.size();
        int chars = nb.totalChars();
        if (expectedParts > 0 && expectedParts != count) {
            r.error = "段数不符：期望 " + expectedParts + " 段，实际 " + count + " 段（请检查是否漏抄/多抄，确认无误可去掉 expected_parts 重试）";
            return r;
        }
        if (expectedChars > 0 && expectedChars != chars) {
            r.error = "字数不符：期望 " + expectedChars + " 字，实际 " + chars + " 字（可能漏抄/多抄，确认无误可去掉 expected_chars 重试）";
            return r;
        }
        StringBuilder sb = new StringBuilder(chars + count * 2);
        PartMeta prev = null;
        for (PartMeta p : nb.parts) {
            String t = readPart(clean, p.seq);
            if (t == null) {
                r.error = "第 " + p.seq + " 段的文件缺失（meta 有记录但 " + String.format(Locale.US, "%03d.txt", p.seq)
                        + " 不在），请重新抄这一段";
                r.missing.add(p.seq);
                return r;
            }
            if (prev != null) {
                boolean seamless = "page".equals(prev.kind) && "page".equals(p.kind)
                        && !prev.url.isEmpty() && prev.url.equals(p.url)
                        && p.offset == prev.offset + prev.chars;
                if (!seamless) sb.append("\n\n");
            }
            sb.append(t);
            prev = p;
        }
        String text = sb.toString();
        try {
            writeText(mergedFile(clean), text);
        } catch (IOException e) {
            r.error = "写合并文件失败：" + e.getMessage();
            return r;
        }
        nb.mergedAt = System.currentTimeMillis();
        nb.mergedChars = text.length();
        nb.updatedAt = nb.mergedAt;
        try {
            saveMeta(clean, nb);
        } catch (IOException ignored) {
        }
        r.ok = true;
        r.parts = count;
        r.chars = chars;
        r.text = text;
        return r;
    }

    /** 已合并的全文（merged.txt）；没有返回 ""。 */
    public String mergedText(String book) {
        String clean = ExcerptRules.cleanTitle(book);
        File f = mergedFile(clean);
        if (!f.isFile()) return "";
        try {
            return readText(f);
        } catch (IOException e) {
            return "";
        }
    }

    // ---------- 给模型看的 JSON ----------

    /** 不指定书 → 列出所有分段笔记本。 */
    public static String listJson(ExcerptParts store) {
        List<Object> arr = new ArrayList<>();
        for (Notebook nb : store.notebooks()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("book", nb.book);
            m.put("author", nb.author == null ? "" : nb.author);
            m.put("parts", nb.parts.size());
            m.put("chars", nb.totalChars());
            m.put("complete", nb.complete());
            m.put("missing", new ArrayList<Object>(nb.missingSeqs()));
            m.put("merged", nb.mergedAt > 0);
            m.put("nextSeq", nb.maxSeq() + 1);
            arr.add(m);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ok", true);
        root.put("total", arr.size());
        root.put("books", arr);
        root.put("hint", arr.isEmpty()
                ? "还没有分段抄录。整书抄录用 excerpt_page(book, offset) 逐页抄，最后 excerpt_merge(book)。"
                : "查看某本书的分段详情用 excerpt_status(book)。");
        return JsonOut.write(root);
    }

    /** 某本书的分段进度：分段清单、总字数、缺哪些段、是否齐全、是否已合并。 */
    public static String statusJson(ExcerptParts store, String book) {
        String clean = ExcerptRules.cleanTitle(book);
        Notebook nb = store.load(clean);
        Map<String, Object> root = new LinkedHashMap<>();
        if (nb == null) {
            root.put("ok", true);
            root.put("book", clean);
            root.put("parts", 0);
            root.put("chars", 0);
            root.put("complete", false);
            root.put("missing", new ArrayList<Object>());
            root.put("merged", false);
            root.put("nextSeq", 1);
            root.put("list", new ArrayList<Object>());
            root.put("message", "还没有这本书的分段抄录；先用 excerpt_page(book=\"" + clean + "\") 抄页面正文。");
            return JsonOut.write(root);
        }
        List<Integer> miss = nb.missingSeqs();
        root.put("ok", true);
        root.put("book", nb.book);
        root.put("author", nb.author == null ? "" : nb.author);
        root.put("parts", nb.parts.size());
        root.put("chars", nb.totalChars());
        root.put("complete", nb.complete());
        root.put("missing", new ArrayList<Object>(miss));
        root.put("merged", nb.mergedAt > 0);
        root.put("mergedChars", nb.mergedChars);
        root.put("nextSeq", nb.maxSeq() + 1);
        List<Object> list = new ArrayList<>();
        int shown = 0;
        for (PartMeta p : nb.parts) {
            if (shown >= 100) break;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("seq", p.seq);
            m.put("chars", p.chars);
            m.put("kind", p.kind);
            if ("page".equals(p.kind)) m.put("offset", p.offset);
            if (!p.site.isEmpty()) m.put("site", p.site);
            if (!p.pageTitle.isEmpty()) m.put("page", shorten(p.pageTitle, 40));
            list.add(m);
            shown++;
        }
        root.put("list", list);
        if (nb.parts.size() > shown) root.put("listNote", "分段较多只列出前 " + shown + " 段（共 " + nb.parts.size() + " 段）");
        String msg;
        if (!miss.isEmpty()) {
            msg = "还缺第 " + joinInts(miss) + " 段（missing 列出），补齐后再调用 excerpt_merge";
        } else if (nb.mergedAt <= 0) {
            msg = "分段齐全（" + nb.parts.size() + " 段共 " + nb.totalChars() + " 字），可以调用 excerpt_merge 校验并合并";
        } else {
            msg = "分段齐全且已合并（" + nb.mergedChars + " 字）；合并后又加了新分段则需重新合并";
        }
        root.put("message", msg);
        return JsonOut.write(root);
    }

    // ---------- 内部 ----------

    private void saveMeta(String book, Notebook nb) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("book", nb.book);
        m.put("author", nb.author == null ? "" : nb.author);
        m.put("createdAt", nb.createdAt);
        m.put("updatedAt", nb.updatedAt);
        m.put("mergedAt", nb.mergedAt);
        m.put("mergedChars", nb.mergedChars);
        List<Object> parts = new ArrayList<>();
        for (PartMeta p : nb.parts) {
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("seq", p.seq);
            pm.put("chars", p.chars);
            pm.put("kind", p.kind);
            pm.put("offset", p.offset);
            pm.put("pageTitle", p.pageTitle == null ? "" : p.pageTitle);
            pm.put("url", p.url == null ? "" : p.url);
            pm.put("site", p.site == null ? "" : p.site);
            pm.put("createdAt", p.createdAt);
            parts.add(pm);
        }
        m.put("parts", parts);
        File dir = bookDir(nb.book);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("mkdirs failed " + dir);
        writeText(metaFile(nb.book), JsonOut.write(m) + "\n");
    }

    private static void sortParts(List<PartMeta> parts) {
        Collections.sort(parts, new Comparator<PartMeta>() {
            @Override
            public int compare(PartMeta a, PartMeta b) {
                return Integer.compare(a.seq, b.seq);
            }
        });
    }

    private static String joinInts(List<Integer> nums) {
        StringBuilder sb = new StringBuilder();
        for (Integer n : nums) {
            if (sb.length() > 0) sb.append("、");
            sb.append(n);
        }
        return sb.toString();
    }

    private static String shorten(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private static double num(Object o) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        try {
            return Double.parseDouble(String.valueOf(o).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String readText(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void writeText(File f, String text) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        File tmp = new File(parent, f.getName() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
        } finally {
            try {
                out.close();
            } catch (IOException ignored) {
            }
        }
        if (!tmp.renameTo(f)) {
            FileOutputStream out2 = new FileOutputStream(f);
            try {
                out2.write((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            } finally {
                try {
                    out2.close();
                } catch (IOException ignored) {
                }
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }
}
