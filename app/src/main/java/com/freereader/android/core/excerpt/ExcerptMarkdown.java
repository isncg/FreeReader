package com.freereader.android.core.excerpt;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 摘抄导出 Markdown（纯 Java）：同一个来源（同一本书 / 同一网址）的摘抄合并成一份文件。
 * 开头固定写清出处（书名/作者/网站/来源页面列表/时间）与版权声明；每条摘抄单独写自己的出处页面与网址
 * （原文分散在多页时每条都注明来自哪一页），并带时间与备注。文件由 AI 反复编辑续写。
 */
public final class ExcerptMarkdown {

    private ExcerptMarkdown() {
    }

    private static final String HASH_CHARS = "0123456789abcdef";

    public static String fmt(long millis) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(millis));
    }

    /** 渲染某个来源的整份摘抄文件（target 所在来源，其它来源条目不会混进来）。 */
    public static String render(Excerpt target, List<Excerpt> all, String exportTime) {
        List<Excerpt> same = ExcerptReview.entriesOf(all, target);
        Excerpt first = same.get(0);

        // 汇总：网站、来源页面（去重，保持出现顺序）
        Set<String> sites = new LinkedHashSet<>();
        Map<String, String> pages = new LinkedHashMap<>();
        for (Excerpt e : same) {
            String site = e.site == null ? "" : e.site.trim();
            if (!site.isEmpty()) sites.add(site);
            String url = e.url == null ? "" : e.url.trim();
            String pt = e.pageTitle == null ? "" : e.pageTitle.trim();
            if (!url.isEmpty() || !pt.isEmpty()) {
                String key = !url.isEmpty() ? url : "title:" + pt;
                String line = !url.isEmpty() ? (pt.isEmpty() ? url : pt + " · " + url) : pt;
                if (!pages.containsKey(key)) pages.put(key, line);
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("# 摘抄：").append(ExcerptRules.displayName(first)).append("\n\n");
        sb.append("- 书名：").append(orPlaceholder(ExcerptRules.cleanTitle(first.bookTitle))).append("\n");
        sb.append("- 作者：").append(orPlaceholder(first.author)).append("\n");
        sb.append("- 网站：").append(sites.isEmpty() ? "（未注明）" : join(sites, "、")).append("\n");
        sb.append("- 来源页面：\n");
        if (pages.isEmpty()) sb.append("  - （未注明）\n");
        else for (String line : pages.values()) sb.append("  - ").append(line).append("\n");
        sb.append("- 摘抄时间：").append(fmt(first.createdAt)).append("\n");
        String tag = ExcerptRules.safeTag(first.session);
        if (!tag.isEmpty()) sb.append("- 摘抄会话：").append(tag).append("\n");
        sb.append("- 导出时间：").append(exportTime == null || exportTime.isEmpty() ? fmt(System.currentTimeMillis()) : exportTime).append("\n");
        sb.append("\n> 版权声明：").append(ExcerptRules.COPYRIGHT_NOTE).append("\n\n");
        sb.append("---\n");
        int n = 0;
        for (Excerpt e : same) {
            n++;
            sb.append("\n## 摘抄 ").append(n).append(" · ").append(fmt(e.createdAt)).append("\n\n");
            sb.append("- 出处页面：").append(orPlaceholder(e.pageTitle)).append("\n");
            sb.append("- 网址：").append(orPlaceholder(e.url)).append("\n\n");
            String text = ExcerptRules.normalize(e.text);
            for (String line : text.split("\n", -1)) {
                sb.append("> ").append(line).append("\n");
            }
            String note = ExcerptRules.normalize(e.note);
            if (!note.isEmpty()) {
                sb.append("\n备注：");
                String[] lines = note.split("\n");
                for (int i = 0; i < lines.length; i++) {
                    if (i > 0) sb.append("\n");
                    sb.append(lines[i]);
                }
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    /**
     * 导出文件名：ExcerptRules.fileName，但若存储里另有其它来源同名，则加 4 位来源哈希消歧，
     * 避免两个不同来源互相覆盖。
     */
    public static String exportFileName(Excerpt target, List<Excerpt> all) {
        String base = ExcerptRules.fileName(target);
        String key = ExcerptRules.sourceKey(target);
        boolean clash = false;
        Set<String> seen = new HashSet<>();
        if (all != null) {
            for (Excerpt e : all) {
                if (e == null) continue;
                String k = ExcerptRules.sourceKey(e);
                if (k.equals(key) || !seen.add(k)) continue;
                if (ExcerptRules.fileName(e).equals(base)) {
                    clash = true;
                    break;
                }
            }
        }
        if (!clash) return base;
        String stem = base.endsWith(".md") ? base.substring(0, base.length() - 3) : base;
        return stem + "-" + shortHash(key) + ".md";
    }

    /** 32 位 FNV-1a 哈希取后 4 位十六进制（文件名消歧用，无依赖）。 */
    public static String shortHash(String s) {
        int h = 0x811c9dc5;
        for (int i = 0; s != null && i < s.length(); i++) {
            h ^= s.charAt(i) & 0xFF;
            h *= 0x01000193;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            sb.append(HASH_CHARS.charAt((h >>> (i * 4)) & 0xF));
        }
        return sb.toString();
    }

    /** 整书抄录的导出文件名（与短摘抄的 -摘抄.md 区分开，避免互相覆盖）。 */
    public static String copyFileName(String book) {
        return copyFileName(book, "");
    }

    /** 整书抄录的导出文件名：<书名>-抄录-<会话标签>.md（不同会话的摘抄任务文件互相区分）。 */
    public static String copyFileName(String book, String sessionTag) {
        String t = ExcerptRules.cleanTitle(book);
        String safe = ExcerptRules.sanitizeFileName(t, 40);
        if (safe.isEmpty()) safe = "在线摘抄";
        String tag = ExcerptRules.safeTag(sessionTag);
        return safe + "-抄录" + (tag.isEmpty() ? "" : "-" + tag) + ".md";
    }

    /**
     * 渲染整书分段抄录合并后的 Markdown：头部写清出处（书名/作者/网站/来源页面列表/分段数/时间）与版权声明，
     * 正文是校验分段齐全后合并的全文。
     */
    public static String renderBookCopy(ExcerptParts.Notebook nb, List<ExcerptParts.PartMeta> parts,
                                        String mergedText, String exportTime) {
        return renderBookCopy(nb, parts, mergedText, exportTime, "");
    }

    /** 同上，另在头部注明摘抄会话标签（不同会话任务区分用）。 */
    public static String renderBookCopy(ExcerptParts.Notebook nb, List<ExcerptParts.PartMeta> parts,
                                        String mergedText, String exportTime, String sessionTag) {
        ExcerptParts.Notebook n = nb == null ? new ExcerptParts.Notebook() : nb;
        List<ExcerptParts.PartMeta> ps = parts == null ? new ArrayList<ExcerptParts.PartMeta>() : parts;
        Set<String> sites = new LinkedHashSet<>();
        Map<String, String> pages = new LinkedHashMap<>();
        int chars = 0;
        for (ExcerptParts.PartMeta p : ps) {
            chars += p.chars;
            if (p.site != null && !p.site.trim().isEmpty()) sites.add(p.site.trim());
            String url = p.url == null ? "" : p.url.trim();
            String pt = p.pageTitle == null ? "" : p.pageTitle.trim();
            if (!url.isEmpty() || !pt.isEmpty()) {
                String key = !url.isEmpty() ? url : "title:" + pt;
                String line = !url.isEmpty() ? (pt.isEmpty() ? url : pt + " · " + url) : pt;
                if (!pages.containsKey(key)) pages.put(key, line);
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("# 摘抄：").append(displayNameOf(n.book)).append("\n\n");
        sb.append("- 书名：").append(orPlaceholder(ExcerptRules.cleanTitle(n.book))).append("\n");
        sb.append("- 作者：").append(orPlaceholder(n.author)).append("\n");
        sb.append("- 网站：").append(sites.isEmpty() ? "（未注明）" : join(sites, "、")).append("\n");
        sb.append("- 来源页面：\n");
        if (pages.isEmpty()) sb.append("  - （未注明）\n");
        else for (String line : pages.values()) sb.append("  - ").append(line).append("\n");
        sb.append("- 分段：").append(ps.size()).append(" 段，共 ").append(chars).append(" 字（已校验分段齐全并合并）\n");
        String tag = ExcerptRules.safeTag(sessionTag);
        if (!tag.isEmpty()) sb.append("- 摘抄会话：").append(tag).append("\n");
        if (n.createdAt > 0) sb.append("- 摘抄时间：").append(fmt(n.createdAt)).append("\n");
        if (n.mergedAt > 0) sb.append("- 合并时间：").append(fmt(n.mergedAt)).append("\n");
        sb.append("- 导出时间：").append(exportTime == null || exportTime.isEmpty() ? fmt(System.currentTimeMillis()) : exportTime).append("\n");
        sb.append("\n> 版权声明：").append(ExcerptRules.COPYRIGHT_NOTE).append("\n\n---\n\n");
        sb.append(mergedText == null ? "" : mergedText).append("\n");
        return sb.toString();
    }

    private static String displayNameOf(String book) {
        String b = ExcerptRules.cleanTitle(book);
        return b.isEmpty() ? "在线摘抄" : "《" + b + "》";
    }

    private static String join(Iterable<String> it, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : it) {
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
        }
        return sb.toString();
    }

    private static String orPlaceholder(String s) {
        String t = s == null ? "" : s.trim();
        return t.isEmpty() ? "（未注明）" : t;
    }
}
