package com.freereader.android.core.paginate;

import java.util.ArrayList;
import java.util.List;

/** 一节的页表。complete=false 表示因为 maxPages 限制只算了前几页。 */
public final class PageList {
    public final List<Page> pages = new ArrayList<>();
    public boolean complete = true;

    /**
     * 返回包含字符偏移 offset 的页。endOffset 是开区间（最后一行的 lineEnd，指向下一个字符），
     * 所以恰好等于某页 endOffset 的偏移属于下一页：用严格小于判断；越界返回最后一页。
     */
    public int findPage(int offset) {
        if (pages.isEmpty()) return 0;
        for (int i = 0; i < pages.size(); i++) {
            Page p = pages.get(i);
            if (offset < p.endOffset) return i;
        }
        return pages.size() - 1;
    }

    public int size() {
        return pages.size();
    }
}
