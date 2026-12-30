package com.freereader.android.core.paginate;

import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.Heading;
import com.freereader.android.core.ir.PageBreak;
import com.freereader.android.core.ir.Pre;
import com.freereader.android.core.ir.Section;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯 Java 分页器：只通过 BlockLayoutFactory 拿行度量，因此可在 JVM 上用假度量断言。
 *
 * 规则（与 AGENTS.md §5 对应）：
 *  - 块间距 = max(上一块 bottom, 本块 top)，页首块丢弃上 margin
 *  - noSplit 块放不下整块换页；高于整页的 Pre 改为逐行分页，图片由引擎等比缩放
 *  - 孤寡行（默认各 2 行）：页尾只有 1 行 → 整块换页；拆完下一页只剩 1 行 → 从前页借 1 行
 *  - keepWithNext（标题）：放不下「本块 + 下一块前 2 行」→ 整组换页
 *  - PageBreak / pageBreakBefore → 强制换页
 *  - maxPages 限制前瞻/懒分页：只算前 maxPages 页，complete=false
 */
public final class Paginator {

    private static final float EPS = 0.5f;

    private Paginator() {
    }

    public static PageList paginate(Section section, float pageWidth, float pageHeight,
                                    BlockLayoutFactory f, int maxPages) {
        return paginate(section, pageWidth, pageHeight, f, maxPages, false);
    }

