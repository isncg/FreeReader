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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 本地摘抄存储（纯 Java，java.io）：excerpts/<excerpts.json> 存全部摘抄（新的在前）。
 * 单文件 + 临时文件改名写入；文件损坏当空处理不崩。
 */
public final class ExcerptStore {

    public static final int MAX_EXCERPTS = 500;

    private final File dir;
    private final File file;

    public ExcerptStore(File dir) {
        this.dir = dir;
        this.file = new File(dir, "excerpts.json");
    }

    public File dir() {
        return dir;
    }

    /** 来源归组键（同 ExcerptRules.sourceKey；按同一网址归为一组）。 */
    public static String sourceKey(Excerpt e) {
        return ExcerptRules.sourceKey(e);
    }

    /** 全部摘抄，按摘抄时间倒序（新的在前）。 */
    public List<Excerpt> list() {
        List<Excerpt> out = new ArrayList<>();
        for (Object o : readAll()) {
            if (!(o instanceof Map)) continue;
            Excerpt e = fromMap((Map<?, ?>) o);
            if (e != null && !e.id.isEmpty() && !e.text.isEmpty()) out.add(e);
        }
        Collections.sort(out, new Comparator<Excerpt>() {
            @Override
            public int compare(Excerpt a, Excerpt b) {
                int c = Long.compare(b.createdAt, a.createdAt);
                return c != 0 ? c : b.id.compareTo(a.id);
            }
        });
        return out;
    }

    /** 同一来源（同一网址）的摘抄，新的在前。 */
    public List<Excerpt> forSource(String sourceKey) {
        List<Excerpt> out = new ArrayList<>();
        for (Excerpt e : list()) {
            if (ExcerptRules.sourceKey(e).equals(sourceKey)) out.add(e);
        }
        return out;
    }

    /** 同一来源下已存在的相同正文摘抄（去重用）；没有返回 null。 */
    public Excerpt findByText(String sourceKey, String text) {
        String key = sourceKey == null ? "" : sourceKey;
        String norm = ExcerptRules.normalize(text);
        if (norm.isEmpty()) return null;
        for (Excerpt e : list()) {
            if (!ExcerptRules.sourceKey(e).equals(key)) continue;
            if (ExcerptRules.normalize(e.text).equals(norm)) return e;
        }
        return null;
    }

    /** 新增一条摘抄（填好 id/时间并落盘）；超过 MAX_EXCERPTS 丢掉最旧的。 */
    public boolean add(Excerpt e) {
        if (e == null) return false;
        e.text = ExcerptRules.normalize(e.text);
        if (ExcerptRules.validate(e.text).length() > 0) return false;
        long now = System.currentTimeMillis();
        if (e.createdAt <= 0) e.createdAt = now;
        if (e.updatedAt <= 0) e.updatedAt = e.createdAt;
        e.bookTitle = ExcerptRules.cleanTitle(e.bookTitle);
        e.author = e.author == null ? "" : e.author.trim();
        if (e.site == null || e.site.trim().isEmpty()) e.site = ExcerptRules.siteOf(e.url);
        if (e.id == null || e.id.isEmpty()) e.id = newId(e.createdAt);
        List<Excerpt> all = list();
        int old = findById(all, e.id);
        if (old >= 0) all.remove(old);
        all.add(e);
        Collections.sort(all, new Comparator<Excerpt>() {
            @Override
            public int compare(Excerpt a, Excerpt b) {
                int c = Long.compare(b.createdAt, a.createdAt);
                return c != 0 ? c : b.id.compareTo(a.id);
            }
        });
        while (all.size() > MAX_EXCERPTS) all.remove(all.size() - 1);
        return writeAll(all);
    }

