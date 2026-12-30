package com.freereader.android.engine;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Paint;
import android.graphics.text.LineBreakConfig;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.Heading;
import com.freereader.android.core.ir.Hr;
import com.freereader.android.core.ir.ImageBlock;
import com.freereader.android.core.ir.ListBlock;
import com.freereader.android.core.ir.Paragraph;
import com.freereader.android.core.ir.Pre;
import com.freereader.android.core.ir.Quote;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.paginate.BlockLayout;
import com.freereader.android.core.paginate.BlockLayoutFactory;
import com.freereader.android.core.paginate.PageList;
import com.freereader.android.core.paginate.Paginator;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Android 侧排版引擎：把 Block 变成 StaticLayout（系统文本栈：HarfBuzz + ICU 断行 + 字体回退），
 * 并实现 core 的 BlockLayoutFactory 供纯 Java 分页器调用。一个实例 = 一节 + 一套排版参数。
 */
public final class TextEngine implements BlockLayoutFactory {

    private final Context ctx;
    public final Section section;
    public final Typography typo;
    public final Theme theme;
    public final float contentWidth;

    private final TextPaint basePaint;
    private final Map<String, byte[]> resources;
    private float contentHeight = Float.POSITIVE_INFINITY;
    private final IdentityHashMap<Block, StaticLayout> layouts = new IdentityHashMap<>();
    private final IdentityHashMap<Block, BlockLayout> adapters = new IdentityHashMap<>();

    public TextEngine(Context ctx, Section section, Typography typo, Theme theme, float contentWidth) {
        this(ctx, section, typo, theme, contentWidth, null);
    }

    public TextEngine(Context ctx, Section section, Typography typo, Theme theme, float contentWidth,
                      Map<String, byte[]> resources) {
        this.ctx = ctx.getApplicationContext();
        this.section = section;
        this.typo = typo;
        this.theme = theme;
        this.contentWidth = contentWidth;
        this.resources = resources;
        this.basePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        this.basePaint.setTextSize(typo.basePx);
        this.basePaint.setColor(theme.text);
        this.basePaint.setTypeface(Fonts.userFont(this.ctx, typo));
    }

    /** 图片资源解码（带 LRU 缓存）；没有资源/解码失败返回 null。 */
    public Bitmap bitmap(String ref, int targetWidthPx) {
        return ImageStore.get(ctx, resources, ref, targetWidthPx);
    }

    /** 图片占位与绘制共用同一比例，宽高都不超过版心。 */
    public float[] imageSize(ImageBlock ib, float width) {
        return imageSize(ib, width, contentHeight);
    }

    public float[] imageSize(ImageBlock ib, float width, float height) {
        if (width <= 0f || height <= 0f) return new float[]{0f, 0f};
        float natural = ib.width > 0 ? ib.width * typo.density : width;
        float w = Math.min(width, natural);
        if (w <= 0f) w = width;
        float h;
        if (ib.width > 0 && ib.height > 0) {
            h = w * ib.height / (float) ib.width;
        } else {
            h = Math.min(w, 160f * typo.density);
        }
        if (h > height) {
            w *= height / h;
            h = height;
        }
        return new float[]{w, h};
    }

    public TextPaint basePaint() {
        return basePaint;
    }

    public PageList paginate(float contentHeight, int maxPages) {
        if (this.contentHeight != contentHeight) {
            this.contentHeight = contentHeight;
            adapters.keySet().removeIf(b -> b instanceof ImageBlock);
        }
        return Paginator.paginate(section, contentWidth, contentHeight, this, maxPages, typo.titleOwnPage);
    }

    public StaticLayout staticLayout(Block b) {
        return layouts.get(b);
    }

    // ---------- BlockLayoutFactory ----------

    @Override
    public BlockLayout layout(Block b, float width) {
        BlockLayout cached = adapters.get(b);
        if (cached != null) return cached;
        BlockLayout bl;
        if (b instanceof Paragraph || b instanceof Heading || b instanceof Pre
                || b instanceof ListBlock || b instanceof Quote) {
            StaticLayout sl = buildTextLayout(b, width);
            layouts.put(b, sl);
            bl = new LayoutAdapter(sl);
        } else if (b instanceof ImageBlock) {
            ImageBlock ib = (ImageBlock) b;
            float[] sz = imageSize(ib, width);
            bl = new SimpleLayout(1, sz[1]);
        } else if (b instanceof Hr) {
            bl = new SimpleLayout(1, Math.max(12f * typo.density, typo.basePx));
        } else {
            bl = SimpleLayout.EMPTY;
        }
        adapters.put(b, bl);
        return bl;
    }

