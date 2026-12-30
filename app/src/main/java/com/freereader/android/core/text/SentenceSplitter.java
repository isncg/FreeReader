package com.freereader.android.core.text;

import java.util.ArrayList;
import java.util.List;

/**
 * 朗读切句（纯 Java）：把 Section.flatText 切成适合 TTS 的句子区间 [start,end)，偏移就是 flatText 的
 * UTF-16 下标（与分页 Page/Piece 的偏移同一套，见 AGENTS.md §5/§3）。
 *
 * 规则：
 *  - 句末：。！？；… 与 . ! ? ; 以及换行 '\n'；紧跟的收尾引号/括号并入前一句；
 *  - 不切：小数点（3.14）、英文缩写（Mr./Dr./e.g. 等）、点后不是空白/收尾（网址）；
 *  - 过短的相邻句合并（< MIN_CHARS，且同一段内、合起来 <= SOFT_MAX）；
 *  - 长句优先在逗号/顿号/冒号/分号/破折号处切（<= SOFT_MAX），找不到时保留到 MAX_CHARS，
 *    超过 MAX_CHARS 硬切（远低于 TextToSpeech.getMaxSpeechInputLength() 的 4000）。
 */
public final class SentenceSplitter {

    public static final int MAX_CHARS = 300;
    public static final int SOFT_MAX = 120;
    public static final int MIN_CHARS = 12;

    public static final class Sentence {
        public final int start;
        public final int end;

        public Sentence(int start, int end) {
            this.start = start;
            this.end = end;
        }

        public int length() {
            return end - start;
        }

        @Override
        public String toString() {
            return "[" + start + "," + end + ")";
        }
    }

    private static final String CLOSERS = "”’」』）】》〉)]］\"'";
    private static final String BREAK_CHARS = "，、,：:；;—";

    private static final String[] ABBREV = {
            "mr", "mrs", "ms", "dr", "prof", "st", "vs", "etc", "e.g", "i.e", "no"
    };

    private SentenceSplitter() {
    }

