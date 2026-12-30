package com.freereader.android.core.ir;

import java.util.ArrayList;
import java.util.List;

/** 列表（M1 由 HTML/EPUB 产生；M0 TXT 不用）。 */
public final class ListBlock extends Block {
    public boolean ordered;
    public int start = 1;
    public String styleType = "disc"; // disc/circle/square/decimal/lower-alpha/lower-roman/none
    public final List<ListItem> items = new ArrayList<>();

    @Override
    public String plainText() {
        StringBuilder sb = new StringBuilder();
        for (ListItem it : items) {
            if (sb.length() > 0) sb.append('\n');
            if (it.marker != null && !it.marker.isEmpty()) sb.append(it.marker).append(' ');
            sb.append(it.plainText());
        }
        return sb.toString();
    }
}
