package com.freereader.android.core.ir;

import java.util.ArrayList;
import java.util.List;

/**
 * 阅读顺序的最小单位（一章/一个 EPUB spine 项/一页 PDF）。
 * blocks 是已算平样式的 IR；flatText 是各块纯文本用 '\n' 分隔拼成的规范文本，
 * 所有锚点/行偏移都是它上面的 UTF-16 下标。
 */
public final class Section {
    public static final int REFLOW = 0;
    public static final int PDF = 1;
    public static final int IMAGE_PAGES = 2;
    public static final int FIXED_HTML = 3;

    public String id = "";
    public String title = "";
    public int layoutKind = REFLOW;
    /** 是否作为目录项显示（超长章切出的续块不显示）。 */
    public boolean tocEntry = true;

    public final List<Block> blocks = new ArrayList<>();
    public String flatText = "";

    public int textLength() {
        return flatText.length();
    }

    /** 解析完成后必须调用：填好每个块的 flatStart/flatLength 与 flatText。 */
    public void finish() {
        StringBuilder sb = new StringBuilder();
        for (Block b : blocks) {
            b.flatStart = sb.length();
            String t = b.plainText();
            b.flatLength = t.length();
            sb.append(t).append('\n');
        }
        flatText = sb.toString();
    }
}
