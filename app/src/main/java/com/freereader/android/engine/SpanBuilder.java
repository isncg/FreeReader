package com.freereader.android.engine;

import android.graphics.Typeface;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.MetricAffectingSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.SubscriptSpan;
import android.text.style.SuperscriptSpan;
import android.text.style.UnderlineSpan;

import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.BreakLine;
import com.freereader.android.core.ir.Heading;
import com.freereader.android.core.ir.Inline;
import com.freereader.android.core.ir.ListBlock;
import com.freereader.android.core.ir.ListItem;
import com.freereader.android.core.ir.Paragraph;
import com.freereader.android.core.ir.Pre;
import com.freereader.android.core.ir.Quote;
import com.freereader.android.core.ir.Ruby;
import com.freereader.android.core.ir.Style;
import com.freereader.android.core.ir.TextRun;

import java.util.List;

/**
 * Block → Spanned（含行内 span 与段落 span），并把对齐/缩进解析成 StaticLayout 所需的形式。
 * 用户设置与书内样式的覆盖关系（AGENTS.md §4 覆盖表）在这里落地：
 *  - 行内字号 = 基准 × 块 sizeEm × 行内相对 sizeEm
 *  - 对齐：CSS 指定则用 CSS，否则用户默认
 *  - 首行缩进：CSS 指定则用 CSS，否则用户设置；softSplit 续块不缩进
 *  - 列表（ListBlock）与引用（Quote）：按与 plainText() 严格一致的文本拼接子块并套用行内 span
 */
public final class SpanBuilder {

    public static final class Result {
        public CharSequence text;
        public Layout.Alignment alignment = Layout.Alignment.ALIGN_NORMAL;
        public boolean justify;
        public float fontPx;
        public boolean pre;
    }

    private SpanBuilder() {
    }

