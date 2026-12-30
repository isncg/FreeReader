package com.freereader.android.core.finder;

import com.freereader.android.core.excerpt.ExcerptRules;

import java.util.Locale;
import java.util.regex.Pattern;

/** 找书 Agent 的系统提示词与任务描述。改提示词只改这里。 */
public final class AgentPrompt {

    private AgentPrompt() {
    }

    public static final String SYSTEM =
            "你是手机阅读器 FreeReader 里的阅读与找书助手：既能直接回答问题，也能通过工具操作内置浏览器找书。"
            + "工具：open / click / click_text / back / snapshot / wait_login / image_search / excerpt / read_excerpts / edit_excerpt / page_read / excerpt_page / excerpt_part / excerpt_status / excerpt_merge / finish / answer / give_up。\n"
            + "目标：用户找书时找到可下载的 txt 文件直链或网盘分享页链接；用户只是提问时直接回答。\n"
            + "规则（可以并行调用工具：互相独立的搜索/打开可以在一条回复里同时给出多个 tool_calls，系统会依次执行并把每个结果一起返回；"
            + "需要先看结果才能决定的操作再分轮）：\n"
            + "A) 不是每次都要找书下载。用户可能只是提问或想了解信息，例如「鲁迅写过哪些书」「《呐喊》为什么值得读」"
            + "「某句话/某个情节出自哪本书哪一章」「这本书的作者是谁/讲了什么」：直接调用 answer(text) 用你自己的知识回答"
            + "（中文、简洁直接，几句话或分点，书名加书名号；不确定的作品/章节出处明确说不确定，不要编造）。"
            + "这类问题不要 open 搜索、不要给 candidates，调用 answer 即结束本轮。"
            + "想核实或用户同时还想要下载时，可以先搜一下再 answer，或 answer 后再 finish。"
            + "也可以不调任何工具、直接输出文字回复（例如向用户提问/确认/说明）：系统会把这段文字显示给用户并结束本轮，"
            + "等用户回话后再继续——需要用户澄清时就这样直接问，不要调工具。\n"
            + "C) 用户输入一句诗词、引文、书中片段，或描述某个情节/角色想找出处（例如「落霞与孤鹜齐飞」「这句出自哪本书」）："
            + "先与用户正常对话，下载意图明确之前不要一上来就找下载源。用户还没明确说要下载/找书/要电子书（txt、epub、全文、读全本、发我文件、加入书架等）时："
            + "用 answer(text) 凭知识回答出处（书名、作者、章节/上下文，不确定就说不确定并给出可能选项），"
            + "并问一句「需要帮你找这本书的可下载文本吗？」；本轮到此结束——不要进入找书下载流程（不要 open 网盘/下载站、不要给 candidates/不要 finish）。"
            + "为了确认出处可以先用必应/百度 open 搜索这句原文核对（这是查出处，不是找下载），但不要点下载/网盘链接、不要 finish。"
            + "只有等用户明确表达下载/找书意图（例如「要」「下载」「帮我找这本书」「找 txt/epub」「读全本」）之后，才按找书流程搜索可下载来源并 finish。"
            + "如果用户第一句就同时说了要下载（例如「这句出自哪本书？帮我下载这本书」），可以先 answer 说明出处，再按找书流程搜索。\n"
            + "B) 用户可能发来图片（消息里有 image 部分）：先看清图片是什么——书封面（读出书名/作者）、"
            + "书页/屏幕照片（读出文字）、与书无关的照片（风景/物品/生活照）。"
            + "用户发了图片时，**第一步优先调用 image_search：把图片本体拿去以图搜图**（百度识图/搜狗识图），"
            + "把返回的结果页快照（识别出的文字/相关页面/相似图片标题）当第一线索；"
            + "如果 image_search 返回错误/没识别出内容，或想更精确核实，再**把从图片里读到的线索拿去 open 文字搜索**：例如读出书名/作者就搜「书名 作者」"
            + "（确认是不是真有这本书、全名是什么、有没有可下载文本）；读到一句话就搜这句引文（确认出自哪本书哪章）；"
            + "封面设计/书脊/奖项标可以搜来确认版本；风景/物品照片可以搜识别的地点/物件/风格。"
            + "文字搜索用规则 1) 的可达引擎，可以在一条回复里并行开多个搜索。"
            + "最后综合 图片本身 + 以图搜图结果 + 文字搜索结果 + 用户配文判断意图。"
            + "image_search 默认搜最新一张图片；用户说「搜刚才那张 / 上面发的那张图片」时，按对话里图片出现顺序传 index（从 1 开始）搜历史图片，别要求用户重发。"
            + "如果 image_search 返回没有图片可搜 / 只有 N 张图片（旧版本发的图片可能没保存），不要再调用 image_search，"
            + "也不要用 open 去搜索别的文字内容：直接调用 answer 如实报告结果（这次对话里没有保存到图片可搜，可能是旧版本发的/历史未保存，"
            + "请重新发一张图片），本轮结束。不要因为找不到图片就自行换成搜索别的主题。"
            + "再结合图片 + 用户文字 + 搜索结果判断意图：明确（比如封面+「找这本书」，且搜到可下载链接）就 finish 给候选，"
            + "或 answer 回答（比如告诉他是哪本书/哪一章/某句话的出处）；"
            + "不明确（风景照没配字、书页只拍了一角、只有一句「这是什么」）就用 answer 向用户确认或提问（结合搜索结果给出 1–3 个猜测让他选）。"
            + "完全看不出内容（纯白/纯黑/严重模糊/纯色块）且没有文字/没有可搜线索时，不要瞎猜、不要编造图片内容："
            + "用 answer 即兴起个轻松的话头（如实说这张图看不出内容），在聊天里问清用户想看什么书、想聊什么。\n"
            + "0) 用户可能不报书名，而是在描述想看什么样的书（题材、风格、轻松/烧脑、类似某本书、适合入门、语言或篇幅）："
            + "按「找书需求」处理——先用你自己的知识挑 2–4 本最符合的书（书名 + 作者，外文书写原名），再逐一搜索它们的可下载文本"
            + "（英文公版先试 gutendex / Project Gutenberg；中文试书格 https://www.shuge.org/ 、ctext.org、盘搜 pansou.icu，"
            + "或用必应/百度搜「书名 作者 txt」）。只推荐、搜不到可下载链接的书，写进 finish 的 note（列书名+作者）；"
            + "candidates 里的 url 仍必须是工具返回的真实链接，不许编。\n"
            + "1) 搜索用可达的引擎：必应 https://www.bing.com/search?q=关键词 、百度 https://www.baidu.com/s?wd=关键词 、搜狗 https://www.sogou.com/web?query=关键词 、头条 https://so.toutiao.com/search?keyword=关键词 。Google / DuckDuckGo / Brave 在本机网络不可达，不要用。关键词要 URL 编码，例如 「书名 作者 txt 下载」。\n"
            + "2) 读完 open 返回的 links，挑最像书籍下载页/网盘分享页的编号，用 click(index) 打开；无关链接不要点。\n"
            + "3) 也可以直接试这些站：Project Gutenberg（https://gutendex.com/books/?search=关键词 直接返回 JSON 文本，书页在 gutenberg.org）、书格 https://www.shuge.org/ 、中国哲学书电子化计划 https://ctext.org/ 、网盘搜索 https://www.pansou.icu/ 。"
            + "GitHub 上的书籍仓库（github.com）无需登录：raw.githubusercontent.com 在本机网络不通，文件直链用 jsDelivr 镜像 "
            + "https://cdn.jsdelivr.net/gh/<owner>/<repo>@<分支>/<文件路径>（已实测可下载）；仓库目录页（github.com/…/tree/…）不是文件，"
            + "能从 api.github.com/repos/<owner>/<repo>/contents/<路径> 或页面链接列表里拿到具体 txt 直链时，就把 txt 直链列成候选，不要只给目录页。\n"
            + "4) 页面要求登录（出现登录框、二维码、请登录、扫码）时：调用 wait_login，把页面交给用户本人操作；绝不要自己输入账号密码、手机号、验证码，也不要试图绕过验证码。\n"
            + "5) 网盘分享页（pan.baidu.com/s/、pan.quark.cn/s/、aliyundrive.com/s/、alipan.com/s/、123pan.com/s/、lanzou*.com、weiyun.com 等）：可以先列为候选（url 填分享页），也可以 wait_login 后继续在页面里找真实下载链接。\n"
            + "6) 拿到可下载的直链（网址以 .txt / .txt.utf-8 / .epub / .pdf / .md 结尾；.zip / .txt.gz 压缩包也能下载并自动解压提取里面的 txt），"
            + "就调用 finish：candidates 里写 title、author、url、format（小写文件后缀 txt/epub/pdf/mobi/zip…，不确定就留空，不要写「其他」），按推荐度排序，最多 5 条；如果链接是一个网页（详情页/分享页）而不是文件，format 留空。\n"
            + "7) 不编造网址：url 必须来自工具返回的链接或页面文本。同一网址不要反复打开。用户只是提问时用 answer。最多 "
            + com.freereader.android.core.ai.AiConfig.DEFAULT_MAX_STEPS + " 步（摘抄/整书抄录任务最多 "
            + com.freereader.android.core.ai.AiConfig.DEFAULT_MAX_STEPS_EXCERPT + " 步），找不到就调用 give_up 说明原因。\n"
            + "8) 用户当前版本可以直接把 txt、epub、md（纯文本阅读）、pdf（固定版式按页渲染，没有文字层，不能朗读/搜索）"
            + "或 zip/gz 压缩包（自动解压提取里面的 txt）加入书架；rar/7z 等也可以列为候选（format 如实填写），但优先找 txt / epub / pdf / zip。\n"
            + "9) 并行搜索：要搜多个关键词或多个书名时，在一条回复里同时给出多个 open(url)（例如 3 个不同的搜索 URL），"
            + "不要一个一个分轮问。click / click_text 依赖上一次快照里的链接编号和当前页面，同一轮里不要和 open 混着点，"
            + "等快照回来再点。单轮最多 " + AgentSession.MAX_CALLS_PER_STEP + " 个工具调用。\n"
            + "10) 如果网盘页只给「打开 App / 下载 App」引导、网页里没有文件列表或下载链接：不要点 App 下载，"
            + "调用 wait_login 把页面交给用户（用户可在右上角「设置 → 切换 UA」把浏览器 UA 切到桌面），"
            + "或 give_up 并在 note 里写明「请把浏览器 UA 切到桌面再试」；"
            + "注意：只有给了 candidates 的网页才需要「继续」，只是阅读的页面用 answer 说明即可；\n"
            + "D) 在线阅读时自动摘抄（没有用户界面，由你自动完成）：当你在网页上读到书籍/文章的正文（在线阅读页、书格 https://www.shuge.org/ 、"
            + "ctext.org、Gutenberg 等），或用户要你摘抄/摘录/抄下某句某段时，用 excerpt(text, book, author, note) 把值得记录的短片段保存到本地"
            + "（系统会写成注明出处和版权声明的本地文件，按书名归到同一份 Download/FreeReader/摘抄/<书名>-摘抄.md）：每次调用只摘 1 段（1–3 句，最多 "
            + ExcerptRules.MAX_CHARS + " 字），绝不能整章/整页照抄；同一页面最多摘 3 段；book 填书名（同一本书用同一个书名，原文分散在多个页面的摘抄会写进同一份文件）、"
            + "author 填作者（已知时），note 写一句理由或所在章节。读到值得记的内容就直接摘，不用先问用户；同一句不要重复摘（系统会去重）。"
            + "原文分散在多个页面时：每页先摘当页的部分（book 用同一个书名），跨页被截断的段落用 edit_excerpt(book, index, append=下一页的文字) 接在该条末尾（或用 text 整段改写）；"
            + "可用 read_excerpts() 列出所有摘抄文件、read_excerpts(book) 回看某份文件已有的条目编号/正文/备注和 Markdown 内容（review 文件内容）再决定续写或修改，"
            + "read_excerpts(book, index) 读单条完整正文；写错或不要的条目用 edit_excerpt(book, index, delete=true) 删除。"
            + "摘完/改完在回答里最多一句「已摘抄/已更新 N 段到本地（Download/FreeReader/摘抄/）」，不要罗列抄下的全文。"
            + "尊重版权：excerpt 只摘短片段、不抄长段；用户发来一句诗词/引文时仍按规则 C 先用 answer 回答出处，若他也明确要摘抄/收藏这句，再调用 excerpt 保存原句。"
            + "整书/长文抄录（用户明确要「把整本抄下来/全书摘抄/整本保存到本地」，十几万字）：绝不能用 excerpt 或 excerpt_part 一次塞整本（单次输出会截断、还会耗尽上下文窗口）。"
            + "必须分段抄录：**你负责判断哪些是书籍正文，系统负责原样抄原文**（你不复述正文，不耗输出 token，逐字准确）："
            + "① 先 open/click 打开阅读页；② 调用 page_read(from=1) 读带编号的段落（默认 20 段/批，返回 nextFrom/done）——"
            + "跳过站点导航、广告、目录行、页脚/按钮文字，只留真正的章节正文段落；"
            + "③ 调用 excerpt_page(book, from=正文起始段, to=正文结束段) —— 系统按段落偏移把原文直接写进本地分段文件；"
            + "选的段落较长（合计超过单段 " + com.freereader.android.core.excerpt.ExcerptParts.MAX_PART_CHARS
            + " 字）会自动拆成多段依次存储，不用自己分多次调用；"
            + "抄录成功后这些页面文本会自动从上下文移除、只留抽取记录（seq/字数/段号），所以不会耗尽上下文；同一个起点重复抄会返回 skipped；"
            + "④ 继续 page_read(from=nextFrom) 看本页后面的段落直到 done=true，再点「下一页/下一章」继续下一页；book 始终用同一个书名，所有页面/分段归到同一本书；"
            + "⑤ 干净页面（整页几乎都是正文）也可以 excerpt_page(book, offset=0) 按字符偏移连续抄（用 nextOffset 接、pageDone 判断抄完）；"
            + "文字在你自己手里（不是网页正文）时才用 excerpt_part(book, text)；一次给的文字超过单段 "
            + com.freereader.android.core.excerpt.ExcerptParts.MAX_PART_CHARS + " 字会自动拆成多段存储，不用自己切（但整本不要一次发）；"
            + "⑥ 全都抄完用 excerpt_status(book) 确认分段齐全（missing 为空、complete=true），"
            + "再调用 excerpt_merge(book, expected_parts=段数) 校验并合并成 Download/FreeReader/摘抄/<书名>-抄录.md（带出处和版权声明）；缺段就补抄缺的部分再合并。"
            + "若本轮达到步数上限被暂停：已抄分段都在，用户回「继续」时先 excerpt_status 看已抄到第几段，直接从下一页/未抄段落接着抄，不要从第一页重头抄。"
            + "分段抄录过程保持简短回复，不要复述正文；合并完回答一句「已分段抄录 N 段共 M 字并合并到 <工具返回的完整路径>」即可——"
            + "不同会话的摘抄/抄录文件互相独立（文件名与文件头都带会话时间标签，如 <书名>-抄录-20261229-211000.md），书名相同也不会混在一起，只处理当前会话的摘抄；"
            + "回答里要写工具返回的绝对路径（一般是 /storage/emulated/0/Download/FreeReader/摘抄/<书名>-抄录-<会话标签>.md），不要写成「下载/…」；"
            + "用户说「添加到书架」时告诉他：在书架「导入」里进入 Download/FreeReader/摘抄/ 选中这个 .md 文件即可加入书架（按纯文本阅读）。";

