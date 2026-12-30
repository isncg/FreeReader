package com.freereader.android.core.ir;

import java.util.ArrayList;
import java.util.List;

public final class Heading extends Block {
    public int level = 1;
    public final List<Inline> inlines = new ArrayList<>();

    public Heading(int level) {
        this.level = level;
    }

    @Override
    public String plainText() {
        StringBuilder sb = new StringBuilder();
        for (Inline in : inlines) sb.append(in.plainText());
        return sb.toString();
    }
}