    @Override
    public float marginTop(Block b) {
        float em;
        if (!Float.isNaN(b.style.marginTopEm)) {
            em = b.style.marginTopEm;
        } else if (b.softSplit) {
            em = 0f;
        } else if (b instanceof Paragraph) {
            em = typo.paragraphSpacingEm;
        } else if (b instanceof Heading) {
            em = 0.6f;
        } else if (b instanceof ListBlock || b instanceof Quote) {
            em = 0.4f;
        } else {
            em = 0f;
        }
        return em * typo.basePx;
    }

    @Override
    public float marginBottom(Block b) {
        float em;
        if (!Float.isNaN(b.style.marginBottomEm)) {
            em = b.style.marginBottomEm;
        } else if (b.softSplit) {
            em = 0f;
        } else if (b instanceof Paragraph) {
            em = typo.paragraphSpacingEm;
        } else if (b instanceof ListBlock || b instanceof Quote) {
            em = 0.4f;
        } else {
            em = 0f;
        }
        return em * typo.basePx;
    }

    // ---------- StaticLayout 构建 ----------

    private StaticLayout buildTextLayout(Block b, float width) {
        SpanBuilder.Result r = SpanBuilder.build(b, typo, theme);
        TextPaint p = new TextPaint(basePaint);
        p.setTextSize(r.fontPx);
        p.setColor(theme.text);
        p.setTypeface(Fonts.resolve(ctx, typo, b.style, r.pre));

        float lineEm = typo.lineSpacing;
        if (!Float.isNaN(b.style.lineHeightMult)) {
            lineEm = Math.max(typo.lineSpacing, b.style.lineHeightMult);
        }
        float natural = naturalLineHeight(p);
        float mult = natural > 0f ? (lineEm * r.fontPx / natural) : 1f;
        mult = Math.max(0.5f, mult);

        int w = Math.max(1, (int) Math.floor(width + 0.5f));
        StaticLayout.Builder sb = StaticLayout.Builder.obtain(r.text, 0, r.text.length(), p, w)
                .setAlignment(r.alignment)
                .setIncludePad(false)
                .setLineSpacing(0f, mult)
                .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NORMAL)
                .setJustificationMode(r.justify ? Layout.JUSTIFICATION_MODE_INTER_WORD
                        : Layout.JUSTIFICATION_MODE_NONE);
        if (Build.VERSION.SDK_INT >= 28) {
            sb.setUseLineSpacingFromFallbacks(false);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            LineBreakConfig lbc = new LineBreakConfig.Builder()
                    .setLineBreakStyle(LineBreakConfig.LINE_BREAK_STYLE_NORMAL)
                    .setLineBreakWordStyle(LineBreakConfig.LINE_BREAK_WORD_STYLE_NONE)
                    .build();
            sb.setLineBreakConfig(lbc);
        }
        return sb.build();
    }

    /** 字体自身的行高（ascent..descent+leading），用来把「行距 em」换算成 spacingMultiplier。 */
    public static float naturalLineHeight(Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return fm.descent - fm.ascent + fm.leading;
    }

    // ---------- 适配器 ----------

    public static final class LayoutAdapter implements BlockLayout {
        private final StaticLayout l;

        public LayoutAdapter(StaticLayout l) {
            this.l = l;
        }

        @Override
        public int lineCount() {
            return l.getLineCount();
        }

        @Override
        public float lineTop(int i) {
            return l.getLineTop(i);
        }

        @Override
        public float lineBottom(int i) {
            return l.getLineBottom(i);
        }

        @Override
        public int lineStart(int i) {
            return l.getLineStart(i);
        }

        @Override
        public int lineEnd(int i) {
            return l.getLineEnd(i);
        }
    }

    /** 单行定高块（图片/分隔线/占位）。 */
    public static final class SimpleLayout implements BlockLayout {
        public static final SimpleLayout EMPTY = new SimpleLayout(0, 0f);
        private final int lines;
        private final float h;

        public SimpleLayout(int lines, float h) {
            this.lines = lines;
            this.h = h;
        }

        @Override
        public int lineCount() {
            return lines;
        }

        @Override
        public float lineTop(int i) {
            return 0f;
        }

        @Override
        public float lineBottom(int i) {
            return h;
        }

        @Override
        public int lineStart(int i) {
            return 0;
        }

        @Override
        public int lineEnd(int i) {
            return 0;
        }
    }
}