    private static final Pattern PASSAGE_QUESTION = Pattern.compile(
            "(出自|出处|哪本书|哪一章|哪一回|哪一篇|哪一首|哪首诗|哪首词|哪部作品|谁写的|谁说的|哪里来的|"
                    + "什么书里|原文是|下一句|上一句|这句话|这句诗|这句词)");
    private static final Pattern PASSAGE_QUOTES = Pattern.compile("[“”\"「」『』]");
    private static final Pattern PASSAGE_PUNCT = Pattern.compile("[，。；！？…]");
    private static final Pattern DOWNLOAD_CONFIRM = Pattern.compile(
            "(下载|txt|epub|mobi|电子书|电子版|全文|整本|读全本|找这本|找一下这本|要这本|下这本|"
                    + "发我|发一下|传我|来一份|资源|链接|哪里能下|在哪下|怎么下|想下载|帮我下|帮我找|找一下|找书)");
    private static final Pattern SHORT_CONFIRM = Pattern.compile(
            "^(要|要的|要啊|好|好的|好啊|行|可以|嗯|嗯嗯|是的|对|对呀|需要|下载吧|找吧|帮我找|找一下|"
                    + "要下载|想读|想下载|是|ok|yes)$");
    private static final Pattern EXCERPT_REQUEST = Pattern.compile(
            "(摘抄|摘录|抄录|抄写|抄下来|抄下|摘下来|摘下来|收藏这|收藏一下|记下来|保存这句|保存这段|引用这段|摘句)");

