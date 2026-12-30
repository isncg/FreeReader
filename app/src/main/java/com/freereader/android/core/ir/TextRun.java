package com.freereader.android.core.ir;

public final class TextRun extends Inline {
    public final String text;

    public TextRun(String text, Style style) {
        super(style);
        this.text = text == null ? "" : text;
    }

    @Override
    public String plainText() {
        return text;
    }
}
