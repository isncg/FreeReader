package com.freereader.android.core.ir;

/** 强制换行（&lt;br&gt;）。纯文本贡献 '\n'。 */
public final class BreakLine extends Inline {
    public BreakLine(Style style) {
        super(style);
    }

    @Override
    public String plainText() {
        return "\n";
    }
}