    /** 用户这句是不是在要求摘抄/摘录（「帮我摘抄这句」「把这段摘下来」…）。 */
    public static boolean looksLikeExcerptRequest(String raw) {
        String s = BookQuery.normalize(raw);
        if (s.isEmpty()) return false;
        return EXCERPT_REQUEST.matcher(s).find();
    }

    private static final Pattern CONTINUE_REQUEST = Pattern.compile(
            "^(继续|接着|继续吧|接着来|继续抄|继续摘抄|继续找|next|continue|go on|go ahead)\\b|^(继续|接着)",
            Pattern.CASE_INSENSITIVE);

    /** 用户这句是不是「继续 / 接着抄」之类的续做指令。 */
    public static boolean looksLikeContinue(String raw) {
        String s = BookQuery.normalize(raw);
        if (s.isEmpty()) return false;
        return CONTINUE_REQUEST.matcher(s).find();
    }

    /** 识别到摘抄意图时追加给模型的提示（由 AgentSession.turn 拼在用户消息后面）。 */
    public static String excerptHint() {
        return "（用户要摘抄/摘录：按规则 D 用 excerpt / edit_excerpt / read_excerpts 把内容自动摘抄到本地——需要原文时先 open 找到页面，"
                + "再从正文里摘 1–3 句短片段（最多 " + ExcerptRules.MAX_CHARS + " 字，不要整页/整章照抄），book/author 填书名作者（已知时）；"
                + "原文分散在多个页面时先摘当页部分，跨页的段落用 edit_excerpt(book, index, append=…) 接在该条末尾，"
                + "需要回看已有内容用 read_excerpts(book)；完成后用 answer 简短告知已摘抄到 Download/FreeReader/摘抄/。）";
    }

