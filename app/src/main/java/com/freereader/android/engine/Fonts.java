package com.freereader.android.engine;

import android.content.Context;
import android.graphics.Typeface;

import com.freereader.android.core.ir.Style;
import com.freereader.android.diag.Log;
import com.freereader.android.store.Prefs;

/** 字体解析：内置思源宋体子集（assets/fonts/serif-sc-subset.ttf）+ 系统无衬线/衬线/等宽。 */
public final class Fonts {

    public static final String ASSET = "fonts/serif-sc-subset.ttf";

    private static Typeface builtin;
    private static boolean tried;

    private Fonts() {
    }

    /** 内置宋体子集；加载失败回退系统 serif（并写日志），不能崩。 */
    public static synchronized Typeface builtin(Context ctx) {
        if (!tried) {
            tried = true;
            try {
                builtin = Typeface.createFromAsset(ctx.getAssets(), ASSET);
            } catch (Throwable t) {
                builtin = null;
                Log.line("fonts", "内置字体加载失败: " + Log.stack(t));
            }
        }
        return builtin != null ? builtin : Typeface.create("serif", Typeface.NORMAL);
    }

    public static boolean builtinLoaded() {
        return builtin != null;
    }

    public static Typeface userFont(Context ctx, Typography typo) {
        switch (typo.fontChoice) {
            case Prefs.FONT_SYSTEM_SANS:
                return Typeface.create("sans-serif", Typeface.NORMAL);
            case Prefs.FONT_SYSTEM_SERIF:
                return Typeface.create("serif", Typeface.NORMAL);
            default:
                return builtin(ctx);
        }
    }

    public static Typeface resolve(Context ctx, Typography typo, Style st, boolean pre) {
        if (pre || (st != null && st.fontFamily == Style.FONT_MONO)) return Typeface.MONOSPACE;
        return userFont(ctx, typo);
    }
}
