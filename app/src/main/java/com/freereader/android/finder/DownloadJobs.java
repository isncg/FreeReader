package com.freereader.android.finder;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 下载/校验/入库任务的进程级线程池：不随 FinderActivity 销毁而中断
 * （用户离开下载管理页/找书页时下载必须继续跑完；之前用 Activity 的 worker 会被 onDestroy shutdownNow 打断）。
 */
final class DownloadJobs {

    static final String NO_RETRY = "下载地址已失效，无法继续或重试，请重新找书下载。";

    private static final ExecutorService EXEC = Executors.newFixedThreadPool(2, new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "finder-download");
            t.setDaemon(false);
            return t;
        }
    });

    /** 失败任务可重试所需的下载信息：只放进程内存（Cookie/带签名 URL 不落盘，重启后不保留）。 */
    static final class Retry {
        final String url;
        final String cookie;
        final String title;
        final String format;

        Retry(String url, String cookie, String title, String format) {
            this.url = url == null ? "" : url;
            this.cookie = Downloader.cookieFor(this.url, this.url, cookie);
            this.title = title == null ? "" : title;
            this.format = format == null ? "" : format;
        }
    }

    private static final Map<String, Retry> RETRIES = new ConcurrentHashMap<>();

    /** 运行中任务控制：暂停（保留 .part 续传）/ 取消（删除任务）。 */
    static final class Control {
        volatile Thread runner;
        volatile boolean pause;
        volatile boolean cancel;
    }

    private static final Map<String, Control> CONTROLS = new ConcurrentHashMap<>();

    private DownloadJobs() {
    }

    static void submit(Runnable r) {
        EXEC.execute(r);
    }

    static void beginRun(String tid) {
        Control c = CONTROLS.get(tid);
        if (c == null) {
            c = new Control();
            CONTROLS.put(tid, c);
        }
        c.runner = Thread.currentThread();
    }

    static void endRun(String tid) {
        CONTROLS.remove(tid);
    }

    /** 请求暂停：下载线程在下一个数据块处退出并保留 .part 文件。没有在跑的任务忽略。 */
    static void requestPause(String tid) {
        Control c = tid == null ? null : CONTROLS.get(tid);
        if (c != null && c.runner != null && !c.cancel) c.pause = true;
    }

    /** 请求取消（删除任务）：下载线程立刻退出，不写失败记录。 */
    static void requestCancel(String tid) {
        Control c = tid == null ? null : CONTROLS.get(tid);
        if (c != null) {
            c.cancel = true;
            c.pause = false;
        }
    }

    static boolean isPaused(String tid) {
        Control c = tid == null ? null : CONTROLS.get(tid);
        return c != null && c.pause && !c.cancel;
    }

    static boolean isCancelled(String tid) {
        Control c = tid == null ? null : CONTROLS.get(tid);
        return c != null && c.cancel;
    }

    static void rememberRetry(String tid, String url, String cookie, String title, String format) {
        if (tid == null || tid.isEmpty() || url == null || url.isEmpty()) return;
        RETRIES.put(tid, new Retry(url, cookie, title, format));
    }

    static Retry retry(String tid) {
        return tid == null ? null : RETRIES.get(tid);
    }

    static void forgetRetry(String tid) {
        if (tid != null) RETRIES.remove(tid);
    }
}
