package com.freereader.android.store;

import android.content.Context;
import android.net.Uri;

import com.freereader.android.core.format.epub.EpubParser;
import com.freereader.android.core.ir.Book;
import com.freereader.android.core.pdf.PdfBook;
import com.freereader.android.core.text.TxtParser;
import com.freereader.android.diag.Log;
import com.freereader.android.engine.PdfSource;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 书籍入库（唯一实现）：按扩展名/内容识别格式 → 解析校验 → sha1 去重 → 写私有目录 → 写 SQLite。
 * 文件选择器导入与找书下载都走这里，避免两套入库逻辑漂移。当前支持 TXT / MD、EPUB 2/3（可重排）与 PDF（固定版式，验页数）。
 */
public final class BookImporter {

    public static final int OK = 0;
    public static final int SKIP = 1; // 已在书架
    public static final int FAIL = 2;

    public static final class Result {
        public int status = FAIL;
        public String id = "";
        public String title = "";
        public int sections;
        public String message = "";
        public String format = "";
    }

    private BookImporter() {
    }

    /** 自动识别格式入库（epub → EpubParser；md/txt → TxtParser）。 */
    public static Result importBook(Context ctx, LibraryStore store, byte[] data, String name) {
        return importBook(ctx, store, data, name, null);
    }

    public static Result importBook(Context ctx, LibraryStore store, byte[] data, String name, String overrideTitle) {
        String ext = BookFormats.ext(name);
        if ("epub".equals(ext) || EpubParser.looksLikeEpub(data, name)) {
            return importEpub(ctx, store, data, name, overrideTitle);
        }
        if ("pdf".equals(ext) || PdfBook.looksLikePdf(data)) {
            return importPdf(ctx, store, data, name, overrideTitle);
        }
        return importTxt(ctx, store, data, name, overrideTitle);
    }

    /** 导入 PDF（字节版，≤64MB 的小文件 / 压缩包内解出的 PDF）：写私有目录 → 验页数 → 记一条固定版式书。 */
    public static Result importPdf(Context ctx, LibraryStore store, byte[] data, String name, String overrideTitle) {
        Result r = new Result();
        r.format = "PDF";
        Log.line("import", "PDF 导入 name=" + name + " bytes=" + (data == null ? 0 : data.length)
                + " header=" + PdfBook.hexHead(data, 12));
        if (data == null || !PdfBook.looksLikePdf(data)) {
            r.message = "不是有效的 PDF 文件";
            Log.line("import", "PDF 拒绝：文件头里没有 %PDF-（name=" + name + " header=" + PdfBook.hexHead(data, 16) + "）");
            return r;
        }
        String id = BookFiles.sha1Hex(data).substring(0, 16);
        r.id = id;
        r.title = titleOf(baseTitleOf(name), overrideTitle);
        if (store.getBook(id) != null) {
            r.status = SKIP;
            return r;
        }
        File file;
        try {
            BookFiles.importBytes(ctx, data, "pdf");
            file = pdfFile(ctx, id);
        } catch (java.io.IOException e) {
            r.message = e.getMessage() == null ? "保存失败" : e.getMessage();
            Log.line("import", "PDF 保存失败 name=" + name + " " + e.getMessage());
            return r;
        }
        return finishPdf(ctx, store, r, file, id, data.length, name);
    }

    /** SAF 的流可能不可 seek；只暂存一份私有副本，校验后直接移动入库。 */
    public static Result importPdfUri(Context ctx, LibraryStore store, Uri uri, String name) throws IOException {
        File tmp = File.createTempFile("import-", ".pdf", ctx.getCacheDir());
        try {
            try (InputStream in = ctx.getContentResolver().openInputStream(uri);
                 FileOutputStream out = new FileOutputStream(tmp)) {
                if (in == null) throw new IOException("打不开文件");
                BookFiles.copyLimited(in, out, BookFiles.MAX_PDF_BYTES);
            }
            return importPdfFile(ctx, store, tmp, name, null, true);
        } finally {
            tmp.delete();
        }
    }

