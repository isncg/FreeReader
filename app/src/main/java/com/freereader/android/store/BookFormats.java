package com.freereader.android.store;

import java.util.Locale;

/** 当前版本支持导入的书籍类型与压缩包类型（唯一清单；M1 起加 epub/fb2/md…）。 */
public final class BookFormats {

    /** 书籍正文格式（导入后可直接阅读；md 按纯文本读取，例如本地摘抄抄录文件；pdf 固定版式按页渲染）。 */
    public static final String[] SUPPORTED_EXT = {"txt", "epub", "md", "pdf"};
    /** 会自动解压、提取里面书籍的压缩包（ZIP / GZIP）。 */
    public static final String[] ARCHIVE_EXT = {"zip", "gz"};
    /** 明确识别、但当前不支持解压的压缩包（RAR/7Z 解码需第三方库与许可证，不做）。 */
    public static final String[] UNSUPPORTED_ARCHIVE_EXT = {"rar", "7z", "tar", "bz2", "xz", "tgz", "tbz", "cab"};
    /** 服务器常把 TXT/ZIP 标成这些后缀（或干脆没后缀）：允许下载，再按文件内容判断。 */
    public static final String[] SNIFFABLE_EXT = {"", "bin", "dat"};

    private BookFormats() {
    }

    /** 小写扩展名（不带点）；没有扩展名返回 ""。 */
    public static String ext(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean isSupportedExt(String ext) {
        return in(SUPPORTED_EXT, ext);
    }

    public static boolean isSupportedFile(String name) {
        return isSupportedExt(ext(name));
    }

    public static boolean isArchiveExt(String ext) {
        return in(ARCHIVE_EXT, ext);
    }

    public static boolean isUnsupportedArchiveExt(String ext) {
        return in(UNSUPPORTED_ARCHIVE_EXT, ext);
    }

    public static boolean isSniffableExt(String ext) {
        if (ext == null) return false;
        for (String s : SNIFFABLE_EXT) if (s.equals(ext)) return true;
        return false;
    }

    /** 正文格式或可自动解压的压缩包。 */
    public static boolean isAcceptedExt(String ext) {
        return isSupportedExt(ext) || isArchiveExt(ext);
    }

    public static boolean isAcceptedFile(String name) {
        return isAcceptedExt(ext(name));
    }

    /** SUPPORTED_EXT + ARCHIVE_EXT 合并（给 CandidateLinks.actionFor 判断哪些后缀可直接下载）。 */
    public static String[] acceptedExt() {
        String[] all = new String[SUPPORTED_EXT.length + ARCHIVE_EXT.length];
        System.arraycopy(SUPPORTED_EXT, 0, all, 0, SUPPORTED_EXT.length);
        System.arraycopy(ARCHIVE_EXT, 0, all, SUPPORTED_EXT.length, ARCHIVE_EXT.length);
        return all;
    }

    private static boolean in(String[] list, String ext) {
        if (ext == null || ext.isEmpty()) return false;
        for (String s : list) if (s.equals(ext)) return true;
        return false;
    }

    /** 给界面用的说明文字，如 "TXT"。 */
    public static String supportedLabel() {
        return joinLabel(SUPPORTED_EXT);
    }

    /** 给界面用的说明文字：支持的正文 + 自动解压的压缩包，如 "TXT、ZIP、GZ"。 */
    public static String acceptedLabel() {
        return joinLabel(acceptedExt());
    }

    private static String joinLabel(String[] exts) {
        StringBuilder sb = new StringBuilder();
        for (String s : exts) {
            if (sb.length() > 0) sb.append("、");
            sb.append(s.toUpperCase(Locale.ROOT));
        }
        return sb.toString();
    }
}
