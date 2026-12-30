package com.freereader.android.core.ir;

/** 阅读位置锚点：节下标 + 该节 flatText 上的 UTF-16 偏移（当前页第一行首字符）。 */
public final class Anchor {
    public final int sectionIndex;
    public final int charOffset;

    public Anchor(int sectionIndex, int charOffset) {
        this.sectionIndex = sectionIndex;
        this.charOffset = Math.max(0, charOffset);
    }

    public static Anchor start() {
        return new Anchor(0, 0);
    }

    @Override
    public String toString() {
        return "Anchor{" + sectionIndex + "," + charOffset + "}";
    }
}
