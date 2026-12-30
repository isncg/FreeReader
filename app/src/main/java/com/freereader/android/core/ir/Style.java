package com.freereader.android.core.ir;

/**
 * 算平后的文字样式。解析期把 CSS/默认值算进这里，运行期不再查样式表。
 * 浮点字段用 NaN 表示「未指定 → 用用户设置」；颜色 0 表示「用主题色」。
 */
public final class Style {
    // 字体类别（CSS 层的语义）；实际字体由用户字体设置 + 引擎解析
    public static final int FONT_UNSET = -1;
    public static final int FONT_SERIF = 0;
    public static final int FONT_SANS = 1;
    public static final int FONT_MONO = 2;
    public static final int FONT_EMBEDDED_BASE = 100; // 100 + 嵌入字体 id

    public static final int ALIGN_UNSET = -1;
    public static final int ALIGN_LEFT = 0;
    public static final int ALIGN_CENTER = 1;
    public static final int ALIGN_RIGHT = 2;
    public static final int ALIGN_JUSTIFY = 3;

    public static final int VALIGN_NORMAL = 0;
    public static final int VALIGN_SUPER = 1;
    public static final int VALIGN_SUB = 2;

    public int fontFamily = FONT_UNSET;
    public float sizeEm = 1f;
    public int weight = 400;
    public boolean italic;
    public boolean underline;
    public boolean strike;
    public int color = 0;          // 0 = 主题文字色
    public int bgColor = 0;        // 0 = 无背景
    public int align = ALIGN_UNSET;
    public float lineHeightMult = Float.NaN;  // CSS line-height（乘数）
    public float indentEm = Float.NaN;        // 首行缩进（em）
    public float marginTopEm = Float.NaN;
    public float marginBottomEm = Float.NaN;
    public float marginLeftEm = Float.NaN;
    public float marginRightEm = Float.NaN;
    public float letterSpacingEm = 0f;
    public int valign = VALIGN_NORMAL;
    public boolean pre;            // white-space: pre

    public Style copy() {
        Style s = new Style();
        s.fontFamily = fontFamily;
        s.sizeEm = sizeEm;
        s.weight = weight;
        s.italic = italic;
        s.underline = underline;
        s.strike = strike;
        s.color = color;
        s.bgColor = bgColor;
        s.align = align;
        s.lineHeightMult = lineHeightMult;
        s.indentEm = indentEm;
        s.marginTopEm = marginTopEm;
        s.marginBottomEm = marginBottomEm;
        s.marginLeftEm = marginLeftEm;
        s.marginRightEm = marginRightEm;
        s.letterSpacingEm = letterSpacingEm;
        s.valign = valign;
        s.pre = pre;
        return s;
    }
}
