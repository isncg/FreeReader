package com.freereader.android.finder;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 下载管理记录（内存列表 + files/finder/downloads.json 持久化，最多 100 条，新记录在最前）。
 * FinderActivity 在下载/校验/入库各阶段更新状态；DownloadActivity 轮询读取展示（含实时进度）。
 * 只记域名与书名等必要信息，不存 Cookie / 完整下载 URL 查询串。
 */
public final class DownloadStore {

    public static final String ST_DOWNLOADING = "DOWNLOADING";
    public static final String ST_PAUSED = "PAUSED";          // 用户暂停，.part 保留，可继续
    public static final String ST_VERIFYING = "VERIFYING";
    public static final String ST_CHECKED = "CHECKED";       // 下载并核验完，等确认加入书架/选压缩包条目
    public static final String ST_IMPORTED = "IMPORTED";
    public static final String ST_DISCARDED = "DISCARDED";
    public static final String ST_FAILED = "FAILED";

    private static final int MAX_ITEMS = 100;

    public static final class Item {
        public String id = "";
        public String title = "";
        public String fileName = "";
        public String host = "";
        public String state = ST_DOWNLOADING;
        public String message = "";
        public String bookId = "";
        public long bytes;
        public long total;
        public long startedAt;
        public long updatedAt;
    }

    private static final List<Item> ITEMS = new ArrayList<>();
    private static final Object LOCK = new Object();
    private static boolean loaded;
    private static File file;

    private DownloadStore() {
    }