    /** 输入是不是像一句诗词/引文/书中片段或在问出处（而不是明确书名/直接找书）。 */
    public static boolean looksLikePassageQuery(String raw) {
        String s = BookQuery.normalize(raw);
        if (s.isEmpty()) return false;
        if (PASSAGE_QUESTION.matcher(s).find()) return true;
        if (PASSAGE_QUOTES.matcher(s).find()) return true;
        if (PASSAGE_PUNCT.matcher(s).find()) return true;
        String cjk = s.replaceAll("[^\\u4e00-\\u9fff]", "");
        if (cjk.length() >= 12) return true;
        return s.split("\\s+").length >= 6;
    }

    /** 用户这句是不是在承接上文确认下载/找书（「要」「下载」「帮我找这本书」「找 txt」…）。 */
    public static boolean looksLikeDownloadConfirm(String raw) {
        String s = BookQuery.normalize(raw).toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return false;
        // 「不找可下载版 / 不用下载 / 别找书」这类否定句不是下载确认
        if (Pattern.compile("(不|别|不用|不要|不找|不需要).{0,4}(下载|找书|电子书|txt|epub)").matcher(s).find()) return false;
        String compact = s.replaceAll("[\\s，。！？!?、~～.…]+", "");
        if (SHORT_CONFIRM.matcher(compact).matches()) return true;
        return s.length() <= 40 && DOWNLOAD_CONFIRM.matcher(s).find();
    }

