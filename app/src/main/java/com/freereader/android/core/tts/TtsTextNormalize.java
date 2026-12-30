package com.freereader.android.core.tts;

/**
 * 朗读前的文本规范化（纯 Java，JVM 可断言）。
 *
 * 1) 全角数字/字母/符号：sherpa-onnx 的 rule fst（number.fst / date.fst）只认半角，
 *    实测全角数字「２０２６年」在所有模型（melo / zh-hf / matcha）里都被前端当 OOV 丢弃
 *    （整句只剩「年」，时长 0.22s）；全角字母（ＡＢＣ）同理。只把全角数字 ０-９、字母 Ａ-Ｚ ａ-ｚ、
 *    `％－．／＝` 转半角，表意空格 U+3000 转普通空格；中文标点（，。！？：；“”等）保持原样。
 * 2) `+` / `＋` → 「加」（"3+5" 念成"三加五"，"C++" 念"西加加"；原来所有模型都把 + 当 OOV 丢）。
 * 3) 预组罗马数字字符（Ⅰ…Ⅻ Ⅼ Ⅽ Ⅾ Ⅿ 及小写 U+2170–U+217F）与带圈/括号数字
 *    （①…⑳ ⑴…⒇ ⒈…⒛ ⓪，U+2460–U+24EA）都不在任何模型词表里，会被整字跳过；
 *    这里直接换成中文数字（Ⅳ→四、Ⅻ→十二、①→一、ⅩⅣ→十四）。
 * 4) 纯中文模型（matcha-baker / zh-hf-* / zh-ll，见 TtsCatalog.Entry.zhOnly）：词表里没有任何拉丁字母，
 *    英文单词/字母会被整词跳过（实测 "A股" 的 A、"F1赛车" 的 F、"GDP" 全部 OOV 丢弃）。
 *    {@link #spellLatin} 把字母按中文近似读音逐字替换（A→诶、B→必、…、Z→贼），
 *    即按字母名读音念（"GDP"→"吉迪皮"），不拼英文单词；melo / Matcha zh-en 自带英文词表，不需要。
 * 5) 空白：sherpa-onnx 的 matcha/lexicon 前端会把每个空格当成「空格 token」插进音素序列
 *    （matcha 中文模型 tokens.txt 里空格是 id 0），模型会把它念出一个额外的音节 —— 章节标题
 *    「第5章 山边小村」中间的空格就会被念出来。{@link #stripSpaces} 删掉紧挨中日韩文字的空格
 *    （英文单词之间、数字之间的空格保留，melo 等中英混合模型靠它分词）。
 *    合成前统一走 {@link #prepare}。
 */
public final class TtsTextNormalize {

    private TtsTextNormalize() {
    }

    /** A–Z 的中文近似字母读音（这些字都在这批中文模型的 lexicon.txt 里）。 */
    public static final String[] LETTER_READINGS = {
            "诶", "必", "西", "迪", "伊", "艾夫", "吉", "艾尺", "艾", "杰", "凯", "艾尔", "艾姆",
            "恩", "欧", "皮", "丘", "阿尔", "艾斯", "提", "优", "维", "达布留", "艾克斯", "歪", "贼"
    };

    private static final String[] DIG = {"零", "一", "二", "三", "四", "五", "六", "七", "八", "九"};

    /** 0–9999 的中文数字（只用于罗马数字/带圈数字这类单个字符）。 */
    static String chineseNum(int n) {
        if (n <= 0) return "零";
        if (n < 10) return DIG[n];
        if (n < 20) return "十" + (n % 10 == 0 ? "" : DIG[n % 10]);
        if (n < 100) return DIG[n / 10] + "十" + (n % 10 == 0 ? "" : DIG[n % 10]);
        if (n < 1000) {
            int h = n / 100, r = n % 100;
            return DIG[h] + "百" + (r == 0 ? "" : (r < 10 ? "零" + DIG[r] : chineseNum(r)));
        }
        int th = n / 1000, r = n % 1000;
        return DIG[th] + "千" + (r == 0 ? "" : (r < 100 ? "零" + (r < 10 ? DIG[r] : chineseNum(r)) : chineseNum(r)));
    }

