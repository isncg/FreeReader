package com.freereader.android.core.text;

/** 文本规范化：去 BOM、统一换行、去零宽字符、NBSP → 普通空格。 */
public final class TextNorm {
    private TextNorm() {
    }

    public static String normalize(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        int start = 0;
        if (s.charAt(0) == '\uFEFF') start = 1;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\r':
                    if (i + 1 < s.length() && s.charAt(i + 1) == '\n') i++;
                    sb.append('\n');
                    break;
                case '\u2028':
                case '\u2029':
                    sb.append('\n');
                    break;
                case '\u00A0':
                    sb.append(' ');
                    break;
                case '\u200B':
                case '\uFEFF':
                    break; // 零宽空格/BOM 丢弃
                default:
                    sb.append(c);
                    break;
            }
        }
        return sb.toString();
    }
}
