package com.freereader.android.core.ir;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 一本书的顶层模型：元数据 + 阅读顺序的 Section 列表。 */
public final class Book {
    public String title = "";
    public String author = "";
    public String format = ""; // "TXT" / "EPUB" / ...
    public String id = "";
    public String language = "";
    public final List<Section> sections = new java.util.ArrayList<>();
    /** EPUB 等格式解析出的资源（图片等）：key = 解析期引用（包内路径），value = 原始字节。 */
    public final Map<String, byte[]> resources = new LinkedHashMap<>();

    public int totalChars() {
        int n = 0;
        for (Section s : sections) n += s.textLength();
        return n;
    }

    public int charsBefore(int sectionIndex) {
        int n = 0;
        for (int i = 0; i < sectionIndex && i < sections.size(); i++) n += sections.get(i).textLength();
        return n;
    }

    public String titleOf(int sectionIndex) {
        if (sectionIndex < 0 || sectionIndex >= sections.size()) return "";
        String t = sections.get(sectionIndex).title;
        return t.isEmpty() ? ("第 " + (sectionIndex + 1) + " 节") : t;
    }

    /** 固定版式书（PDF 等：每页一个非重排 Section）：不走文字排版/朗读，按页渲染。 */
    public boolean isFixedLayout() {
        if (sections.isEmpty()) return false;
        return sections.get(0).layoutKind != Section.REFLOW;
    }

    /** 这一节有没有可显示的内容：非重排节（图片页/PDF 页）恒有；重排节要有文字或图片/分隔线块。只有标题没正文的空节返回 false。 */
    public static boolean hasContent(Section s) {
        if (s == null) return false;
        if (s.layoutKind != Section.REFLOW) return true;
        if (s.textLength() > 0) return true;
        if (s.blocks.isEmpty()) return false;
        for (Block b : s.blocks) {
            if (b instanceof ImageBlock || b instanceof Hr) return true;
            String t = b.plainText();
            if (t != null && !t.trim().isEmpty()) return true;
        }
        return false;
    }

    /**
     * 从 from 开始按 dir（+1 向后 / -1 向前）找第一个有内容的节（跳过只有标题没正文的空节）。
     * from 自己有内容就返回 from；找不到返回 -1。
     */
    public int readableSection(int from, int dir) {
        if (sections.isEmpty()) return -1;
        int n = sections.size();
        int start = Math.max(0, Math.min(from, n - 1));
        if (hasContent(sections.get(start))) return start;
        int step = dir < 0 ? -1 : 1;
        for (int i = start + step; i >= 0 && i < n; i += step) {
            if (hasContent(sections.get(i))) return i;
        }
        return -1;
    }
}
