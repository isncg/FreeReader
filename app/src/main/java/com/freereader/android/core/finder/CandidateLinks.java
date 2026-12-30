package com.freereader.android.core.finder;

import java.util.Locale;

/**
 * 候选链接的格式归一化与点击动作判定（纯 Java，JVM 可断言）。
 * 背景：模型标的 format 可能是「其他 / other / 未知」这类占位词，链接本身可能是一个网页（书籍详情页、
 * 搜索页、网盘分享页）而不是文件；这种候选以前会被判「当前版本不支持 其它 格式」直接拒绝。
 * 现在：只有「明确带了不支持的文件后缀（pdf/epub/…）」才判不支持；不带文件后缀或未知格式的一律当页面，
 * 打开交给用户/AI 继续看（页面里的下载会被 DownloadListener 接管）。
 */
public final class CandidateLinks {

    private CandidateLinks() {
    }

    /** 点击候选后的动作。 */
    public static final int ACT_DOWNLOAD = 1;    // 支持的直接下载（txt 等）
    public static final int ACT_PAGE = 2;        // 当页面打开（网盘页 / 书籍详情页 / 未知格式）
    public static final int ACT_UNSUPPORTED = 3; // 明确的、当前版本打不开的文件（pdf/epub/…）

    /** 已知的书籍/压缩包文件后缀（用来区分「文件」和「网页」）。 */
    private static final String[] FILE_EXTS = {
            "txt", "text", "epub", "mobi", "azw", "azw3", "kf8", "prc", "pdb", "pdf", "fb2", "fbz",
            "md", "markdown", "html", "htm", "xhtml", "doc", "docx", "odt", "rtf", "wps",
            "zip", "rar", "7z", "tar", "gz", "bz2", "cbz", "cbr", "djvu", "lit", "chm"
    };

    /** 模型给的占位/无意义格式词。 */
    private static final String[] PLACEHOLDERS = {
            "其他", "其它", "未知", "格式未知", "未知格式", "other", "others", "unknown", "n/a", "na", "-", "none", "null"
    };

    /**
     * 归一化格式：占位词/空 → 从 URL 后缀猜（猜不出留空）；有具体后缀就小写保留。
     */
    public static String normalizeFormat(String raw, String url) {
        String f = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        while (f.startsWith(".")) f = f.substring(1);
        if (isPlaceholder(f)) f = "";
        if (!f.isEmpty()) return f;
        return extFromUrl(url);
    }

    static boolean isPlaceholder(String f) {
        if (f == null || f.isEmpty()) return true;
        for (String p : PLACEHOLDERS) if (p.equals(f)) return true;
        return false;
    }

