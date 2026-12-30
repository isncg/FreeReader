package com.freereader.android.core.ir;

import java.util.ArrayList;
import java.util.List;

/** 引用块（M1 由 blockquote 产生）。 */
public final class Quote extends Block {
    public final List<Block> blocks = new ArrayList<>();

    @Override
    public String plainText() {
        StringBuilder sb = new StringBuilder();
        for (Block b : blocks) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(b.plainText());
        }
        return sb.toString();
    }
}