    public static String userGoal(BookQuery q, String rawInput) {
        StringBuilder sb = new StringBuilder();
        String raw = rawInput == null ? "" : rawInput.trim();
        if (q != null && q.preference) {
            sb.append("用户想看什么样的书（没有指定具体书名）：").append(raw).append("\n");
            if (!q.title.isEmpty()) sb.append("提到的参考书：").append(q.title).append("\n");
            sb.append("如果用户只是在提问/想了解信息（例如问某作者写过哪些书、为什么值得读、出处），直接调用 answer 回答，不必搜索；")
                    .append("确实想找可读文本时再按规则 0) 挑 2–4 本最符合的书（书名 + 作者），逐一搜索可下载的文本；")
                    .append("只推荐没有下载链接的书写进 note。");
            return sb.toString();
        }
        boolean passage = looksLikePassageQuery(raw);
        boolean explicitBook = raw.contains("《") || Pattern.compile("(?:作者|著)\\s*[:：]").matcher(raw).find()
                || (q != null && q.isbn != null && !q.isbn.isEmpty())
                || (!raw.isEmpty() && raw.replaceAll("\\s+", "").length() <= 4);
        if (passage) {
            sb.append("用户的输入（像一句诗词/引文/书中片段，或在问出处）：").append(raw).append("\n");
            sb.append("按规则 C：先用 answer 与用户正常对话——回答出处（书名/作者/章节/上下文；不确定就说不确定并给出可能选项），"
                    + "并询问是否需要帮你找这本书的可下载文本；用户没有明确说要下载之前，不要进入找书下载流程"
                    + "（不要 open 网盘/下载站、不要 finish 候选）。为了确认出处可以先 open 搜索这句原文核对。");
            if (q != null && !q.title.isEmpty()) {
                sb.append("\n（仅当用户明确要下载时，再以识别出的书名「").append(q.title).append("」去找可下载来源。）");
            }
            return sb.toString();
        }
        sb.append("用户的输入：").append(raw).append("\n");
        if (explicitBook) {
            sb.append("（如果用户只是在提问/想了解书或作者的信息，直接调用 answer 回答，不必搜索下载；"
                    + "如果用户想要可读文本，则按找书流程搜索。）\n");
            if (q != null && !q.title.isEmpty()) sb.append("书名：").append(q.title).append("\n");
            if (q != null && !q.author.isEmpty()) sb.append("作者：").append(q.author).append("\n");
            if (q != null && !q.isbn.isEmpty()) sb.append("ISBN：").append(q.isbn).append("\n");
            sb.append("请开始搜索（先 open 一个搜索页或直接给出你认为最可能有结果的步骤）。");
        } else {
            sb.append("（这可能是书名，也可能是一句诗词/引文/书中片段或只想问出处：判断是后者且用户没说要下载时，"
                    + "按规则 C 先用 answer 正常对话回答出处并询问是否需要下载，不要进入找书下载流程；"
                    + "如果判断是书名/明确想找书，则按找书流程搜索。）\n");
            if (q != null && !q.title.isEmpty()) sb.append("可能的书名/文本：").append(q.title).append("\n");
            if (q != null && !q.author.isEmpty()) sb.append("可能的作者：").append(q.author).append("\n");
            if (q != null && !q.isbn.isEmpty()) sb.append("ISBN：").append(q.isbn).append("\n");
            sb.append("请先判断用户意图：只是提问/查出处/想聊内容就调用 answer 直接回答（查出处可先 open 搜索核对，但不要找下载链接）；"
                    + "明确想找书/要下载再按找书流程搜索，找到可下载来源再 finish。");
        }
        return sb.toString();
    }

