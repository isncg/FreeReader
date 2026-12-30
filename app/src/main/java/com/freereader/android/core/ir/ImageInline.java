package com.freereader.android.core.ir;

/** 行内图片。纯文本不贡献字符。 */
public final class ImageInline extends Inline {
    public final String ref;
    public final int width;
    public final int height;

    public ImageInline(String ref, int width, int height, Style style) {
        super(style);
        this.ref = ref;
        this.width = width;
        this.height = height;
    }

    @Override
    public String plainText() {
        return "";
    }
}
