package com.freereader.android.core.ir;

import java.util.ArrayList;
import java.util.List;

public final class ListItem extends Block {
    public final List<Block> blocks = new ArrayList<>();
    /** 由解析期生成的列表编号文本（如 "1." / "•"），空表示不显示。 */
    public String marker = "";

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