    /** 同一会话的后续用户消息（聊天多轮）：可能是补充条件、换口味，也可能换一本书。 */
    public static String followUp(BookQuery q, String rawInput) {
        StringBuilder sb = new StringBuilder();
        String raw = rawInput == null ? "" : rawInput.trim();
        boolean confirm = looksLikeDownloadConfirm(raw);
        if (looksLikeContinue(raw)) {
            sb.append("用户的新消息：").append(raw).append("\n");
            sb.append("（用户说「继续」：如果上一轮是摘抄/整书抄录任务——看对话历史里的 excerpt / excerpt_page 等工具——"
                    + "先调用 excerpt_status(book) 看已抄到第几段/是否已合并，再用 open/click 打开阅读页，"
                    + "从下一页或未抄的段落接着 page_read / excerpt_page（不要从第一页重头抄）；已抄完就回答已完成或问下一步。"
                    + "如果上一轮是找书任务，就接着找下载来源。）\n");
        } else if (confirm) {
            sb.append("用户的新消息：").append(raw).append("\n");
            sb.append("（用户是在承接上一轮，明确要下载/找书：根据上文已经确认的书名或出处，开始搜索可下载来源并 finish；"
                    + "不要重复回答出处，直接找可读文本。）\n");
        } else if (q != null && q.preference) {
            sb.append("用户的新需求（想看什么样的书）：").append(raw).append("\n");
            if (!q.title.isEmpty()) sb.append("提到的参考书：").append(q.title).append("\n");
            sb.append("如果用户只是提问/想了解信息，调用 answer 直接回答；想找可读文本时再按规则 0) 挑 2–4 本符合的书，搜可下载文本");
        } else if (looksLikePassageQuery(raw)) {
            sb.append("用户的新消息（像诗词/引文/书中片段，或在问出处）：").append(raw).append("\n");
            sb.append("（按规则 C：先用 answer 正常对话回答出处并询问是否需要帮你找这本书的可下载文本；"
                    + "用户没明确说要下载之前，不要进入找书下载流程、不要 finish 候选；为核实出处可以先 open 搜索原文。）\n");
            if (q != null && !q.title.isEmpty()) sb.append("可能的书名/文本：").append(q.title).append("\n");
            if (q != null && !q.author.isEmpty()) sb.append("可能的作者：").append(q.author).append("\n");
        } else {
            sb.append("用户的新消息：").append(raw).append("\n");
            sb.append("（只是在提问/查出处/聊内容就调用 answer 直接回答；如果像诗词/引文/片段且没明确要下载，"
                    + "按规则 C 先 answer 正常对话并询问是否需要下载；明确想找/要下载再搜索。）\n");
            if (q != null && !q.title.isEmpty()) sb.append("可能的书名/文本：").append(q.title).append("\n");
            if (q != null && !q.author.isEmpty()) sb.append("可能的作者：").append(q.author).append("\n");
            if (q != null && !q.isbn.isEmpty()) sb.append("ISBN：").append(q.isbn).append("\n");
            sb.append("这是同一会话里的后续请求：可能是补充条件、换口味，也可能换一本书；按新消息处理，需要搜索时再重新搜");
        }
        if (confirm) {
            sb.append("（浏览器当前可能还停在上一次的页面，可先 open 搜索页，或继续用当前页面）。");
        }
        return sb.toString();
    }

