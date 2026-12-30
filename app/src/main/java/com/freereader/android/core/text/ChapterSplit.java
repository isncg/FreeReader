package com.freereader.android.core.text;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * TXT 章节切分：按「第N章/卷/回/节…」「Chapter N」等标题行切；
 * 单个章节超过 64K 字符时在行边界再切成多节（续节不进目录）。
 */
public final class ChapterSplit {

    public static final int MAX_SECTION_CHARS = 64000;

    public static final class Chapter {
        public String title = "";
        public String text = "";
        public boolean tocEntry = true;
    }

    private static final Pattern HEAD = Pattern.compile(
            "^(第[0-9０-９一二三四五六七八九十百千万零〇两]{1,8}[卷部回章节集篇幕](?:[\\s　:：、.．\\-—].*)?"
                    + "|Chapter\\s+\\d{1,3}(?:[\\s:：.\\-].*)?"
                    + "|CHAPTER\\s+[IVXLC0-9]{1,6}(?:[\\s:：.\\-].*)?"
                    + "|(?:序章|楔子|引子|前言|尾声|后记|番外|终章)(?:[\\s　:：].{0,20}|[一二三四五六七八九十0-9０-９]{1,3})?"
                    + "|Prologue.{0,20}|PROLOGUE.{0,20}|Epilogue.{0,20}|EPILOGUE.{0,20})$");

    private ChapterSplit() {
    }

    public static boolean isHeading(String rawLine) {
        String t = rawLine.trim();
        if (t.isEmpty() || t.length() > 40) return false;
        if (t.indexOf('。') >= 0 || t.indexOf('，') >= 0) return false;
        char last = t.charAt(t.length() - 1);
        if (last == '，' || last == '、' || last == '；' || last == '：' || last == '“' || last == '「' || last == '《') return false;
        return HEAD.matcher(t).matches();
    }

    /** 切分章节（输入已规范化换行）。返回的 Chapter.text 不含标题行本身。 */
    public static List<Chapter> split(String text) {
        List<Chapter> out = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        boolean[] head = new boolean[lines.length];
        boolean[] drop = new boolean[lines.length];
        for (int i = 0; i < lines.length; i++) head[i] = isHeading(lines[i]);
        suppressTocHeadings(lines, head, drop);
        String title = "";
        StringBuilder body = new StringBuilder();
        boolean any = false;
        for (int li = 0; li < lines.length; li++) {
            String line = lines[li];
            // split("\n", -1) 会在末尾补一个空串（文本以换行结尾时），不要把它当成正文
            if (li == lines.length - 1 && line.isEmpty() && text.endsWith("\n")) break;
            if (drop[li]) continue;
            if (head[li]) {
                Chapter ch = new Chapter();
                ch.title = title;
                ch.text = body.toString();
                out.add(ch);
                title = line.trim();
                body.setLength(0);
                any = true;
            } else {
                body.append(line).append('\n');
            }
        }
        if (any || body.length() > 0) {
            Chapter ch = new Chapter();
            ch.title = title;
            ch.text = body.toString();
            out.add(ch);
        }
        // 去掉完全空的章节，并按规定长度上限再切
        List<Chapter> result = new ArrayList<>();
        for (Chapter ch : out) {
            if (ch.text.trim().isEmpty()) {
                if (!ch.title.isEmpty()) {
                    // 只有标题没有正文：保留为一个空节（目录里能看到）
                    result.add(ch);
                }
                continue;
            }
            if (ch.text.length() <= MAX_SECTION_CHARS) {
                result.add(ch);
            } else {
                splitLarge(ch, result);
            }
        }
        return result;
    }

