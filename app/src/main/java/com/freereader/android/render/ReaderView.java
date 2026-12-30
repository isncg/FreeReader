package com.freereader.android.render;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;

import com.freereader.android.core.ir.Section;
import com.freereader.android.core.paginate.PageList;
import com.freereader.android.core.pdf.PdfScroll;
import com.freereader.android.core.pdf.PdfStrips;
import com.freereader.android.engine.TextEngine;
import com.freereader.android.engine.Theme;
import com.freereader.android.engine.Typography;

import java.util.Map;

/**
 * 阅读页自绘 View：只负责画已算好的页；分页/解析在后台线程（ReaderActivity）。
 * 触摸：左 ⅓ 上一页、右 ⅓ 下一页、中间呼出菜单；左右滑动同翻页。
 * 固定版式（PDF）模式：画已渲染好的整页位图，支持双指缩放（捏合）与单指拖动平移，单击仍按分区翻页/呼菜单。
 */
public final class ReaderView extends View {

    public interface Listener {
        void onTapPrev();

        void onTapNext();

        void onTapCenter();

        void onSizeReady(int w, int h);

        /** PDF 捏合缩放：factor 相对当前比例，焦点在视口 (fx, fy)。 */
        default void onPdfZoom(float factor, float fx, float fy) {
        }

        /** PDF 单指拖动平移：视口像素位移。 */
        default void onPdfPan(float dx, float dy) {
        }

        /** 横屏连续滚动：单指上下拖动（dy 是手指位移，往下拖为正；内容跟着手指走）。 */
        default void onPdfScrollBy(float dy) {
        }

        /** 横屏连续滚动：松手甩动（vy 是手指速度，像素/秒，往上甩为负）。 */
        default void onPdfFling(float velocityY) {
        }

        /** PDF 单击（视口坐标）：先判链接命中，没命中再按区域翻页/呼出菜单（由 Activity 决定）。 */
        default void onPdfTap(float x, float y) {
        }
    }

    private Listener listener;
    private Typography typo;
    private Theme theme = Theme.of(Theme.DAY);
    private Section section;
    private TextEngine engine;
    private PageList pages;
    private int pageIndex;
    private String footerLeft = "";
    private String footerRight = "";
    private String message = "";
    /** 朗读当前句高亮（section.flatText 偏移）；-1 = 无。 */
    private int highlightStart = -1;
    private int highlightEnd = -1;
    private final GestureDetector gd;
    private final Paint msgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // 固定版式（PDF）模式
    private boolean pdfMode;
    private Bitmap pdfBitmap;
    // 横屏连续滚动模式（scrollLayout != null 时生效）：位图由 Activity 放进 scrollStrips（页号+横带序号 → 横带位图）
    private PdfScroll scrollLayout;
    private Map<Long, Bitmap> scrollStrips;
    private float scrollY;
    private float scrollDownY, scrollLastY;
    private boolean scrollDragged;
    private VelocityTracker velocity;
    private final ScaleGestureDetector scaleDet;
    private final int touchSlop;
    private float pdfDownX, pdfDownY, pdfLastX, pdfLastY;
    private boolean pdfDragged;
    private boolean pdfPinching;

    public ReaderView(Context c) {
        this(c, null);
    }

