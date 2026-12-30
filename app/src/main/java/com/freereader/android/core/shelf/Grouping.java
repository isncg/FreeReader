package com.freereader.android.core.shelf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 书架分组排版（纯 Java）：书 + 分组 → 显示行（组头 + 组内书 / 未分组书）。 */
public final class Grouping {

    public static final int ROW_GROUP = 0;
    public static final int ROW_BOOK = 1;

    private Grouping() {
    }

    public static final class Book {
        public final String id;
        public final String title;
        public final long groupId;   // 0 = 未分组
        public final long sortTime;  // 最近阅读/加入时间，用于未分组与分组排序

        public Book(String id, String title, long groupId, long sortTime) {
            this.id = id == null ? "" : id;
            this.title = title == null ? "" : title;
            this.groupId = groupId;
            this.sortTime = sortTime;
        }
    }

    public static final class Group {
        public final long id;
        public final String name;
        public final long createdAt;

        public Group(long id, String name, long createdAt) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.createdAt = createdAt;
        }
    }

    public static final class Row {
        public final int type;
        public final Group group;   // ROW_GROUP
        public final Book book;     // ROW_BOOK
        public final boolean collapsed;
        public final int memberCount;

        private Row(int type, Group group, Book book, boolean collapsed, int memberCount) {
            this.type = type;
            this.group = group;
            this.book = book;
            this.collapsed = collapsed;
            this.memberCount = memberCount;
        }
    }

    /**
     * 展开成显示行：分组在前（按组内最新活动时间倒序），接着是未分组书（按时间倒序）；
     * 组内按书名自然序（第 1 卷 < 第 2 卷 < 第 10 卷）；折叠的组只输出组头。
     */
    public static List<Row> layout(List<Book> books, List<Group> groups, Set<Long> collapsedIds) {
        Set<Long> collapsed = collapsedIds == null ? new HashSet<>() : collapsedIds;
        Map<Long, Group> groupMap = new HashMap<>();
        if (groups != null) {
            for (Group g : groups) groupMap.put(g.id, g);
        }
        Map<Long, List<Book>> members = new HashMap<>();
        List<Book> loose = new ArrayList<>();
        if (books != null) {
            for (Book b : books) {
                if (b.groupId != 0 && groupMap.containsKey(b.groupId)) {
                    members.computeIfAbsent(b.groupId, k -> new ArrayList<>()).add(b);
                } else {
                    loose.add(b);
                }
            }
        }
        loose.sort((a, b) -> Long.compare(b.sortTime, a.sortTime));

        final Map<Long, Long> lastActive = new HashMap<>();
        for (Group g : groupMap.values()) {
            List<Book> list = members.get(g.id);
            if (list != null) {
                list.sort((a, b) -> {
                    int c = naturalCompare(a.title, b.title);
                    if (c != 0) return c;
                    return a.id.compareTo(b.id);
                });
                long max = Long.MIN_VALUE;
                for (Book b : list) max = Math.max(max, b.sortTime);
                lastActive.put(g.id, max);
            } else {
                lastActive.put(g.id, g.createdAt);
            }
        }

        List<Group> ordered = new ArrayList<>(groupMap.values());
        ordered.sort(Comparator
                .comparingLong((Group g) -> lastActive.getOrDefault(g.id, 0L)).reversed()
                .thenComparing(Comparator.comparingLong((Group g) -> g.createdAt).reversed())
                .thenComparingLong(g -> g.id));

        List<Row> rows = new ArrayList<>();
        for (Group g : ordered) {
            List<Book> list = members.getOrDefault(g.id, Collections.emptyList());
            boolean col = collapsed.contains(g.id);
            rows.add(new Row(ROW_GROUP, g, null, col, list.size()));
            if (!col) {
                for (Book b : list) rows.add(new Row(ROW_BOOK, g, b, false, list.size()));
            }
        }
        for (Book b : loose) rows.add(new Row(ROW_BOOK, null, b, false, 0));
        return rows;
    }

    /** 自然序：数字段按数值比较（卷2 < 卷10），字母忽略大小写，其它按字符。 */
    public static int naturalCompare(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        int i = 0, j = 0;
        int la = a.length(), lb = b.length();
        while (i < la && j < lb) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (isDigit(ca) && isDigit(cb)) {
                int si = i, sj = j;
                while (i < la && isDigit(a.charAt(i))) i++;
                while (j < lb && isDigit(b.charAt(j))) j++;
                int ai = si;
                while (ai < i - 1 && a.charAt(ai) == '0') ai++;
                int bj = sj;
                while (bj < j - 1 && b.charAt(bj) == '0') bj++;
                int lena = i - ai, lenb = j - bj;
                if (lena != lenb) return lena < lenb ? -1 : 1;
                for (int k = 0; k < lena; k++) {
                    char x = a.charAt(ai + k), y = b.charAt(bj + k);
                    if (x != y) return x < y ? -1 : 1;
                }
                continue;
            }
            char x = Character.toLowerCase(ca), y = Character.toLowerCase(cb);
            if (x != y) return x < y ? -1 : 1;
            i++;
            j++;
        }
        if (i < la) return 1;
        if (j < lb) return -1;
        return 0;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * 从书名建议分组名：去掉末尾的卷/册编号（第N卷、Vol.N、Vol N、(N)、【N】等），
     * 剥完为空则返回原书名。用于「新建分组」的默认输入。
     */
    public static String suggestGroupName(String title) {
        if (title == null) return "";
        String s = title.trim();
        if (s.isEmpty()) return "";
        while (true) {
            String before = s;
            s = s.replaceAll("(?s)\\s*第\\s*[0-9一二三四五六七八九十百千零两]+\\s*[卷卷册部集回章]\\s*$", "");
            s = s.replaceAll("(?s)\\s*[卷册部集]\\s*[0-9一二三四五六七八九十百千零两]+\\s*$", "");
            s = s.replaceAll("(?i)(?s)\\s*(vol\\.?|volume)\\s*[0-9一二三四五六七八九十百千零两]+\\s*$", "");
            s = s.replaceAll("(?s)\\s*[（(\\[【]\\s*[0-9一二三四五六七八九十百千零两]+\\s*[）)\\]】]\\s*$", "");
            s = s.replaceAll("(?s)\\s+[0-9]{1,3}\\s*$", "");
            s = s.trim();
            if (s.equals(before)) break;
        }
        return s.isEmpty() ? title.trim() : s;
    }

    /** 解析折叠组 id 列表（逗号分隔，来自 Prefs）。 */
    public static Set<Long> parseIds(String csv) {
        Set<Long> out = new HashSet<>();
        if (csv == null || csv.isEmpty()) return out;
        for (String part : csv.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            try {
                out.add(Long.parseLong(p));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    /** 折叠组 id → 逗号分隔字符串（升序，便于持久化与比较）。 */
    public static String joinIds(Set<Long> ids) {
        if (ids == null || ids.isEmpty()) return "";
        List<Long> list = new ArrayList<>(ids);
        Collections.sort(list);
        StringBuilder sb = new StringBuilder();
        for (Long id : list) {
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        return sb.toString();
    }
}
