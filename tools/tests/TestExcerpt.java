package com.freereader.android.core.tests;

import com.freereader.android.core.excerpt.Excerpt;
import com.freereader.android.core.excerpt.ExcerptEditor;
import com.freereader.android.core.excerpt.ExcerptMarkdown;
import com.freereader.android.core.excerpt.ExcerptPage;
import com.freereader.android.core.excerpt.ExcerptParts;
import com.freereader.android.core.excerpt.ExcerptReview;
import com.freereader.android.core.excerpt.ExcerptRules;
import com.freereader.android.core.excerpt.ExcerptStore;
import com.freereader.android.core.util.Json;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.freereader.android.core.tests.TestUtil.check;
import static com.freereader.android.core.tests.TestUtil.eq;

/** 在线阅读摘抄（规则 / 导出 Markdown 出处版权 / 本地存储）断言。 */
public final class TestExcerpt {

    private TestExcerpt() {
    }

    public static void run() {
        rules();
        markdown();
        review();
        File dir = new File(System.getProperty("java.io.tmpdir", "/tmp"),
                "fr-excerpt-" + System.nanoTime());
        try {
            store(dir);
            editing(dir);
            parts(dir);
            chunks(dir);
            pageParas();
        } catch (Exception e) {
            check(false, "excerpt suite threw " + e);
        } finally {
            rmrf(dir);
        }
    }

    private static Excerpt ex(String text, String url, long ts) {
        Excerpt e = new Excerpt();
        e.text = text;
        e.url = url;
        e.createdAt = ts;
        return e;
    }

    private static void rules() {
        // 规范化
        eq(ExcerptRules.normalize("  第一行  \r\n第二行\t\t多  空格\r\n\r\n\r\n\r\n结尾 \n"),
                "第一行\n第二行 多 空格\n\n结尾", "normalize 去空行/统一换行/压空格");
        eq(ExcerptRules.normalize("a\u00A0b\u3000c"), "a b c", "normalize NBSP/全角空格");
        eq(ExcerptRules.normalize(null), "", "normalize null");
        eq(ExcerptRules.normalize("   \n\n  "), "", "normalize 全空白");

        // 校验：空 / 上限 / 超限
        check(!ExcerptRules.validate("").isEmpty(), "validate 空内容拒绝");
        check(!ExcerptRules.validate("   ").isEmpty(), "validate 空白拒绝");
        StringBuilder ok = new StringBuilder();
        for (int i = 0; i < ExcerptRules.MAX_CHARS; i++) ok.append('字');
        eq(ExcerptRules.validate(ok.toString()), "", "validate 正好上限通过");
        String over = ok + "多";
        String err = ExcerptRules.validate(over);
        check(!err.isEmpty(), "validate 超上限拒绝");
        check(err.contains(String.valueOf(ExcerptRules.MAX_CHARS)), "超限提示含上限字数");
        check(err.contains(String.valueOf(ExcerptRules.MAX_CHARS + 1)), "超限提示含当前字数");
        check(err.contains("版权"), "超限提示说明版权");
        eq(ExcerptRules.MAX_CHARS, 600, "单条上限 600 字");

        // 站点解析
        eq(ExcerptRules.siteOf("https://www.example.com:8080/a/b?q=1"), "www.example.com", "siteOf 带端口");
        eq(ExcerptRules.siteOf("http://Example.COM/x"), "example.com", "siteOf 小写");
        eq(ExcerptRules.siteOf("www.foo.com/book/1"), "www.foo.com", "siteOf 无协议兜底");
        eq(ExcerptRules.siteOf(""), "", "siteOf 空");
        eq(ExcerptRules.siteOf(null), "", "siteOf null");

        // 文件名清洗
        eq(ExcerptRules.sanitizeFileName("三体/黑暗 森林:第*一?章"), "三体黑暗 森林第一章",
                "sanitize 去非法字符");
        eq(ExcerptRules.sanitizeFileName("  ..标题..  "), "标题", "sanitize 去首尾点与空白");
        eq(ExcerptRules.sanitizeFileName("a\nb\tc"), "a b c", "sanitize 换行变空格");
        eq(ExcerptRules.sanitizeFileName(""), "", "sanitize 空");
        eq(ExcerptRules.sanitizeFileName("1234567890", 4), "1234", "sanitize 截断");
        eq(ExcerptRules.sanitizeFileName("标题.", 3), "标题", "sanitize 截断后去尾点");
        eq(ExcerptRules.sanitizeFileName("《三体》"), "《三体》", "sanitize 保留中文书名号");

        // 展示名
        Excerpt e = ex("正文", "https://www.example.com/read/1", 1000);
        e.site = "www.example.com";
        eq(ExcerptRules.displayName(e), "www.example.com", "displayName 无书名无标题用站点");
        e.pageTitle = "在线阅读 - 示例";
        eq(ExcerptRules.displayName(e), "在线阅读 - 示例", "displayName 用页面标题");
        e.bookTitle = "三体";
        eq(ExcerptRules.displayName(e), "《三体》", "displayName 用书名");

        // 文件名
        Excerpt f = new Excerpt();
        f.bookTitle = "三体";
        eq(ExcerptRules.fileName(f), "三体-摘抄.md", "fileName 用书名");
        Excerpt g = new Excerpt();
        g.pageTitle = "某书/在线阅读?x=1";
        eq(ExcerptRules.fileName(g), "某书在线阅读x=1-摘抄.md", "fileName 用页面标题并清洗");
        Excerpt h = new Excerpt();
        eq(ExcerptRules.fileName(h), "在线摘抄-摘抄.md", "fileName 全空兜底");
        f.bookTitle = " 三体 ";
        eq(ExcerptRules.fileName(f), "三体-摘抄.md", "fileName 去空白");

        // 来源归组键
        Excerpt k1 = ex("x", " https://example.com/a ", 1);
        eq(ExcerptRules.sourceKey(k1), "https://example.com/a", "sourceKey 用网址");
        Excerpt k2 = ex("x", "", 1);
        k2.pageTitle = "页";
        k2.site = "example.com";
        eq(ExcerptRules.sourceKey(k2), "title:页|example.com", "sourceKey 无网址用标题+站点");
        Excerpt k3 = ex("x", "", 1);
        eq(ExcerptRules.sourceKey(k3), "unknown", "sourceKey 全空");

        // 书分组：有书名时按同一本书归一个来源（分散在多页也进同一份文件）
        Excerpt k4 = ex("x", "https://www.example.com/p1", 1);
        k4.bookTitle = "《三体》";
        eq(ExcerptRules.cleanTitle("《三体》"), "三体", "cleanTitle 去书名号");
        eq(ExcerptRules.cleanTitle(" 《三体》 "), "三体", "cleanTitle 去空白与书名号");
        eq(ExcerptRules.cleanTitle("三体"), "三体", "cleanTitle 原文");
        eq(ExcerptRules.cleanTitle("《三体"), "三体", "cleanTitle 只有左书名号");
        eq(ExcerptRules.cleanTitle(null), "", "cleanTitle null");
        eq(ExcerptRules.sourceKey(k4), "book:三体", "sourceKey 有书名按书分组");
        Excerpt k5 = ex("y", "https://www.example.com/p2", 2);
        k5.bookTitle = "三体";
        eq(ExcerptRules.sourceKey(k5), "book:三体", "sourceKey 不同页同书同键");
        eq(ExcerptRules.displayName(k4), "《三体》", "displayName 书名去重书名号");
        eq(ExcerptRules.fileName(k4), "三体-摘抄.md", "fileName 书名去书名号");
    }

