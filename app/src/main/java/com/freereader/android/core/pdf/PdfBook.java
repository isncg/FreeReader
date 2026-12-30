package com.freereader.android.core.pdf;

import com.freereader.android.core.ir.Book;
import com.freereader.android.core.ir.Section;

/**
 * PDF 书籍模型（纯 Java）：固定版式，一页一个 Section（layoutKind=PDF），没有文字层。
 * 渲染由 Android 侧 engine/PdfSource（系统 PdfRenderer）完成，core 只负责结构/进度/魔数。
 */
public final class PdfBook {

    private PdfBook() {
    }

    /** 文件头识别：%PDF- 可以不在第 0 字节（PDF 规范允许前导字节，头出现在前 1024 字节内）。 */
    public static boolean looksLikePdf(byte[] data) {
        if (data == null || data.length < 5) return false;
        int limit = Math.min(data.length - 4, 1024);
        for (int i = 0; i < limit; i++) {
            if (data[i] == '%' && data[i + 1] == 'P' && data[i + 2] == 'D' && data[i + 3] == 'F' && data[i + 4] == '-') {
                return true;
            }
        }
        return false;
    }

    /** 前 N 字节的十六进制（日志诊断用）。 */
    public static String hexHead(byte[] data, int n) {
        if (data == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, data.length); i++) sb.append(String.format("%02x ", data[i] & 0xFF));
        return sb.toString().trim();
    }

    /** 用页数建出书的结构：sections = 页数，每节 title「第 N 页」。 */
    public static Book model(String title, String author, int pageCount) {
        Book b = new Book();
        b.title = title == null ? "" : title;
        b.author = author == null ? "" : author;
        b.format = "PDF";
        int n = Math.max(1, pageCount);
        for (int i = 0; i < n; i++) {
            Section s = new Section();
            s.id = "p" + (i + 1);
            s.title = pageTitle(i);
            s.layoutKind = Section.PDF;
            s.tocEntry = true;
            b.sections.add(s);
        }
        return b;
    }

    public static String pageTitle(int index) {
        return "第 " + (index + 1) + " 页";
    }

    /** 固定版式进度：读到第 pageIndex+1 页 / 总页数（0..100）。 */
    public static float percent(int pageIndex, int pageCount) {
        if (pageCount <= 0) return 0f;
        int p = Math.max(0, Math.min(pageIndex, pageCount - 1));
        return (p + 1) * 100f / pageCount;
    }
}
