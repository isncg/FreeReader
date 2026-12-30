package com.freereader.android.render;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;

import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.Hr;
import com.freereader.android.core.ir.ImageBlock;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.ir.Style;
import com.freereader.android.core.paginate.Page;
import com.freereader.android.engine.TextEngine;
import com.freereader.android.engine.Theme;
import com.freereader.android.engine.Typography;

/**
 * 页绘制：ReaderView 与 SampleDump 共用，保证「真机样张 = 阅读页真实绘制」。
 */
public final class PagePainter {

    private PagePainter() {
    }

    public static float footerHeight(Typography typo) {
        return 24f * typo.density;
    }

    public static float contentHeight(int viewH, Typography typo) {
        return viewH - 2f * typo.marginVpx - footerHeight(typo);
    }

    public static float contentWidth(int viewW, Typography typo) {
        return viewW - 2f * typo.marginHpx;
    }

    public static RectF contentRect(int viewW, int viewH, Typography typo) {
        float footerH = footerHeight(typo);
        return new RectF(typo.marginHpx, typo.marginVpx,
                viewW - typo.marginHpx, viewH - typo.marginVpx - footerH);
    }

    public static void drawPage(Canvas canvas, Section section, TextEngine engine, Page page,
                                RectF content, Theme theme) {
        drawPage(canvas, section, engine, page, content, theme, -1, -1);
    }

