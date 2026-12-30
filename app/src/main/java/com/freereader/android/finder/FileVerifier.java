package com.freereader.android.finder;

import com.freereader.android.core.format.epub.EpubParser;
import com.freereader.android.core.ir.Book;
import com.freereader.android.core.text.EncodingDetect;
import com.freereader.android.core.text.TxtParser;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/** 下载后校验（TXT）：非空、魔数不是 PDF/ZIP/RAR、不是网页、能被 TxtParser 解出正文。 */
public final class FileVerifier {

    public static final class Result {
        public boolean ok;
        public String code = "";
        public String detail = "";
        public Book book;
    }

    private FileVerifier() {
    }

    public static Result verifyTxt(byte[] data, String expectedTitle) {
        Result r = new Result();
        if (data == null || data.length == 0) {
            r.code = "CORRUPT";
            r.detail = "空文件";
            return r;
        }
        if (data.length < 256) {
            r.code = "CORRUPT";
            r.detail = "文件太小（" + data.length + " 字节）";
            return r;
        }
        if (startsWith(data, "%PDF") || startsWith(data, "PK\u0003\u0004") || startsWith(data, "Rar!")) {
            r.code = "CORRUPT";
            r.detail = "内容不是纯文本（文件魔数不符）";
            return r;
        }
        byte[] headBytes = Arrays.copyOf(data, Math.min(data.length, 512));
        String head = EncodingDetect.decodeText(headBytes).trim().toLowerCase(Locale.ROOT);
        if (head.startsWith("<!doctype") || head.startsWith("<html") || head.startsWith("<?xml")) {
            r.code = "CORRUPT";
            r.detail = "下载到的是网页/XML，不是文本";
            return r;
        }
        Book book = TxtParser.parse(data, expectedTitle);
        if (book.totalChars() == 0) {
            r.code = "CORRUPT";
            r.detail = "解析后没有正文";
            return r;
        }
        r.ok = true;
        r.book = book;
        return r;
    }

    /** 下载后校验（EPUB）：能解析出正文结构即通过；DRM/固定版式/损坏给出明确原因。 */
    public static Result verifyEpub(byte[] data, String expectedTitle) {
        Result r = new Result();
        if (data == null || data.length == 0) {
            r.code = "CORRUPT";
            r.detail = "空文件";
            return r;
        }
        if (data.length < 256) {
            r.code = "CORRUPT";
            r.detail = "文件太小（" + data.length + " 字节）";
            return r;
        }
        try {
            Book book = EpubParser.parse(data, expectedTitle);
            if (book.totalChars() == 0) {
                boolean any = false;
                for (com.freereader.android.core.ir.Section s : book.sections) {
                    if (Book.hasContent(s)) { any = true; break; }
                }
                if (!any) {
                    r.code = "CORRUPT";
                    r.detail = "EPUB 解析后没有正文";
                    return r;
                }
            }
            r.ok = true;
            r.book = book;
            return r;
        } catch (EpubParser.EpubException e) {
            r.code = "DRM".equals(e.code) || "FIXED_LAYOUT".equals(e.code) ? "UNSUPPORTED_FORMAT" : "CORRUPT";
            r.detail = e.getMessage() == null ? "EPUB 解析失败" : e.getMessage();
            return r;
        } catch (Throwable t) {
            r.code = "CORRUPT";
            r.detail = "EPUB 解析异常：" + (t.getMessage() == null ? t.toString() : t.getMessage());
            return r;
        }
    }

    /** 下载后校验（PDF）：魔数 %PDF，且系统 PdfRenderer 能打开、页数 > 0；加密/损坏给出明确原因。 */
    public static Result verifyPdf(java.io.File tmpDir, byte[] data, String expectedTitle) {
        Result r = new Result();
        if (data == null || data.length == 0) {
            r.code = "CORRUPT";
            r.detail = "空文件";
            return r;
        }
        if (!com.freereader.android.core.pdf.PdfBook.looksLikePdf(data)) {
            r.code = "CORRUPT";
            r.detail = "内容不是 PDF（文件魔数不符）";
            return r;
        }
        if (data.length < 64) {
            r.code = "CORRUPT";
            r.detail = "文件太小（" + data.length + " 字节）";
            return r;
        }
        java.io.File tmp = new java.io.File(tmpDir, "verify-" + System.nanoTime() + ".pdf");
        try {
            try (java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp)) {
                fo.write(data);
            }
            int pages;
            try (com.freereader.android.engine.PdfSource src = com.freereader.android.engine.PdfSource.open(tmp)) {
                pages = src.pageCount();
            }
            if (pages <= 0) {
                r.code = "CORRUPT";
                r.detail = "PDF 没有页面";
                return r;
            }
            r.ok = true;
            r.book = com.freereader.android.core.pdf.PdfBook.model(expectedTitle, "", pages);
            r.detail = pages + " 页";
            return r;
        } catch (com.freereader.android.engine.PdfSource.PdfException e) {
            r.code = "ENCRYPTED".equals(e.code) ? "UNSUPPORTED_FORMAT" : "CORRUPT";
            r.detail = e.getMessage() == null ? "PDF 无法打开" : e.getMessage();
            return r;
        } catch (Throwable t) {
            r.code = "CORRUPT";
            r.detail = "PDF 校验异常：" + (t.getMessage() == null ? t.toString() : t.getMessage());
            return r;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    /** 下载后校验（PDF 文件版，大文件直接按文件验、不读进内存）：魔数 + 真开 PdfRenderer 验页数。 */
    public static Result verifyPdfFile(java.io.File f, String expectedTitle) {
        Result r = new Result();
        if (f == null || !f.isFile() || f.length() == 0) {
            r.code = "CORRUPT";
            r.detail = "文件不存在或为空";
            return r;
        }
        if (!com.freereader.android.core.pdf.PdfBook.looksLikePdf(
                com.freereader.android.store.BookFiles.readHead(f, 1024))) {
            r.code = "CORRUPT";
            r.detail = "内容不是 PDF（文件魔数不符）";
            return r;
        }
        try {
            int pages;
            try (com.freereader.android.engine.PdfSource src = com.freereader.android.engine.PdfSource.open(f)) {
                pages = src.pageCount();
            }
            if (pages <= 0) {
                r.code = "CORRUPT";
                r.detail = "PDF 没有页面";
                return r;
            }
            r.ok = true;
            r.book = com.freereader.android.core.pdf.PdfBook.model(expectedTitle, "", pages);
            r.detail = pages + " 页";
            return r;
        } catch (com.freereader.android.engine.PdfSource.PdfException e) {
            r.code = "ENCRYPTED".equals(e.code) ? "UNSUPPORTED_FORMAT" : "CORRUPT";
            r.detail = e.getMessage() == null ? "PDF 无法打开" : e.getMessage();
            return r;
        } catch (Throwable t) {
            r.code = "CORRUPT";
            r.detail = "PDF 校验异常：" + (t.getMessage() == null ? t.toString() : t.getMessage());
            return r;
        }
    }

    static boolean startsWith(byte[] data, String s) {
        byte[] b = s.getBytes(StandardCharsets.ISO_8859_1);
        if (data.length < b.length) return false;
        for (int i = 0; i < b.length; i++) if (data[i] != b[i]) return false;
        return true;
    }
}