    private static void markdown() {
        Excerpt a1 = ex("第一行\n第二行", "https://www.example.com/read/1", 1000L);
        a1.bookTitle = "三体";
        a1.author = "刘慈欣";
        a1.pageTitle = "三体 在线阅读";
        a1.site = "www.example.com";
        a1.note = "第一章开头";
        Excerpt a2 = ex("后来的一句", "https://www.example.com/read/1", 2000L);
        a2.bookTitle = "三体";
        a2.pageTitle = "三体 在线阅读";
        a2.site = "www.example.com";
        Excerpt b1 = ex("别的来源", "https://other.com/x", 1500L);
        b1.pageTitle = "别的页面";
        b1.site = "other.com";
        java.util.List<Excerpt> all = new java.util.ArrayList<>();
        all.add(a2);
        all.add(b1);
        all.add(a1);

        String md = ExcerptMarkdown.render(a2, all, "2026-12-29 10:00");
        check(md.startsWith("# 摘抄：《三体》\n"), "md 标题用书名");
        check(md.contains("- 书名：三体"), "md 含书名");
        check(md.contains("- 作者：刘慈欣"), "md 含作者");
        check(md.contains("- 网站：www.example.com"), "md 含网站");
        check(md.contains("- 来源页面：\n  - 三体 在线阅读 · https://www.example.com/read/1"),
                "md 含来源页面");
        check(md.contains("- 摘抄时间："), "md 含摘抄时间");
        check(md.contains("- 导出时间：2026-12-29 10:00"), "md 含导出时间");
        check(md.contains("> 版权声明："), "md 含版权声明");
        check(md.contains("个人学习"), "md 版权声明写个人学习用途");
        check(md.contains("归原作者"), "md 版权声明写版权归属");
        check(md.contains("请勿传播"), "md 版权声明写不得传播");
        check(md.contains("## 摘抄 1 · "), "md 有摘抄 1");
        check(md.contains("## 摘抄 2 · "), "md 有摘抄 2");
        check(md.contains("- 出处页面：三体 在线阅读"), "md 条目含出处页面");
        check(md.contains("- 网址：https://www.example.com/read/1"), "md 条目含网址");
        check(md.contains("> 第一行\n> 第二行"), "md 正文按行加引用前缀");
        check(md.contains("备注：第一章开头"), "md 含备注");
        check(md.indexOf("第一行") < md.indexOf("后来的一句"), "md 同来源按时间正序");
        check(!md.contains("别的来源"), "md 不混入其它来源");
        int c1 = md.indexOf("## 摘抄 1");
        int c2 = md.indexOf("## 摘抄 2");
        check(c1 > md.indexOf("版权声明"), "版权声明在正文之前");
        check(c2 > c1, "摘抄编号递增");

        // 同一本书分散在多页：同一份文件、汇总来源页面、每条各记自己的网址
        Excerpt p1 = ex("第一页的文字", "https://www.example.com/p1", 1000L);
        p1.bookTitle = "三体";
        p1.pageTitle = "在线阅读 第一页";
        p1.site = "www.example.com";
        Excerpt p2 = ex("第二页的续文", "https://www.example.com/p2", 2000L);
        p2.bookTitle = "三体";
        p2.pageTitle = "在线阅读 第二页";
        p2.site = "www.example.com";
        java.util.List<Excerpt> multi = java.util.Arrays.asList(p2, p1);
        String mdMulti = ExcerptMarkdown.render(p2, multi, "2026-12-29 10:00");
        check(mdMulti.contains("- 来源页面：\n  - 在线阅读 第一页 · https://www.example.com/p1\n  - 在线阅读 第二页 · https://www.example.com/p2"),
                "多页同书：来源页面列出两页");
        check(mdMulti.contains("## 摘抄 1 · ") && mdMulti.contains("- 网址：https://www.example.com/p1"),
                "多页同书：第 1 条是自己的网址");
        check(mdMulti.contains("## 摘抄 2 · ") && mdMulti.contains("- 网址：https://www.example.com/p2"),
                "多页同书：第 2 条是自己的网址");
        check(mdMulti.indexOf("第一页的文字") < mdMulti.indexOf("第二页的续文"), "多页同书：按时间正序");

        // 缺失出处用占位
        Excerpt bare = ex("只有正文", "", 3000L);
        String md2 = ExcerptMarkdown.render(bare, null, "");
        check(md2.contains("- 书名：（未注明）"), "md 缺书名占位");
        check(md2.contains("- 作者：（未注明）"), "md 缺作者占位");
        check(md2.contains("- 来源页面：\n  - （未注明）"), "md 缺来源页面占位");
        check(md2.contains("- 网址：（未注明）"), "md 条目缺网址占位");
        check(md2.contains("# 摘抄：在线摘抄"), "md 缺元数据标题兜底");
        check(md2.contains("> 版权声明："), "md 兜底也带版权声明");
        check(md2.contains("- 导出时间："), "md 导出时间为空时自动填当前时间");

        // 同名不同来源（无书名，页面标题相同、网址不同）→ 文件名消歧
        Excerpt x = ex("x", "https://a.com/1", 1L);
        x.pageTitle = "同名页";
        x.site = "a.com";
        Excerpt y = ex("y", "https://b.com/2", 2L);
        y.pageTitle = "同名页";
        y.site = "b.com";
        java.util.List<Excerpt> both = java.util.Arrays.asList(x, y);
        String nx = ExcerptMarkdown.exportFileName(x, both);
        String ny = ExcerptMarkdown.exportFileName(y, both);
        eq(ExcerptMarkdown.exportFileName(x, java.util.Collections.singletonList(x)), "同名页-摘抄.md",
                "无重名用普通文件名");
        check(nx.startsWith("同名页-摘抄-") && nx.endsWith(".md"), "重名加哈希后缀");
        check(ny.startsWith("同名页-摘抄-") && ny.endsWith(".md"), "重名另一方也加哈希");
        check(!nx.equals(ny), "两个来源文件名不同");
        eq(nx.length(), "同名页-摘抄-".length() + 4 + 3, "哈希 4 位 + .md");
        eq(ExcerptMarkdown.shortHash("abc").length(), 4, "shortHash 4 位");
        eq(ExcerptMarkdown.shortHash("abc"), ExcerptMarkdown.shortHash("abc"), "shortHash 稳定");
        check(!ExcerptMarkdown.shortHash("abc").equals(ExcerptMarkdown.shortHash("abd")), "shortHash 区分不同输入");
    }

