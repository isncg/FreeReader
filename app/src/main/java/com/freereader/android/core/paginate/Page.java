package com.freereader.android.core.paginate;

import java.util.ArrayList;
import java.util.List;

/** 一页 = 若干 Piece（块内一段连续行），以及它们在 section.flatText 上的字符范围。 */
public final class Page {

    public static final class Piece {
        public final int blockIndex;
        public final int lineFrom;   // 含
        public final int lineTo;     // 含
        /** 本 Piece 第一行的顶部在页内容区里的 y（px，相对内容区顶部）。 */
        public final float y;
        /** 绝对字符偏移（section.flatText 下标）。 */
        public final int startOffset;
        public final int endOffset;

        public Piece(int blockIndex, int lineFrom, int lineTo, float y, int startOffset, int endOffset) {
            this.blockIndex = blockIndex;
            this.lineFrom = lineFrom;
            this.lineTo = lineTo;
            this.y = y;
            this.startOffset = startOffset;
            this.endOffset = endOffset;
        }
    }

    public final List<Piece> pieces = new ArrayList<>();
    public int startOffset = -1;
    public int endOffset = -1;
}
