package com.freereader.android.store;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;

/** 书籍文件存储：导入后复制到 files/books/<sha1前16位>/book.txt（只读原文件不改写）。 */
public final class BookFiles {

    public static final long MAX_IMPORT_BYTES = 64L * 1024 * 1024;
    /** PDF 单独放宽（阅读端 PdfRenderer 直接按文件渲染，不把整份读进内存；导入走流式拷贝）。 */
    public static final long MAX_PDF_BYTES = 512L * 1024 * 1024;

    private BookFiles() {
    }

    public static String displayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String s = c.getString(0);
                if (s != null) return s;
            }
        } catch (Throwable ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null ? "book.txt" : last;
    }

    public static byte[] readAll(Context ctx, Uri uri) throws IOException {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("打不开文件");
            return readStream(in);
        }
    }

    /** 直接读文件（内置文件浏览器导入用；需要所有文件访问权限，见 FilePickerActivity）。 */
    public static byte[] readFile(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return readStream(in);
        }
    }

    private static byte[] readStream(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(1 << 16);
        byte[] buf = new byte[1 << 16];
        int n;
        long total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > MAX_IMPORT_BYTES) throw new IOException("文件太大（>64MB）");
            bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }

    /** 读文件开头 n 字节（识别魔数用；文件不存在/读失败返回空数组）。 */
    public static byte[] readHead(File f, int n) {
        byte[] buf = new byte[Math.max(0, n)];
        if (f == null || !f.isFile()) return new byte[0];
        try (InputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r <= 0) break;
                off += r;
            }
            if (off == buf.length) return buf;
            byte[] out = new byte[off];
            System.arraycopy(buf, 0, out, 0, off);
            return out;
        } catch (Throwable t) {
            return new byte[0];
        }
    }

    /** 流式算文件 sha1（大 PDF 不整份读进内存）。 */
    public static String sha1HexFile(File f) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            try (InputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b & 0xFF));
            return sb.toString();
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("计算校验失败：" + t);
        }
    }

    static void copyLimited(InputStream in, OutputStream out, long maxBytes) throws IOException {
        long total = 0;
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) throw new IOException("文件太大（>" + (maxBytes / (1024 * 1024)) + "MB）");
            out.write(buf, 0, n);
        }
    }

    /** 流式拷贝 src 到 files/books/<id>/book.<ext>（先写 .tmp 再改名）；超过 maxBytes 抛 IOException。 */
    public static void copyFileToPrivate(Context ctx, String id, File src, String ext, long maxBytes) throws IOException {
        File dir = new File(new File(ctx.getFilesDir(), "books"), id);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("创建目录失败");
        String e = ext == null || ext.isEmpty() ? "txt" : ext;
        File dst = new File(dir, "book." + e);
        if (dst.exists()) return;
        File tmp = new File(dir, "book." + e + ".tmp");
        try (InputStream in = new FileInputStream(src); FileOutputStream fo = new FileOutputStream(tmp)) {
            copyLimited(in, fo, maxBytes);
        } catch (IOException ex) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw ex;
        }
        if (!tmp.renameTo(dst)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("保存文件失败");
        }
    }

    public static String sha1Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b & 0xFF));
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(data.length);
        }
    }

    /** 写入私有目录，返回 id（sha1 前 16 位）；已存在则直接返回。默认 book.txt。 */
    public static String importBytes(Context ctx, byte[] data) throws IOException {
        return importBytes(ctx, data, "txt");
    }

    /** 写入私有目录为 book.<ext>（如 book.epub），返回 id（sha1 前 16 位）；已存在则直接返回。 */
    public static String importBytes(Context ctx, byte[] data, String ext) throws IOException {
        String id = sha1Hex(data).substring(0, 16);
        File dir = new File(new File(ctx.getFilesDir(), "books"), id);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("创建目录失败");
        String e = ext == null || ext.isEmpty() ? "txt" : ext;
        File f = new File(dir, "book." + e);
        if (!f.exists()) {
            File tmp = new File(dir, "book." + e + ".tmp");
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                fo.write(data);
            }
            if (!tmp.renameTo(f)) throw new IOException("保存文件失败");
        }
        return id;
    }

    public static void deleteBookDir(Context ctx, String id) {
        deleteRecursive(new File(new File(ctx.getFilesDir(), "books"), id));
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteRecursive(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
