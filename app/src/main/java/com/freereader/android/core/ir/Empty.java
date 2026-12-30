package com.freereader.android.core.ir;

/** 空块（占位，分页时丢弃空段落）。 */
public final class Empty extends Block {
    @Override
    public String plainText() {
        return "";
    }
}
