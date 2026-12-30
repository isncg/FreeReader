package com.freereader.android.core.pdf;

/**
 * PDF 里的一个链接注释（/Subtype /Link）：矩形用「页面左上角为原点、单位 pt」的坐标（和 PdfRenderer 页面空间一致）。
 * 要么是外部链接（uri），要么是文档内跳转（targetPage，0 起）；解析不出目标的注释不产生 PdfLink。
 */
public final class PdfLink {

    public final float left;
    public final float top;
    public final float right;
    public final float bottom;
    /** 外部链接地址（http/https/mailto…），没有则 null。 */
    public final String uri;
    /** 文档内跳转的目标页（0 起），没有则 -1。 */
    public final int targetPage;

    public PdfLink(float left, float top, float right, float bottom, String uri, int targetPage) {
        this.left = Math.min(left, right);
        this.right = Math.max(left, right);
        this.top = Math.min(top, bottom);
        this.bottom = Math.max(top, bottom);
        this.uri = uri;
        this.targetPage = targetPage;
    }

    public boolean isExternal() {
        return uri != null && !uri.isEmpty();
    }

    public float width() {
        return right - left;
    }

    public float height() {
        return bottom - top;
    }

    @Override
    public String toString() {
        return "PdfLink[" + left + "," + top + "," + right + "," + bottom
                + (uri != null ? " uri=" + uri : "") + (targetPage >= 0 ? " page=" + (targetPage + 1) : "") + "]";
    }
}