    public ReaderView(Context c, AttributeSet a) {
        super(c, a);
        setFocusable(true);
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                handleTap(e.getX());
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null) return false;
                if (Math.abs(vx) > Math.abs(vy) && Math.abs(vx) > 600f && listener != null) {
                    if (vx < 0) listener.onTapNext();
                    else listener.onTapPrev();
                    return true;
                }
                return false;
            }
        });
        scaleDet = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                if (pdfMode && pdfBitmap != null && listener != null) {
                    listener.onPdfZoom(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                }
                return true;
            }
        });
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setStyle(Typography t, Theme th) {
        typo = t;
        theme = th;
        invalidate();
    }

    public void setContent(Section sec, TextEngine eng, PageList pl, int page, String msg) {
        pdfMode = false;
        pdfBitmap = null;
        scrollLayout = null;
        scrollStrips = null;
        section = sec;
        engine = eng;
        pages = pl;
        message = msg == null ? "" : msg;
        setPage(page);
    }

    public void setMessage(String msg) {
        pdfMode = false;
        pdfBitmap = null;
        scrollLayout = null;
        scrollStrips = null;
        message = msg == null ? "" : msg;
        section = null;
        engine = null;
        pages = null;
        invalidate();
    }

    /** 固定版式：显示一张已按视口大小渲染好的页位图（位图归调用的 Activity 管理，View 不回收）。 */
    public void setPdfBitmap(Bitmap bmp) {
        pdfMode = true;
        scrollLayout = null;
        scrollStrips = null;
        pdfBitmap = bmp;
        message = "";
        section = null;
        engine = null;
        pages = null;
        invalidate();
    }

    /** 固定版式：页渲染失败时显示提示文字（仍留在 pdf 模式，保留手势）。 */
    public void setPdfMessage(String msg) {
        pdfMode = true;
        scrollLayout = null;
        scrollStrips = null;
        pdfBitmap = null;
        message = msg == null ? "" : msg;
        invalidate();
    }

    public boolean isPdfMode() {
        return pdfMode;
    }

    /**
     * 横屏连续滚动模式：给定滚动布局与「页号+横带序号 → 横带位图」的共享 Map（Activity 负责渲染/回收位图）。
     * layout 传 null 退出滚动模式。
     */
    public void setScrollMode(PdfScroll layout, Map<Long, Bitmap> bitmaps) {
        scrollLayout = layout;
        scrollStrips = bitmaps;
        pdfMode = false;
        pdfBitmap = null;
        section = null;
        engine = null;
        pages = null;
        message = "";
        scrollY = layout == null ? 0f : layout.scroll();
        invalidate();
    }

    public boolean isScrollMode() {
        return scrollLayout != null;
    }

    public void setScrollY(float y) {
        scrollY = y;
        invalidate();
    }

    public void setPage(int p) {
        int max = pages == null ? 0 : Math.max(0, pages.size() - 1);
        pageIndex = Math.max(0, Math.min(p, max));
        invalidate();
    }

    /** 设置朗读高亮区间（section.flatText 偏移），-1 清除。 */
    public void setHighlight(int start, int end) {
        highlightStart = start;
        highlightEnd = end;
        invalidate();
    }

    public int pageIndex() {
        return pageIndex;
    }

    public PageList pages() {
        return pages;
    }

    public void setFooter(String left, String right) {
        footerLeft = left == null ? "" : left;
        footerRight = right == null ? "" : right;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w > 0 && h > 0 && listener != null) listener.onSizeReady(w, h);
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(theme.bg);
        if (typo == null) return;
        if (scrollLayout != null) {
            drawScroll(c);
            return;
        }
        if (pdfMode) {
            if (pdfBitmap != null && !pdfBitmap.isRecycled()) {
                c.drawBitmap(pdfBitmap, 0, 0, null);
            } else {
                drawMessage(c, message.isEmpty() ? "正在渲染…" : message);
            }
            PagePainter.drawFooter(c, getWidth(), getHeight(), typo, theme, footerLeft, footerRight);
            return;
        }
        if (engine == null || pages == null || pages.size() == 0) {
            drawMessage(c, message.isEmpty() ? "正在排版…" : message);
            return;
        }
        int pi = Math.max(0, Math.min(pageIndex, pages.size() - 1));
        RectF content = PagePainter.contentRect(getWidth(), getHeight(), typo);
        PagePainter.drawPage(c, section, engine, pages.pages.get(pi), content, theme,
                highlightStart, highlightEnd);
        PagePainter.drawFooter(c, getWidth(), getHeight(), typo, theme, footerLeft, footerRight);
    }

    /** 横屏连续滚动：把可见页的横带位图从 scrollY 处往下画；还没渲染好的横带画占位框。 */
    private void drawScroll(Canvas c) {
        PdfScroll sl = scrollLayout;
        float stripH = sl.viewHeight();
        int first = sl.firstVisible();
        int last = sl.lastVisible();
        for (int i = first; i <= last; i++) {
            float pageTopContent = sl.pageTop(i);
            float pageTop = pageTopContent - scrollY;
            float w = sl.pageWidth(i);
            float h = sl.pageHeight(i);
            int s0 = PdfStrips.firstVisible(h, pageTopContent, scrollY, stripH, stripH);
            int s1 = PdfStrips.lastVisible(h, pageTopContent, scrollY, stripH, stripH);
            boolean any = false;
            for (int s = s0; s <= s1; s++) {
                Bitmap bmp = scrollStrips == null ? null : scrollStrips.get(PdfStrips.key(i, s));
                if (bmp != null && !bmp.isRecycled()) {
                    float sy = pageTop + s * stripH;
                    float sh = PdfStrips.stripHeight(h, s, stripH);
                    c.drawBitmap(bmp, null, new RectF(0f, sy, w, sy + sh), null);
                    any = true;
                }
            }
            if (!any) {
                float top = pageTop;
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(theme.divider);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1f, 1.5f * typo.density));
                c.drawRect(0.5f, top + 0.5f, w - 0.5f, top + h - 0.5f, p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(theme.secondary);
                p.setTextSize(14f * typo.scaledDensity);
                p.setTextAlign(Paint.Align.CENTER);
                c.drawText(message.isEmpty() ? ("正在渲染第 " + (i + 1) + " 页…") : message,
                        w * 0.5f, top + Math.min(h, sl.viewHeight()) * 0.5f, p);
            }
        }
        PagePainter.drawFooter(c, getWidth(), getHeight(), typo, theme, footerLeft, footerRight);
    }

    private void drawMessage(Canvas c, String msg) {
        msgPaint.setColor(theme.secondary);
        msgPaint.setTextSize(15f * typo.scaledDensity);
        msgPaint.setTextAlign(Paint.Align.CENTER);
        c.drawText(msg, getWidth() / 2f, getHeight() / 2f, msgPaint);
    }

    private void handleTap(float x) {
        if (listener == null) return;
        float w = getWidth();
        if (x < w * 0.33f) listener.onTapPrev();
        else if (x > w * 0.67f) listener.onTapNext();
        else listener.onTapCenter();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (scrollLayout != null) return handleScrollTouch(e);
        if (!pdfMode) {
            gd.onTouchEvent(e);
            return true;
        }
        return handlePdfTouch(e);
    }

    /** 横屏连续滚动触摸：单指上下拖动滚动、松手按速度甩动；没拖动 = 单击（任意位置）呼出/收起菜单。 */
    private boolean handleScrollTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                scrollDownY = scrollLastY = e.getY();
                scrollDragged = false;
                if (velocity == null) velocity = VelocityTracker.obtain();
                else velocity.clear();
                velocity.addMovement(e);
                break;
            case MotionEvent.ACTION_MOVE: {
                if (velocity != null) velocity.addMovement(e);
                float y = e.getY();
                float dy = y - scrollLastY;
                if (Math.abs(y - scrollDownY) > touchSlop) scrollDragged = true;
                if (scrollDragged && listener != null) listener.onPdfScrollBy(dy);
                scrollLastY = y;
                break;
            }
            case MotionEvent.ACTION_UP: {
                if (velocity != null) velocity.addMovement(e);
                if (!scrollDragged) {
                    if (listener != null) listener.onPdfTap(e.getX(), e.getY());
                } else if (velocity != null && listener != null) {
                    velocity.computeCurrentVelocity(1000);
                    float vy = velocity.getYVelocity();
                    if (Math.abs(vy) > 400f) listener.onPdfFling(vy);
                }
                scrollDragged = false;
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                scrollDragged = false;
                break;
            default:
                break;
        }
        return true;
    }

    private boolean handlePdfTouch(MotionEvent e) {
        scaleDet.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pdfDownX = pdfLastX = e.getX();
                pdfDownY = pdfLastY = e.getY();
                pdfDragged = false;
                pdfPinching = false;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                pdfPinching = true;
                pdfDragged = true; // 双指操作不算单击
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                // 换指：把单指基准重设到还按着的那根手指，否则抬起一根后画面瞬移
                int idx = e.getActionIndex();
                int keep = idx == 0 ? 1 : 0;
                if (keep < e.getPointerCount()) {
                    pdfDownX = pdfLastX = e.getX(keep);
                    pdfDownY = pdfLastY = e.getY(keep);
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (e.getPointerCount() == 1 && !scaleDet.isInProgress()) {
                    float x = e.getX(), y = e.getY();
                    float dx = x - pdfLastX, dy = y - pdfLastY;
                    float total = Math.abs(x - pdfDownX) + Math.abs(y - pdfDownY);
                    if (total > touchSlop) pdfDragged = true;
                    if (pdfDragged && listener != null) listener.onPdfPan(dx, dy);
                    pdfLastX = x;
                    pdfLastY = y;
                } else if (e.getPointerCount() >= 2) {
                    pdfPinching = true;
                    pdfDragged = true;
                }
                break;
            }
            case MotionEvent.ACTION_UP: {
                boolean wasPinch = pdfPinching;
                pdfPinching = false;
                if (!pdfDragged && !wasPinch && listener != null) listener.onPdfTap(e.getX(), e.getY());
                pdfDragged = false;
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                pdfPinching = false;
                pdfDragged = false;
                break;
            default:
                break;
        }
        return true;
    }
}
