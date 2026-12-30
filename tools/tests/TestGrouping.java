package com.freereader.android.core.tests;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

import com.freereader.android.core.shelf.Grouping;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 书架分组（Grouping）断言：自然排序 / 行展开 / 折叠 / 建议分组名 / id 解析。 */
public final class TestGrouping {

    private TestGrouping() {
    }

    public static void run() {
        naturalCompare();
        layoutOrder();
        layoutCollapse();
        orphanAndEmpty();
        suggestNames();
        idCsv();
    }

    private static Grouping.Book book(String id, String title, long groupId, long time) {
        return new Grouping.Book(id, title, groupId, time);
    }

    private static void naturalCompare() {
        check(Grouping.naturalCompare("卷1", "卷2") < 0, "卷1 < 卷2");
        check(Grouping.naturalCompare("卷2", "卷10") < 0, "卷2 < 卷10");
        check(Grouping.naturalCompare("第9卷", "第10卷") < 0, "第9卷 < 第10卷");
        check(Grouping.naturalCompare("Vol. 9", "Vol. 10") < 0, "Vol9 < Vol10");
        check(Grouping.naturalCompare("卷10", "卷2") > 0, "卷10 > 卷2");
        eq(Grouping.naturalCompare("卷1", "卷1"), 0, "相同为 0");
        eq(Grouping.naturalCompare("第01卷", "第1卷"), 0, "前导零等价");
        eq(Grouping.naturalCompare("abc", "ABC"), 0, "忽略大小写");
        check(Grouping.naturalCompare("卷1", "卷1 上") < 0, "前缀更短在前");
        check(Grouping.naturalCompare("", "a") < 0, "空串在前");
        eq(Grouping.naturalCompare(null, ""), 0, "null 视为空");
    }

    private static void layoutOrder() {
        // 组 1「轻小说」两卷（时间较早），组 2「系列B」一本（时间最新）；未分组两本
        List<Grouping.Book> books = new ArrayList<>(Arrays.asList(
                book("a", "轻小说 第10卷", 1, 100),
                book("b", "轻小说 第2卷", 1, 300),
                book("c", "轻小说 第1卷", 1, 200),
                book("d", "系列B 第1卷", 2, 900),
                book("e", "散书旧", 0, 50),
                book("f", "散书新", 0, 80)
        ));
        List<Grouping.Group> groups = Arrays.asList(
                new Grouping.Group(1, "轻小说", 10),
                new Grouping.Group(2, "系列B", 20)
        );
        List<Grouping.Row> rows = Grouping.layout(books, groups, null);
        eq(rows.size(), 8, "2 组头 + 6 本书");
        eq(rows.get(0).type, Grouping.ROW_GROUP, "首行是组头");
        eq(rows.get(0).group.name, "系列B", "组按最新活动时间倒序（系列B 900 在前）");
        eq(rows.get(0).memberCount, 1, "系列B 成员 1");
        eq(rows.get(1).type, Grouping.ROW_BOOK, "组头后是书");
        eq(rows.get(1).book.id, "d", "系列B 内是 d");
        eq(rows.get(1).group.name, "系列B", "组内书带组引用");
        eq(rows.get(2).type, Grouping.ROW_GROUP, "第二组头");
        eq(rows.get(2).group.name, "轻小说", "轻小说组第二（成员最新 300）");
        eq(rows.get(2).memberCount, 3, "轻小说 3 本");
        eq(rows.get(3).book.title, "轻小说 第1卷", "组内自然序 1");
        eq(rows.get(4).book.title, "轻小说 第2卷", "组内自然序 2");
        eq(rows.get(5).book.title, "轻小说 第10卷", "组内自然序 10");
        eq(rows.get(6).book.id, "f", "未分组按时间倒序（新在前）");
        check(rows.get(6).group == null, "未分组书无组");
        eq(rows.get(7).book.id, "e", "未分组旧书在后");
    }