    /**
     * 带朗读高亮：highlightStart/End 是 section.flatText 的字符区间（与 Page.Piece 偏移同一套），
     * 高亮以覆盖层画在文字下面，不重建 StaticLayout、不注入 span。
     */
    public static void drawPage(Canvas canvas, Section section, TextEngine engine, Page page,
                                RectF content, Theme theme, int highlightStart, int highlightEnd) {
        canvas.save();
        canvas.clipRect(content);
        boolean hl = highlightStart >= 0 && highlightEnd > highlightStart;
        for (int i = 0; i < page.pieces.size(); i++) {
            Page.Piece pc = page.pieces.get(i);
            Block b = section.blocks.get(pc.blockIndex);
            if (b instanceof Hr) {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(theme.divider);
                p.setStrokeWidth(Math.max(1f, 1.5f * engine.typo.density));
                float y = content.top + pc.y + (engine.layout(b, content.width()).lineBottom(0)) * 0.5f;
                canvas.drawLine(content.left, y, content.right, y, p);
                continue;
            }
            if (b instanceof ImageBlock) {
                ImageBlock ib = (ImageBlock) b;
                float[] sz = engine.imageSize(ib, content.width(), content.height() - pc.y);
                float boxW = sz[0];
                float h = sz[1];
                if (boxW <= 0 || h <= 0) continue;
                float top = content.top + pc.y;
                int al = b.style != null ? b.style.align : Style.ALIGN_UNSET;
                Bitmap bmp = engine.bitmap(ib.ref, (int) Math.ceil(boxW));
                if (bmp != null) {
                    float bw = bmp.getWidth();
                    float bh = bmp.getHeight();
                    float scale = Math.min(boxW / bw, h / bh);
                    float dw = bw * scale;
                    float dh = bh * scale;
                    float dx = imageLeft(content, dw, al);
                    Paint ip = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                    canvas.drawBitmap(bmp, null, new RectF(dx, top, dx + dw, top + dh), ip);
                    continue;
                }
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(theme.divider);
                p.setStyle(Paint.Style.STROKE);
                float left = imageLeft(content, boxW, al);
                canvas.drawRect(left, top, left + boxW, top + h, p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(theme.secondary);
                p.setTextSize(12f * engine.typo.scaledDensity);
                p.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("［图片" + (ib.alt.isEmpty() ? "" : "：" + ib.alt) + "］",
                        left + boxW * 0.5f, top + h * 0.5f, p);
                continue;
            }
            StaticLayout lay = engine.staticLayout(b);
            if (lay == null) continue;
            canvas.save();
            canvas.translate(content.left, content.top + pc.y - lay.getLineTop(pc.lineFrom));
            // lay.draw 画的是整块所有行：块被拆页时（piece 只含 lineFrom..lineTo）后面的行会继续往下画，
            // 渗进页底剩余空白（甚至穿过版心底边被裁成半行）；必须只保留本 piece 的行区间。
            if (pc.lineFrom > 0 || pc.lineTo < lay.getLineCount() - 1) {
                canvas.clipRect(0f, lay.getLineTop(pc.lineFrom),
                        content.width(), lay.getLineBottom(pc.lineTo));
            }
            if (hl) drawHighlight(canvas, lay, b, pc, highlightStart, highlightEnd, engine, theme);
            lay.draw(canvas);
            canvas.restore();
        }
        canvas.restore();
    }

    private static float imageLeft(RectF content, float width, int align) {
        if (align == Style.ALIGN_LEFT) return content.left;
        if (align == Style.ALIGN_RIGHT) return content.right - width;
        return content.left + (content.width() - width) * 0.5f;
    }

    private static void drawHighlight(Canvas canvas, StaticLayout lay, Block b, Page.Piece pc,
                                      int hlStart, int hlEnd, TextEngine engine, Theme theme) {
        int absS = Math.max(hlStart, pc.startOffset);
        int absE = Math.min(hlEnd, pc.endOffset);
        if (absE <= absS) return;
        CharSequence text = lay.getText();
        int len = text == null ? 0 : text.length();
        if (len <= 0) return;
        int ls = Math.max(0, Math.min(len, absS - b.flatStart));
        int le = Math.max(0, Math.min(len, absE - b.flatStart));
        if (le <= ls) return;
        int lineS = Math.max(pc.lineFrom, Math.min(lay.getLineForOffset(ls), pc.lineTo));
        int lineE = Math.max(pc.lineFrom, Math.min(lay.getLineForOffset(le - 1), pc.lineTo));
        if (lineE < lineS) lineE = lineS;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(theme.ttsHighlight);
        p.setStyle(Paint.Style.FILL);
        float r = 2.5f * engine.typo.density;
        for (int li = lineS; li <= lineE; li++) {
            float left = li == lineS ? xStart(lay, ls, li) : lay.getLineLeft(li);
            float right = li == lineE ? xEnd(lay, le, li) : lay.getLineRight(li);
            float lineL = lay.getLineLeft(li);
            float lineR = lay.getLineRight(li);
            left = Math.max(lineL, Math.min(lineR, left));
            right = Math.max(lineL, Math.min(lineR, right));
            if (right < left) {
                float t = left;
                left = right;
                right = t;
            }
            if (right - left < 1f) right = left + Math.max(1f, engine.typo.basePx * 0.08f);
            canvas.drawRoundRect(left, lay.getLineTop(li), right, lay.getLineBottom(li), r, r, p);
        }
    }

    private static float xStart(Layout lay, int offset, int line) {
        if (offset <= lay.getLineStart(line)) return lay.getLineLeft(line);
        return lay.getPrimaryHorizontal(offset);
    }

    private static float xEnd(Layout lay, int offset, int line) {
        if (offset >= lay.getLineEnd(line)) return lay.getLineRight(line);
        return lay.getPrimaryHorizontal(offset);
    }

    public static void drawFooter(Canvas canvas, int viewW, int viewH, Typography typo, Theme theme,
                                  String left, String right) {
        float textSize = 11f * typo.scaledDensity;
        float footerTop = viewH - typo.marginVpx - footerHeight(typo);
        float baseline = footerTop + footerHeight(typo) * 0.55f + textSize * 0.35f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(theme.secondary);
        p.setTextSize(textSize);
        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        p.setTextAlign(Paint.Align.LEFT);
        if (left != null && !left.isEmpty()) {
            canvas.drawText(left, typo.marginHpx, baseline, p);
        }
        p.setTextAlign(Paint.Align.RIGHT);
        if (right != null && !right.isEmpty()) {
            canvas.drawText(right, viewW - typo.marginHpx, baseline, p);
        }
    }
}
