package com.freereader.android.engine;

/** 主题令牌：日间 / 纸黄 / 夜间 / 纯黑。 */
public final class Theme {
    public static final int DAY = 0;
    public static final int SEPIA = 1;
    public static final int NIGHT = 2;
    public static final int BLACK = 3;

    public final int id;
    public final int bg;
    public final int text;
    public final int secondary;
    public final int divider;
    /** 朗读当前句的高亮底色（半透明，画在文字下面）。 */
    public final int ttsHighlight;

    private Theme(int id, int bg, int text, int secondary, int divider, int ttsHighlight) {
        this.id = id;
        this.bg = bg;
        this.text = text;
        this.secondary = secondary;
        this.divider = divider;
        this.ttsHighlight = ttsHighlight;
    }

    public static Theme of(int id) {
        switch (id) {
            case SEPIA:
                return new Theme(SEPIA, 0xFFF4ECD8, 0xFF3B2F1E, 0xFF8B7A5E, 0xFFE0D3B8, 0x55E0B45C);
            case NIGHT:
                return new Theme(NIGHT, 0xFF15171A, 0xFFC9CDD3, 0xFF707781, 0xFF2A2E34, 0x553E6A9E);
            case BLACK:
                return new Theme(BLACK, 0xFF000000, 0xFFB9BFC7, 0xFF6A7078, 0xFF262626, 0x553E6A9E);
            case DAY:
            default:
                return new Theme(DAY, 0xFFFFFFFF, 0xFF1A1A1A, 0xFF8A8A8A, 0xFFE6E6E6, 0x55FFD54F);
        }
    }

    public static String name(int id) {
        switch (id) {
            case SEPIA:
                return "sepia";
            case NIGHT:
                return "night";
            case BLACK:
                return "black";
            default:
                return "day";
        }
    }

    public boolean isDark() {
        return id == NIGHT || id == BLACK;
    }

    /** 把书内 CSS 指定的颜色映射到当前主题下可读的颜色（夜间压亮度、提亮）。0 = 用主题文字色。 */
    public int mapCssColor(int css) {
        if (css == 0) return text;
        int r = (css >> 16) & 0xFF, g = (css >> 8) & 0xFF, b = css & 0xFF;
        double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        if (isDark()) {
            if (lum < 0.55) {
                // 太暗的颜色在夜间提亮：保留色相比例，整体拉到可读亮度
                double k = 0.80 / Math.max(0.05, lum);
                r = (int) Math.min(255, r * k + 60);
                g = (int) Math.min(255, g * k + 60);
                b = (int) Math.min(255, b * k + 60);
            }
        } else {
            if (lum > 0.7 && css != 0xFFFFFFFF) {
                // 太浅的颜色在日间压暗
                double k = 0.45 / lum;
                r = (int) (r * k);
                g = (int) (g * k);
                b = (int) (b * k);
            }
        }
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