    public static List<Sentence> split(String text) {
        List<Sentence> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        int n = text.length();
        List<Sentence> raw = new ArrayList<>();
        int segStart = 0;
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                addTrimmed(raw, text, segStart, i);
                int j = i + 1;
                while (j < n && (text.charAt(j) == '\n' || text.charAt(j) == '\r')) j++;
                i = j;
                segStart = j;
                continue;
            }
            if (isTerminator(text, i)) {
                int j = i + 1;
                while (j < n && isRepeatTerminator(text.charAt(j), c)) j++;
                while (j < n && isCloser(text.charAt(j))) j++;
                addTrimmed(raw, text, segStart, j);
                i = j;
                while (i < n && (text.charAt(i) == '\n' || text.charAt(i) == '\r')) i++;
                segStart = i;
                continue;
            }
            i++;
        }
        if (segStart < n) addTrimmed(raw, text, segStart, n);

        List<Sentence> merged = mergeShort(raw, text);
        for (Sentence s : merged) splitLong(s, text, out);
        return out;
    }

    private static void addTrimmed(List<Sentence> out, String text, int start, int end) {
        int a = start;
        int b = end;
        while (a < b && Character.isWhitespace(text.charAt(a))) a++;
        while (b > a && Character.isWhitespace(text.charAt(b - 1))) b--;
        if (b > a) out.add(new Sentence(a, b));
    }

    private static boolean isTerminator(String text, int i) {
        char c = text.charAt(i);
        switch (c) {
            case '。':
            case '！':
            case '？':
            case '；':
            case '…':
            case '!':
            case '?':
            case ';':
                return true;
            case '.':
                return isPeriodTerminator(text, i);
            default:
                return false;
        }
    }

    private static boolean isPeriodTerminator(String text, int i) {
        int n = text.length();
        // 小数点：3.14
        if (i > 0 && i + 1 < n
                && Character.isDigit(text.charAt(i - 1)) && Character.isDigit(text.charAt(i + 1))) {
            return false;
        }
        // 点后必须是空白/结尾/收尾引号/另一个点（连续点当省略号），否则是网址或缩写的一部分
        char next = i + 1 < n ? text.charAt(i + 1) : 0;
        if (i + 1 < n && next != '.' && !Character.isWhitespace(next) && !isCloser(next)
                && next != '\n' && next != '\r') {
            return false;
        }
        // 英文缩写：向前取单词
        int a = i;
        while (a > 0) {
            char p = text.charAt(a - 1);
            if (Character.isLetter(p) || p == '.') a--;
            else break;
        }
        if (a < i) {
            String word = text.substring(a, i).toLowerCase();
            if (word.endsWith(".")) word = word.substring(0, word.length() - 1);
            if (word.length() == 1 && Character.isUpperCase(text.charAt(a))) return false; // 首字母缩写 J. K.
            for (String ab : ABBREV) {
                if (ab.equals(word)) return false;
            }
            // p.m. / i.e. / U.S. 这类逐字母缩写
            String[] parts = word.split("\\.");
            boolean initials = parts.length > 1;
            for (String part : parts) {
                if (part.length() != 1) {
                    initials = false;
                    break;
                }
            }
            if (initials) return false;
        }
        return true;
    }

    private static boolean isRepeatTerminator(char c, char first) {
        String set = "。！？!?.…";
        if (set.indexOf(c) < 0 || set.indexOf(first) < 0) return false;
        // 点只和点/省略号连用；中文感叹问号可以混排（？！）
        if (c == '.' || first == '.') return c == '.' || c == '…' || first == '…';
        return true;
    }

    private static boolean isCloser(char c) {
        return CLOSERS.indexOf(c) >= 0;
    }

    private static List<Sentence> mergeShort(List<Sentence> raw, String text) {
        List<Sentence> out = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            Sentence cur = raw.get(i);
            while (cur.length() < MIN_CHARS && i + 1 < raw.size()) {
                Sentence nx = raw.get(i + 1);
                int combined = nx.end - cur.start;
                if (combined > SOFT_MAX) break;
                // 跨段不合并（中间隔着换行）
                boolean samePara = true;
                for (int k = cur.end; k < nx.start; k++) {
                    char ch = text.charAt(k);
                    if (ch == '\n' || ch == '\r') {
                        samePara = false;
                        break;
                    }
                }
                if (!samePara) break;
                cur = new Sentence(cur.start, nx.end);
                i++;
            }
            out.add(cur);
        }
        return out;
    }

    private static void splitLong(Sentence s, String text, List<Sentence> out) {
        int a = s.start;
        int b = s.end;
        while (b - a > SOFT_MAX) {
            int limit = Math.min(b, a + SOFT_MAX);
            int minCut = a + Math.max(MIN_CHARS, SOFT_MAX * 3 / 5);
            int cut = -1;
            for (int p = limit - 1; p >= minCut; p--) {
                if (BREAK_CHARS.indexOf(text.charAt(p)) >= 0) {
                    cut = p + 1;
                    break;
                }
            }
            if (cut < 0) {
                if (b - a <= MAX_CHARS) break;
                cut = a + MAX_CHARS;
                if (cut < b && Character.isHighSurrogate(text.charAt(cut - 1))) cut--;
                int sp = cut;
                while (sp > a + MIN_CHARS && !Character.isWhitespace(text.charAt(sp - 1))) sp--;
                if (sp > a + MIN_CHARS) cut = sp;
            }
            if (cut <= a) cut = Math.min(b, a + MAX_CHARS);
            addTrimmed(out, text, a, cut);
            a = cut;
            while (a < b && Character.isWhitespace(text.charAt(a))) a++;
        }
        if (b > a) addTrimmed(out, text, a, b);
    }
}