    private static void review() {
        Excerpt a1 = ex("第一段正文", "https://www.example.com/p1", 1000L);
        a1.pageTitle = "在线阅读 第一页";
        a1.bookTitle = "《三体》";
        a1.author = "刘慈欣";
        a1.site = "www.example.com";
        Excerpt a2 = ex("第二段的续写", "https://www.example.com/p2", 2000L);
        a2.pageTitle = "在线阅读 第二页";
        a2.bookTitle = "三体";
        a2.author = "刘慈欣";
        a2.site = "www.example.com";
        Excerpt b1 = ex("别的书摘抄", "https://other.com/x", 1500L);
        b1.pageTitle = "别的页面";
        b1.site = "other.com";
        java.util.List<Excerpt> all = java.util.Arrays.asList(a2, b1, a1);

        // 文件清单
        String list = ExcerptReview.listJson(all);
        Object lr = Json.parse(list);
        eq(Json.firstString(lr, "total"), "2", "review 列表文件数");
        check(list.contains("\"file\":\"三体-摘抄.md\""), "review 列表文件名");
        check(list.contains("\"book\":\"三体\""), "review 列表书名去书名号");
        check(list.contains("\"author\":\"刘慈欣\""), "review 列表作者");
        check(list.contains("\"count\":2"), "review 列表条数");
        check(list.contains("\"chars\":11"), "review 列表字数（5+6=11）");
        check(list.contains("https://www.example.com/p1") && list.contains("https://www.example.com/p2"),
                "review 列表汇总网址");
        check(list.contains("https://other.com/x"), "review 列表含另一来源");
        check(ExcerptReview.listJson(null).contains("\"total\":0"), "review 空存储");

        // 回看某份文件（按书名，书名带《》也能匹配）
        String read = ExcerptReview.readJson(all, "《三体》", 0);
        check(read.contains("\"ok\":true"), "review 读文件 ok");
        check(read.contains("\"file\":\"三体-摘抄.md\""), "review 读文件文件名");
        check(read.contains("\"count\":2"), "review 读文件条数");
        check(read.contains("\"index\":1") && read.contains("第一段正文"), "review 条目 1");
        check(read.contains("\"index\":2") && read.contains("第二段的续写"), "review 条目 2");
        check(read.indexOf("第一段正文") < read.indexOf("第二段的续写"), "review 条目按时间正序");
        check(read.contains("## 摘抄 1") && read.contains("版权声明"), "review 带文件 markdown 内容");
        check(read.contains("https://www.example.com/p2"), "review markdown 含第二页网址");
        check(!read.contains("别的书摘抄"), "review 不混入别的来源");
        check(read.contains("\"shown\":2"), "review shown");

        // 选择器：文件名 / 部分匹配 / 网址
        check(ExcerptReview.readJson(all, "三体-摘抄.md", 0).contains("\"ok\":true"), "review 文件名选择");
        check(ExcerptReview.readJson(all, "三体", 0).contains("\"ok\":true"), "review 部分匹配");
        check(ExcerptReview.readJson(all, "https://other.com/x", 0).contains("别的书摘抄"), "review 网址选择");

        // 单条读取
        String one = ExcerptReview.readJson(all, "三体", 2);
        check(one.contains("\"entry\"") && one.contains("第二段的续写"), "review 单条读取");
        check(!one.contains("第一段正文"), "review 单条只含目标条目");
        check(one.contains("\"count\":2"), "review 单条带总条数");

        // 越界 / 没找到 / 空选择器
        String bad = ExcerptReview.readJson(all, "三体", 5);
        check(bad.contains("\"ok\":false") && bad.contains("第 5 条不存在"), "review 单条越界");
        String miss = ExcerptReview.readJson(all, "不存在的书", 0);
        check(miss.contains("\"ok\":false") && miss.contains("没有找到"), "review 没找到");
        check(ExcerptReview.readJson(all, "", 0).contains("\"files\""), "review 空选择器列文件");

        // 条目太多时按预算截断并提示用 index 读单条
        java.util.List<Excerpt> many = new java.util.ArrayList<>();
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < 600; i++) t.append('字');
        for (int i = 0; i < 20; i++) {
            Excerpt e = ex("第" + i + "条" + t, "https://many.com/p", 1000L + i);
            e.pageTitle = "很多条";
            e.site = "many.com";
            many.add(e);
        }
        String manyJson = ExcerptReview.readJson(many, "很多条", 0);
        check(manyJson.contains("\"count\":20"), "review 很多条 count");
        Object mr = Json.parse(manyJson);
        int shown = (int) Double.parseDouble(Json.firstString(mr, "shown"));
        check(shown > 0 && shown < 20, "review 很多条按预算截断 shown=" + shown);
        check(manyJson.contains("read_excerpts"), "review 截断时提示用 index 读");
        String last = ExcerptReview.readJson(many, "很多条", 20);
        check(last.contains("\"ok\":true") && last.contains("第19条"), "review 可按 index 读最后一条");
    }

    private static void store(File dir) {
        ExcerptStore store = new ExcerptStore(dir);
        eq(store.list().size(), 0, "store 空");

        Excerpt a1 = ex("  第一段  \r\n第二行 ", "https://www.example.com/a", 1000L);
        a1.bookTitle = "三体";
        a1.author = "刘慈欣";
        a1.note = "备注一";
        a1.pageTitle = "示例页";
        check(store.add(a1), "store 新增 a1");
        check(!a1.id.isEmpty(), "store 自动生成 id");
        eq(a1.site, "www.example.com", "store 自动填 site");
        eq(a1.text, "第一段\n第二行", "store 规范化正文");

        Excerpt a2 = ex("第二段", "https://www.example.com/a", 2000L);
        a2.bookTitle = "三体";
        check(store.add(a2), "store 新增 a2");
        Excerpt b1 = ex("另一个来源", "https://other.com/b", 1500L);
        check(store.add(b1), "store 新增 b1");

        List<Excerpt> all = store.list();
        eq(all.size(), 3, "store 共 3 条");
        eq(all.get(0).text, "第二段", "store 新的在前");
        eq(all.get(1).text, "另一个来源", "store 按时间倒序 2");
        eq(all.get(2).text, "第一段\n第二行", "store 按时间倒序 3");
        eq(store.forSource("book:三体").size(), 2, "forSource 按书分组（两页同书）");
        eq(store.forSource("https://other.com/b").size(), 1, "forSource 无书名按网址分组");
        eq(ExcerptStore.sourceKey(a1), "book:三体", "store.sourceKey 委托规则");

        // 去重查询：同来源 + 相同正文（规范化后）才算重复
        check(store.findByText("book:三体", "第一段\n第二行") != null, "findByText 命中");
        check(store.findByText("book:三体", "  第一段  \r\n第二行 ") != null, "findByText 规范化后命中");
        check(store.findByText("https://other.com/b", "第一段\n第二行") == null, "findByText 不同来源不算");
        check(store.findByText("book:三体", "别的正文") == null, "findByText 正文不同不算");
        check(store.findByText("book:三体", "  ") == null, "findByText 空正文不算");

        // 超限/空拒绝
        StringBuilder big = new StringBuilder();
        for (int i = 0; i <= ExcerptRules.MAX_CHARS; i++) big.append('字');
        Excerpt over = ex(big.toString(), "https://x.com", 3000L);
        check(!store.add(over), "store 拒绝超限摘抄");
        check(!store.add(ex("   ", "https://x.com", 3000L)), "store 拒绝空摘抄");
        eq(store.list().size(), 3, "拒绝后数量不变");

        // 同一毫秒两条也能区分 id
        Excerpt s1 = ex("同时一", "https://t.com/1", 5000L);
        Excerpt s2 = ex("同时二", "https://t.com/2", 5000L);
        check(store.add(s1) && store.add(s2), "store 同毫秒新增两条");
        check(!s1.id.equals(s2.id), "store 同毫秒 id 不重复");

        // 重新打开：字段往返
        ExcerptStore reloaded = new ExcerptStore(dir);
        List<Excerpt> persisted = reloaded.list();
        eq(persisted.size(), 5, "store 落盘重读 5 条");
        Excerpt r = reloaded.forSource("book:三体").get(1);
        eq(r.bookTitle, "三体", "往返书名");
        eq(r.author, "刘慈欣", "往返作者");
        eq(r.note, "备注一", "往返备注");
        eq(r.pageTitle, "示例页", "往返页面标题");
        eq(r.url, "https://www.example.com/a", "往返网址");
        eq(r.site, "www.example.com", "往返网站");
        eq(r.createdAt, 1000L, "往返时间");

        // 删除
        check(reloaded.delete(a1.id), "store 删除");
        check(!reloaded.delete("不存在"), "store 删除不存在返回 false");
        eq(reloaded.list().size(), 4, "store 删除后 4 条");
        eq(reloaded.forSource("book:三体").size(), 1, "store 删除后来源剩 1 条");

        // 按 id 查询
        check(reloaded.findById(a2.id) != null && reloaded.findById(a2.id).text.equals("第二段"), "findById 命中");
        check(reloaded.findById("不存在") == null, "findById 未命中");

        // 书名归一化：加《》与不加算同一本书
        Excerpt s3 = ex("书名号测试", "https://t.com/3", 5500L);
        s3.bookTitle = "《红楼梦》";
        check(store.add(s3), "store 新增书名带书名号");
        eq(s3.bookTitle, "红楼梦", "store 归一化书名（去书名号）");
        eq(ExcerptRules.sourceKey(s3), "book:红楼梦", "store 归一化后的分组键");

        // 损坏文件当空处理，不抛异常且还能继续写
        try {
            File f = new File(dir, "excerpts.json");
            FileOutputStream out = new FileOutputStream(f);
            out.write("{broken".getBytes(StandardCharsets.UTF_8));
            out.close();
        } catch (Exception e) {
            check(false, "写坏文件失败 " + e);
        }
        ExcerptStore broken = new ExcerptStore(dir);
        eq(broken.list().size(), 0, "store 损坏文件当空");
        check(broken.add(ex("恢复后", "https://r.com", 6000L)), "store 损坏后可继续写");
        eq(broken.list().size(), 1, "store 恢复后 1 条");

        // 上限：超过 MAX_EXCERPTS 丢最旧的
        File capDir = new File(dir, "cap");
        ExcerptStore cap = new ExcerptStore(capDir);
        for (int i = 0; i < ExcerptStore.MAX_EXCERPTS + 3; i++) {
            Excerpt e = ex("第" + i + "条", "https://cap.com/same", 10000L + i);
            cap.add(e);
        }
        List<Excerpt> capped = cap.list();
        eq(capped.size(), ExcerptStore.MAX_EXCERPTS, "store 上限裁剪");
        eq(capped.get(0).text, "第" + (ExcerptStore.MAX_EXCERPTS + 2) + "条", "store 保留最新的");
        eq(capped.get(capped.size() - 1).text, "第3条", "store 丢掉最旧的 3 条");
    }

    private static void editing(File dir) throws Exception {
        ExcerptStore store = new ExcerptStore(new File(dir, "edit"));
        Excerpt a1 = ex("第一页的半句", "https://www.example.com/p1", 1000L);
        a1.bookTitle = "三体";
        a1.author = "刘慈欣";
        a1.pageTitle = "第一页";
        check(store.add(a1), "editor 准备 a1");
        Excerpt a2 = ex("另一段", "https://www.example.com/p2", 2000L);
        a2.bookTitle = "三体";
        a2.pageTitle = "第二页";
        check(store.add(a2), "editor 准备 a2");

        // 跨页续抄：append 到第 1 条末尾（不自动加分隔符）
        ExcerptEditor.Result r = ExcerptEditor.apply(store, "三体", 1, null, "，接下一页的半句。", null, false);
        check(r.ok, "editor append ok");
        eq(r.remaining, 2, "editor remaining");
        eq(r.sourceKey, "book:三体", "editor sourceKey");
        Excerpt got = store.findById(a1.id);
        eq(got.text, "第一页的半句，接下一页的半句。", "editor append 直接拼接");
        eq(got.createdAt, 1000L, "editor 保留原时间");
        check(got.updatedAt > 0, "editor updatedAt");

        // append 可以用换行开头接成新行
        r = ExcerptEditor.apply(store, "三体", 1, null, "\n第二行", null, false);
        check(r.ok, "editor append newline ok");
        eq(store.findById(a1.id).text, "第一页的半句，接下一页的半句。\n第二行", "editor append 带换行");

        // text 整段改写 + note
        r = ExcerptEditor.apply(store, "三体", 2, "改写后的第二段", null, "备注二", false);
        check(r.ok, "editor text replace ok");
        Excerpt g2 = store.findById(a2.id);
        eq(g2.text, "改写后的第二段", "editor 替换正文");
        eq(g2.note, "备注二", "editor 改备注");
        eq(g2.createdAt, 2000L, "editor 替换保留时间（顺序不变）");

        // 只改备注（用文件名选择器）
        r = ExcerptEditor.apply(store, "三体-摘抄.md", 2, null, null, "新备注", false);
        check(r.ok, "editor 只改备注 ok");
        eq(store.findById(a2.id).note, "新备注", "editor 只改备注生效");
        eq(store.findById(a2.id).text, "改写后的第二段", "editor 只改备注不动正文");

        // 没有要修改的内容
        r = ExcerptEditor.apply(store, "三体", 1, null, null, null, false);
        check(!r.ok && r.error.contains("没有要修改的内容"), "editor 空修改报错");
        // 索引越界 / 书不存在
        r = ExcerptEditor.apply(store, "三体", 9, null, null, "x", false);
        check(!r.ok && r.error.contains("第 9 条不存在"), "editor 越界报错");
        r = ExcerptEditor.apply(store, "没这本书", 1, null, null, "x", false);
        check(!r.ok && r.error.contains("没有找到"), "editor 书不存在报错");

        // 会话（摘抄任务）区分：不同会话文件名/目录不同
        eq(ExcerptRules.sessionKey(""), "default", "sessionKey 空 = default");
        eq(ExcerptRules.sessionKey("1798549777518"), "1798549777518", "sessionKey 数字原样");
        eq(ExcerptRules.sessionKey("a/b c"), "abc", "sessionKey 清洗非法字符");
        eq(ExcerptRules.sessionTag(""), "", "sessionTag 空为空串");
        String tag1 = ExcerptRules.sessionTag("1798549777518");
        check(tag1.matches("\\d{8}-\\d{6}"), "sessionTag 毫秒时间戳 → yyyyMMdd-HHmmss got=" + tag1);
        String tag2 = ExcerptRules.sessionTag("1798549897518");
        check(!tag1.equals(tag2), "不同毫秒时间戳标签不同");
        eq(ExcerptRules.sessionTag("abc-def"), "abc-def", "sessionTag 非时间戳用短串");
        eq(ExcerptRules.sessionTag("a/b:c"), "abc", "sessionTag 清洗非法字符");
        check(ExcerptRules.sessionTag("!!!").length() == 4, "sessionTag 全非法字符用 4 位哈希");
        eq(ExcerptRules.safeTag("20261229-211000"), "20261229-211000", "safeTag 保留合法标签");
        eq(ExcerptRules.safeTag("a/b c"), "abc", "safeTag 清洗");

        Excerpt se1 = ex("第一会话摘抄", "https://www.example.com/p1", 3000L);
        se1.bookTitle = "三体";
        se1.session = ExcerptRules.sessionTag("1798549777518");
        Excerpt se2 = ex("第二会话摘抄", "https://www.example.com/p1", 4000L);
        se2.bookTitle = "三体";
        se2.session = ExcerptRules.sessionTag("1798549877654");
        check(ExcerptRules.fileName(se1).matches("三体-\\d{8}-\\d{6}-摘抄\\.md"), "fileName 带会话标签 got=" + ExcerptRules.fileName(se1));
        check(!ExcerptRules.fileName(se1).equals(ExcerptRules.fileName(se2)), "不同会话同书文件名不同");
        Excerpt plain = ex("无会话摘抄", "https://www.example.com/p3", 5000L);
        plain.bookTitle = "三体";
        eq(ExcerptRules.fileName(plain), "三体-摘抄.md", "无会话文件名保持旧格式");
        String mdS = ExcerptMarkdown.render(se1, java.util.Collections.singletonList(se1), "2026-12-29 21:00");
        check(mdS.contains("- 摘抄会话：" + se1.session), "摘抄 md 头部有会话标签");
        check(!mdS.contains(se2.text), "摘抄 md 不混入其它会话条目");
        check(!ExcerptMarkdown.render(plain, java.util.Collections.singletonList(plain), "t").contains("摘抄会话"), "无会话不写会话行");
        eq(ExcerptMarkdown.copyFileName("三体", se1.session), "三体-抄录-" + se1.session + ".md", "copyFileName 带会话标签");
        eq(ExcerptMarkdown.copyFileName("三体", ""), "三体-抄录.md", "copyFileName 无会话旧格式");

        // 分段抄录：按会话分目录 + 旧版未分会话目录 adoptLegacy
        File pRoot = new File(dir, "session-parts");
        ExcerptParts legacy = new ExcerptParts(pRoot);
        legacy.append("旧书", "", "旧版未分会话的一段。", "", "", "", "text", 0);
        File sessionRoot = new File(pRoot, "1798549777518");
        ExcerptParts.adoptLegacy(pRoot, sessionRoot, "旧书");
        check(new File(new File(sessionRoot, "旧书"), "meta.json").isFile(), "adoptLegacy 把旧分段搬进会话目录");
        check(!new File(pRoot, "旧书").isDirectory(), "adoptLegacy 旧目录已移走");
        eq(new ExcerptParts(sessionRoot).readPart("旧书", 1), "旧版未分会话的一段。", "adoptLegacy 内容完整");
        // 目标已存在不覆盖
        ExcerptParts.adoptLegacy(pRoot, sessionRoot, "旧书");
        eq(new ExcerptParts(sessionRoot).readPart("旧书", 1), "旧版未分会话的一段。", "adoptLegacy 重复调用不覆盖");
        // 同 rooted 时 no-op
        ExcerptParts.adoptLegacy(sessionRoot, sessionRoot, "旧书");
        eq(new ExcerptParts(sessionRoot).readPart("旧书", 1), "旧版未分会话的一段。", "adoptLegacy 同目录 no-op");
        // 两个会话各自的整书抄录互不影响
        File partsBase = new File(dir, "session2-parts");
        ExcerptParts psA = new ExcerptParts(new File(partsBase, ExcerptRules.sessionKey("1798549777518")));
        ExcerptParts psB = new ExcerptParts(new File(partsBase, ExcerptRules.sessionKey("1798549877654")));
        psA.append("三体", "", "会话 A 第一段。", "", "https://x.test/1", "x.test", "page", 0);
        psB.append("三体", "", "会话 B 第一段。", "", "https://x.test/1", "x.test", "page", 0);
        eq(psA.parts("三体").size(), 1, "会话 A 1 段");
        eq(psB.parts("三体").size(), 1, "会话 B 1 段");
        eq(psA.readPart("三体", 1), "会话 A 第一段。", "会话 A 内容不串");
        eq(psB.readPart("三体", 1), "会话 B 第一段。", "会话 B 内容不串");
        ExcerptParts.Notebook nbT = psA.load("三体");
        String mdBookTag = ExcerptMarkdown.renderBookCopy(nbT, psA.parts("三体"), "正文", "2026-12-29 21:10", ExcerptRules.sessionTag("1798549777518"));
        check(mdBookTag.contains("- 摘抄会话：" + ExcerptRules.sessionTag("1798549777518")), "抄录 md 头部有会话标签");
        check(ExcerptMarkdown.renderBookCopy(nbT, psA.parts("三体"), "正文", "t").indexOf("摘抄会话") < 0, "抄录 md 无会话不写会话行");

        // ExcerptStore 持久化 session 字段
        File sesDir = new File(dir, "session-store");
        ExcerptStore sesStore = new ExcerptStore(sesDir);
        check(sesStore.add(se1), "session store add");
        eq(sesStore.list().get(0).session, se1.session, "store 往返保留 session");
        ExcerptStore reload = new ExcerptStore(sesDir);
        eq(reload.list().get(0).session, se1.session, "store 重新加载 session 仍在");

        // 版权上限：改写/追加后超过 600 字被拒且正文不变
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < ExcerptRules.MAX_CHARS + 1; i++) big.append('字');
        r = ExcerptEditor.apply(store, "三体", 2, big.toString(), null, null, false);
        check(!r.ok && r.error.contains("不符合要求") && r.error.contains("600"), "editor text 超长拒绝");
        StringBuilder appendBig = new StringBuilder();
        for (int i = 0; i < ExcerptRules.MAX_CHARS; i++) appendBig.append('字');
        r = ExcerptEditor.apply(store, "三体", 2, null, appendBig.toString(), null, false);
        check(!r.ok && r.error.contains(String.valueOf(ExcerptRules.MAX_CHARS)), "editor append 超长拒绝");
        eq(store.findById(a2.id).text, "改写后的第二段", "editor 拒绝后正文不变");

        // 删除某条
        r = ExcerptEditor.apply(store, "三体", 2, null, null, null, true);
        check(r.ok && r.deleted, "editor delete ok");
        eq(r.remaining, 1, "editor 删除后剩 1 条");
        check(store.findByText("book:三体", "改写后的第二段") == null, "editor 删除后查不到");
        eq(store.findById(a1.id).text, "第一页的半句，接下一页的半句。\n第二行", "editor 删第 2 条不影响第 1 条");
        // 删除最后一条
        r = ExcerptEditor.apply(store, "三体", 1, null, null, null, true);
        check(r.ok && r.remaining == 0, "editor 删除最后一条");
        eq(store.list().size(), 0, "editor 全部删除");
    }

    private static void parts(File dir) throws Exception {
        File root = new File(dir, "parts");
        ExcerptParts store = new ExcerptParts(root);
        eq(ExcerptParts.bookKey("《三体》"), "三体", "bookKey 去书名号");
        eq(ExcerptParts.bookKey("   "), "untitled", "bookKey 空兜底");
        check(ExcerptParts.partTextProblem("").contains("空"), "partText 空拒绝");
        check(ExcerptParts.partTextProblem("   ").contains("空"), "partText 空白拒绝");
        StringBuilder big = new StringBuilder();
        for (int i = 0; i <= ExcerptParts.MAX_PART_CHARS; i++) big.append('字');
        check(ExcerptParts.partTextProblem(big.toString()).contains(String.valueOf(ExcerptParts.MAX_PART_CHARS)),
                "partText 超长拒绝");
        eq(ExcerptParts.partTextProblem("正常一段"), "", "partText 正常通过");
        eq(store.parts("三体").size(), 0, "parts 初始为空");
        eq(store.nextSeq("三体"), 1, "nextSeq 1");
        check(store.load("三体") == null, "load 不存在返回 null");

        // 页面分段：同页连续 offset
        ExcerptParts.PartMeta p1 = store.append("三体", "刘慈欣", "第一页第一段。", "第1页",
                "https://www.example.com/p1", "www.example.com", "page", 0);
        eq(p1.seq, 1, "part seq 1");
        eq(p1.chars, 7, "part chars");
        eq(p1.kind, "page", "part kind page");
        eq(store.nextSeq("三体"), 2, "nextSeq 2");
        ExcerptParts.PartMeta p2 = store.append("《三体》", "", "第一页第二段。", "第1页",
                "https://www.example.com/p1", "www.example.com", "page", 7);
        eq(p2.seq, 2, "part seq 2（书名带《》归同一本）");
        store.append("三体", "", "第二页内容。", "第2页", "https://www.example.com/p2", "www.example.com", "page", 0);
        store.append("三体", "", "  手动的一段。  ", "第2页", "https://www.example.com/p2", "www.example.com", "text", 0);

        ExcerptParts.Notebook nb = store.load("三体");
        eq(nb.parts.size(), 4, "notebook 4 段");
        eq(nb.author, "刘慈欣", "notebook 保留作者");
        eq(nb.totalChars(), 26, "notebook 总字数 7+7+6+6");
        check(nb.complete(), "notebook 齐全");
        check(nb.missingSeqs().isEmpty(), "notebook 无缺段");
        eq(nb.mergedAt, 0, "未合并");
        eq(store.readPart("三体", 2), "第一页第二段。", "readPart");
        eq(store.readPart("三体", 9), null, "readPart 不存在");
        eq(store.readPart("三体", 4), "手动的一段。", "kind=text 规范化后存储");
        check(new File(new File(root, "三体"), "001.txt").isFile(), "每段单独一个文件 001.txt");
        check(new File(new File(root, "三体"), "meta.json").isFile(), "meta.json 存在");

        // 状态与列表 JSON
        String st = ExcerptParts.statusJson(store, "《三体》");
        check(st.contains("\"parts\":4") && st.contains("\"complete\":true") && st.contains("\"missing\":[]"),
                "status 齐全");
        check(st.contains("\"nextSeq\":5") && st.contains("excerpt_merge"), "status 提示合并");
        check(st.contains("\"seq\":1") && st.contains("\"page\":\"第1页\""), "status 分段清单");
        String ls = ExcerptParts.listJson(store);
        check(ls.contains("\"total\":1") && ls.contains("三体") && ls.contains("\"parts\":4"), "listJson");
        check(!ls.contains("没有分段抄录"), "listJson 非空不给空提示");
        check(ExcerptParts.statusJson(store, "没有的书").contains("\"parts\":0"), "status 不存在的书");
        check(ExcerptParts.listJson(new ExcerptParts(new File(dir, "empty-parts"))).contains("\"total\":0"),
                "listJson 空");

        // 合并：同页相邻 offset 无缝拼接；不同页 / 手动段之间空行分隔
        ExcerptParts.MergeResult r = store.merge("三体", 0, 0);
        check(r.ok, "merge ok");
        eq(r.parts, 4, "merge parts");
        eq(r.chars, 26, "merge chars");
        String expect = "第一页第一段。第一页第二段。\n\n第二页内容。\n\n手动的一段。";
        eq(r.text, expect, "merge 拼接规则");
        eq(store.mergedText("三体"), expect, "mergedText 落盘");
        check(store.load("三体").mergedAt > 0, "merge 记 mergedAt");
        check(store.load("三体").mergedChars == expect.length(), "merge 记 mergedChars");
        check(ExcerptParts.statusJson(store, "三体").contains("\"merged\":true"), "status 显示已合并");

        // 期望段数 / 字数核对
        ExcerptParts.MergeResult r2 = store.merge("三体", 0, 5);
        check(!r2.ok && r2.error.contains("段数不符") && r2.error.contains("期望 5 段"), "merge expected_parts 不符");
        ExcerptParts.MergeResult r3 = store.merge("三体", 999, 0);
        check(!r3.ok && r3.error.contains("字数不符") && r3.error.contains("999"), "merge expected_chars 不符");
        ExcerptParts.MergeResult r4 = store.merge("三体", 26, 4);
        check(r4.ok, "merge 期望值一致通过");

        // 整书抄录 Markdown
        ExcerptParts.Notebook nbM = store.load("三体");
        String md = ExcerptMarkdown.renderBookCopy(nbM, store.parts("三体"), r.text, "2026-12-29 10:00");
        check(md.startsWith("# 摘抄：《三体》\n"), "copy md 标题");
        check(md.contains("- 书名：三体") && md.contains("- 作者：刘慈欣"), "copy md 书名作者");
        check(md.contains("- 网站：www.example.com"), "copy md 网站");
        check(md.contains("  - 第1页 · https://www.example.com/p1"), "copy md 来源页 1");
        check(md.contains("  - 第2页 · https://www.example.com/p2"), "copy md 来源页 2");
        check(md.contains("- 分段：4 段，共 26 字"), "copy md 分段统计");
        check(md.contains("- 导出时间：2026-12-29 10:00"), "copy md 导出时间");
        check(md.contains("> 版权声明：") && md.contains("请勿传播"), "copy md 版权声明");
        check(md.contains("---\n\n" + expect + "\n"), "copy md 正文");
        eq(ExcerptMarkdown.copyFileName("《三体》"), "三体-抄录.md", "copyFileName");
        eq(ExcerptMarkdown.copyFileName(""), "在线摘抄-抄录.md", "copyFileName 兜底");

        // 追加新分段后 mergedAt 复位（要重新合并）
        store.append("三体", "", "新的一段。", "第2页", "https://www.example.com/p2", "www.example.com", "text", 0);
        check(store.load("三体").mergedAt == 0, "append 后需重新合并");
        ExcerptParts.MergeResult r5 = store.merge("三体", 0, 0);
        check(r5.ok && r5.parts == 5, "追加后重新合并 5 段");
        check(r5.text.endsWith("\n\n新的一段。"), "追加段落在末尾");

        // 超长分段拒绝
        try {
            store.append("三体", "", big.toString(), "", "", "", "text", 0);
            check(false, "append 超长应抛异常");
        } catch (IllegalArgumentException e) {
            check(e.getMessage().contains("最多"), "append 超长提示");
        }

        // 缺段：meta 记录 1,3（缺 2）
        File gapDir = new File(root, "缺段书");
        writeText(new File(gapDir, "001.txt"), "甲");
        writeText(new File(gapDir, "003.txt"), "丙");
        writeText(new File(gapDir, "meta.json"), "{\"book\":\"缺段书\",\"author\":\"\",\"createdAt\":1,\"updatedAt\":2,"
                + "\"mergedAt\":0,\"mergedChars\":0,\"parts\":["
                + "{\"seq\":1,\"chars\":1,\"kind\":\"text\",\"offset\":0,\"pageTitle\":\"\",\"url\":\"\",\"site\":\"\",\"createdAt\":1},"
                + "{\"seq\":3,\"chars\":1,\"kind\":\"text\",\"offset\":0,\"pageTitle\":\"\",\"url\":\"\",\"site\":\"\",\"createdAt\":3}]}");
        ExcerptParts store2 = new ExcerptParts(root);
        eq(store2.missing("缺段书").size(), 1, "missing 1 段");
        eq(store2.missing("缺段书").get(0), 2, "missing 是第 2 段");
        check(!store2.complete("缺段书"), "缺段 complete=false");
        ExcerptParts.MergeResult rg = store2.merge("缺段书", 0, 0);
        check(!rg.ok && rg.error.contains("缺第 2 段") && rg.missing.contains(2), "merge 缺段报错并列出缺段");
        check(ExcerptParts.statusJson(store2, "缺段书").contains("\"complete\":false"), "status 缺段");
        check(ExcerptParts.statusJson(store2, "缺段书").contains("补"), "status 提示补齐");
        // 补上第 2 段（seq 自动按 existing 顺延？——直接 append 会变成 seq=4；真实流程里缺段只会来自 meta 损坏，
        // 但 missing 检测要能报出「第 2 段」这一缺口即可）

        // 段文件缺失：meta 有第 1、2 段，但 002.txt 不在
        File missFileDir = new File(root, "丢文件书");
        writeText(new File(missFileDir, "001.txt"), "一");
        writeText(new File(missFileDir, "meta.json"), "{\"book\":\"丢文件书\",\"author\":\"\",\"createdAt\":1,\"updatedAt\":2,"
                + "\"mergedAt\":0,\"mergedChars\":0,\"parts\":["
                + "{\"seq\":1,\"chars\":1,\"kind\":\"text\",\"offset\":0,\"pageTitle\":\"\",\"url\":\"\",\"site\":\"\",\"createdAt\":1},"
                + "{\"seq\":2,\"chars\":1,\"kind\":\"text\",\"offset\":0,\"pageTitle\":\"\",\"url\":\"\",\"site\":\"\",\"createdAt\":2}]}");
        ExcerptParts.MergeResult rm = new ExcerptParts(root).merge("丢文件书", 0, 0);
        check(!rm.ok && rm.error.contains("第 2 段的文件缺失"), "merge 段文件丢失报错");

        // 不存在的书合并报错
        ExcerptParts.MergeResult rn = store.merge("不存在的书", 0, 0);
        check(!rn.ok && rn.error.contains("还没有"), "merge 无分段报错");
    }

    private static void chunks(File dir) throws Exception {
        int max = ExcerptParts.MAX_PART_CHARS;
        // splitChunks：空/null
        check(ExcerptParts.splitChunks("", max).isEmpty(), "chunks 空文本");
        check(ExcerptParts.splitChunks(null, max).isEmpty(), "chunks null");
        // 无标点硬切：每块 ≤ max，不丢字
        StringBuilder raw = new StringBuilder();
        for (int i = 0; i < max * 2 + 500; i++) raw.append('字');
        java.util.List<String> hs = ExcerptParts.splitChunks(raw.toString(), max);
        eq(hs.size(), 3, "chunks 硬切 3 块");
        eq(hs.get(0).length(), max, "chunks 硬切块 1 = max");
        eq(hs.get(1).length(), max, "chunks 硬切块 2 = max");
        eq(hs.get(2).length(), 500, "chunks 硬切块 3 = 余数");
        StringBuilder join = new StringBuilder();
        for (String c : hs) join.append(c);
        eq(join.toString(), raw.toString(), "chunks 拼回原文不丢字");
        // 优先在换行处切（换行保留在前一块末尾）
        String nl = rep('a', max - 100) + "\n" + rep('b', max - 100);
        java.util.List<String> ns = ExcerptParts.splitChunks(nl, max);
        eq(ns.size(), 2, "chunks 换行处切成 2 块");
        eq(ns.get(0).length(), max - 99, "chunks 在换行后断开");
        check(ns.get(0).endsWith("\n"), "chunks 块 1 以换行结尾");
        check(ns.get(1).startsWith("b"), "chunks 块 2 从换行后开始");
        // 其次在标点处切
        String pn = rep('甲', max - 50) + "。" + rep('乙', max - 100);
        java.util.List<String> ps = ExcerptParts.splitChunks(pn, max);
        eq(ps.size(), 2, "chunks 标点处切成 2 块");
        check(ps.get(0).endsWith("。"), "chunks 在句号后断开");

        // appendAuto：page 分段自动拆分，offset 连续 → 合并无缝
        ExcerptParts root = new ExcerptParts(new File(dir, "chunks"));
        String rare = rep('甲', max - 1) + "𠮷乙";
        root.appendAuto("生僻字", "", rare, "", "https://x.test/p1", "", "page", 0);
        ExcerptParts.MergeResult merged = root.merge("生僻字", rare.length(), 2);
        check(merged.ok && rare.equals(merged.text), "3000 字边界处的生僻字落盘再合并不损坏");
        String emoji = rep('甲', 599) + "😀乙";
        java.util.List<ExcerptPage.Para> pp = ExcerptPage.split(emoji, 600);
        check(pp.size() == 2 && pp.get(0).end == 599 && pp.get(1).text.equals("😀乙"), "分页选段不拆 emoji");
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < max * 2 + 800; i++) body.append('文');
        java.util.List<ExcerptParts.PartMeta> added = root.appendAuto("长书", "作者", body.toString(), "第1页",
                "https://x.test/p1", "x.test", "page", 100);
        eq(added.size(), 3, "appendAuto page 自动拆 3 段");
        eq(added.get(0).seq, 1, "appendAuto seq 1");
        eq(added.get(2).seq, 3, "appendAuto seq 3");
        eq(added.get(0).offset, 100, "appendAuto offset 起 100");
        eq(added.get(1).offset, 100 + added.get(0).chars, "appendAuto offset 连续 2");
        eq(added.get(2).offset, 100 + added.get(0).chars + added.get(1).chars, "appendAuto offset 连续 3");
        for (ExcerptParts.PartMeta p : added) {
            check(p.chars <= max, "appendAuto 每段 ≤ max seq=" + p.seq);
        }
        eq(root.totalChars("长书"), body.length(), "appendAuto 总字数不丢字");
        ExcerptParts.MergeResult m = root.merge("长书", body.length(), 3);
        check(m.ok, "appendAuto merge ok");
        eq(m.text, body.toString(), "appendAuto page 合并无缝等于原文");
        eq(root.load("长书").parts.get(0).url, "https://x.test/p1", "appendAuto 记录来源页");

        // appendAuto：text 分段（模型手动给的超长文字）自动拆分
        StringBuilder txt = new StringBuilder();
        for (int i = 0; i < 12; i++) txt.append(rep('字', 400)).append("\n\n");
        java.util.List<ExcerptParts.PartMeta> ta = root.appendAuto("手动书", "", txt.toString(), "", "", "", "text", 0);
        check(ta.size() >= 2, "appendAuto text 拆成多段 n=" + ta.size());
        int sum = 0;
        for (ExcerptParts.PartMeta p : ta) {
            check(p.chars <= max, "appendAuto text 每段 ≤ max");
            sum += p.chars;
        }
        eq(root.totalChars("手动书"), sum, "appendAuto text 总字数 = 各段之和");
        int normLen = ExcerptRules.normalize(txt.toString()).length();
        check(sum <= normLen && normLen - sum <= ta.size() * 2, "appendAuto text 只丢段边界空行 sum=" + sum + " norm=" + normLen);
        ExcerptParts.MergeResult tm = root.merge("手动书", 0, 0);
        check(tm.ok, "appendAuto text merge ok");
        eq(tm.text.replaceAll("\\n+", "\n"), ExcerptRules.normalize(txt.toString()).replaceAll("\\n+", "\n"),
                "appendAuto text 合并内容与原文一致");
        // 空内容报错
        try {
            root.appendAuto("空书", "", "   \n  ", "", "", "", "text", 0);
            check(false, "appendAuto 空内容应抛异常");
        } catch (IllegalArgumentException e) {
            check(e.getMessage().contains("空"), "appendAuto 空内容提示");
        }
    }

    private static String rep(char c, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(c);
        return sb.toString();
    }

    private static void pageParas() {
        // 空 / 单行 / 多行（保留精确偏移，段落文本是原文子串）
        check(ExcerptPage.split("", 600).isEmpty(), "page 空文本无段落");
        check(ExcerptPage.split(null, 600).isEmpty(), "page null 无段落");
        String text = "首页 分类 排行榜\n\n第一章 夜色如墨\n风从窗缝里钻进来。\n  下一章 目录  ";
        java.util.List<ExcerptPage.Para> ps = ExcerptPage.split(text, 600);
        eq(ps.size(), 4, "page 按行切 4 段（空行/纯空白行跳过）");
        eq(ps.get(0).n, 1, "page 段号从 1 开始");
        eq(ps.get(0).text, "首页 分类 排行榜", "page 段 1 文本");
        eq(ps.get(1).text, "第一章 夜色如墨", "page 段 2 文本（空行跳过）");
        eq(ps.get(2).text, "风从窗缝里钻进来。", "page 段 3 文本");
        eq(ps.get(3).text, "下一章 目录", "page 段 4 文本（去首尾空白）");
        eq(ps.get(3).n, 4, "page 段号连续");
        for (ExcerptPage.Para p : ps) {
            eq(text.substring(p.start, p.end), p.text, "page 段落偏移可精确回取 n=" + p.n);
        }
        // 按段落区间原样取原文（含段间换行）
        eq(ExcerptPage.slice(ps, text, 2, 3), "第一章 夜色如墨\n风从窗缝里钻进来。", "page slice 2..3");
        eq(ExcerptPage.slice(ps, text, 1, 1), "首页 分类 排行榜", "page slice 单段");
        eq(ExcerptPage.slice(ps, text, 2, 4), "第一章 夜色如墨\n风从窗缝里钻进来。\n  下一章 目录", "page slice 2..4");
        check(ExcerptPage.slice(ps, text, 0, 1) == null, "page slice 越界 from=0");
        check(ExcerptPage.slice(ps, text, 3, 2) == null, "page slice 越界 to<from");
        check(ExcerptPage.slice(ps, text, 1, 9) == null, "page slice 越界 to>N");
        eq(ExcerptPage.range(2, 3), "2–3", "page range 文案");
        eq(ExcerptPage.range(2, 2), "2", "page range 单段文案");

        // 超长行按标点切成 ≤ maxParaChars 的块，且每块都还是原文子串
        StringBuilder longLine = new StringBuilder();
        for (int i = 0; i < 60; i++) longLine.append("这是一句比较长的正文，用来测试长段落切分。");
        String lt = longLine.toString();
        java.util.List<ExcerptPage.Para> lps = ExcerptPage.split(lt, 100);
        check(lps.size() > 5, "page 长行切成多块 n=" + lps.size());
        int prevEnd = -1;
        for (ExcerptPage.Para p : lps) {
            check(p.end - p.start <= 100, "page 长行块 ≤ 100 字 n=" + p.n + " len=" + (p.end - p.start));
            eq(lt.substring(p.start, p.end), p.text, "page 长行块是原文子串 n=" + p.n);
            check(p.start >= prevEnd, "page 长行块不重叠且递增 n=" + p.n);
            prevEnd = p.end;
            // 尽量断在标点后
            if (p.end < lt.length()) {
                char last = p.text.charAt(p.text.length() - 1);
                check("。，！？；".indexOf(last) >= 0, "page 长行在标点处断开 n=" + p.n + " last=" + last);
            }
        }
        // 无标点的超长行也能硬切（每块 ≤ max）
        StringBuilder noPunct = new StringBuilder();
        for (int i = 0; i < 250; i++) noPunct.append('字');
        java.util.List<ExcerptPage.Para> nps = ExcerptPage.split(noPunct.toString(), 100);
        eq(nps.size(), 3, "page 无标点硬切 3 块");
        eq(nps.get(0).end - nps.get(0).start, 100, "page 硬切块长 100");
        eq(nps.get(2).text.length(), 50, "page 硬切尾块 50");
        // 拼回去等于原文（去掉切分处空白后）
        StringBuilder joined = new StringBuilder();
        for (ExcerptPage.Para p : nps) joined.append(p.text);
        eq(joined.toString(), noPunct.toString(), "page 硬切拼回原文");
    }

    private static void writeText(File f, String text) {
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            FileOutputStream out = new FileOutputStream(f);
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.close();
        } catch (Exception e) {
            check(false, "写文件失败 " + e);
        }
    }

    private static void rmrf(File f) {
        if (f == null || !f.exists()) return;
        File[] cs = f.listFiles();
        if (cs != null) for (File c : cs) rmrf(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
