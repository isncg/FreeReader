package com.freereader.android.core.pdf;

/**
 * 横屏连续滚动的「横带」切分（纯 Java）：一页按视口高度切成若干条横带（strip），
 * 每带单独渲染成一张视口宽 × ≤视口高 的位图，滚动时只渲染露出来的那条 —— 内存上限固定在「几条横带」，
 * 再长的 PDF 页面也不会撑爆内存。坐标都是内容坐标（px，未减滚动偏移）。
 */
public final class PdfStrips {

    private PdfStrips() {
    }

    /** 该页一共要几条横带（至少 1 条）。 */
    public static int stripCount(float pageHeight, float stripH) {
        if (pageHeight <= 0f || stripH <= 0f) return 1;
        int n = (int) Math.ceil(pageHeight / stripH);
        return Math.max(1, n);
    }

    /** 与视口 [scrollY, scrollY+viewH] 相交的第一条横带（下限 0）。 */
    public static int firstVisible(float pageHeight, float pageTop, float scrollY, float viewH, float stripH) {
        if (stripH <= 0f) return 0;
        float yInPage = Math.max(0f, scrollY - pageTop);
        int i = (int) Math.floor(yInPage / stripH);
        int max = stripCount(pageHeight, stripH) - 1;
        return Math.max(0, Math.min(i, max));
    }

    /** 与视口相交的最后一条横带（上限 stripCount-1）。 */
    public static int lastVisible(float pageHeight, float pageTop, float scrollY, float viewH, float stripH) {
        if (stripH <= 0f) return 0;
        float bottom = Math.min(pageHeight, scrollY + viewH - pageTop - 0.5f);
        int i = (int) Math.floor(Math.max(0f, bottom) / stripH);
        int max = stripCount(pageHeight, stripH) - 1;
        return Math.max(0, Math.min(i, max));
    }

    /** 这条横带的高度（px；最后一条可能不满 stripH）。 */
    public static float stripHeight(float pageHeight, int stripIndex, float stripH) {
        float top = stripIndex * stripH;
        return Math.max(0f, Math.min(stripH, pageHeight - top));
    }

    /** 缓存键：页号 + 横带序号（直接给 Map&lt;Long, Bitmap&gt; 用）。 */
    public static long key(int page, int strip) {
        return ((long) page << 32) | (strip & 0xffffffffL);
    }
}