    public static void init(Context c) {
        synchronized (LOCK) {
            if (loaded) return;
            file = new File(new File(c.getApplicationContext().getFilesDir(), "finder"), "downloads.json");
            loaded = true;
            try {
                if (file.exists()) {
                    String s = new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                    JSONArray arr = new JSONArray(s);
                    boolean interrupted = false;
                    for (int i = 0; i < arr.length() && ITEMS.size() < MAX_ITEMS; i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        Item it = new Item();
                        it.id = o.optString("id", "");
                        it.title = o.optString("title", "");
                        it.fileName = o.optString("fileName", "");
                        it.host = o.optString("host", "");
                        it.state = o.optString("state", ST_FAILED);
                        it.message = o.optString("message", "");
                        it.bookId = o.optString("bookId", "");
                        it.bytes = o.optLong("bytes", 0);
                        it.total = o.optLong("total", 0);
                        it.startedAt = o.optLong("startedAt", 0);
                        it.updatedAt = o.optLong("updatedAt", 0);
                        // 待选 ZIP、待入库数据和下载凭证都只在进程内；旧 .part 也会在下方清理。
                        if (ST_DOWNLOADING.equals(it.state) || ST_VERIFYING.equals(it.state)
                                || ST_PAUSED.equals(it.state) || ST_CHECKED.equals(it.state)) {
                            interrupted = true;
                            it.message = ST_CHECKED.equals(it.state) ? "上次未入库的文件已失效" : "上次下载中断";
                            it.state = ST_FAILED;
                        }
                        ITEMS.add(it);
                    }
                    if (interrupted) saveLocked();
                }
            } catch (Throwable ignored) {
                // 记录文件损坏就当空列表
            }
            // 进程重启后旧下载线程都没了（下载地址只在内存里）：清掉上次留下的 .part，避免占空间
            try {
                File tmp = new File(new File(c.getApplicationContext().getFilesDir(), "finder"), "tmp");
                File[] kids = tmp.listFiles();
                if (kids != null) {
                    for (File k : kids) {
                        if (k != null && k.getName().endsWith(".part")) k.delete();
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 当前列表快照（新 → 旧）。 */
    public static List<Item> list(Context c) {
        init(c);
        synchronized (LOCK) {
            List<Item> out = new ArrayList<>();
            for (Item it : ITEMS) out.add(copy(it));
            return out;
        }
    }

    private static Item copy(Item s) {
        Item it = new Item();
        it.id = s.id;
        it.title = s.title;
        it.fileName = s.fileName;
        it.host = s.host;
        it.state = s.state;
        it.message = s.message;
        it.bookId = s.bookId;
        it.bytes = s.bytes;
        it.total = s.total;
        it.startedAt = s.startedAt;
        it.updatedAt = s.updatedAt;
        return it;
    }

    public static void add(Context c, Item it) {
        init(c);
        synchronized (LOCK) {
            ITEMS.add(0, copy(it));
            while (ITEMS.size() > MAX_ITEMS) ITEMS.remove(ITEMS.size() - 1);
            saveLocked();
        }
    }

    public static void update(Context c, String id, String state, String message) {
        update(c, id, null, state, message, null);
    }

    /** title / bookId 传 null 表示不改。 */
    public static void update(Context c, String id, String title, String state, String message, String bookId) {
        init(c);
        synchronized (LOCK) {
            for (Item it : ITEMS) {
                if (!it.id.equals(id)) continue;
                if (title != null && !title.isEmpty()) it.title = title;
                if (state != null) it.state = state;
                if (message != null) it.message = message;
                if (bookId != null) it.bookId = bookId;
                it.updatedAt = System.currentTimeMillis();
                saveLocked();
                return;
            }
        }
    }

    /** 失败任务重试：同一条记录回到下载中（不新增记录，清空进度）。 */
    public static void restart(Context c, String id, String message) {
        init(c);
        synchronized (LOCK) {
            for (Item it : ITEMS) {
                if (!it.id.equals(id)) continue;
                it.state = ST_DOWNLOADING;
                it.message = message == null ? "" : message;
                it.bytes = 0;
                it.total = 0;
                it.updatedAt = System.currentTimeMillis();
                saveLocked();
                return;
            }
        }
    }

    /** 实时进度：只改内存（不每次写盘），状态变化时才落盘。 */
    public static void progress(String id, long got, long total) {
        synchronized (LOCK) {
            for (Item it : ITEMS) {
                if (!it.id.equals(id)) continue;
                it.bytes = got;
                if (total > 0) it.total = total;
                return;
            }
        }
    }

    /** 记录是否还存在（防删除任务后旧线程又把它当待确认弹出来）。 */
    public static boolean has(Context c, String id) {
        if (id == null) return false;
        init(c);
        synchronized (LOCK) {
            for (Item it : ITEMS) {
                if (it.id.equals(id)) return true;
            }
            return false;
        }
    }

    /** 删除一条下载记录（不删除已入库的书）。 */
    public static boolean remove(Context c, String id) {
        init(c);
        synchronized (LOCK) {
            for (int i = 0; i < ITEMS.size(); i++) {
                if (ITEMS.get(i).id.equals(id)) {
                    ITEMS.remove(i);
                    saveLocked();
                    return true;
                }
            }
            return false;
        }
    }

    /** 原子移除已结束的记录，返回实际移除项供调用方释放对应的进程内数据。 */
    static List<Item> clearFinished(Context c) {
        init(c);
        synchronized (LOCK) {
            List<Item> removed = new ArrayList<>();
            for (int i = ITEMS.size() - 1; i >= 0; i--) {
                String st = ITEMS.get(i).state;
                if (!ST_DOWNLOADING.equals(st) && !ST_PAUSED.equals(st) && !ST_VERIFYING.equals(st)) {
                    removed.add(ITEMS.remove(i));
                }
            }
            saveLocked();
            return removed;
        }
    }

    private static void saveLocked() {
        if (file == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (Item it : ITEMS) {
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                o.put("title", it.title);
                o.put("fileName", it.fileName);
                o.put("host", it.host);
                o.put("state", it.state);
                o.put("message", it.message == null ? "" : it.message);
                o.put("bookId", it.bookId == null ? "" : it.bookId);
                o.put("bytes", it.bytes);
                o.put("total", it.total);
                o.put("startedAt", it.startedAt);
                o.put("updatedAt", it.updatedAt);
                arr.put(o);
            }
            File dir = file.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                fo.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (file.exists() && !file.delete()) {
                // 删不掉就直接覆盖
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream fo = new FileOutputStream(file)) {
                    fo.write(arr.toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {
            // 写盘失败不影响下载
        }
    }
}
