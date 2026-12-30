package com.freereader.android.diag;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** 把测试样张/JSON 写到「下载/<relPath>/<name>」。API 29+ 走 MediaStore，无需权限。
 * 注意：png 也必须进 MediaStore.Downloads 集合——Images 集合只允许 DCIM/Pictures，
 * 往 Images 里写 RELATIVE_PATH=Download/... 会抛 IllegalArgumentException。 */
public final class Downloads {

    private Downloads() {
    }

    public static void putBitmap(Context ctx, String relPath, String name, Bitmap bmp) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, bo)) throw new IOException("png compress failed");
        putBytes(ctx, relPath, name, "image/png", bo.toByteArray());
    }

    public static void putBytes(Context ctx, String relPath, String name, String mime, byte[] data)
            throws IOException {
        String rel = Environment.DIRECTORY_DOWNLOADS + "/" + relPath;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = ctx.getContentResolver();
            Uri coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            Uri uri = insertDownload(cr, coll, rel, name, mime);
            try (OutputStream os = cr.openOutputStream(uri, "w")) {
                if (os == null) throw new IOException("openOutputStream null");
                os.write(data);
            }
            return;
        }
        writeFileBytes(relPath, name, data);
    }

    /**
     * 写「下载/<relPath>/<name>」：同名同目录的文件已存在就覆盖（截断重写），否则新建。
     * 摘抄导出按来源重写整份 Markdown 用它（避免 MediaStore 自动改名成 name (1).md）。
     * 注意 MediaStore 的 RELATIVE_PATH 值带尾部斜杠（"Download/xxx/"），比较时必须归一化，
     * 否则每次都查不到旧文件 → 新建 → 文件管理器里出现一堆 "xxx (1).md"。
     */
    public static void putOrOverwriteBytes(Context ctx, String relPath, String name, String mime, byte[] data)
            throws IOException {
        String rel = Environment.DIRECTORY_DOWNLOADS + "/" + relPath;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = ctx.getContentResolver();
            Uri coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            Uri existing = findDownload(cr, coll, relPath, name);
            if (existing != null && writeExisting(cr, existing, data)) {
                cleanupDuplicates(cr, coll, relPath, name);
                return;
            }
            if (existing != null) {
                // 覆盖失败：删旧记录再重插，避免留两份
                try {
                    cr.delete(existing, null, null);
                } catch (Throwable ignored) {
                }
            }
            Uri uri = insertDownload(cr, coll, rel, name, mime);
            try (OutputStream os = cr.openOutputStream(uri, "w")) {
                if (os == null) throw new IOException("openOutputStream null");
                os.write(data);
            }
            cleanupDuplicates(cr, coll, relPath, name);
            return;
        }
        writeFileBytes(relPath, name, data);
    }

    /**
     * 把 src 文件流式复制到「下载/<relPath>/<name>」：同名同目录已存在就覆盖（截断重写），否则新建。
     * 大文件（如几百 MB 的 PDF）不整份进内存。API 29+ 走 MediaStore.Downloads，返回写出的字节数。
     */
    public static long putFileOrOverwrite(Context ctx, String relPath, String name, String mime, File src)
            throws IOException {
        if (src == null || !src.isFile()) throw new IOException("文件不存在");
        String rel = Environment.DIRECTORY_DOWNLOADS + "/" + relPath;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = ctx.getContentResolver();
            Uri coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            Uri existing = findDownload(cr, coll, relPath, name);
            if (existing != null) {
                for (String mode : new String[]{"wt", "w"}) {
                    try (OutputStream os = cr.openOutputStream(existing, mode)) {
                        if (os == null) continue;
                        long n = copyFileToStream(src, os);
                        cleanupDuplicates(cr, coll, relPath, name);
                        return n;
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    cr.delete(existing, null, null);
                } catch (Throwable ignored) {
                }
            }
            Uri uri = insertDownload(cr, coll, rel, name, mime);
            try (OutputStream os = cr.openOutputStream(uri, "w")) {
                if (os == null) throw new IOException("openOutputStream null");
                long n = copyFileToStream(src, os);
                cleanupDuplicates(cr, coll, relPath, name);
                return n;
            }
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), relPath);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("mkdirs failed " + dir);
        File dst = new File(dir, name);
        try (java.io.InputStream in = new java.io.FileInputStream(src);
             FileOutputStream fo = new FileOutputStream(dst)) {
            return copyFileToStream(in, fo);
        }
    }

    private static long copyFileToStream(File src, OutputStream os) throws IOException {
        try (java.io.InputStream in = new java.io.FileInputStream(src)) {
            return copyFileToStream(in, os);
        }
    }

    private static long copyFileToStream(java.io.InputStream in, OutputStream os) throws IOException {
        byte[] buf = new byte[1 << 16];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            os.write(buf, 0, n);
            total += n;
        }
        return total;
    }

    /** 覆盖写已有 Downloads 记录：先试截断写 "wt"，不行再试 "w"。 */
    private static boolean writeExisting(ContentResolver cr, Uri existing, byte[] data) {
        for (String mode : new String[]{"wt", "w"}) {
            try (OutputStream os = cr.openOutputStream(existing, mode)) {
                if (os == null) continue;
                os.write(data);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** 删掉同目录同名的历史重复文件（"name (1).md"、"name (2).md"…），避免一份摘抄多个副本。 */
    private static void cleanupDuplicates(ContentResolver cr, Uri coll, String relPath, String name) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        String like = base.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + " (%";
        String want = normRel(Environment.DIRECTORY_DOWNLOADS + "/" + relPath);
        try (android.database.Cursor c = cr.query(coll,
                new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.RELATIVE_PATH},
                MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ? ESCAPE '\\'", new String[]{like}, null)) {
            if (c == null) return;
            java.util.List<Uri> dups = new java.util.ArrayList<>();
            while (c.moveToNext()) {
                String dn = c.getString(1);
                String rp = c.getString(2);
                if (dn == null || rp == null) continue;
                if (!normRel(rp).equals(want)) continue;
                if (!dn.matches(java.util.regex.Pattern.quote(base) + " \\(\\d+\\)" + java.util.regex.Pattern.quote(ext))) continue;
                dups.add(android.content.ContentUris.withAppendedId(coll, c.getLong(0)));
            }
            for (Uri u : dups) {
                try {
                    cr.delete(u, null, null);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 归一化相对路径：合并重复斜杠、去首尾斜杠（MediaStore 返回值带尾斜杠）。 */
    private static String normRel(String rel) {
        if (rel == null) return "";
        String r = rel.replaceAll("/+", "/");
        while (r.startsWith("/")) r = r.substring(1);
        while (r.endsWith("/")) r = r.substring(0, r.length() - 1);
        return r;
    }

    /** 删除「下载/<relPath>/<name>」（存在才删）。 */
    public static boolean deleteIfExists(Context ctx, String relPath, String name) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentResolver cr = ctx.getContentResolver();
                Uri coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                Uri u = findDownload(cr, coll, relPath, name);
                return u != null && cr.delete(u, null, null) > 0;
            } catch (Throwable t) {
                return false;
            }
        }
        File f = new File(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), relPath), name);
        return f.isFile() && f.delete();
    }

    private static Uri insertDownload(ContentResolver cr, Uri coll, String rel, String name, String mime) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
        Uri uri = null;
        try {
            uri = cr.insert(coll, v);
        } catch (Throwable ignored) {
            // 个别机型不认 text/markdown，回落 text/plain
            v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            try {
                uri = cr.insert(coll, v);
            } catch (Throwable ignored2) {
            }
        }
        if (uri == null) throw new IOException("MediaStore insert failed: " + rel + name);
        return uri;
    }

    /** 查同目录同名的 Downloads 文件（按 RELATIVE_PATH 归一化比较，忽略首尾斜杠差异）。 */
    private static Uri findDownload(ContentResolver cr, Uri coll, String relPath, String name) {
        String want = normRel(Environment.DIRECTORY_DOWNLOADS + "/" + relPath);
        try (android.database.Cursor c = cr.query(coll,
                new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH},
                MediaStore.MediaColumns.DISPLAY_NAME + "=?", new String[]{name}, null)) {
            if (c == null) return null;
            while (c.moveToNext()) {
                String rp = c.getString(1);
                if (rp == null) continue;
                if (normRel(rp).equals(want)) {
                    return android.content.ContentUris.withAppendedId(coll, c.getLong(0));
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void writeFileBytes(String relPath, String name, byte[] data) throws IOException {
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), relPath);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("mkdirs failed " + dir);
        File f = new File(dir, name);
        try (FileOutputStream fo = new FileOutputStream(f)) {
            fo.write(data);
        }
    }
}