    /** 从 URL 末尾猜书籍后缀（忽略查询串/锚点）；猜不出返回 ""。 */
    public static String extFromUrl(String url) {
        if (url == null) return "";
        String u = url.toLowerCase(Locale.ROOT);
        int cut = u.indexOf('?');
        if (cut >= 0) u = u.substring(0, cut);
        cut = u.indexOf('#');
        if (cut >= 0) u = u.substring(0, cut);
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.endsWith(".txt.utf-8")) return "txt";
        for (String e : FILE_EXTS) {
            if (u.endsWith("." + e)) return e;
        }
        return "";
    }

    /** 是不是已知的（书/压缩包）文件后缀。 */
    public static boolean isFileExt(String ext) {
        if (ext == null || ext.isEmpty()) return false;
        for (String e : FILE_EXTS) if (e.equals(ext)) return true;
        return false;
    }

    /** 公开代码托管/直链站：不需要登录，也不该走「登录交接 + 继续让 AI 接着找」那套流程。 */
    private static final String[] PUBLIC_HOSTS = {
            "github.com", "gist.github.com", "api.github.com", "raw.githubusercontent.com",
            "objects.githubusercontent.com", "codeload.github.com",
            "cdn.jsdelivr.net", "fastly.jsdelivr.net", "testingcf.jsdelivr.net", "gcore.jsdelivr.net",
            "gitee.com", "gitlab.com", "bitbucket.org", "raw.gitmirror.com"
    };

    /** 是不是公开的直链/代码托管站（不需要用户登录）。 */
    public static boolean isPublicHost(String url) {
        String host = hostLower(url);
        if (host.isEmpty()) return false;
        for (String h : PUBLIC_HOSTS) {
            if (host.equals(h) || host.endsWith("." + h)) return true;
        }
        return false;
    }

    private static String hostLower(String url) {
        if (url == null) return "";
        String u = url.trim();
        int i = u.indexOf("://");
        if (i < 0) return "";
        String rest = u.substring(i + 3).toLowerCase(Locale.ROOT);
        int cut = rest.indexOf('/');
        if (cut >= 0) rest = rest.substring(0, cut);
        cut = rest.indexOf('?');
        if (cut >= 0) rest = rest.substring(0, cut);
        cut = rest.indexOf('#');
        if (cut >= 0) rest = rest.substring(0, cut);
        int at = rest.lastIndexOf('@');
        if (at >= 0) rest = rest.substring(at + 1);
        int colon = rest.indexOf(':');
        if (colon >= 0) rest = rest.substring(0, colon);
        if (rest.startsWith("www.")) rest = rest.substring(4);
        return rest;
    }

    /**
     * 把代码托管站的文件页 / 原始页 URL 换成能直接下载的直链；不是文件页返回 null。
     *  - https://github.com/&lt;o&gt;/&lt;r&gt;/blob/&lt;ref&gt;/&lt;path&gt; → https://cdn.jsdelivr.net/gh/&lt;o&gt;/&lt;r&gt;@&lt;ref&gt;/&lt;path&gt;
     *  - https://github.com/&lt;o&gt;/&lt;r&gt;/raw/&lt;ref&gt;/&lt;path&gt;  → 同上
     *  - https://raw.githubusercontent.com/&lt;o&gt;/&lt;r&gt;/&lt;ref&gt;/&lt;path&gt; → 同上
     *  - https://cdn.jsdelivr.net/gh/&lt;o&gt;/&lt;r&gt;@&lt;ref&gt;/&lt;path&gt;（本身就是直链）→ 原样返回
     * 说明：raw.githubusercontent.com 在本机网络不可达，所以统一换到 jsDelivr 镜像（已实测可用）。
     * 仓库首页 / tree 目录页（没有文件路径）返回 null——那仍然是页面。
     */
    public static String directDownloadUrl(String url) {
        return convert(url, true);
    }

    /**
     * 只认真正的「下载/Raw」链接（github.com/&lt;o&gt;/&lt;r&gt;/raw/… 与 raw.githubusercontent.com/…），
     * 不碰 /blob/ 文件查看页——用户在仓库里点文件名是去看内容，只有点「Raw / Download raw file」才算下载。
     */
    public static String rawDownloadUrl(String url) {
        return convert(url, false);
    }

    private static String convert(String url, boolean allowBlob) {
        if (url == null) return null;
        String u = url.trim();
        int scheme = u.indexOf("://");
        if (scheme < 0) return null;
        String proto = u.substring(0, scheme).toLowerCase(Locale.ROOT);
        if (!proto.equals("http") && !proto.equals("https")) return null;
        String host = hostLower(u);
        String after = u.substring(scheme + 3);
        int slash = after.indexOf('/');
        if (slash < 0) return null;
        String path = after.substring(slash + 1);
        if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        // 去掉查询串/锚点（jsDelivr 不需要 github 的 ?plain=1 之类）
        int cut = path.indexOf('?');
        if (cut >= 0) path = path.substring(0, cut);
        cut = path.indexOf('#');
        if (cut >= 0) path = path.substring(0, cut);
        while (path.startsWith("/")) path = path.substring(1);
        if (path.isEmpty()) return null;

        if (host.equals("cdn.jsdelivr.net") || host.equals("fastly.jsdelivr.net")
                || host.equals("testingcf.jsdelivr.net") || host.equals("gcore.jsdelivr.net")) {
            return isFileExt(extFromUrl(u)) ? u : null;
        }
        String[] seg = path.split("/");
        if (host.equals("github.com")) {
            // <owner>/<repo>/blob|raw/<ref>/<file...>；新版 raw 链接的 ref 是 refs/heads/<分支> 或 refs/tags/<标签>
            if (seg.length < 5) return null;
            String kind = seg[2];
            if (!kind.equals("blob") && !kind.equals("raw")) return null;
            if (kind.equals("blob") && !allowBlob) return null;
            int r = 3;
            if (seg.length >= 7 && seg[3].equals("refs")
                    && (seg[4].equals("heads") || seg[4].equals("tags"))) {
                r = 5;
            }
            return jsdelivr(seg[0], seg[1], seg[r], join(seg, r + 1));
        }
        if (host.equals("raw.githubusercontent.com")) {
            // <owner>/<repo>/<ref>/<file...>（也可能带 refs/heads|tags）
            if (seg.length < 4) return null;
            int r = 2;
            if (seg.length >= 6 && seg[2].equals("refs")
                    && (seg[3].equals("heads") || seg[3].equals("tags"))) {
                r = 4;
            }
            return jsdelivr(seg[0], seg[1], seg[r], join(seg, r + 1));
        }
        return null;
    }

    /** 是不是可以直接当下载处理的代码托管直链（/raw/、raw.githubusercontent.com、jsDelivr 带书籍后缀）。 */
    public static boolean isDirectDownloadUrl(String url) {
        return rawDownloadUrl(url) != null;
    }

    private static String jsdelivr(String owner, String repo, String ref, String rest) {
        if (owner.isEmpty() || repo.isEmpty() || ref.isEmpty() || rest.isEmpty()) return null;
        String out = "https://cdn.jsdelivr.net/gh/" + owner + "/" + repo + "@" + ref + "/" + rest;
        return isFileExt(extFromUrl(out)) ? out : null;
    }

    private static String join(String[] seg, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < seg.length; i++) {
            if (i > from) sb.append('/');
            sb.append(seg[i]);
        }
        return sb.toString();
    }

    /** jsDelivr 各镜像域名：主域名某些网络会被重置，下载失败时按顺序换下一个。 */
    private static final String[] JSDELIVR_HOSTS = {
            "cdn.jsdelivr.net", "fastly.jsdelivr.net", "testingcf.jsdelivr.net", "gcore.jsdelivr.net"
    };

    /**
     * 同一条直链的备用下载地址：jsDelivr 镜像（给了就换主机名，其它站只有原链接本身）。
     * 返回的列表第一个永远是原 url。
     */
    public static java.util.List<String> downloadCandidates(String url) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (url == null || url.isEmpty()) return out;
        out.add(url);
        String host = hostLower(url);
        boolean jsd = false;
        for (String h : JSDELIVR_HOSTS) if (h.equals(host)) jsd = true;
        if (!jsd) return out;
        int scheme = url.indexOf("://");
        String proto = url.substring(0, scheme + 3);
        int slash = url.indexOf('/', scheme + 3);
        String rest = slash < 0 ? "" : url.substring(slash);
        for (String h : JSDELIVR_HOSTS) {
            if (h.equals(host)) continue;
            out.add(proto + h + rest);
        }
        return out;
    }

    /**
     * 点候选链接应该做什么：
     *  - needsLogin（网盘）→ 打开页面交给用户；
     *  - 格式在 supportedExt 里 → 直接下载；
     *  - 格式为空/未知或不带文件后缀 → 当页面打开（书籍详情页/分享页，页面内下载会被接管）；
     *  - 明确是不支持的文件后缀（pdf/epub/mobi/zip…）→ 不支持。
     */
    public static int actionFor(String format, String url, boolean needsLogin, String[] supportedExt) {
        if (needsLogin) return ACT_PAGE;
        String f = normalizeFormat(format, url);
        for (String s : supportedExt == null ? new String[0] : supportedExt) {
            if (s.equals(f)) return ACT_DOWNLOAD;
        }
        if (f.isEmpty()) return ACT_PAGE;
        if (!isFileExt(f)) return ACT_PAGE;
        return ACT_UNSUPPORTED;
    }
}
