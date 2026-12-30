package com.freereader.android.core.finder;

/** 内置浏览器 UA 预设（纯 Java，JVM 可断言）：有些网盘在手机 UA 下只给「打开 App」下载页，切桌面 UA 才能留在网页里。 */
public final class UserAgents {

    private UserAgents() {
    }

    public static final String MODE_MOBILE = "mobile";
    public static final String MODE_DESKTOP = "desktop";
    public static final String MODE_CUSTOM = "custom";

    public static final String MOBILE =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/126.0.0.0 Mobile Safari/537.36";

    /** 桌面 Windows Chrome：网盘/搜索页给完整网页版，不弹 App 下载引导。 */
    public static final String DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/126.0.0.0 Safari/537.36";

    /** mode 解析成实际 UA 字符串：desktop → DESKTOP；custom 且非空 → 自定义；其它一律回退 MOBILE。 */
    public static String resolve(String mode, String custom) {
        if (MODE_DESKTOP.equals(mode)) return DESKTOP;
        if (MODE_CUSTOM.equals(mode) && custom != null && !custom.trim().isEmpty()) return custom.trim();
        return MOBILE;
    }

    /** 给界面显示的模式名。 */
    public static String label(String mode) {
        if (MODE_DESKTOP.equals(mode)) return "桌面（Windows Chrome）";
        if (MODE_CUSTOM.equals(mode)) return "自定义";
        return "手机（Android Chrome）";
    }
}
