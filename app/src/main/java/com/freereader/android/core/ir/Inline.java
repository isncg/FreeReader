package com.freereader.android.core.ir;

/** 行内元素基类。style == null 表示继承所在块的样式。 */
public abstract class Inline {
    public Style style;

    protected Inline(Style style) {
        this.style = style;
    }

    /** 该行内元素贡献给段落纯文本的内容（不含换行）。 */
    public abstract String plainText();
}
