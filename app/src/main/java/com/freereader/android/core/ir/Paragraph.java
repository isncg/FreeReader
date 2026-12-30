package com.freereader.android.core.ir;

import java.util.ArrayList;
import java.util.List;

public final class Paragraph extends Block {
    public final List<Inline> inlines = new ArrayList<>();

    @Override
    public String plainText() {
        StringBuilder sb = new StringBuilder();
        for (Inline in : inlines) sb.append(in.plainText());
        return sb.toString();
    }
}
