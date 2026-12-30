package com.freereader.android.core.pdf;

/**
 * PDF 裁白边（纯 Java）：从按比例缩小的页面位图（ARGB 像素数组）里找「有墨迹的内容框」。
 * 返回归一化坐标 {l, t, r, b} ∈ [0,1]，四周留一点边距；空白页/检测异常时回退整页 {0,0,1,1}。
 */
public final class PdfMargins {

    /** 亮度低于此值算墨迹（0..255）。 */
    public static final int DEFAULT_THRESHOLD = 225;
    /** 内容框四周留白（占页面比例）。 */
    public static final float PAD = 0.012f;
    /** 内容框任一边小于页面的这个比例 → 认为检测异常（例如只剩一个角标/杂点），回退整页。 */
    public static final float MIN_SIDE = 0.10f;
    /** 墨迹像素占比低于此值 → 当空白页，回退整页。 */
    public static final float MIN_INK = 0.0004f;

    private PdfMargins() {
    }

    public static float[] contentBox(int[] argb, int w, int h, int threshold) {
        float[] full = {0f, 0f, 1f, 1f};
        if (argb == null || w <= 0 || h <= 0 || argb.length < w * h) return full;
        int minRow = -1, maxRow = -1, minCol = -1, maxCol = -1;
        int ink = 0;
        // 每行/每列至少这么多个暗像素才算「有内容」，忽略孤立杂点
        int minCount = Math.max(2, w / 200);
        boolean[] rowHit = new boolean[h];
        int[] colHits = new int[w];
        for (int y = 0; y < h; y++) {
            int count = 0;
            int base = y * w;
            for (int x = 0; x < w; x++) {
                int p = argb[base + x];
                int a = (p >>> 24) & 0xFF;
                if (a == 0) continue; // 透明按白处理
                int r = (p >> 16) & 0xFF;
                int g = (p >> 8) & 0xFF;
                int b = p & 0xFF;
                int lum = (r * 299 + g * 587 + b * 114) / 1000;
                if (lum < threshold) {
                    count++;
                    ink++;
                    colHits[x]++;
                }
            }
            if (count >= minCount) rowHit[y] = true;
        }
        if (ink < Math.max(4, (int) (w * h * MIN_INK))) return full;
        for (int y = 0; y < h; y++) {
            if (rowHit[y]) {
                if (minRow < 0) minRow = y;
                maxRow = y;
            }
        }
        int minColCount = Math.max(2, h / 200);
        for (int x = 0; x < w; x++) {
            if (colHits[x] >= minColCount) {
                if (minCol < 0) minCol = x;
                maxCol = x;
            }
        }
        if (minRow < 0 || minCol < 0 || maxRow < minRow || maxCol < minCol) return full;
        float l = minCol / (float) w;
        float t = minRow / (float) h;
        float r = (maxCol + 1) / (float) w;
        float b = (maxRow + 1) / (float) h;
        l = Math.max(0f, l - PAD);
        t = Math.max(0f, t - PAD);
        r = Math.min(1f, r + PAD);
        b = Math.min(1f, b + PAD);
        if (r - l < MIN_SIDE || b - t < MIN_SIDE) return full;
        return new float[]{l, t, r, b};
    }
}
