package com.freereader.android.core.finder;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 脏标题清洗：去推广词/格式词/网盘词/括号附注，保留真实书名（规则确定性，可测）。 */
public final class TitleCleaner {

    /** 推广/格式/网盘词（大小写不敏感）。 */
    private static final Pattern PROMO = Pattern.compile(
            "(?i)(全\\s*\\d+\\s*[册卷集部])|(精校版?)|(校对版?)|(高清版?)|(扫描版)|(典藏版?)|(珍藏版?)|(完整版)|(未删减版?)|(无删减)|(完结版?)|(全本)|(电子书)|(文字版)|(中文版)|(英文版)|(插图版)|(套装)|(合集)|(PDF)|(EPUB)|(MOBI)|(AZW3)|(TXT)|(DOCX)|(百度网盘)|(夸克网盘)|(阿里云盘)|(蓝奏云盘)|(蓝奏云)|(网盘)|(下载)|(整理)|(资源)");

    private static final Pattern EXT = Pattern.compile("(?i)\\.(txt|epub|pdf|mobi|azw3|zip|rar|docx)\\s*$");
    private static final Pattern BRACKET = Pattern.compile("[【\\[（(]([^】\\]）)]{1,40})[】\\]）)]");
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private static final Pattern TRIM_EDGE = Pattern.compile("^[\\s\\-—–_:：,，.。·|]+|[\\s\\-—–_:：,，.。·|]+$");

    private TitleCleaner() {
    }

    public static String clean(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        String fallback = s;
        s = EXT.matcher(s).replaceFirst("");
        // 括号里是推广词就整组去掉，否则保留
        Matcher bm = BRACKET.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (bm.find()) {
            String inner = bm.group(1).trim();
            boolean promoOnly = !inner.isEmpty() && isPromoOnly(inner);
            bm.appendReplacement(sb, Matcher.quoteReplacement(promoOnly ? " " : bm.group(0)));
        }
        bm.appendTail(sb);
        s = sb.toString();
        s = PROMO.matcher(s).replaceAll(" ");
        // 书名号/引号 → 空格
        s = s.replaceAll("[《》「」『』“”\"]", " ");
        s = s.replace('_', ' ').replace('|', ' ').replace('·', ' ');
        s = SPACE.matcher(s).replaceAll(" ").trim();
        s = TRIM_EDGE.matcher(s).replaceAll("");
        s = SPACE.matcher(s).replaceAll(" ").trim();
        return s.isEmpty() ? fallback : s;
    }

    /** 括号内整段都是推广词/格式/序号（如 "PDF高清" "完结" "全3册"）、或用分隔符连接的推广词。 */
    private static boolean isPromoOnly(String inner) {
        String t = SPACE.matcher(inner.replaceAll("[,，/|+\\-—]", " ")).replaceAll(" ").trim();
        if (t.isEmpty()) return true;
        String[] parts = t.split(" ");
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (PROMO.matcher(p).replaceAll("").trim().isEmpty()) continue;
            if (PROMO.matcher(p).find() && p.length() <= 12) continue; // 如 "PDF高清版" "精校完结"
            return false;
        }
        return true;
    }

    /** 用于比较的折叠形式：小写、只留字母/数字/汉字。 */
    public static String fold(String s) {
        if (s == null) return "";
        String l = s.toLowerCase(java.util.Locale.ROOT);
        StringBuilder sb = new StringBuilder(l.length());
        for (int i = 0; i < l.length(); i++) {
            char c = l.charAt(i);
            if (Character.isLetterOrDigit(c)) sb.append(c);
        }
        return sb.toString();
    }
}
