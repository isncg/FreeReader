package com.freereader.android.core.ir;

/**
 * 块级元素基类。flatStart/flatLength 由 {@link Section#finish()} 填写，
 * 表示本块纯文本在 section.flatText 中的起点与长度。
 */
public abstract class Block {
    public Style style = new Style();
    /** 标题等：尽量与下一块的前 2 行同页。 */
    public boolean keepWithNext;
    public boolean pageBreakBefore;
    /** 图片、hr、pre 等：不可跨页拆开。 */
    public boolean noSplit;
    /** 超长段按句末软拆出来的续块：不加首行缩进、不加段距。 */
    public boolean softSplit;

    public int flatStart;
    public int flatLength;

    /** 本块的纯文本（不含块间分隔符 '\n'）。 */
    public abstract String plainText();
}
