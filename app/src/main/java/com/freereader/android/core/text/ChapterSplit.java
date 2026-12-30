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
        return splitLines(text.split("\n", -1));
    }

    static List<Chapter> splitLines(String[] lines) {
        List<Chapter> out = new ArrayList<>();
        boolean[] head = new boolean[lines.length];
        boolean[] drop = new boolean[lines.length];
        for (int i = 0; i < lines.length; i++) head[i] = isHeading(lines[i]);
        suppressTocHeadings(lines, head, drop);
        Chapter chapter = new Chapter();
        StringBuilder body = new StringBuilder();
        boolean first = true;
        for (int li = 0; li < lines.length; li++) {
            String line = lines[li];
            if (li == lines.length - 1 && line.isEmpty()) break;
            if (drop[li]) continue;
            if (head[li]) {
                if (body.length() > 0 || (first && !chapter.title.isEmpty())) {
                    out.add(piece(chapter, body.toString(), first));
                }
                chapter = new Chapter();
                chapter.title = line.trim();
                body.setLength(0);
                first = true;
                continue;
            }
            // 边读边切，不先拼完整个超长章再复制、分行一次。
            if (body.length() > 0 && body.length() + line.length() + 1 > MAX_SECTION_CHARS) {
                out.add(piece(chapter, body.toString(), first));
                first = false;
                body.setLength(0);
            }
            int start = 0;
            while (line.length() - start >= MAX_SECTION_CHARS) {
                int end = start + MAX_SECTION_CHARS;
                if (end < line.length() && Character.isSurrogatePair(line.charAt(end - 1), line.charAt(end))) end--;
                out.add(piece(chapter, line.substring(start, end), first));
                start = end;
                first = false;
            }
            if (start == 0 || start < line.length()) body.append(line, start, line.length()).append('\n');
        }
        if (body.length() > 0 || (first && !chapter.title.isEmpty())) out.add(piece(chapter, body.toString(), first));
        out.removeIf(ch -> ch.title.isEmpty() && ch.text.trim().isEmpty());
        return out;
    }

    private static final Pattern NUMBERED_ENTRY = Pattern.compile("[0-9０-９]{1,6}[.．、][\\s　]*[^。！？!?]{1,40}");

    /** 只去掉能确认的目录项。短句、诗行或对话不因长度短而被当成目录。 */
    private static void suppressTocHeadings(String[] lines, boolean[] head, boolean[] drop) {
        for (int i = 0; i < lines.length; i++) {
            if (!isTocMarker(lines[i])) continue;
            drop[i] = true;
            int j = nextNonBlank(lines, i + 1);
            int count = 0;
            while (j >= 0 && NUMBERED_ENTRY.matcher(lines[j].trim()).matches()) {
                count++;
                j = nextNonBlank(lines, j + 1);
            }
            if (count >= 2 && j >= 0 && head[j]) java.util.Arrays.fill(drop, i + 1, j, true);
        }
        // 连续标题末尾重复前面的标题，才认为前面是目录；否则保留卷名等原文。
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
            if (run.size() >= 2) {
                int last = run.get(run.size() - 1);
                String title = lines[last].trim();
                boolean repeated = false;
                for (int k : run) {
                    if (k == last) break;
                    if (lines[k].trim().equals(title)) repeated = true;
                    head[k] = false;
                }
                if (repeated) java.util.Arrays.fill(drop, i, last, true);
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

    private static int nextNonBlank(String[] lines, int from) {
        for (int i = Math.max(0, from); i < lines.length; i++) {
            if (!lines[i].trim().isEmpty()) return i;
        }
        return -1;
    }

    private static Chapter piece(Chapter src, String text, boolean first) {
        Chapter c = new Chapter();
        c.title = first ? src.title : (src.title.isEmpty() ? "" : src.title + "（续）");
        c.text = text;
        c.tocEntry = first && src.tocEntry;
        return c;
    }
}