    /** 预组罗马数字字符（U+2160–U+217F）的数值；不是则 0。 */
    private static int romanValue(char c) {
        if (c == 0x2160 || c == 0x2170) return 1;   // Ⅰ ⅰ
        if (c == 0x2161 || c == 0x2171) return 2;   // Ⅱ ⅱ
        if (c == 0x2162 || c == 0x2172) return 3;   // Ⅲ ⅲ
        if (c == 0x2163 || c == 0x2173) return 4;   // Ⅳ ⅳ
        if (c == 0x2164 || c == 0x2174) return 5;   // Ⅴ ⅴ
        if (c == 0x2165 || c == 0x2175) return 6;   // Ⅵ ⅵ
        if (c == 0x2166 || c == 0x2176) return 7;   // Ⅶ ⅶ
        if (c == 0x2167 || c == 0x2177) return 8;   // Ⅷ ⅷ
        if (c == 0x2168 || c == 0x2178) return 9;   // Ⅸ ⅸ
        if (c == 0x2169 || c == 0x2179) return 10;  // Ⅹ ⅹ
        if (c == 0x216A || c == 0x217A) return 11;  // Ⅺ ⅺ
        if (c == 0x216B || c == 0x217B) return 12;  // Ⅻ ⅻ
        if (c == 0x216C || c == 0x217C) return 50;  // Ⅼ ⅼ
        if (c == 0x216D || c == 0x217D) return 100; // Ⅽ ⅽ
        if (c == 0x216E || c == 0x217E) return 500; // Ⅾ ⅾ
        if (c == 0x216F || c == 0x217F) return 1000;// Ⅿ ⅿ
        return 0;
    }

    /** 带圈/括号/点号数字（①…⑳ ⑴…⒇ ⒈…⒛）及 ⓪ 的数值；不是则 -1。 */
    private static int circledValue(char c) {
        if (c == 0x24EA) return 0; // ⓪
        if (c >= 0x2460 && c <= 0x2473) return c - 0x2460 + 1; // ①-⑳
        if (c >= 0x2474 && c <= 0x2487) return c - 0x2474 + 1; // ⑴-⒇
        if (c >= 0x2488 && c <= 0x249B) return c - 0x2488 + 1; // ⒈-⒛
        return -1;
    }

    private static boolean needs(char c) {
        if (c == '+' || c == 0xFF0B || c == 0x3000) return true;
        if (c >= 0xFF10 && c <= 0xFF19) return true; // ０-９
        if (c >= 0xFF21 && c <= 0xFF3A) return true; // Ａ-Ｚ
        if (c >= 0xFF41 && c <= 0xFF5A) return true; // ａ-ｚ
        if (c == 0xFF05 || c == 0xFF0D || c == 0xFF0E || c == 0xFF0F || c == 0xFF1D) return true;
        if (romanValue(c) > 0) return true;
        return circledValue(c) >= 0;
    }

    /** 把单个需要处理的字符替换成朗读文本；不需要处理的返回 null。 */
    private static String replace(char c) {
        if (c == '+' || c == 0xFF0B) return "加";
        if (c == 0x3000) return " ";
        if (c >= 0xFF10 && c <= 0xFF19) return String.valueOf((char) (c - 0xFEE0));
        if (c >= 0xFF21 && c <= 0xFF3A) return String.valueOf((char) (c - 0xFEE0));
        if (c >= 0xFF41 && c <= 0xFF5A) return String.valueOf((char) (c - 0xFEE0));
        switch (c) {
            case 0xFF05: return "%";
            case 0xFF0D: return "-";
            case 0xFF0E: return ".";
            case 0xFF0F: return "/";
            case 0xFF1D: return "=";
            default:
                break;
        }
        int rv = romanValue(c);
        if (rv > 0) return chineseNum(rv);
        int cv = circledValue(c);
        if (cv >= 0) return chineseNum(cv);
        return null;
    }

