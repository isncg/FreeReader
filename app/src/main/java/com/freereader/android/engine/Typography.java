package com.freereader.android.engine;

import android.util.DisplayMetrics;

import com.freereader.android.store.Prefs;

/** 不可变的排版快照：由 Prefs + 屏幕密度算出 px。分页/渲染只认它，改设置就新建一份。 */
public final class Typography {
    public final int fontChoice;
    public final float fontSizeSp;
    public final float lineSpacing;      // 行距：基线间距 / 字号（em）
    public final float indentEm;         // 用户首行缩进（CSS 未指定时用）
    public final float marginHdp;
    public final float marginVdp;
    public final float paragraphSpacingEm;
    public final int align;              // Style.ALIGN_JUSTIFY / ALIGN_LEFT
    public final int themeId;
    public final boolean titleOwnPage;   // 章节标题单独一页（false = 与下段同页）

    public final float density;
    public final float scaledDensity;
    public final float basePx;
    public final float marginHpx;
    public final float marginVpx;

    private Typography(Prefs p, DisplayMetrics dm) {
        fontChoice = p.font();
        fontSizeSp = p.fontSizeSp();
        lineSpacing = p.lineSpacing();
        indentEm = p.indentEm();
        marginHdp = p.marginHdp();
        marginVdp = p.marginVdp();
        paragraphSpacingEm = p.paragraphSpacingEm();
        align = p.align();
        themeId = p.theme();
        titleOwnPage = p.titleOwnPage();
        density = dm.density;
        scaledDensity = dm.scaledDensity;
        basePx = fontSizeSp * dm.scaledDensity;
        marginHpx = marginHdp * dm.density;
        marginVpx = marginVdp * dm.density;
    }

    public static Typography from(Prefs p, DisplayMetrics dm) {
        return new Typography(p, dm);
    }

    public String fontName() {
        switch (fontChoice) {
            case Prefs.FONT_SYSTEM_SANS:
                return "system_sans";
            case Prefs.FONT_SYSTEM_SERIF:
                return "system_serif";
            default:
                return "builtin_serif";
        }
    }

    public String alignName() {
        return align == com.freereader.android.core.ir.Style.ALIGN_LEFT ? "left" : "justify";
    }

    public String themeName() {
        return Theme.name(themeId);
    }
}
