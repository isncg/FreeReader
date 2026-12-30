package com.freereader.android.core.ir;

/** 水平分隔线。 */
public final class Hr extends Block {
    public Hr() {
        this.noSplit = true;
    }

    @Override
    public String plainText() {
        return "";
    }
}