    /**
     * 全角数字/字母/数字符号 → 半角，U+3000 → 空格，`+`/`＋` → 「加」，
     * 罗马数字字符 / 带圈数字 → 中文数字；其它字符（含中文标点）原样保留。
     * 替换项会让字符串变长（"+"→"加"、"Ⅻ"→"十二"）。
     */
    public static String normalize(String text) {
        if (text == null || text.isEmpty()) return "";
        int n = text.length();
        boolean changed = false;
        for (int i = 0; i < n; i++) {
            if (needs(text.charAt(i))) {
                changed = true;
                break;
            }
        }
        if (!changed) return text;
        StringBuilder sb = new StringBuilder(n + 16);
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (needs(c)) {
                String rep = replace(c);
                if (rep != null) {
                    sb.append(rep);
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /**
     * 把拉丁字母逐个替换成中文近似字母读音（纯中文模型用；不改其它字符）。
     * "A4纸" → "诶4纸"、"GDP" → "吉迪皮"、"iPhone" → "艾皮艾尺欧恩伊"。
     */
    public static String spellLatin(String text) {
        if (text == null || text.isEmpty()) return "";
        int n = text.length();
        boolean has = false;
        for (int i = 0; i < n; i++) {
            if (isAsciiLetter(text.charAt(i))) {
                has = true;
                break;
            }
        }
        if (!has) return text;
        StringBuilder sb = new StringBuilder(n + 16);
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (c >= 'A' && c <= 'Z') sb.append(LETTER_READINGS[c - 'A']);
            else if (c >= 'a' && c <= 'z') sb.append(LETTER_READINGS[c - 'a']);
            else sb.append(c);
        }
        return sb.toString();
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    /**
     * 空格是否紧挨中文/日文/韩文（含中文标点、全角符号、全角空格）。
     * 用宽松区段判断，宁可多删空白也不要把空格 token 留在音素序列里。
     */
    private static boolean cjkLike(char c) {
        if (c >= 0x2000 && c <= 0x206F) return true; // 通用标点 “ ” ‘ ’ — … 等
        if (c >= 0x2E80 && c <= 0x9FFF) return true; // 部首、CJK 标点、假名、汉字
        if (c >= 0xAC00 && c <= 0xD7AF) return true; // 谚文音节
        if (c >= 0xD800 && c <= 0xDBFF) return true; // 代理对（扩展区汉字等）
        if (c >= 0xF900 && c <= 0xFAFF) return true; // 兼容汉字
        if (c >= 0xFE30 && c <= 0xFE4F) return true; // CJK 兼容形式
        if (c >= 0xFF00 && c <= 0xFFEF) return true; // 全角形式
        return false;
    }

    /**
     * 去掉不该被念出来的空白。
     *
     * 真机/模型实测（sherpa-onnx 2.0.4 + matcha-icefall-zh-baker，22.05 kHz）：
     * "第5章 墨大夫" 1.72 s / "第5章墨大夫" 1.41 s，"一 二 三" 1.15 s / "一二三" 0.79 s，
     * 空格被前端当空格 token 插进去后模型会多念一个音节；半角空格与全角空格（U+3000，
     * 经 {@link #normalize} 转成空格后）都会出声。
     *
     * 规则：一段空白的前一字符或后一字符是中文/日文/韩文/中文标点（{@link #cjkLike}）→ 整段删掉
     * （首尾空白也删）；其它空白（英文单词之间、数字之间）折叠成一个半角空格。
     * 纯中文模型先经 {@link #spellLatin} 把字母换成汉字，英文单词之间的空格也随之删掉。
     */
    public static String stripSpaces(String text) {
        if (text == null || text.isEmpty()) return "";
        int n = text.length();
        StringBuilder sb = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (!isSpace(c)) {
                sb.append(c);
                i++;
                continue;
            }
            int j = i;
            while (j < n && isSpace(text.charAt(j))) j++;
            char prev = sb.length() > 0 ? sb.charAt(sb.length() - 1) : 0;
            char next = j < n ? text.charAt(j) : 0;
            boolean drop = prev == 0 || next == 0 || cjkLike(prev) || cjkLike(next);
            if (!drop) sb.append(' ');
            i = j;
        }
        return sb.toString();
    }

    /**
     * 合成前的完整处理：{@link #normalize} →（纯中文模型）{@link #spellLatin} → {@link #stripSpaces}。
     *
     * @param zhOnly 该音色是不是纯中文模型（{@code TtsCatalog.Entry.zhOnly}）
     */
    public static String prepare(String text, boolean zhOnly) {
        String s = normalize(text);
        if (zhOnly) s = spellLatin(s);
        return stripSpaces(s);
    }
}
