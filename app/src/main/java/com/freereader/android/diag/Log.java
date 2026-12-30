package com.freereader.android.diag;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 真机日志：追加写「下载/FreeReaderLog.txt」（API 29+ 走 MediaStore，无需权限）。
 * 没有 adb，任何诊断信息都只能写这里给 Termux 读；所有异常吞掉，日志本身不能弄崩 App。
 */
public final class Log {

    private static final String FILE = "FreeReaderLog.txt";
    private static final java.util.concurrent.Executor WRITER = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(256), r -> new Thread(r, "reader-log"),
            new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());
    private static Context app;
    private static Uri uri;
    private static String version = "?";

    private Log() {
    }

    public static void init(Context c, String ver) {
        app = c.getApplicationContext();
        version = ver;
        line("app", "启动 v" + ver + " sdk=" + Build.VERSION.SDK_INT + " " + Build.MODEL
                + " " + android.os.Build.VERSION.RELEASE);
    }

    public static String version() {
        return version;
    }

    public static void line(String tag, String msg) {
        if (app == null) return;
        String s = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
        String out = s + " [" + tag + "] " + msg + "\n";
        WRITER.execute(() -> {
            try (OutputStream os = open()) {
                if (os != null) os.write(out.getBytes(StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
                // 日志失败不能影响功能
            }
        });
    }

    public static String stack(Throwable t) {
        if (t == null) return "null";
        StringBuilder sb = new StringBuilder(t.getClass().getName());
        StackTraceElement[] st = t.getStackTrace();
        for (int i = 0; i < Math.min(st.length, 8); i++) {
            sb.append("\n    at ").append(st[i]);
        }
        if (t.getCause() != null && t.getCause() != t) {
            sb.append(" caused by ").append(t.getCause().getClass().getName());
        }
        return sb.toString();
    }

    private static OutputStream open() throws IOException {
        ContentResolver cr = app.getContentResolver();
        if (Build.VERSION.SDK_INT >= 29) {
            if (uri == null) {
                Uri coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                String rel = Environment.DIRECTORY_DOWNLOADS + "/";
                try (Cursor c = cr.query(coll, new String[]{MediaStore.Downloads._ID},
                        MediaStore.Downloads.DISPLAY_NAME + "=? AND " + MediaStore.Downloads.RELATIVE_PATH + "=?",
                        new String[]{FILE, rel}, null)) {
                    if (c != null && c.moveToFirst()) {
                        uri = ContentUris.withAppendedId(coll, c.getLong(0));
                    }
                } catch (Throwable ignored) {
                }
                if (uri == null) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Downloads.DISPLAY_NAME, FILE);
                    v.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                    v.put(MediaStore.Downloads.RELATIVE_PATH, rel);
                    try {
                        uri = cr.insert(coll, v);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (uri == null) return null;
            return cr.openOutputStream(uri, "wa");
        }
        File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        File f = new File(dir, FILE);
        return new FileOutputStream(f, true);
    }
}
