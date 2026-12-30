package com.freereader.android.core.pdf;

/**
 * 固定版式 PDF 的「垂直连续滚动」布局（纯 Java，横屏阅读用）：
 * 每页按适宽（页面宽铺满视口）等比缩放、纵向依次堆叠（页间留 gap），滚动位置 y 表示视口顶部在内容里的偏移。
 * 只算几何：每页宽/高/顶部/缩放，当前页（视口中心落在哪页），可见页范围，滚动边界与「跳到某页」。
 */
public final class PdfScroll {

    private final float[] wPt;
    private final float[] hPt;
    private final float[] width;
    private final float[] height;
    private final float[] scale;
    private final float[] top;

    private float gap;
    private float viewW;
    private float viewH;
    private float total;
    private float scroll;

    /** contentW/contentH：每页有效内容尺寸（pt，宽高都要 > 0）。 */
    public PdfScroll(float[] contentW, float[] contentH) {
        int n = contentW == null || contentH == null ? 0 : Math.min(contentW.length, contentH.length);
        if (n <= 0) {
            n = 1;
            wPt = new float[]{1f};
            hPt = new float[]{1f};
        } else {
            wPt = new float[n];
            hPt = new float[n];
            for (int i = 0; i < n; i++) {
                wPt[i] = contentW[i] > 0f && Float.isFinite(contentW[i]) ? contentW[i] : 1f;
                hPt[i] = contentH[i] > 0f && Float.isFinite(contentH[i]) ? contentH[i] : 1f;
            }
        }
        width = new float[n];
        height = new float[n];
        scale = new float[n];
        top = new float[n];
    }

    public int pageCount() {
        return wPt.length;
    }

    /** 视口宽高变化 / 首次进入时重排；保留当前滚动位置（按 clamp）。 */
    public void layout(float viewW, float viewH, float gapPx) {
        this.viewW = Math.max(1f, viewW);
        this.viewH = Math.max(1f, viewH);
        this.gap = Math.max(0f, gapPx);
        recompute();
        setScroll(scroll);
    }

    private void recompute() {
        float y = 0f;
        for (int i = 0; i < wPt.length; i++) {
            if (i > 0) y += gap;
            top[i] = y;
            scale[i] = viewW / wPt[i];
            width[i] = viewW;
            height[i] = hPt[i] * scale[i];
            y += height[i];
        }
        total = y;
    }

    /**
     * 修正某页的实际尺寸：建布局时所有页先按首页尺寸假设（不逐页问 PdfRenderer，上千页的书要好几秒），
     * 渲染到某页时发现尺寸不同再用这个改过来。返回 true 表示改了（调用方需重排该页横带）。
     */
    public boolean setPageSize(int i, float w, float h) {
        if (i < 0 || i >= wPt.length) return false;
        float nw = w > 0f && Float.isFinite(w) ? w : 1f;
        float nh = h > 0f && Float.isFinite(h) ? h : 1f;
        if (Math.abs(nw - wPt[i]) < 0.01f && Math.abs(nh - hPt[i]) < 0.01f) return false;
        wPt[i] = nw;
        hPt[i] = nh;
        if (viewW > 0f && viewH > 0f) recompute();
        setScroll(scroll);
        return true;
    }

    /** 该页在布局里用的尺寸（pt）。 */
    public float pageWidthPt(int i) {
        return wPt[clampIdx(i)];
    }

    public float pageHeightPt(int i) {
        return hPt[clampIdx(i)];
    }

    public float pageTop(int i) {
        i = clampIdx(i);
        return top[i];
    }

    public float pageBottom(int i) {
        i = clampIdx(i);
        return top[i] + height[i];
    }

    public float pageWidth(int i) {
        return width[clampIdx(i)];
    }

    public float pageHeight(int i) {
        return height[clampIdx(i)];
    }

    /** 该页 pt → px 的缩放（= viewW / 页宽 pt）。 */
    public float pageScale(int i) {
        return scale[clampIdx(i)];
    }

    public float totalHeight() {
        return total;
    }

    public float viewHeight() {
        return viewH;
    }

    public float maxScroll() {
        return Math.max(0f, total - viewH);
    }

    public float scroll() {
        return scroll;
    }

    public void setScroll(float y) {
        if (!Float.isFinite(y)) y = 0f;
        scroll = Math.max(0f, Math.min(maxScroll(), y));
    }

    public void scrollBy(float dy) {
        if (!Float.isFinite(dy)) return;
        setScroll(scroll + dy);
    }

    /** 视口中心落在哪一页（在页间缝隙里取上一页；越界取首页/末页）。 */
    public int currentPage() {
        float center = scroll + viewH * 0.5f;
        for (int i = 0; i < top.length; i++) {
            if (center < top[i] + height[i]) return i;
        }
        return top.length - 1;
    }

    /** 当前视口里第一个露出的页（底部超过视口顶）。 */
    public int firstVisible() {
        float y = scroll;
        for (int i = 0; i < top.length; i++) {
            if (top[i] + height[i] > y + 0.5f) return i;
        }
        return top.length - 1;
    }

    /** 当前视口里最后一个露出的页（顶部在视口底之上）。 */
    public int lastVisible() {
        float y = scroll + viewH;
        int last = 0;
        for (int i = 0; i < top.length; i++) {
            if (top[i] < y - 0.5f) last = i;
            else break;
        }
        return last;
    }

    /** 把某页滚到视口顶部（末页不够一屏时 clamp 到最底）。 */
    public void scrollToPage(int page) {
        int p = clampIdx(page);
        setScroll(top[p]);
    }

    private int clampIdx(int i) {
        if (i < 0) return 0;
        if (i >= top.length) return top.length - 1;
        return i;
    }
}
