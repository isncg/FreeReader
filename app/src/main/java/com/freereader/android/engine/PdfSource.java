package com.freereader.android.engine;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import com.freereader.android.core.pdf.PdfMargins;
import com.freereader.android.core.pdf.PdfView;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;

/**
 * 系统 PdfRenderer 封装（只渲染，无文字层/目录/搜索）：
 * 同一时刻只打开一个 Page（用完即关），每次直接按当前视口变换渲染成「屏幕大小」的位图，
 * 放大时按新比例重新渲染可见区域（位图恒定一屏，不随缩放膨胀）。
 * 所有方法都由同一个后台线程（ReaderActivity 的 worker）调用，内部加锁防与 close 竞争。
 */
public final class PdfSource implements Closeable {

    public static final class PdfException extends Exception {
        public final String code; // ENCRYPTED / CORRUPT / EMPTY

        public PdfException(String code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    private static final int CROP_THUMB_W = 220;
    private static final int CROP_CACHE = 16;

    private final File file;
    private ParcelFileDescriptor pfd;
    private PdfRenderer renderer;
    private int pageCount;
    private boolean closed;
    private final HashMap<Integer, int[]> sizes = new HashMap<>();   // page → {w,h} pt
    private final HashMap<Integer, float[]> crops = new HashMap<>(); // page → {l,t,r,b} 归一化

    private PdfSource(File f) {
        file = f;
    }

    /** 打开 PDF（加密 / 损坏 / 空文件抛带原因的错误）。Android 15 之前 PdfRenderer 打不开加密 PDF。 */
    public static PdfSource open(File f) throws PdfException {
        PdfSource s = new PdfSource(f);
        try {
            s.pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            s.renderer = new PdfRenderer(s.pfd);
            s.pageCount = s.renderer.getPageCount();
        } catch (SecurityException e) {
            s.close();
            throw new PdfException("ENCRYPTED", "加密 PDF 暂不支持（Android 15 之前系统无法打开加密 PDF）");
        } catch (IOException e) {
            s.close();
            String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase(java.util.Locale.ROOT);
            if (m.contains("password") || m.contains("encrypt")) {
                throw new PdfException("ENCRYPTED", "加密 PDF 暂不支持（Android 15 之前系统无法打开加密 PDF）");
            }
            throw new PdfException("CORRUPT", "PDF 无法打开（文件损坏或格式不支持）");
        } catch (Throwable t) {
            s.close();
            throw new PdfException("CORRUPT", "PDF 无法打开：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
        }
        if (s.pageCount <= 0) {
            s.close();
            throw new PdfException("EMPTY", "PDF 没有可显示的页面");
        }
        return s;
    }

    public File file() {
        return file;
    }

    public synchronized int pageCount() {
        return pageCount;
    }

    /** 页面尺寸（pt）：{宽, 高}。 */
    public synchronized int[] pageSize(int index) throws IOException {
        if (closed) throw new IOException("PDF 已关闭");
        int[] sz = sizes.get(index);
        if (sz != null) return sz;
        try (PdfRenderer.Page p = renderer.openPage(index)) {
            sz = new int[]{Math.max(1, p.getWidth()), Math.max(1, p.getHeight())};
        } catch (RuntimeException e) {
            throw new IOException("PDF 第 " + (index + 1) + " 页打不开：" + e.getMessage());
        }
        sizes.put(index, sz);
        return sz;
    }

    /** 所有页的尺寸（pt）：{{w,h},…}（进入横屏连续滚动时一次取齐，只读宽高不渲染）。 */
    public synchronized int[][] allPageSizes() throws IOException {
        if (closed) throw new IOException("PDF 已关闭");
        int n = pageCount;
        int[][] out = new int[n][];
        for (int i = 0; i < n; i++) out[i] = pageSize(i);
        return out;
    }

    /** 裁白边用：小缩略图扫描出的内容框，归一化 {l, t, r, b}；空白页/失败返回整页。 */
    public synchronized float[] cropBox(int index) throws IOException {
        if (closed) throw new IOException("PDF 已关闭");
        float[] c = crops.get(index);
        if (c != null) return c;
        int[] sz = pageSize(index);
        int tw = Math.min(CROP_THUMB_W, Math.max(32, sz[0] * 2));
        int th = Math.max(1, Math.round(tw * (float) sz[1] / sz[0]));
        Bitmap bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        try {
            Canvas cv = new Canvas(bmp);
            cv.drawColor(0xFFFFFFFF);
            try (PdfRenderer.Page p = renderer.openPage(index)) {
                Matrix m = new Matrix();
                m.setScale(tw / (float) p.getWidth(), th / (float) p.getHeight());
                p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            }
            int[] px = new int[tw * th];
            bmp.getPixels(px, 0, tw, 0, 0, tw, th);
            c = PdfMargins.contentBox(px, tw, th, PdfMargins.DEFAULT_THRESHOLD);
        } catch (RuntimeException e) {
            c = new float[]{0f, 0f, 1f, 1f};
        } finally {
            bmp.recycle();
        }
        if (crops.size() >= CROP_CACHE) crops.clear();
        crops.put(index, c);
        return c;
    }

    /** 按视口变换 view 把一页渲染成 viewW×viewH 的白底位图（调用方负责回收）。 */
    public synchronized Bitmap render(int index, int viewW, int viewH, PdfView view) throws IOException {
        if (closed) throw new IOException("PDF 已关闭");
        int w = Math.max(1, viewW), h = Math.max(1, viewH);
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            Canvas cv = new Canvas(bmp);
            cv.drawColor(0xFFFFFFFF);
            float[] mtx = view.matrix();
            Matrix m = new Matrix();
            m.setScale(mtx[0], mtx[0]);
            m.postTranslate(mtx[1], mtx[2]);
            try (PdfRenderer.Page p = renderer.openPage(index)) {
                p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            }
            return bmp;
        } catch (RuntimeException e) {
            bmp.recycle();
            throw new IOException("PDF 第 " + (index + 1) + " 页渲染失败：" + e.getMessage());
        }
    }

    /** 渲染页面的一条横带（横屏连续滚动用）：位图 w×h，页面按 scale 缩放后往上移 offsetY 像素（渲染页面 y∈[offsetY, offsetY+h)）。 */
    public synchronized Bitmap renderStrip(int index, int w, int h, float scale, float offsetY) throws IOException {
        if (closed) throw new IOException("PDF 已关闭");
        int bw = Math.max(1, w), bh = Math.max(1, h);
        Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        try {
            Canvas cv = new Canvas(bmp);
            cv.drawColor(0xFFFFFFFF);
            Matrix m = new Matrix();
            m.setScale(scale, scale);
            m.postTranslate(0f, -offsetY);
            try (PdfRenderer.Page p = renderer.openPage(index)) {
                p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            }
            return bmp;
        } catch (RuntimeException e) {
            bmp.recycle();
            throw new IOException("PDF 第 " + (index + 1) + " 页渲染失败：" + e.getMessage());
        }
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        try {
            if (renderer != null) renderer.close();
        } catch (Throwable ignored) {
        }
        try {
            if (pfd != null) pfd.close();
        } catch (Throwable ignored) {
        }
        renderer = null;
        pfd = null;
    }
}