    public static Result build(Block block, Typography typo, Theme theme) {
        Result r = new Result();
        SpannableStringBuilder sb = new SpannableStringBuilder();
        float blockEm = block.style != null && block.style.sizeEm > 0f ? block.style.sizeEm : 1f;
        r.fontPx = typo.basePx * blockEm;

        if (block instanceof Pre) {
            r.pre = true;
            sb.append(((Pre) block).text);
        } else if (block instanceof Paragraph || block instanceof Heading) {
            List<Inline> inlines = block instanceof Paragraph
                    ? ((Paragraph) block).inlines : ((Heading) block).inlines;
            appendInlines(sb, inlines, 1f, r.fontPx, typo, theme);
        } else if (block instanceof ListBlock || block instanceof Quote) {
            appendContainer(sb, block, blockEm, r.fontPx, typo, theme, 0);
        } else {
            sb.append(block.plainText());
        }

        if (sb.length() > 0) {
            int resolvedAlign = block.style.align != Style.ALIGN_UNSET ? block.style.align : typo.align;
            if (resolvedAlign == Style.ALIGN_CENTER) {
                r.alignment = Layout.Alignment.ALIGN_CENTER;
            } else if (resolvedAlign == Style.ALIGN_RIGHT) {
                r.alignment = Layout.Alignment.ALIGN_OPPOSITE;
            } else {
                r.alignment = Layout.Alignment.ALIGN_NORMAL;
                r.justify = resolvedAlign == Style.ALIGN_JUSTIFY;
            }
            if (block.style.bgColor != 0) {
                sb.setSpan(new BackgroundColorSpan(theme.mapCssColor(block.style.bgColor)),
                        0, sb.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
            }
            float indentEm = 0f;
            boolean blockIndentable = !(block instanceof Heading) && !(block instanceof Pre)
                    && !(block instanceof ListBlock) && !(block instanceof Quote);
            if (!block.softSplit && blockIndentable) {
                indentEm = !Float.isNaN(block.style.indentEm) ? block.style.indentEm : typo.indentEm;
            }
            int firstIndent = Math.round(indentEm * r.fontPx);
            float leftEm = !Float.isNaN(block.style.marginLeftEm) ? Math.max(0f, block.style.marginLeftEm) : 0f;
            if ((block instanceof ListBlock || block instanceof Quote) && leftEm <= 0f) {
                leftEm = 1f; // 列表/引用默认左侧留 1 字
            }
            int leftPx = Math.round(leftEm * typo.basePx);
            if (firstIndent > 0 || leftPx > 0) {
                sb.setSpan(new LeadingMarginSpan.Standard(firstIndent + leftPx, leftPx),
                        0, sb.length(), Spanned.SPAN_PARAGRAPH);
            }
        }
        r.text = sb;
        return r;
    }

    /** 列表/引用：按与 plainText() 完全相同的规则拼接子块文本并套用行内 span。 */
    private static void appendContainer(SpannableStringBuilder sb, Block block, float rootEm, float rootPx,
                                        Typography typo, Theme theme, int depth) {
        if (depth > 12) {
            sb.append(block.plainText());
            return;
        }
        if (block instanceof ListBlock) {
            ListBlock lb = (ListBlock) block;
            for (int ii = 0; ii < lb.items.size(); ii++) {
                ListItem it = lb.items.get(ii);
                if (ii > 0) sb.append('\n');
                if (it.marker != null && !it.marker.isEmpty()) {
                    sb.append(it.marker).append(' ');
                }
                for (int bi = 0; bi < it.blocks.size(); bi++) {
                    if (bi > 0) sb.append('\n');
                    appendChildBlock(sb, it.blocks.get(bi), rootEm, rootPx, typo, theme, depth + 1);
                }
            }
        } else if (block instanceof Quote) {
            Quote q = (Quote) block;
            for (int bi = 0; bi < q.blocks.size(); bi++) {
                if (bi > 0) sb.append('\n');
                appendChildBlock(sb, q.blocks.get(bi), rootEm, rootPx, typo, theme, depth + 1);
            }
        }
    }

    private static void appendChildBlock(SpannableStringBuilder sb, Block cb, float rootEm, float rootPx,
                                         Typography typo, Theme theme, int depth) {
        if (cb instanceof Paragraph || cb instanceof Heading) {
            float cbEm = cb.style != null && cb.style.sizeEm > 0f ? cb.style.sizeEm : 1f;
            float factor = cbEm / Math.max(0.01f, rootEm);
            List<Inline> inlines = cb instanceof Paragraph
                    ? ((Paragraph) cb).inlines : ((Heading) cb).inlines;
            appendInlines(sb, inlines, factor, rootPx, typo, theme);
        } else if (cb instanceof Pre) {
            sb.append(((Pre) cb).text);
        } else if (cb instanceof ListBlock || cb instanceof Quote) {
            appendContainer(sb, cb, rootEm, rootPx, typo, theme, depth);
        } else {
            sb.append(cb.plainText());
        }
    }

    private static void appendInlines(SpannableStringBuilder sb, List<Inline> inlines, float factor,
                                      float outerPx, Typography typo, Theme theme) {
        for (Inline in : inlines) {
            if (in instanceof TextRun) {
                int start = sb.length();
                sb.append(((TextRun) in).text);
                int end = sb.length();
                if (in.style != null && end > start) {
                    applyRunSpans(sb, start, end, in.style, factor, outerPx, typo, theme);
                }
            } else if (in instanceof Ruby) {
                Ruby rb = (Ruby) in;
                int start = sb.length();
                sb.append(rb.base);
                int end = sb.length();
                if (in.style != null && end > start) {
                    applyRunSpans(sb, start, end, in.style, factor, outerPx, typo, theme);
                }
                // TODO(M1): 注文用自定义 span 画在基字上方
            } else if (in instanceof BreakLine) {
                sb.append('\n');
            } else {
                sb.append(in.plainText());
            }
        }
    }

    private static void applyRunSpans(SpannableStringBuilder sb, int start, int end, Style st,
                                      float factor, float outerPx, Typography typo, Theme theme) {
        float em = factor * (st.sizeEm > 0f ? st.sizeEm : 1f);
        if (Math.abs(em - 1f) > 1e-4f) {
            int px = Math.max(1, Math.round(outerPx * em));
            sb.setSpan(new AbsoluteSizeSpan(px), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        int styleBits = 0;
        if (st.weight >= 600) styleBits |= Typeface.BOLD;
        if (st.italic) styleBits |= Typeface.ITALIC;
        if (styleBits != 0) {
            sb.setSpan(new StyleSpan(styleBits), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (st.underline) {
            sb.setSpan(new UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (st.strike) {
            sb.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (st.color != 0) {
            sb.setSpan(new ForegroundColorSpan(theme.mapCssColor(st.color)), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (st.bgColor != 0) {
            sb.setSpan(new BackgroundColorSpan(theme.mapCssColor(st.bgColor)), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (st.letterSpacingEm != 0f) {
            sb.setSpan(new LetterSpacingSpan(st.letterSpacingEm), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (st.valign == Style.VALIGN_SUPER) {
            sb.setSpan(new SuperscriptSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        } else if (st.valign == Style.VALIGN_SUB) {
            sb.setSpan(new SubscriptSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    /** letter-spacing（em）。 */
    public static final class LetterSpacingSpan extends MetricAffectingSpan {
        private final float em;

        public LetterSpacingSpan(float em) {
            this.em = em;
        }

        @Override
        public void updateMeasureState(TextPaint p) {
            p.setLetterSpacing(em);
        }

        @Override
        public void updateDrawState(TextPaint tp) {
            tp.setLetterSpacing(em);
        }
    }
}
