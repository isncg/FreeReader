package com.freereader.android.store;

import android.content.Context;
import android.os.Environment;

import com.freereader.android.diag.Downloads;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/**
 * 书籍导出/分享的公共逻辑：文件名清洗、MIME 推断、导出到公共目录「下载/FreeReader/导出/」。
 * 导出走 diag/Downloads（API 29+ 写 MediaStore.Downloads，不需要存储权限；同名覆盖）。
 */
public final class BookExporter {

    /** 导出子目录（相对 Download 根）。 */
    public static final String EXPORT_REL = "FreeReader/导出";

    private BookExporter() {
    }

    /** 书籍文件扩展名（取 rec.path 的后缀，退化为 rec.format，再退化 txt）。 */
    public static String extOf(LibraryStore.BookRecord r) {
        String ext = "";
        if (r != null && r.path != null) {
            int dot = r.path.lastIndexOf('.');
            if (dot >= 0 && dot < r.path.length() - 1) ext = r.path.substring(dot + 1);
        }
        if (ext.isEmpty() && r != null && r.format != null) ext = r.format;
        ext = ext.toLowerCase(Locale.ROOT).trim();
        return ext.isEmpty() ? "txt" : ext;
    }

    public static String mimeOf(String ext) {
        String e = ext == null ? "" : ext.toLowerCase(Locale.ROOT);
        switch (e) {
            case "txt":
                return "text/plain";
            case "md":
                return "text/markdown";
            case "html":
            case "htm":
                return "text/html";
            case "epub":
                return "application/epub+zip";
            case "pdf":
                return "application/pdf";
            case "zip":
                return "application/zip";
            case "gz":
                return "application/gzip";
            case "fb2":
                return "application/x-fictionbook+xml";
            case "mobi":
                return "application/x-mobipocket-ebook";
            default:
                return "application/octet-stream";
        }
    }

    /** 导出/分享用的文件名：<清洗后的书名>.<ext>。 */
    public static String displayName(LibraryStore.BookRecord r) {
        String title = r == null ? null : r.title;
        return sanitize(title) + "." + extOf(r);
    }

    /** 去掉文件名非法字符（/ \ : * ? " < > | 与控制字符）、首尾点/空白，限 80 字；空名回退 "book"。 */
    public static String sanitize(String title) {
        if (title == null) return "book";
        StringBuilder sb = new StringBuilder(title.length());
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            if (c < 0x20 || "/\\:*?\"<>|".indexOf(c) >= 0) continue;
            sb.append(c);
        }
        String s = sb.toString().trim();
        while (s.startsWith(".")) s = s.substring(1).trim();
        if (s.length() > 80) s = s.substring(0, 80).trim();
        if (s.isEmpty()) return "book";
        return s;
    }

    /** 导出到「下载/FreeReader/导出/<书名>.<ext>」（同名覆盖），返回写出的字节数。 */
    public static long exportToDownload(Context ctx, LibraryStore.BookRecord r) throws IOException {
        File src = new File(r == null || r.path == null ? "" : r.path);
        if (!src.isFile()) throw new IOException("书籍文件不存在");
        return Downloads.putFileOrOverwrite(ctx, EXPORT_REL, displayName(r), mimeOf(extOf(r)), src);
    }

    /** 公共导出目录的绝对路径（提示用，例如 /storage/emulated/0/Download/FreeReader/导出）。 */
    public static String exportDirPath() {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                EXPORT_REL).getAbsolutePath();
    }
}