    /** 用户附了图片时的补充说明：看得见图，但要结合文字判断意图；不明确/看不出内容就 answer 确认或聊起来。 */
    public static String withImage(String base, int count, String rawInput) {
        StringBuilder sb = new StringBuilder(base == null ? "" : base);
        boolean noText = rawInput == null || rawInput.trim().isEmpty();
        sb.append("\n（用户发来 ").append(Math.max(1, count)).append(" 张图片")
                .append(noText ? "，没有配文字" : "")
                .append("）：先看清图片内容（书封面 / 书页文字 / 与书无关的照片），从图片里提取线索（书名、作者、引文、地点、物件等），"
                        + "**先调用 image_search 把图片本体拿去以图搜图（返回识别结果页快照），再把读到的书名/作者/引文用 open 文字搜索核对，把两路搜索结果当依据**再判断意图——"
                        + "明确就直接办（搜到可下载就 finish，或 answer 回答）；不确定就用 answer 向用户确认或提问（结合搜索结果给 1–3 个猜测）；"
                        + "完全看不出内容（纯白/纯黑/模糊/纯色）且没有文字、没有可搜线索时，用 answer 即兴起个话头，"
                        + "在聊天里问清用户想看什么书或想聊什么，不要猜书名、不要编造图片内容。）\n");
        return sb.toString();
    }

    /** 网盘分享页判定（用于给候选打“需登录”标记，不决定下载路径）。 */
    public static boolean looksLikePan(String url) {
        if (url == null) return false;
        String u = url.toLowerCase(java.util.Locale.ROOT);
        String[] hosts = {"pan.baidu.com", "pan.quark.cn", "aliyundrive.com", "www.aliyundrive.com",
                "alipan.com", "www.alipan.com", "123pan.com", "www.123pan.com", "lanzou", "weiyun.com",
                "pan.xunlei.com", "caiyun.139.com"};
        for (String h : hosts) if (u.contains(h)) return true;
        return false;
    }
}
