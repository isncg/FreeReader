package com.freereader.android.core.finder;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 候选打分：书名 40 + 作者 20 + 格式 10 + 大小 10 + 来源 10 + 语言 10；< 40 不进列表。 */
public final class Scorer {

    public static final int MIN_SCORE = 40;
    public static final long MAX_BYTES = 64L * 1024 * 1024;

    private Scorer() {
    }

    /** 标题相似度低于此值时直接 0 分：作者/格式/语言等中性分不得把不相关的书顶过阈值。 */
    public static final float MIN_TITLE_SIM = 0.25f;

    public static int score(Candidate c, BookQuery q, String[] allowedExts) {
        if (c == null) return 0;
        String want = q.title == null || q.title.isEmpty() ? q.text : q.title;
        float sim = titleSim(c.title, want);
        if (sim < MIN_TITLE_SIM) return 0;
        int title = Math.round(40f * sim);

        int author;
        String qa = TitleCleaner.fold(q.author);
        String ca = TitleCleaner.fold(c.author);
        if (qa.isEmpty()) author = 10;
        else if (ca.isEmpty()) author = 0;
        else if (ca.contains(qa) || qa.contains(ca)) author = 20;
        else if (tokenOverlap(qa, ca)) author = 12;
        else author = 0;

        int fmt = JsonSearchSource.contains(allowedExts, c.format) ? 10 : 0;

        int size;
        if (c.sizeBytes <= 0) size = 5;
        else if (c.sizeBytes < 5 * 1024) size = 3;
        else if (c.sizeBytes > MAX_BYTES) size = 0;
        else size = 10;

        int src = SourceDef.KIND_DIRECT.equals(c.sourceKind) ? 10 : (SourceDef.KIND_PAN.equals(c.sourceKind) ? 6 : 4);

        int lang;
        boolean cjk = hasCjk(want);
        if (c.lang == null || c.lang.isEmpty()) lang = 5;
        else if (cjk) lang = c.lang.toLowerCase(Locale.ROOT).startsWith("zh") ? 10 : 0;
        else lang = c.lang.toLowerCase(Locale.ROOT).startsWith("zh") ? 0 : 10;

        int total = title + author + fmt + size + src + lang;
        return Math.max(0, Math.min(100, total));
    }

    /** 书名相似度 0..1：完全相等 1；包含 0.6+0.4*长度比；否则字符二元组 Dice。 */
    public static float titleSim(String a, String b) {
        String x = TitleCleaner.fold(TitleCleaner.clean(a));
        String y = TitleCleaner.fold(TitleCleaner.clean(b));
        if (x.isEmpty() || y.isEmpty()) return 0f;
        if (x.equals(y)) return 1f;
        if (x.contains(y) || y.contains(x)) {
            float ratio = (float) Math.min(x.length(), y.length()) / Math.max(x.length(), y.length());
            return 0.6f + 0.4f * ratio;
        }
        List<String> bx = bigrams(x);
        List<String> by = bigrams(y);
        if (bx.isEmpty() || by.isEmpty()) return 0f;
        int common = 0;
        List<String> pool = new ArrayList<>(by);
        for (String g : bx) {
            if (pool.remove(g)) common++;
        }
        return (2f * common) / (bx.size() + by.size());
    }

    private static List<String> bigrams(String s) {
        List<String> out = new ArrayList<>();
        if (s.length() == 1) {
            out.add(s);
            return out;
        }
        for (int i = 0; i + 1 < s.length(); i++) out.add(s.substring(i, i + 2));
        return out;
    }

    private static boolean tokenOverlap(String a, String b) {
        String[] pa = a.split("[^a-z0-9\\u4e00-\\u9fff]+");
        for (String p : pa) {
            if (p.length() >= 2 && b.contains(p)) return true;
        }
        return false;
    }

    public static boolean hasCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') return true;
        }
        return false;
    }
}
