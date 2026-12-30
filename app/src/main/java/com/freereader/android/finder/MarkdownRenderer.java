package com.freereader.android.finder;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.UnderlineSpan;
import android.text.style.URLSpan;

import com.freereader.android.core.text.MarkdownText;

import java.util.List;

/** 把 core 解析出的 Markdown 块画成 Spannable（Android 层）。 */
public final class MarkdownRenderer {

    private static final int C_LINK = 0xFF1A73E8;
    private static final int C_CODE_BG = 0xFFEFF1F4;
    private static final int C_QUOTE = 0xFF666666;
    private static final int C_HR = 0xFF9A9A9A;

    private MarkdownRenderer() {
    }

    public static CharSequence render(String md) {
        if (md == null || md.isEmpty()) return "";
        List<MarkdownText.Block> blocks = MarkdownText.parse(md);
        if (blocks.isEmpty()) return "";
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (int bi = 0; bi < blocks.size(); bi++) {
            MarkdownText.Block b = blocks.get(bi);
            if (bi > 0) sb.append('\n');
            if (b.kind == MarkdownText.HR) {
                int start = sb.length();
                sb.append("────────");
                sb.setSpan(new ForegroundColorSpan(C_HR), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                continue;
            }
            if (b.kind == MarkdownText.CODE) {
                int start = sb.length();
                sb.append(b.text());
                sb.setSpan(new TypefaceSpan("monospace"), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(C_CODE_BG), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new RelativeSizeSpan(0.92f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                continue;
            }
            if (b.kind == MarkdownText.ITEM) {
                for (int k = 0; k < Math.max(0, b.level); k++) sb.append("    ");
                sb.append(b.marker);
            } else if (b.kind == MarkdownText.QUOTE) {
                sb.append("▍ ");
            }
            float size = 1f;
            boolean forceBold = false;
            if (b.kind == MarkdownText.H) {
                forceBold = true;
                size = b.level <= 1 ? 1.35f : b.level == 2 ? 1.22f : b.level == 3 ? 1.12f : 1.05f;
            }
            int quoteStart = sb.length();
            for (MarkdownText.Span sp : b.spans) {
                int start = sb.length();
                sb.append(sp.text);
                int end = sb.length();
                if (end <= start) continue;
                boolean bold = sp.bold || forceBold;
                if (bold && sp.italic) {
                    sb.setSpan(new StyleSpan(Typeface.BOLD_ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                } else if (bold) {
                    sb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                } else if (sp.italic) {
                    sb.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                if (sp.strike) sb.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (sp.code) {
                    sb.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new BackgroundColorSpan(C_CODE_BG), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                if (!sp.link.isEmpty()) {
                    String l = sp.link;
                    if (l.startsWith("http://") || l.startsWith("https://") || l.startsWith("mailto:")) {
                        sb.setSpan(new URLSpan(l), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        sb.setSpan(new UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    sb.setSpan(new ForegroundColorSpan(C_LINK), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                if (size != 1f) sb.setSpan(new RelativeSizeSpan(size), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (b.kind == MarkdownText.QUOTE && sb.length() > quoteStart) {
                sb.setSpan(new ForegroundColorSpan(C_QUOTE), quoteStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return sb;
    }
}
