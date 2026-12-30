package com.freereader.android.core.pdf;

/**
 * PDF 页面在视口里的变换（纯 Java，不含 android.*）：
 *   vx = (px - originX) * scale + tx
 *   vy = (py - originY) * scale + ty
 * contentW/contentH 是「有效页面尺寸」（裁白边后，单位 pt）；originX/originY 是有效区域在原始页面里的左上角（pt）。
 * Android 侧用 matrix() 组成 Matrix 交给 PdfRenderer；缩放/平移都经过 clamp 保证页面不会被拖出视野。
 */
public final class PdfView {

    public static final int FIT_PAGE = 0;
    public static final int FIT_WIDTH = 1;

    public float viewW;
    public float viewH;
    public float contentW;
    public float contentH;
    public float originX;
    public float originY;
    public float scale;
    public float tx;
    public float ty;
    public int mode;

    private PdfView() {
    }

    /** 建一个按 mode 适配（适页 / 适宽）的视图变换。 */
    public static PdfView fit(int mode, float viewW, float viewH, float contentW, float contentH,
                              float originX, float originY) {
        PdfView v = new PdfView();
        v.mode = mode == FIT_WIDTH ? FIT_WIDTH : FIT_PAGE;
        v.viewW = Math.max(1f, viewW);
        v.viewH = Math.max(1f, viewH);
        v.contentW = Math.max(1f, contentW);
        v.contentH = Math.max(1f, contentH);
        v.originX = originX;
        v.originY = originY;
        v.resetFit();
        return v;
    }

    public float fitPageScale() {
        return Math.min(viewW / contentW, viewH / contentH);
    }

    public float fitWidthScale() {
        return viewW / contentW;
    }

    /** 最小缩放 = 适页（整页都在视野里）；最大 = 适页/适宽较大者的 5 倍。 */
    public float minScale() {
        return Math.min(fitPageScale(), fitWidthScale());
    }

    public float maxScale() {
        return Math.max(fitWidthScale(), fitPageScale()) * 5f;
    }

    /** 回到该 mode 的适配状态。 */
    public void resetFit() {
        scale = mode == FIT_WIDTH ? fitWidthScale() : fitPageScale();
        tx = 0f;
        ty = 0f;
        clamp();
    }

    /** 以视口里 (fx, fy) 为中心缩放 factor 倍（捏合手势：焦点下的页面内容保持不动）。 */
    public void zoomBy(float factor, float fx, float fy) {
        if (!Float.isFinite(factor) || factor <= 0f) return;
        float s2 = Math.max(minScale(), Math.min(maxScale(), scale * factor));
        if (s2 == scale) {
            clamp();
            return;
        }
        // 焦点处的页面内容坐标（相对有效内容左上角）
        float cx = (fx - tx) / scale;
        float cy = (fy - ty) / scale;
        scale = s2;
        tx = fx - cx * s2;
        ty = fy - cy * s2;
        clamp();
    }

    /** 平移（拖动）：dx/dy 为视口像素位移。 */
    public void panBy(float dx, float dy) {
        tx += dx;
        ty += dy;
        clamp();
    }

    /** 页面内容比视口小时居中；比视口大时不允许拖出空白。 */
    public void clamp() {
        float cw = contentW * scale;
        float ch = contentH * scale;
        if (cw <= viewW) tx = (viewW - cw) * 0.5f;
        else tx = Math.max(viewW - cw, Math.min(0f, tx));
        if (ch <= viewH) ty = (viewH - ch) * 0.5f;
        else ty = Math.max(viewH - ch, Math.min(0f, ty));
    }

    /** 交给 PdfRenderer 的矩阵：{scale, translateX, translateY}（页面 pt → 位图像素）。 */
    public float[] matrix() {
        return new float[]{scale, tx - originX * scale, ty - originY * scale};
    }

    /** 内容是否超出视口（超出才需要/才允许拖动）。 */
    public boolean pannable() {
        return contentW * scale > viewW + 0.5f || contentH * scale > viewH + 0.5f;
    }
}
