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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;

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
            Uri uri = insertDownload(cr, coll, rel, name, mime, false);
            try (OutputStream os = cr.openOutputStream(uri, "w")) {
                if (os == null) throw new IOException("openOutputStream null");
                os.write(data);
            }
            return;
        }
        writeFileBytes(relPath, name, data);
    }

    /** 更新摘抄时只替换本应用上一次写入的版本，不清理任何带编号的副本。 */
    public static void putOrOverwriteBytes(Context ctx, String relPath, String name, String mime, byte[] data)
            throws IOException {
        export(ctx, relPath, name, mime, new java.io.ByteArrayInputStream(data), data.length, true);
    }

    /** 书籍不可变，重复导出相同内容无需重写，同名不同内容拒绝覆盖。 */
    public static long putFileOrOverwrite(Context ctx, String relPath, String name, String mime, File src)
            throws IOException {
        if (src == null || !src.isFile()) throw new IOException("文件不存在");
        long size = src.length();
        try (InputStream in = new FileInputStream(src)) {
            export(ctx, relPath, name, mime, in, size, false);
        }
        return size;
    }

    private static final String CONFLICT = "已存在同名文件，请先重命名或移走原文件";

    private static synchronized void export(Context ctx, String relPath, String name, String mime,
                                            InputStream in, long size, boolean editable) throws IOException {
        boolean scoped = Build.VERSION.SDK_INT >= 29;
        ContentResolver cr = ctx.getContentResolver();
        Uri coll = scoped ? MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) : null;
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), relPath);
        File dst = new File(dir, name);
        Uri old = scoped ? findDownload(cr, coll, relPath, name) : null;
        android.content.SharedPreferences records = ctx.getSharedPreferences("exports", Context.MODE_PRIVATE);
        String key = dst.getPath();
        String oldHash = null;
        Object oldKey = null;
        if (scoped ? old != null : dst.exists()) {
            if (!scoped) oldKey = fileKey(dst);
            try (InputStream prior = scoped ? cr.openInputStream(old) : new FileInputStream(dst)) {
                if (prior == null) throw new IOException(CONFLICT);
                String hash = digest(prior);
                if (!editable && hash.equals(digest(in))) return;
                if (!editable || !hash.equals(records.getString(key, ""))) throw new IOException(CONFLICT);
                oldHash = hash;
            }
        }
        String receipt = "";
        if (editable) { // 摘抄来源是内存中的 ByteArrayInputStream
            receipt = digest(in);
            in.reset();
        }
        if (scoped) {
            String rel = Environment.DIRECTORY_DOWNLOADS + "/" + relPath;
            int dot = name.lastIndexOf('.');
            String suffix = dot < 0 ? "" : name.substring(dot);
            String token = "fr-" + java.util.UUID.randomUUID();
            String backupName = token + "-old" + suffix;
            Uri fresh = insertDownload(cr, coll, rel, token + suffix, mime, true);
            boolean moved = false;
            boolean published = false;
            try {
                try (OutputStream os = cr.openOutputStream(fresh, "w")) {
                    if (os == null) throw new IOException("打不开导出文件");
                    copyFileToStream(in, os, size);
                }
                // 先写完再让出旧名；发布失败时恢复原名，不截断或删除原件。
                if (old != null) {
                    checkDownload(cr, coll, relPath, name, old, oldHash);
                    rename(cr, old, backupName, false);
                    moved = true;
                    checkDownload(cr, coll, relPath, backupName, old, oldHash);
                }
                if (findDownload(cr, coll, relPath, name) != null) throw new IOException(CONFLICT);
                rename(cr, fresh, name, true);
                if (!fresh.equals(findDownload(cr, coll, relPath, name))) throw new IOException(CONFLICT);
                // 改名不会使已打开的编辑句柄失效；删除前再读实际移走的那一份。
                if (moved) checkDownload(cr, coll, relPath, backupName, old, oldHash);
                published = true;
            } finally {
                if (!published) {
                    try {
                        cr.delete(fresh, null, null);
                    } finally {
                        if (moved && old.equals(findDownload(cr, coll, relPath, backupName))
                                && findDownload(cr, coll, relPath, name) == null) rename(cr, old, name, false);
                    }
                }
            }
            if (moved) cr.delete(old, null, null);
        } else {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("创建目录失败");
            File tmp = File.createTempFile("fr-", ".tmp", dir);
            try {
                try (OutputStream os = new FileOutputStream(tmp)) {
                    copyFileToStream(in, os, size);
                }
                File backup = new File(dir, tmp.getName() + "-old");
                if (oldKey != null) {
                    checkFile(dst, oldKey, oldHash);
                    Files.move(dst.toPath(), backup.toPath());
                }
                try {
                    if (oldKey != null) checkFile(backup, oldKey, oldHash);
                    // renameTo 在 Android 会覆盖复制期间出现的同名文件。
                    try {
                        Files.createLink(dst.toPath(), tmp.toPath());
                    } catch (FileAlreadyExistsException conflict) {
                        throw new IOException(CONFLICT, conflict);
                    } catch (IOException | UnsupportedOperationException noLinks) {
                        // 模拟外部存储可能不支持硬链接；默认 copy 不允许替换目标。
                        Files.copy(tmp.toPath(), dst.toPath());
                    }
                } catch (IOException | RuntimeException failure) {
                    if (oldKey != null && !dst.exists()) Files.move(backup.toPath(), dst.toPath());
                    if (failure instanceof FileAlreadyExistsException) throw new IOException(CONFLICT, failure);
                    throw failure;
                }
                if (oldKey != null) {
                    checkFile(backup, oldKey, oldHash);
                    backup.delete();
                }
            } finally {
                tmp.delete();
            }
        }
        if (editable) records.edit().putString(key, receipt).apply();
    }

    private static Object fileKey(File f) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(f.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        Object key = attrs.fileKey();
        if (!attrs.isRegularFile()) throw new IOException(CONFLICT);
        return key != null ? key : java.util.Arrays.asList(attrs.creationTime(), attrs.lastModifiedTime());
    }

    private static void checkFile(File f, Object key, String expected) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            if (!expected.equals(digest(in)) || !key.equals(fileKey(f))) throw new IOException(CONFLICT);
        }
    }

    private static void checkDownload(ContentResolver cr, Uri coll, String relPath, String name,
                                      Uri old, String expected) throws IOException {
        if (!old.equals(findDownload(cr, coll, relPath, name))) throw new IOException(CONFLICT);
        try (InputStream in = cr.openInputStream(old)) {
            if (in == null || !expected.equals(digest(in))) throw new IOException(CONFLICT);
        }
    }

    private static void rename(ContentResolver cr, Uri uri, String name, boolean publish) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        if (publish) v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        if (cr.update(uri, v, null, null) != 1) throw new IOException("导出文件改名失败");
    }

    private static String digest(InputStream in) throws IOException {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) digest.update(buf, 0, n);
            return java.util.Base64.getEncoder().encodeToString(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static void copyFileToStream(InputStream in, OutputStream os, long expected) throws IOException {
        byte[] buf = new byte[1 << 16];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            os.write(buf, 0, n);
            total += n;
        }
        if (total != expected) throw new IOException("导出文件长度不符");
    }

    /** 归一化相对路径：合并重复斜杠、去首尾斜杠（MediaStore 返回值带尾斜杠）。 */
    private static String normRel(String rel) {
        if (rel == null) return "";
        String r = rel.replaceAll("/+", "/");
        while (r.startsWith("/")) r = r.substring(1);
        while (r.endsWith("/")) r = r.substring(0, r.length() - 1);
        return r;
    }

    /** 删除最后一段摘抄时保留用户编辑过的、无法确认来源的文件。 */
    public static synchronized boolean deleteIfExists(Context ctx, String relPath, String name) {
        File f = new File(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), relPath), name);
        android.content.SharedPreferences records = ctx.getSharedPreferences("exports", Context.MODE_PRIVATE);
        String expected = records.getString(f.getPath(), "");
        if (expected.isEmpty()) return false;
        try {
            ContentResolver cr = ctx.getContentResolver();
            Uri u = null;
            if (Build.VERSION.SDK_INT >= 29) {
                u = findDownload(cr, MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), relPath, name);
                if (u == null) return false;
            }
            try (InputStream in = u != null ? cr.openInputStream(u) : new FileInputStream(f)) {
                if (in == null || !expected.equals(digest(in))) return false;
            }
            boolean deleted = u != null ? cr.delete(u, null, null) > 0 : f.delete();
            if (deleted) records.edit().remove(f.getPath()).apply();
            return deleted;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static Uri insertDownload(ContentResolver cr, Uri coll, String rel, String name, String mime, boolean pending) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
        if (pending) v.put(MediaStore.MediaColumns.IS_PENDING, 1);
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
