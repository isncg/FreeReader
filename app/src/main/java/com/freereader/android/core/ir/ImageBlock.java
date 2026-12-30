package com.freereader.android.core.ir;

/** 块级图片。width/height 为原始像素（0 表示未知）。 */
public final class ImageBlock extends Block {
    public String ref = "";
    public int width;
    public int height;
    public String alt = "";

    public ImageBlock() {
        this.noSplit = true;
    }

    @Override
    public String plainText() {
        return "";
    }
}
