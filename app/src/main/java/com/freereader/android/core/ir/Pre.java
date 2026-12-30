package com.freereader.android.core.ir;

/** 预格式化文本（保留空白与换行）。 */
public final class Pre extends Block {
    public String text = "";

    @Override
    public String plainText() {
        return text;
    }
}
