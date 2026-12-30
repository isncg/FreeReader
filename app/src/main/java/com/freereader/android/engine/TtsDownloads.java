package com.freereader.android.engine;

import android.content.Context;

import com.freereader.android.core.tts.TtsCatalog;
import com.freereader.android.diag.Log;
import com.freereader.android.finder.Downloader;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 音色模型数据（纯数据文件，不是 APK）的进程级下载器：
 *  - 下载线程独立于 Activity（离开音色管理页不中断）；同一时刻只下一个；
 *  - 每个模型一个目录 files/tts/models/<id>/，按 {@link TtsCatalog.Entry#files} 逐文件下载，
 *    每个文件单独校验字节数，已完整的文件跳过，中断后再次下载按 Range 续传（Downloader 自带）；
 *  - 记录只放内存，重启后按磁盘文件是否与目录登记字节数一致恢复「已下载」状态。
 *
 * 网络只在用户点「下载」时发起（复用 finder 包的网络层），阅读主链路不联网。
 */
public final class TtsDownloads {

    public static final class Status {
        public int state = TtsCatalog.ST_NONE;
        public long got = 0;
        public long total = -1;
        public String error = "";
        public File dir;
    }

    private static final class Task {
        final TtsCatalog.Entry entry;
        volatile boolean cancelled = false;
        volatile boolean failed = false;
        volatile long got = 0;
        volatile long total = -1;
        volatile String error = "";

        Task(TtsCatalog.Entry e) {
            entry = e;
            total = e.sizeBytes;
        }
    }

    private static final Map<String, Task> tasks = new HashMap<>();
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tts-dl");
        t.setDaemon(true);
        return t;
    });

    private TtsDownloads() {
    }

    public static File modelsRoot(Context c) {
        return new File(new File(c.getApplicationContext().getFilesDir(), "tts"), "models");
    }

    public static File modelDir(Context c, String id) {
        return new File(modelsRoot(c), id);
    }

    public static File fileFor(Context c, String id, String relPath) {
        return new File(modelDir(c, id), relPath);
    }

    /** 模型文件是否齐全（每个文件都在且字节数与目录登记一致）。 */
    public static boolean isComplete(Context c, TtsCatalog.Entry e) {
        if (e == null) return false;
        for (TtsCatalog.FileSpec f : e.files) {
            File file = fileFor(c, e.id, f.relPath);
            if (!file.isFile() || !TtsCatalog.looksComplete(file.length(), f.sizeBytes)) return false;
        }
        return true;
    }

    /** 已下载完整的模型 id 列表（目录顺序）。 */
    public static List<String> downloadedIds(Context c) {
        List<String> out = new ArrayList<>();
        for (TtsCatalog.Entry e : TtsCatalog.all()) {
            if (isComplete(c, e)) out.add(e.id);
        }
        return out;
    }

    /** 已下载文件已占字节数（用于进度/占用展示）。 */
    public static long presentBytes(Context c, TtsCatalog.Entry e) {
        long sum = 0;
        for (TtsCatalog.FileSpec f : e.files) {
            File file = fileFor(c, e.id, f.relPath);
            if (file.isFile()) sum += Math.min(file.length(), f.sizeBytes);
        }
        return sum;
    }

    /** 删除模型目录（先让正在下的任务停掉）。 */
    public static void deleteModel(Context c, String id) {
        cancel(c, id);
        try {
            File dir = modelDir(c, id);
            deleteRecursive(dir);
            synchronized (tasks) {
                tasks.remove(id);
            }
        } catch (Throwable t) {
            Log.line("tts", "删除音色模型异常 " + Log.stack(t));
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] cs = f.listFiles();
            if (cs != null) {
                for (File c : cs) deleteRecursive(c);
            }
        }
        if (!f.delete()) Log.line("tts", "删除失败 " + f);
    }

    public static boolean anyRunning() {
        synchronized (tasks) {
            for (Task t : tasks.values()) {
                if (!t.cancelled && !t.failed) return true;
            }
        }
        return false;
    }

    public static Status status(Context c, TtsCatalog.Entry e) {
        Status s = new Status();
        s.dir = modelDir(c, e.id);
        Task t;
        synchronized (tasks) {
            t = tasks.get(e.id);
        }
        if (t != null) {
            if (t.failed) {
                s.state = TtsCatalog.ST_FAILED;
                s.error = t.error;
                s.got = t.got;
                s.total = t.total;
                return s;
            }
            if (!t.cancelled) {
                s.state = TtsCatalog.ST_DOWNLOADING;
                s.got = t.got;
                s.total = t.total > 0 ? t.total : e.sizeBytes;
                return s;
            }
        }
        if (isComplete(c, e)) {
            s.state = TtsCatalog.ST_DOWNLOADED;
            s.got = e.sizeBytes;
            s.total = e.sizeBytes;
        } else {
            s.got = presentBytes(c, e);
            s.total = e.sizeBytes;
        }
        return s;
    }

    /** 开始/重试下载。返回的 Status.error 非空 = 没启动（例如已有别的音色在下载）。 */
    public static Status start(Context c, TtsCatalog.Entry e) {
        final Context app = c.getApplicationContext();
        synchronized (tasks) {
            Task cur = tasks.get(e.id);
            if (cur != null && !cur.failed && !cur.cancelled) return status(app, e);
            for (Task t : tasks.values()) {
                if (!t.failed && !t.cancelled) {
                    Status s = status(app, e);
                    s.error = "已有音色在下载，请先等待完成或取消";
                    return s;
                }
            }
            final Task task = new Task(e);
            tasks.put(e.id, task);
            Log.line("tts", "音色下载开始 id=" + e.id + " 大小=" + e.sizeBytes
                    + " 文件数=" + e.files.size() + " 已有字节=" + presentBytes(app, e));
            EXEC.execute(() -> {
                long t0 = System.currentTimeMillis();
                try {
                    long base = 0;
                    for (TtsCatalog.FileSpec spec : e.files) {
                        if (task.cancelled) throw new Downloader.CancelledException();
                        File dest = fileFor(app, e.id, spec.relPath);
                        if (dest.isFile() && TtsCatalog.looksComplete(dest.length(), spec.sizeBytes)) {
                            base += spec.sizeBytes;
                            task.got = base;
                            continue;
                        }
                        final long fileBase = base;
                        final TtsCatalog.FileSpec fspec = spec;
                        Downloader.download(spec.url, dest, TtsCatalog.MAX_FILE_BYTES,
                                new Downloader.Listener() {
                                    @Override
                                    public void onProgress(long bytes, long total) {
                                        task.got = fileBase + bytes;
                                        task.total = e.sizeBytes;
                                    }

                                    @Override
                                    public boolean cancelled() {
                                        return task.cancelled;
                                    }
                                });
                        if (task.cancelled) throw new Downloader.CancelledException();
                        long n = dest.isFile() ? dest.length() : 0;
                        if (!TtsCatalog.looksComplete(n, fspec.sizeBytes)) {
                            // 校验不符：删掉这个文件（别留下坏文件导致下次误跳过）
                            if (dest.exists()) dest.delete();
                            throw new IOException("文件大小不符 " + fspec.relPath + " " + n + " / " + fspec.sizeBytes);
                        }
                        base += fspec.sizeBytes;
                        task.got = base;
                    }
                    if (!isComplete(app, e)) throw new IOException("模型文件不完整");
                    Log.line("tts", "音色下载完成 id=" + e.id + " 字节=" + e.sizeBytes
                            + " 耗时=" + (System.currentTimeMillis() - t0) + "ms");
                    synchronized (tasks) {
                        if (tasks.get(e.id) == task) tasks.remove(e.id);
                    }
                } catch (Downloader.CancelledException ce) {
                    Log.line("tts", "音色下载取消 id=" + e.id + " 已下=" + task.got
                            + "（保留片段以便续传）");
                    synchronized (tasks) {
                        if (tasks.get(e.id) == task) tasks.remove(e.id);
                    }
                } catch (Throwable t) {
                    if (task.cancelled) {
                        Log.line("tts", "音色下载取消 id=" + e.id + " 已下=" + task.got);
                        synchronized (tasks) {
                            if (tasks.get(e.id) == task) tasks.remove(e.id);
                        }
                    } else {
                        task.error = t.getMessage() == null ? t.toString() : t.getMessage();
                        task.failed = true;
                        Log.line("tts", "音色下载失败 id=" + e.id + " " + task.error);
                    }
                }
            });
            return status(app, e);
        }
    }

    public static void cancel(Context c, String id) {
        synchronized (tasks) {
            Task t = tasks.get(id);
            if (t != null) t.cancelled = true;
        }
    }

    /** 清掉失败记录（重试前调用；下一次 start 会覆盖）。 */
    public static void clearFailure(String id) {
        synchronized (tasks) {
            Task t = tasks.get(id);
            if (t != null && t.failed) tasks.remove(id);
        }
    }
}