    /** 按 id 更新一条摘抄（改正文/备注；createdAt 不变，updatedAt 记为现在）。 */
    public boolean update(Excerpt e) {
        if (e == null || e.id == null || e.id.isEmpty()) return false;
        e.text = ExcerptRules.normalize(e.text);
        if (ExcerptRules.validate(e.text).length() > 0) return false;
        e.bookTitle = ExcerptRules.cleanTitle(e.bookTitle);
        e.author = e.author == null ? "" : e.author.trim();
        if (e.site == null || e.site.trim().isEmpty()) e.site = ExcerptRules.siteOf(e.url);
        if (e.updatedAt <= 0) e.updatedAt = System.currentTimeMillis();
        List<Excerpt> all = list();
        int idx = findById(all, e.id);
        if (idx < 0) return false;
        all.set(idx, e);
        return writeAll(all);
    }

    /** 按 id 取一条摘抄；没有返回 null。 */
    public Excerpt findById(String id) {
        if (id == null || id.isEmpty()) return null;
        List<Excerpt> all = list();
        int idx = findById(all, id);
        return idx < 0 ? null : all.get(idx);
    }

    /** 删除一条摘抄；返回是否写盘成功。 */
    public boolean delete(String id) {
        if (id == null || id.isEmpty()) return false;
        List<Excerpt> all = list();
        int idx = findById(all, id);
        if (idx < 0) return false;
        all.remove(idx);
        return writeAll(all);
    }

    private static int findById(List<Excerpt> all, String id) {
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(id)) return i;
        }
        return -1;
    }

    private String newId(long ts) {
        String base = Long.toString(ts);
        String id = base;
        int n = 1;
        List<Excerpt> all = list();
        while (findById(all, id) >= 0) {
            id = base + "-" + (++n);
        }
        return id;
    }

    // ---------- 序列化 ----------

    private List<Object> readAll() {
        if (!file.isFile()) return new ArrayList<>();
        try {
            Object root = Json.parse(readText(file));
            if (root instanceof List) return new ArrayList<>((List<?>) root);
            return new ArrayList<>();
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    private boolean writeAll(List<Excerpt> all) {
        try {
            List<Object> arr = new ArrayList<>();
            for (Excerpt e : all) arr.add(toMap(e));
            writeText(file, JsonOut.write(arr) + "\n");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static Map<String, Object> toMap(Excerpt e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", e.id == null ? "" : e.id);
        m.put("text", e.text == null ? "" : e.text);
        m.put("note", e.note == null ? "" : e.note);
        m.put("bookTitle", e.bookTitle == null ? "" : e.bookTitle);
        m.put("author", e.author == null ? "" : e.author);
        m.put("pageTitle", e.pageTitle == null ? "" : e.pageTitle);
        m.put("url", e.url == null ? "" : e.url);
        m.put("site", e.site == null ? "" : e.site);
        m.put("session", e.session == null ? "" : e.session);
        m.put("createdAt", e.createdAt);
        m.put("updatedAt", e.updatedAt);
        return m;
    }

    static Excerpt fromMap(Map<?, ?> m) {
        Excerpt e = new Excerpt();
        e.id = Json.firstString(m, "id");
        e.text = Json.firstString(m, "text");
        if (e.text.isEmpty()) return null;
        e.note = Json.firstString(m, "note");
        e.bookTitle = Json.firstString(m, "bookTitle");
        e.author = Json.firstString(m, "author");
        e.pageTitle = Json.firstString(m, "pageTitle");
        e.url = Json.firstString(m, "url");
        e.site = Json.firstString(m, "site");
        e.session = Json.firstString(m, "session");
        e.createdAt = (long) num(m.get("createdAt"));
        e.updatedAt = (long) num(m.get("updatedAt"));
        e.bookTitle = ExcerptRules.cleanTitle(e.bookTitle);
        if (e.site.isEmpty()) e.site = ExcerptRules.siteOf(e.url);
        return e;
    }

    private static double num(Object o) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        try {
            return Double.parseDouble(String.valueOf(o).trim());
        } catch (Exception ex) {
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
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } finally {
            try {
                out.close();
            } catch (IOException ignored) {
            }
        }
        if (!tmp.renameTo(f)) {
            FileOutputStream out2 = new FileOutputStream(f);
            try {
                out2.write(text.getBytes(StandardCharsets.UTF_8));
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
