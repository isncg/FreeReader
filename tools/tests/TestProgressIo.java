package com.freereader.android.core.tests;

import com.freereader.android.core.shelf.ProgressIo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** 模拟旧阅读页仍在保存时退出、朗读写入、立刻重开同一本书。 */
public final class TestProgressIo {
    public static void run() {
        List<String> events = new ArrayList<>();
        CountDownLatch unblock = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        ProgressIo reader = new ProgressIo(() -> events.add("close"));
        reader.execute(() -> {
            try {
                if (!unblock.await(3, TimeUnit.SECONDS)) throw new AssertionError("等待保存超时");
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            events.add("first");
        });
        reader.execute(() -> events.add("last"));
        reader.close();
        reader.close();
        reader.execute(() -> events.add("stale"));
        ProgressIo tts = new ProgressIo(() -> events.add("tts-close"));
        tts.execute(() -> events.add("tts"));
        tts.close();
        ProgressIo reopened = new ProgressIo(done::countDown);
        reopened.execute(() -> events.add("read"));
        reopened.close();
        unblock.countDown();
        try {
            TestUtil.check(done.await(3, TimeUnit.SECONDS), "进度队列未及时排空");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
        TestUtil.check(events.equals(List.of("first", "last", "close", "tts", "tts-close", "read")),
                "末次进度先于释放和重开，忽略迟到回调：" + events);
    }
}