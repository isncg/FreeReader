package com.freereader.android.core.ir;

/** 注音（ruby）：基字 + 注文。纯文本只贡献基字，注文在渲染期画在基字上方（M1）。 */
public final class Ruby extends Inline {
    public final String base;
    public final String annotation;

    public Ruby(String base, String annotation, Style style) {
        super(style);
        this.base = base == null ? "" : base;
        this.annotation = annotation == null ? "" : annotation;
    }

    @Override
    public String plainText() {
        return base;
    }
}
