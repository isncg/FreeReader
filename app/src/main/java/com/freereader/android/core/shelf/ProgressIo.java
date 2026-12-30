package com.freereader.android.core.shelf;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 阅读页和朗读服务共用一条进度队列：重开书的读取排在旧页最后一次写入之后。 */
public final class ProgressIo implements AutoCloseable {
    // 空闲时不保留线程。解析、排版、PDF 渲染不进这条队列。
    private static final ThreadPoolExecutor SERIAL = new ThreadPoolExecutor(0, 1,
            5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> new Thread(r, "reader-progress"));
    private Runnable release;

    public ProgressIo(Runnable release) {
        this.release = release;
    }

    public synchronized void execute(Runnable task) {
        if (release != null) SERIAL.execute(task);
    }

    /** 只关闭自己的存储，已排队的保存不能被取消，迟到的回调不再入队。 */
    @Override
    public synchronized void close() {
        if (release == null) return;
        SERIAL.execute(release);
        release = null;
    }
}