    /**
     * 导入 PDF（文件版，流式拷贝，支持大文件 ≤ BookFiles.MAX_PDF_BYTES）：
     * 读头验 %PDF- → 流式算 sha1 去重 → 流式拷贝到私有目录 → PdfRenderer 验页数 → 记一条固定版式书；不把整份文件读进内存。
     */
    public static Result importPdfFile(Context ctx, LibraryStore store, File src, String name, String overrideTitle) {
        return importPdfFile(ctx, store, src, name, overrideTitle, false);
    }

    private static Result importPdfFile(Context ctx, LibraryStore store, File src, String name, String overrideTitle,
                                        boolean privateTemp) {
        Result r = new Result();
        r.format = "PDF";
        long srcLen = src == null ? 0 : src.length();
        Log.line("import", "PDF 流式导入 name=" + name + " bytes=" + srcLen
                + " header=" + PdfBook.hexHead(BookFiles.readHead(src, 12), 12));
        if (src == null || !src.isFile() || srcLen <= 0) {
            r.message = "文件不存在或为空";
            Log.line("import", "PDF 拒绝：文件不存在或为空 name=" + name);
            return r;
        }
        if (!PdfBook.looksLikePdf(BookFiles.readHead(src, 1024))) {
            r.message = "不是有效的 PDF 文件";
            Log.line("import", "PDF 拒绝：文件头里没有 %PDF-（name=" + name + "）");
            return r;
        }
        if (srcLen > BookFiles.MAX_PDF_BYTES) {
            r.message = "文件太大（>" + (BookFiles.MAX_PDF_BYTES / (1024 * 1024)) + "MB）";
            Log.line("import", "PDF 拒绝：超过上限 " + src.getName() + " bytes=" + srcLen);
            return r;
        }
        String id;
        try {
            id = BookFiles.sha1HexFile(src).substring(0, 16);
        } catch (java.io.IOException e) {
            r.message = e.getMessage() == null ? "读取失败" : e.getMessage();
            Log.line("import", "PDF 计算校验失败 name=" + name + " " + e.getMessage());
            return r;
        }
        r.id = id;
        r.title = titleOf(baseTitleOf(name), overrideTitle);
        if (store.getBook(id) != null) {
            r.status = SKIP;
            return r;
        }
        File file = pdfFile(ctx, id);
        try {
            if (privateTemp) {
                File dir = file.getParentFile();
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("创建目录失败");
                if (!file.exists() && !src.renameTo(file)) throw new IOException("保存文件失败");
            } else {
                BookFiles.copyFileToPrivate(ctx, id, src, "pdf", BookFiles.MAX_PDF_BYTES);
            }
        } catch (java.io.IOException e) {
            r.message = e.getMessage() == null ? "保存失败" : e.getMessage();
            Log.line("import", "PDF 拷贝失败 name=" + name + " bytes=" + srcLen + " " + e.getMessage());
            return r;
        }
        return finishPdf(ctx, store, r, file, id, srcLen, name);
    }

    private static File pdfFile(Context ctx, String id) {
        return new File(new File(new File(ctx.getFilesDir(), "books"), id), "book.pdf");
    }

    private static String titleOf(String baseTitle, String overrideTitle) {
        String ov = overrideTitle == null ? "" : overrideTitle.trim();
        return !ov.isEmpty() ? ov : baseTitle;
    }

    /** 验页数 → 写一条固定版式书（一页一节）；校验失败删掉刚写的私有目录。 */
    private static Result finishPdf(Context ctx, LibraryStore store, Result r, File file, String id, long size, String name) {
        int pages;
        try (PdfSource src = PdfSource.open(file)) {
            pages = src.pageCount();
        } catch (PdfSource.PdfException e) {
            BookFiles.deleteBookDir(ctx, id);
            r.message = e.getMessage() == null ? "PDF 无法打开" : e.getMessage();
            Log.line("import", "PDF 校验失败 name=" + name + " code=" + e.code + " msg=" + r.message);
            return r;
        } catch (Throwable t) {
            BookFiles.deleteBookDir(ctx, id);
            r.message = "PDF 校验异常：" + (t.getMessage() == null ? t.toString() : t.getMessage());
            Log.line("import", "PDF 校验异常 name=" + name + " " + Log.stack(t));
            return r;
        }
        r.sections = pages;
        LibraryStore.BookRecord rec = new LibraryStore.BookRecord();
        rec.id = id;
        rec.title = r.title;
        rec.author = "";
        rec.format = "PDF";
        rec.path = file.getAbsolutePath();
        rec.size = size;
        rec.addedAt = System.currentTimeMillis();
        rec.sectionCount = pages;
        store.insertBook(rec);
        r.status = OK;
        Log.line("import", "导入 " + rec.title + " format=PDF size=" + size + " pages=" + pages
                + " id=" + id + " title=" + rec.title);
        return r;
    }

