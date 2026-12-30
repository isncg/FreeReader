package com.freereader.android.core.finder;

/** 用户输入 → 查询对象（书名/作者/ISBN）。纯规则，无 AI（F1 才接模型）。 */
public final class BookQuery {

    public String text = "";
    public String title = "";
    public String author = "";
    public String isbn = "";
    /** 用户描述想看什么样的书（题材/风格/类似某本），而不是给出具体书名：此时 title 留空，raw 在 text。 */
    public boolean preference;

    public static BookQuery parse(String raw) {
        BookQuery q = new BookQuery();
        if (raw == null) return q;
        String s = normalize(raw);
        q.text = s;
        if (s.isEmpty()) return q;
        // 先判断是不是「想看什么样的书」的描述（没有具体书名，只有题材/风格/类似某本）
        if (looksLikePreference(s)) {
            q.preference = true;
            // 描述里如果带了《某书》（例如「类似《三体》的」），记下那本书当参考
            java.util.regex.Matcher mr = java.util.regex.Pattern
                    .compile("《([^》]{1,60})》").matcher(s);
            if (mr.find()) q.title = TitleCleaner.clean(mr.group(1));
            return q;
        }

        // 显式作者："作者：xxx" / "作者: xxx"
        java.util.regex.Matcher ma = java.util.regex.Pattern
                .compile("(?:作者|著)\\s*[:：]\\s*([^\\s]{1,40})").matcher(s);
        if (ma.find()) {
            q.author = ma.group(1).trim();
            s = (s.substring(0, ma.start()) + " " + s.substring(ma.end())).trim();
        }
        // 《书名》 形式
        java.util.regex.Matcher mb = java.util.regex.Pattern
                .compile("《([^》]{1,80})》").matcher(s);
        if (mb.find()) {
            q.title = TitleCleaner.clean(mb.group(1));
            String rest = s.substring(0, mb.start()).trim() + " " + s.substring(mb.end()).trim();
            rest = rest.trim();
            if (!rest.isEmpty() && q.author.isEmpty()) {
                // 书名号后面的短串当作者（"红楼梦 曹雪芹"）；过长就丢掉
                if (rest.length() <= 30 && rest.indexOf(' ') < 0) q.author = rest;
                else if (rest.length() > 30) q.title = q.title + " " + TitleCleaner.clean(rest);
            }
        } else {
            q.title = TitleCleaner.clean(s);
        }
        // ISBN：去掉空格连字符后 10 或 13 位
        String digits = s.replaceAll("[\\s\\-]", "");
        if (digits.matches("(?i)(97[89])?\\d{9}[\\dx]")) q.isbn = digits.toUpperCase(java.util.Locale.ROOT);
        if (q.title.isEmpty()) q.title = q.text;
        return q;
    }

    /** 描述式请求（想看什么类型的书）判定：显式意图词，或无书名号的长句描述。纯规则。 */
    public static boolean looksLikePreference(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        // ISBN 直接排除
        if (t.replaceAll("[\\s\\-]", "").matches("(?i)(97[89])?\\d{9}[\\dx]")) return false;
        // 显式作者 或 《》 单独出现通常意味着给出了具体书（但「类似《三体》的」仍是偏好）
        boolean hasTitle = t.contains("《");
        boolean intent = java.util.regex.Pattern.compile(
                "(想看|想读|想找|想听|找一?[本些套部]|推荐|有没有|什么书|哪本书|哪本|类似|好比|像.{1,12}(一样|那样|那种)|"
                        + "风格|题材|类型|类的书|类书|这种书|那类书|方面的书|"
                        + "好看|轻松|治愈|烧脑|下饭|好看点|适合|入门|通俗|硬核|冷门|热门|"
                        + "轻松一点|打发时间|睡前|通勤|消遣|口味|喜好|"
                        + "(?i)(books? about|novels? about|similar to|recommend|looking for|in the mood for|"
                        + "something like|something (light|fun|easy|short|cozy)|for the commute|for the trip|"
                        + "light read|easy read|feel like|feel-good|beginner-friendly))").matcher(t).find();
        if (intent) return true;
        if (hasTitle) return false;
        if (java.util.regex.Pattern.compile("(?:作者|著)\\s*[:：]").matcher(t).find()) return false;
        // 既没有书名号也没有作者标记：只有「像一句话」的才当描述，避免把普通书名误判
        boolean cjk = java.util.regex.Pattern.compile("[\\u4e00-\\u9fff]").matcher(t).find();
        if (cjk) {
            // 出现题材/类别词（小说、科幻、悬疑、历史、科普…）本身就说明是在描述想看什么书
            boolean genre = java.util.regex.Pattern.compile(
                    "(小说|文学|科幻|悬疑|推理|侦探|历史|传记|武侠|言情|奇幻|恐怖|惊悚|哲学|科普|诗歌|散文|戏剧|"
                            + "儿童|青少年|名著|经典|短篇|长篇|故事|绘本|漫画|教材|教程|游记|随笔|回忆录)").matcher(t).find();
            if (genre) return true;
            return t.length() > 14 && (t.contains("的") || t.contains("书") || t.contains("类")
                    || t.contains("点") || t.contains("，") || t.contains(","));
        }
        return t.split("\\s+").length > 7;
    }

    /** 全角→半角、去首尾空白、压缩空白、去书名号外引号。 */
    public static String normalize(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u3000') sb.append(' ');
            else if (c >= '\uFF01' && c <= '\uFF5E') sb.append((char) (c - 0xFEE0));
            else sb.append(c);
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }
}