    /**
     * 把「目录区里的章节标题行」降级为普通文本行。否则目录里的每个标题都会切出一个空章，
     * 而且目录结束后、第一个正文标题之前的那段正文会被挂到目录最后一章的标题下（下一章开头内容缺失）。
     * ① 「目录 / 目 录 / Contents」标记之后的行：标题行算目录条目，直到出现「重复的标题 + 下一行是正文」或连续两行正文；
     * ② 没有目录标记时：连续 ≥3 个标题行（中间只有空行）视为目录堆叠；串尾若出现重复标题（正文重新从第一章开始）则它是正文标题；
     * ③ 两个相邻标题（如「第一卷」紧跟「第一章」）：前一个是卷名/排版行，降级为文本，后一个仍是标题。
     */
    private static void suppressTocHeadings(String[] lines, boolean[] head, boolean[] drop) {
        // ① 目录标记区：标记行与目录条目整行丢弃（不渲染成正文）
        for (int i = 0; i < lines.length; i++) {
            if (!isTocMarker(lines[i])) continue;
            drop[i] = true;
            java.util.Set<String> seen = new java.util.HashSet<>();
            int j = i + 1;
            while (j < lines.length) {
                if (lines[j].trim().isEmpty()) {
                    j++;
                    continue;
                }
                if (head[j]) {
                    String t = lines[j].trim();
                    int nb = nextNonBlank(lines, j + 1);
                    boolean bodyFollows = nb >= 0 && !head[nb];
                    if (seen.contains(t) && bodyFollows) break; // 正文从这里重新开始
                    seen.add(t);
                    head[j] = false;
                    drop[j] = true;
                    j++;
                } else {
                    int nb = nextNonBlank(lines, j + 1);
                    if (nb < 0) {
                        drop[j] = true;
                        j++;
                        continue;
                    }
                    if (!head[nb] && !isTocEntry(lines[j]) && !isTocEntry(lines[nb])) break; // 正文流动 → 目录结束
                    if (isTocEntry(lines[j])) drop[j] = true; // 目录里夹的非标题条目（如「1. 白」）
                    j++;
                }
            }
        }
        // ② 连续标题串（无目录标记也能识别）
        for (int i = 0; i < lines.length; ) {
            if (lines[i].trim().isEmpty() || !head[i]) {
                i++;
                continue;
            }
            ArrayList<Integer> run = new ArrayList<>();
            int j = i;
            while (j < lines.length) {
                if (lines[j].trim().isEmpty()) {
                    j++;
                    continue;
                }
                if (!head[j]) break;
                run.add(j);
                j++;
            }
            if (run.size() >= 3) {
                int cut = run.size();
                for (int k = 1; k < run.size() && cut == run.size(); k++) {
                    String t = lines[run.get(k)].trim();
                    for (int m = 0; m < k; m++) {
                        if (lines[run.get(m)].trim().equals(t)) {
                            cut = k;
                            break;
                        }
                    }
                }
                for (int k = 0; k < cut; k++) {
                    head[run.get(k)] = false;
                    drop[run.get(k)] = true;
                }
            } else if (run.size() == 2) {
                head[run.get(0)] = false; // 卷名行保留为文本
            }
            i = run.isEmpty() ? i + 1 : run.get(run.size() - 1) + 1;
        }
    }

    private static boolean isTocMarker(String line) {
        String t = line == null ? "" : line.trim();
        if (t.isEmpty() || t.length() > 12) return false;
        if (t.matches("^(目\\s*录|目錄|contents|CONTENTS|Contents)$")) return true;
        return t.equals("目 录");
    }

    private static boolean isTocEntry(String line) {
        String t = line == null ? "" : line.trim();
        return t.length() <= 40;
    }

    private static int nextNonBlank(String[] lines, int from) {
        for (int i = Math.max(0, from); i < lines.length; i++) {
            if (!lines[i].trim().isEmpty()) return i;
        }
        return -1;
    }

    private static void splitLarge(Chapter ch, List<Chapter> out) {
        String[] lines = ch.text.split("\n", -1);
        StringBuilder cur = new StringBuilder();
        boolean first = true;
        for (int li = 0; li < lines.length; li++) {
            String line = lines[li];
            if (li == lines.length - 1 && line.isEmpty() && ch.text.endsWith("\n")) break;
            // 单行本身超长：先按长度硬切（不会发生在 TXT 正常段落；防御）
            if (cur.length() > 0 && cur.length() + line.length() + 1 > MAX_SECTION_CHARS) {
                out.add(piece(ch, cur.toString(), first));
                first = false;
                cur.setLength(0);
            }
            while (line.length() > MAX_SECTION_CHARS) {
                out.add(piece(ch, line.substring(0, MAX_SECTION_CHARS), first));
                first = false;
                line = line.substring(MAX_SECTION_CHARS);
            }
            cur.append(line).append('\n');
        }
        if (cur.length() > 0) out.add(piece(ch, cur.toString(), first));
    }

    private static Chapter piece(Chapter src, String text, boolean first) {
        Chapter c = new Chapter();
        c.title = first ? src.title : (src.title.isEmpty() ? "" : src.title + "（续）");
        c.text = text;
        c.tocEntry = first && src.tocEntry;
        return c;
    }
}
