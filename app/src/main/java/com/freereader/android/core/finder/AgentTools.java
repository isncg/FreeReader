package com.freereader.android.core.finder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 找书 Agent 的工具定义（OpenAI function calling 格式）。 */
public final class AgentTools {

    public static final String OPEN = "open";
    public static final String CLICK = "click";
    public static final String CLICK_TEXT = "click_text";
    public static final String BACK = "back";
    public static final String SNAPSHOT = "snapshot";
    public static final String WAIT_LOGIN = "wait_login";
    public static final String IMAGE_SEARCH = "image_search";
    public static final String EXCERPT = "excerpt";
    public static final String READ_EXCERPTS = "read_excerpts";
    public static final String EDIT_EXCERPT = "edit_excerpt";
    public static final String EXCERPT_PAGE = "excerpt_page";
    public static final String PAGE_READ = "page_read";
    public static final String EXCERPT_PART = "excerpt_part";
    public static final String EXCERPT_STATUS = "excerpt_status";
    public static final String EXCERPT_MERGE = "excerpt_merge";
    public static final String FINISH = "finish";
    public static final String ANSWER = "answer";
    public static final String GIVE_UP = "give_up";

    private AgentTools() {
    }

    public static List<Map<String, Object>> definitions() {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(fn(OPEN, "在浏览器里打开一个网址，加载完成后返回页面标题、正文摘要和链接列表（links 带编号）。",
                props("url", schema("string", "完整网址，以 http:// 或 https:// 开头")), req("url")));
        out.add(fn(CLICK, "点击上一次页面快照里的链接编号，等新页面加载完成后返回新快照。",
                props("index", schema("integer", "链接编号（快照里 links 的 i）")), req("index")));
        out.add(fn(CLICK_TEXT, "在当前页面点击文字包含 text 的链接或按钮，等页面变化后返回新快照。",
                props("text", schema("string", "链接或按钮上的文字（可只写一部分）")), req("text")));
        out.add(fn(BACK, "浏览器返回上一页，返回新快照。", props(), req()));
        out.add(fn(SNAPSHOT, "重新获取当前页面的标题、正文摘要和链接列表（页面加载慢或内容变化时用）。", props(), req()));
        out.add(fn(WAIT_LOGIN, "当页面要求登录（网盘/账号）时调用：把当前页面交给用户本人完成登录或操作，"
                + "用户点“继续”后返回最新快照。不要自己尝试输入账号密码或绕过验证码。", props(), req()));
        Map<String, Object> candid = new LinkedHashMap<>();
        candid.put("type", "object");
        candid.put("properties", props(
                "title", schema("string", "书名"),
                "author", schema("string", "作者，可空"),
                "url", schema("string", "真实文件下载网址（http 结尾 .txt / .zip 等）或网盘分享页网址"),
                "format", schema("string", "小写文件后缀，如 txt / epub / pdf / mobi；不确定就留空，不要写「其他」")));
        candid.put("required", Arrays.asList("title", "url"));
        Map<String, Object> candArr = new LinkedHashMap<>();
        candArr.put("type", "array");
        candArr.put("description", "候选列表，按推荐度排序，最多 5 条");
        candArr.put("items", candid);
        Map<String, Object> fprops = new LinkedHashMap<>();
        fprops.put("candidates", candArr);
        fprops.put("note", schema("string", "一句话说明找到了什么/还有什么没找到"));
        out.add(fn(FINISH, "已经找到可下载的书籍候选后调用，结束本次找书。", fprops, req("candidates")));
        out.add(fn(IMAGE_SEARCH, "把对话里用户发过的图片本体拿去以图搜图（百度识图 / 搜狗识图 / Yandex 识图），"
                        + "返回识别结果页面的快照（title/url/text/links）。默认搜最新一张；"
                        + "也可以带 index 搜历史消息里的第 index 张图片（按出现顺序从 1 开始）。"
                        + "用户发了图片时优先用它判断图片是什么（书封面/书页文字/物品/风景），再结合结果决定 answer / finish / 继续 open 搜索。",
                props("index", schema("integer", "要搜对话里的第几张图片（按出现顺序从 1 开始；不填 = 最新一张）")), req()));
        out.add(fn(ANSWER, "用户只是提问/想了解信息（某作者写过哪些书、某本书讲什么、为什么值得读、某句话或情节出自哪本书哪一章等），"
                        + "不需要下载文件时：直接用你自己的知识回答用户，调用后本轮对话结束。回答要中文、简洁直接（几句话或分点）；"
                        + "不确定的作品/章节出处就明说不确定，不要编造。",
                props("text", schema("string", "给用户的回答正文（中文，简洁直接）")), req("text")));
        out.add(fn(GIVE_UP, "确认找不到时调用，说明原因（不要再继续尝试）。",
                props("reason", schema("string", "原因")), req("reason")));
        out.add(fn(EXCERPT, "在线阅读时把值得记录的短片段自动摘抄到本地（系统会写成注明出处和版权声明的本地文件，不需要用户界面）。"
                        + "读到书籍/文章正文时用：每次调用只摘 1 段（1–3 句，最多 600 字），绝不整章/整页照抄；同一页面最多摘 3 段；"
                        + "book/author 填书名与作者（已知时），note 可写理由或所在章节。"
                        + "有书名时按同一本书写进同一份摘抄文件（原文分散在多页也一样）；续抄/修改用 edit_excerpt，回看用 read_excerpts。",
                props("text", schema("string", "摘抄正文（短片段，最多 600 字）"),
                        "book", schema("string", "书名（已知时填写；同一本书用同一个书名，摘抄会归进同一份文件）"),
                        "author", schema("string", "作者（已知时填写）"),
                        "note", schema("string", "备注：为什么摘/章节位置（可选）")),
                req("text")));
        out.add(fn(READ_EXCERPTS, "查看已保存的本地摘抄文件（review 文件内容，没有用户界面）："
                        + "不带参数列出所有摘抄文件（文件名/书名/作者/条数/字数/网址）；"
                        + "带 book（书名或文件名，可部分匹配）返回该文件的条目编号、每条正文与备注、文件的 Markdown 内容；"
                        + "带 index 只读某一条的完整正文。续抄/编辑摘抄文件之前先用它回看已有内容。",
                props("book", schema("string", "书名 / 文件名 / 网址关键字（不填 = 列出全部摘抄文件）"),
                        "index", schema("integer", "只看第 index 条（从 1 开始；0 或不填 = 全部条目）")),
                req()));
        out.add(fn(EDIT_EXCERPT, "编辑本地摘抄文件里的某一条（继续编辑摘抄文件）：原文分散在多页时，先 excerpt 保存当页部分，"
                        + "下一页用 append 把后续文字接在该条末尾；也可 text 整段改写、note 改备注、delete=true 删除。"
                        + "改完正文仍不能超过 600 字（超过请拆成新的一条 excerpt）。先用 read_excerpts 看条目编号。",
                props("book", schema("string", "书名 / 文件名（要匹配到一份摘抄文件）"),
                        "index", schema("integer", "第几条（从 1 开始，按文件顺序；用 read_excerpts 查看编号）"),
                        "append", schema("string", "追加到该条正文末尾的文字（跨页续抄用；直接拼接，要换行在开头加换行）"),
                        "text", schema("string", "新的整段正文（替换原正文；与 append 二选一，空 = 不改正文）"),
                        "note", schema("string", "新备注（空 = 不改备注）"),
                        "delete", schema("boolean", "true = 删除这一条")),
                req("book", "index")));
        out.add(fn(PAGE_READ, "读取当前页面正文的分段（带段号），用来判断哪些段是书籍正文（跳过站点导航/广告/目录行/页脚）。"
                        + "一次读一段批（默认从第 1 段起 20 段，按字数预算截断），返回 {paraTotal, from, to, nextFrom, done, paragraphs:[{n,chars,text}]}。"
                        + "看完后用 excerpt_page(book, from=正文起始段, to=正文结束段) 让系统按段落原样抄录原文——你不需要、也不应该自己复述正文；"
                        + "抄录成功后这些段落文本会被自动从上下文移除（只留抽取记录）。继续 page_read(from=nextFrom) 直到 done=true。",
                props("from", schema("integer", "从第几段开始读（1 开始，默认 1；接着读用上次返回的 nextFrom）"),
                        "count", schema("integer", "本次最多读多少段（默认 20，最多 40）")),
                req()));
        out.add(fn(EXCERPT_PAGE, "整书/长文分段抄录：把当前网页正文的指定部分原样抄进本地分段文件（不经过对话、不占上下文、逐字准确）。"
                        + "推荐用法（AI 判定正文）：先 page_read 看带编号的段落 → 用 from/to 指定要抄的段落区间（跳过导航/广告/目录行）→ 系统按段落偏移原样复制原文；"
                        + "选的段落合计超过单段 " + com.freereader.android.core.excerpt.ExcerptParts.MAX_PART_CHARS
                        + " 字时会自动拆成多段存储，不用自己分多次调用，也不会报错。"
                        + "干净页面也可以用 offset/length 直接从页面正文偏移处抄（默认 "
                        + com.freereader.android.core.excerpt.ExcerptParts.DEFAULT_PAGE_CHUNK + " 字，最多 "
                        + com.freereader.android.core.excerpt.ExcerptParts.MAX_PART_CHARS + " 字）。"
                        + "book 始终用同一个书名，多页/多段自动归到同一本书；抄录成功后对应页面文本会从上下文移除只留记录。"
                        + "全书抄完用 excerpt_status 确认齐全，再 excerpt_merge 合并。",
                props("book", schema("string", "书名（必填；同一本书用同一个书名，分段归到同一本）"),
                        "from", schema("integer", "要抄的起始段号（page_read 的段号，1 开始；跳过导航就从正文段开始）"),
                        "to", schema("integer", "要抄的结束段号（含；不填 = 只抄 from 这一段）"),
                        "offset", schema("integer", "（备用）从当前页面正文的第几个字符开始抄（from/to 不用时）"),
                        "length", schema("integer", "（备用）本次抄多少字（默认 " + com.freereader.android.core.excerpt.ExcerptParts.DEFAULT_PAGE_CHUNK
                                + "，最多 " + com.freereader.android.core.excerpt.ExcerptParts.MAX_PART_CHARS + "）"),
                        "author", schema("string", "作者（已知时填写）")),
                req("book")));
        out.add(fn(EXCERPT_PART, "把一段文字追加到该书的下一分段（手动分段摘抄：文字在你手里、不是网页正文时用）。"
                        + "单段最多 " + com.freereader.android.core.excerpt.ExcerptParts.MAX_PART_CHARS
                        + " 字——传进来的文字超过这个长度会自动拆成多段依次存进多个分段（不用自己切，不会报错）。"
                        + "十几万字的整书不要一次发整本，分多次调用一段段存；存完用 excerpt_status 看进度、excerpt_merge 校验齐全后合并。",
                props("book", schema("string", "书名（必填）"),
                        "text", schema("string", "这一段文字（非空；超过 "
                                + com.freereader.android.core.excerpt.ExcerptParts.MAX_PART_CHARS
                                + " 字会自动拆成多段存储）"),
                        "author", schema("string", "作者（已知时填写）")),
                req("book", "text")));
        out.add(fn(EXCERPT_STATUS, "查看分段抄录进度：不填 book 列出所有在抄的书（段数/字数/是否齐全/是否已合并）；"
                        + "填 book 返回该书已存分段清单（seq/chars/来源页）、总字数、缺哪些段（missing）、complete 是否齐全、merged 是否已合并。"
                        + "合并前先用它确认分段齐全（missing 为空）。",
                props("book", schema("string", "书名（不填 = 列出所有在抄的书）")),
                req()));
        out.add(fn(EXCERPT_MERGE, "确认分段齐全后合并整书抄录：校验 seq 从 1 连续无缺（可用 expected_parts / expected_chars 额外核对），"
                        + "按顺序拼接（同一页相邻片段无缝拼接，不同页/分段之间空行分隔），写出 Download/FreeReader/摘抄/<书名>-抄录.md"
                        + "（带出处与版权声明）。有缺段会报错并列出缺的段，补齐后再合并。",
                props("book", schema("string", "书名（必填）"),
                        "expected_parts", schema("integer", "期望总段数（可选，核对用）"),
                        "expected_chars", schema("integer", "期望总字数（可选，核对用）")),
                req("book")));
        return out;
    }

    private static Map<String, Object> fn(String name, String desc, Map<String, Object> properties,
                                          List<String> required) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("type", "object");
        params.put("properties", properties);
        if (required != null && !required.isEmpty()) params.put("required", required);
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("name", name);
        f.put("description", desc);
        f.put("parameters", params);
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("type", "function");
        tool.put("function", f);
        return tool;
    }

    /** pairs: name(String), schema(Map) 交替。 */
    private static Map<String, Object> props(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    private static Map<String, Object> schema(String type, String desc) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("description", desc);
        return m;
    }

    private static List<String> req(String... names) {
        return Arrays.asList(names);
    }
}