    private static void layoutCollapse() {
        List<Grouping.Book> books = Arrays.asList(
                book("a", "书A 卷1", 1, 100),
                book("b", "书A 卷2", 1, 100),
                book("c", "散书", 0, 50)
        );
        List<Grouping.Group> groups = Arrays.asList(new Grouping.Group(1, "书A", 10));
        Set<Long> collapsed = new HashSet<>(Arrays.asList(1L));
        List<Grouping.Row> rows = Grouping.layout(books, groups, collapsed);
        eq(rows.size(), 2, "折叠组只留组头 + 未分组书");
        eq(rows.get(0).type, Grouping.ROW_GROUP, "第一行组头");
        check(rows.get(0).collapsed, "组头标记折叠");
        eq(rows.get(0).memberCount, 2, "折叠时仍显示成员数");
        eq(rows.get(1).book.id, "c", "未分组书仍显示");
    }

    private static void orphanAndEmpty() {
        // 书指向不存在的组 → 当未分组；空组仍输出组头（便于重命名/删除）
        List<Grouping.Book> books = Arrays.asList(book("a", "孤儿书", 99, 100));
        List<Grouping.Group> groups = Arrays.asList(new Grouping.Group(1, "空组", 10));
        List<Grouping.Row> rows = Grouping.layout(books, groups, null);
        eq(rows.size(), 2, "空组头 + 孤儿书");
        eq(rows.get(0).type, Grouping.ROW_GROUP, "空组头");
        eq(rows.get(0).memberCount, 0, "空组成员 0");
        eq(rows.get(0).group.name, "空组", "空组名");
        eq(rows.get(1).type, Grouping.ROW_BOOK, "孤儿书当未分组");
        eq(rows.get(1).book.id, "a", "孤儿书 id");
        eq(Grouping.layout(new ArrayList<>(), new ArrayList<>(), null).size(), 0, "空书架 0 行");
        eq(Grouping.layout(null, null, null).size(), 0, "null 输入 0 行");
    }

    private static void suggestNames() {
        eq(Grouping.suggestGroupName("轻小说 第1卷"), "轻小说", "去 第1卷");
        eq(Grouping.suggestGroupName("轻小说 第12卷"), "轻小说", "去 第12卷");
        eq(Grouping.suggestGroupName("轻小说卷三"), "轻小说", "去 卷三");
        eq(Grouping.suggestGroupName("书名 Vol.3"), "书名", "去 Vol.3");
        eq(Grouping.suggestGroupName("书名 Volume 12"), "书名", "去 Volume 12");
        eq(Grouping.suggestGroupName("书名（2）"), "书名", "去 （2）");
        eq(Grouping.suggestGroupName("书名 [3]"), "书名", "去 [3]");
        eq(Grouping.suggestGroupName("书名 02"), "书名", "去尾数字");
        eq(Grouping.suggestGroupName("书名 第1卷 第2卷"), "书名", "多段重复剥离");
        eq(Grouping.suggestGroupName("普通书名"), "普通书名", "无后缀原样");
        eq(Grouping.suggestGroupName("  带空格  "), "带空格", "trim");
        eq(Grouping.suggestGroupName("第1卷"), "第1卷", "剥空时保留原名");
        eq(Grouping.suggestGroupName(""), "", "空串");
        eq(Grouping.suggestGroupName(null), "", "null");
    }

    private static void idCsv() {
        Set<Long> ids = new HashSet<>(Arrays.asList(3L, 1L, 12L));
        String csv = Grouping.joinIds(ids);
        eq(csv, "1,3,12", "ids 升序拼接");
        Set<Long> back = Grouping.parseIds(csv);
        eq(back.size(), 3, "解析回 3 个");
        check(back.contains(1L) && back.contains(12L) && back.contains(3L), "解析内容正确");
        eq(Grouping.joinIds(new HashSet<>()), "", "空集合空串");
        eq(Grouping.parseIds("").size(), 0, "空串 0 个");
        eq(Grouping.parseIds(null).size(), 0, "null 0 个");
        eq(Grouping.parseIds("2, x ,5,").size(), 2, "忽略非法项");
        eq(Grouping.joinIds(null), "", "null 集合空串");
    }
}