    public static Result importTxt(Context ctx, LibraryStore store, byte[] data, String name) {
        return importTxt(ctx, store, data, name, null);
    }

    /** overrideTitle 非空时用它当书架书名（下载后用户改名），否则用书内元数据书名 / 文件名。 */
    public static Result importTxt(Context ctx, LibraryStore store, byte[] data, String name, String overrideTitle) {
        String baseTitle = baseTitleOf(name);
        Book book = TxtParser.parse(data, baseTitle);
        if (book.totalChars() == 0) {
            Result r = new Result();
            r.message = "空文件";
            return r;
        }
        return save(ctx, store, book, data, "txt", "TXT", baseTitle, overrideTitle);
    }

    public static Result importEpub(Context ctx, LibraryStore store, byte[] data, String name, String overrideTitle) {
        String baseTitle = baseTitleOf(name);
        Book book;
        try {
            book = EpubParser.parse(data, baseTitle);
        } catch (EpubParser.EpubException e) {
            Result r = new Result();
            r.message = e.getMessage() == null ? "EPUB 解析失败" : e.getMessage();
            Log.line("import", "EPUB 解析失败 name=" + name + " code=" + e.code + " msg=" + r.message);
            return r;
        } catch (Throwable t) {
            Result r = new Result();
            r.message = "EPUB 解析失败：" + (t.getMessage() == null ? t.toString() : t.getMessage());
            Log.line("import", "EPUB 解析异常 name=" + name + " " + Log.stack(t));
            return r;
        }
        return save(ctx, store, book, data, "epub", "EPUB", baseTitle, overrideTitle);
    }

    private static Result save(Context ctx, LibraryStore store, Book book, byte[] data, String ext,
                               String format, String baseTitle, String overrideTitle) {
        Result r = new Result();
        r.format = format;
        String id = BookFiles.sha1Hex(data).substring(0, 16);
        r.id = id;
        String ov = overrideTitle == null ? "" : overrideTitle.trim();
        r.title = !ov.isEmpty() ? ov : (book.title == null || book.title.isEmpty() ? baseTitle : book.title);
        r.sections = book.sections.size();
        if (store.getBook(id) != null) {
            r.status = SKIP;
            return r;
        }
        try {
            BookFiles.importBytes(ctx, data, ext);
        } catch (java.io.IOException e) {
            r.message = e.getMessage() == null ? "保存失败" : e.getMessage();
            return r;
        }
        LibraryStore.BookRecord rec = new LibraryStore.BookRecord();
        rec.id = id;
        rec.title = r.title;
        rec.author = book.author == null ? "" : book.author;
        rec.format = format;
        rec.path = new File(new File(new File(ctx.getFilesDir(), "books"), id), "book." + ext).getAbsolutePath();
        rec.size = data.length;
        rec.addedAt = System.currentTimeMillis();
        rec.sectionCount = book.sections.size();
        store.insertBook(rec);
        r.status = OK;
        Log.line("import", "导入 " + rec.title + " format=" + format + " size=" + data.length
                + " sections=" + book.sections.size() + " id=" + id + " title=" + rec.title
                + " author=" + rec.author + " resources=" + book.resources.size());
        return r;
    }

    private static String baseTitleOf(String name) {
        if (name == null) return "";
        String ext = BookFormats.ext(name);
        return ext.isEmpty() ? name : name.substring(0, name.length() - ext.length() - 1);
    }
}