    /**
     * titleOwnPage=true（用户设置「章节标题单独一页」）：Heading 块另起一页、独占该页，正文从下一页开始；
     * false（默认「与下段同页」）：Heading 的 keepWithNext 生效，标题和下一块前 2 行尽量同页。
     */
    public static PageList paginate(Section section, float pageWidth, float pageHeight,
                                    BlockLayoutFactory f, int maxPages, boolean titleOwnPage) {
        PageList out = new PageList();
        List<Block> blocks = section.blocks;
        List<Page> pages = out.pages;
        Page cur = null;
        float y = 0f;          // 当前页已用高度（内容区坐标）
        float prevBottom = 0f; // 当前页最后一块的 bottom margin（待与下一块 top 折叠）
        boolean complete = true;
        boolean stop = false;

        for (int bi = 0; bi < blocks.size() && !stop; bi++) {
            Block b = blocks.get(bi);
            boolean ownPage = titleOwnPage && b instanceof Heading;
            if (b instanceof PageBreak || b.pageBreakBefore || ownPage) {
                if (cur != null) {
                    if (!cur.pieces.isEmpty()) {
                        finalizePage(cur);
                        pages.add(cur);
                    }
                    cur = null;
                }
                y = 0f;
                prevBottom = 0f;
                if (b instanceof PageBreak) continue; // 分页符本身不占内容；pageBreakBefore 的块继续往下放
            }
            int startLine = 0;
            boolean continued = false;
            while (true) {
                if (cur == null) {
                    if (pages.size() >= maxPages) {
                        complete = false;
                        stop = true;
                        break;
                    }
                    cur = new Page();
                    y = 0f;
                    prevBottom = 0f;
                }
                if (continued) {
                    // 续页：上边距与折叠间距都丢弃
                    y = 0f;
                    prevBottom = 0f;
                }
                BlockLayout lay = f.layout(b, pageWidth);
                int n = lay.lineCount();
                if (n == 0) break;

                float topMargin = continued ? 0f : f.marginTop(b);
                float gap = cur.pieces.isEmpty() ? 0f : Math.max(prevBottom, topMargin);
                float blockTop = y + gap;

                int k = 0;
                for (int j = startLine; j < n; j++) {
                    float used = lay.lineBottom(j) - lay.lineTop(startLine);
                    if (blockTop + used <= pageHeight + EPS) {
                        k++;
                    } else {
                        break;
                    }
                }
                boolean fitsAll = startLine + k == n;

                if (b.noSplit && !fitsAll && !(b instanceof Pre && lay.height() > pageHeight + EPS)) {
                    if (!cur.pieces.isEmpty()) {
                        finalizePage(cur);
                        pages.add(cur);
                        cur = null;
                        y = 0f;
                        prevBottom = 0f;
                        continue;
                    }
                    k = n - startLine;
                    fitsAll = true;
                }

                if (k == 0) {
                    if (!cur.pieces.isEmpty()) {
                        finalizePage(cur);
                        pages.add(cur);
                        cur = null;
                        y = 0f;
                        prevBottom = 0f;
                        continue;
                    }
                    k = 1; // 空页一行都放不下（异常窄的页/超高的行）：强制放 1 行防死循环
                } else if (!fitsAll) {
                    // 孤行：段首块只放 1 行 → 整块挪到下一页（页非空时）
                    if (startLine == 0 && k == 1 && n > 1 && !cur.pieces.isEmpty()) {
                        finalizePage(cur);
                        pages.add(cur);
                        cur = null;
                        y = 0f;
                        prevBottom = 0f;
                        continue;
                    }
                    // 寡行：拆完下一页只剩 1 行 → 本页少放 1 行
                    if (n - (startLine + k) == 1) {
                        if (k > 1) {
                            k--;
                        } else if (!cur.pieces.isEmpty()) {
                            finalizePage(cur);
                            pages.add(cur);
                            cur = null;
                            y = 0f;
                            prevBottom = 0f;
                            continue;
                        }
                    }
                    if (startLine == 0 && k == 1 && n > 1 && !cur.pieces.isEmpty()) {
                        finalizePage(cur);
                        pages.add(cur);
                        cur = null;
                        y = 0f;
                        prevBottom = 0f;
                        continue;
                    }
                    k = Math.max(1, k);
                }
                fitsAll = startLine + k == n;

                // keepWithNext：本块放得下，但「下一块前 2 行」放不下 → 整组换页
                if (!ownPage && fitsAll && b.keepWithNext && bi + 1 < blocks.size()) {
                    Block nb = blocks.get(bi + 1);
                    if (!(nb instanceof PageBreak) && !nb.pageBreakBefore) {
                        BlockLayout nlay = f.layout(nb, pageWidth);
                        int nn = nlay.lineCount();
                        if (nn > 0) {
                            int need = Math.min(nn, 2);
                            float yAfterB = blockTop + (lay.lineBottom(n - 1) - lay.lineTop(startLine));
                            float gap2 = Math.max(f.marginBottom(b), f.marginTop(nb));
                            float needH = nlay.lineBottom(need - 1) - nlay.lineTop(0);
                            if (yAfterB + gap2 + needH > pageHeight + EPS && !cur.pieces.isEmpty()) {
                                finalizePage(cur);
                                pages.add(cur);
                                cur = null;
                                y = 0f;
                                prevBottom = 0f;
                                continue;
                            }
                        }
                    }
                }

                int endLine = startLine + k - 1;
                int absStart = b.flatStart + lay.lineStart(startLine);
                int absEnd = b.flatStart + lay.lineEnd(endLine);
                // 图片等无文本块也有 Section.finish() 写入的分隔换行，纳入区间才能按页首锚点找回该页。
                if (b.flatLength == 0 && absEnd == absStart && absEnd < section.textLength()) absEnd++;
                cur.pieces.add(new Page.Piece(bi, startLine, endLine, blockTop, absStart, absEnd));
                y = blockTop + (lay.lineBottom(endLine) - lay.lineTop(startLine));

                if (fitsAll) {
                    prevBottom = f.marginBottom(b);
                    if (ownPage) {
                        // 标题独占一页：收页，下一块另起一页
                        finalizePage(cur);
                        pages.add(cur);
                        cur = null;
                        y = 0f;
                        prevBottom = 0f;
                    }
                    break;
                }
                // 块被拆开：收页，剩余行在下一页继续
                finalizePage(cur);
                pages.add(cur);
                cur = null;
                y = 0f;
                prevBottom = 0f;
                startLine = endLine + 1;
                continued = true;
            }
        }

        if (!stop && cur != null && !cur.pieces.isEmpty()) {
            finalizePage(cur);
            pages.add(cur);
        }
        out.complete = complete && !stop;
        return out;
    }

    private static void finalizePage(Page p) {
        if (p.pieces.isEmpty()) return;
        p.startOffset = p.pieces.get(0).startOffset;
        p.endOffset = p.pieces.get(p.pieces.size() - 1).endOffset;
    }
}
