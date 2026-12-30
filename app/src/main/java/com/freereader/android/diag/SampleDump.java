package com.freereader.android.diag;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.Build;
import android.os.SystemClock;
import android.text.StaticLayout;
import android.util.DisplayMetrics;

import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.Book;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.paginate.Page;
import com.freereader.android.core.paginate.PageList;
import com.freereader.android.core.text.TxtParser;
import com.freereader.android.engine.Fonts;
import com.freereader.android.engine.TextEngine;
import com.freereader.android.engine.Theme;
import com.freereader.android.engine.Typography;
import com.freereader.android.render.PagePainter;
import com.freereader.android.store.Prefs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 真机排版样张：用与阅读页完全相同的引擎/绘制路径，把内置样张文本排出来，
 * 写 下载/FreeReader/sample-<时间>/meta.json + page-NN.png。
 * 没有 adb，这份 meta.json 是 Termux 侧 tools/check-samples.py 断言禁则/孤寡行/溢出/耗时的唯一依据。
 */
public final class SampleDump {

    public static final int SAMPLE_VERSION = 1;
    public static final int PNG_BUDGET = 6;

    private SampleDump() {
    }

    public static String run(Context ctx) throws Exception {
        long wallStart = SystemClock.uptimeMillis();
        Prefs prefs = new Prefs(ctx);
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        Typography typo = Typography.from(prefs, dm);
        Theme theme = Theme.of(typo.themeId);
        int screenW = dm.widthPixels;
        int screenH = dm.heightPixels;
        float footerH = PagePainter.footerHeight(typo);
        float contentW = PagePainter.contentWidth(screenW, typo);
        float contentH = PagePainter.contentHeight(screenH, typo);
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String rel = "FreeReader/sample-" + ts + "/";

        long p0 = SystemClock.uptimeMillis();
        byte[] bytes = SampleText.TEXT.getBytes(StandardCharsets.UTF_8);
        Book book = TxtParser.parse(bytes, "排版样张");
        long parseSampleMs = SystemClock.uptimeMillis() - p0;

        JSONObject meta = new JSONObject();
        meta.put("sampleVersion", SAMPLE_VERSION);
        meta.put("appVersion", Log.version());
        meta.put("time", ts);
        JSONObject dev = new JSONObject();
        dev.put("model", Build.MODEL);
        dev.put("sdk", Build.VERSION.SDK_INT);
        dev.put("release", Build.VERSION.RELEASE);
        dev.put("screenW", screenW);
        dev.put("screenH", screenH);
        dev.put("density", dm.density);
        dev.put("scaledDensity", dm.scaledDensity);
        meta.put("device", dev);

        JSONObject ty = new JSONObject();
        ty.put("font", typo.fontName());
        ty.put("fontChoice", typo.fontChoice);
        ty.put("builtinFontLoaded", Fonts.builtinLoaded());
        ty.put("fontSizeSp", typo.fontSizeSp);
        ty.put("basePx", typo.basePx);
        ty.put("lineSpacing", typo.lineSpacing);
        ty.put("indentEm", typo.indentEm);
        ty.put("paragraphSpacingEm", typo.paragraphSpacingEm);
        ty.put("marginHdp", typo.marginHdp);
        ty.put("marginVdp", typo.marginVdp);
        ty.put("marginHpx", typo.marginHpx);
        ty.put("marginVpx", typo.marginVpx);
        ty.put("align", typo.alignName());
        ty.put("theme", typo.themeName());
        ty.put("contentWidth", contentW);
        ty.put("contentHeight", contentH);
        ty.put("footerHeight", footerH);
        meta.put("typography", ty);

        JSONArray secArr = new JSONArray();
        JSONArray pageArr = new JSONArray();
        int totalPages = 0;
        int pngCount = 0;
        int pngFailed = 0;
        int lineCount = 0;
        long paginateSampleMs = 0;
        for (int si = 0; si < book.sections.size(); si++) {
            Section sec = book.sections.get(si);
            JSONObject so = new JSONObject();
            so.put("index", si);
            so.put("title", sec.title);
            so.put("chars", sec.textLength());
            so.put("blocks", sec.blocks.size());
            secArr.put(so);

            long a = SystemClock.uptimeMillis();
            TextEngine eng = new TextEngine(ctx, sec, typo, theme, contentW);
            PageList pl = eng.paginate(contentH, Integer.MAX_VALUE);
            paginateSampleMs += SystemClock.uptimeMillis() - a;

            for (int pi = 0; pi < pl.size(); pi++) {
                Page page = pl.pages.get(pi);
                JSONObject po = new JSONObject();
                po.put("page", totalPages);
                po.put("section", si);
                po.put("pageInSection", pi);
                po.put("pagesInSection", pl.size());
                po.put("startOffset", page.startOffset);
                po.put("endOffset", page.endOffset);
                JSONArray lines = new JSONArray();
                for (Page.Piece pc : page.pieces) {
                    Block b = sec.blocks.get(pc.blockIndex);
                    StaticLayout lay = eng.staticLayout(b);
                    if (lay == null) continue;
                    int n = lay.getLineCount();
                    for (int li = pc.lineFrom; li <= pc.lineTo && li < n; li++) {
                        int relStart = lay.getLineStart(li);
                        int relEnd = lay.getLineEnd(li);
                        int absStart = Math.max(0, Math.min(b.flatStart + relStart, sec.flatText.length()));
                        int absEnd = Math.max(absStart, Math.min(b.flatStart + relEnd, sec.flatText.length()));
                        JSONObject lo = new JSONObject();
                        lo.put("block", pc.blockIndex);
                        lo.put("line", li);
                        lo.put("lines", n);
                        lo.put("start", absStart);
                        lo.put("end", absEnd);
                        lo.put("top", round2(pc.y + lay.getLineTop(li) - lay.getLineTop(pc.lineFrom)));
                        lo.put("bottom", round2(pc.y + lay.getLineBottom(li) - lay.getLineTop(pc.lineFrom)));
                        lo.put("baseline", round2(pc.y + lay.getLineBaseline(li) - lay.getLineTop(pc.lineFrom)));
                        lo.put("width", round2(lay.getLineWidth(li)));
                        lo.put("text", sec.flatText.substring(absStart, absEnd));
                        lines.put(lo);
                        lineCount++;
                    }
                }
                po.put("lines", lines);
                pageArr.put(po);

                if (pngCount < PNG_BUDGET) {
                    Bitmap bmp = Bitmap.createBitmap(screenW, screenH, Bitmap.Config.ARGB_8888);
                    Canvas c = new Canvas(bmp);
                    c.drawColor(theme.bg);
                    RectF content = new RectF(typo.marginHpx, typo.marginVpx,
                            screenW - typo.marginHpx, screenH - typo.marginVpx - footerH);
                    PagePainter.drawPage(c, sec, eng, page, content, theme);
                    PagePainter.drawFooter(c, screenW, screenH, typo, theme, book.titleOf(si),
                            "第 " + (pi + 1) + "/" + pl.size() + " 页");
                    try {
                        Downloads.putBitmap(ctx, rel, String.format(Locale.US, "page-%02d.png", pngCount + 1), bmp);
                        pngCount++;
                    } catch (Throwable pe) {
                        pngFailed++;
                        Log.line("sample", "PNG 写入失败 " + Log.stack(pe));
                    } finally {
                        bmp.recycle();
                    }
                }
                totalPages++;
            }
        }
        meta.put("sections", secArr);
        meta.put("pages", pageArr);

        JSONObject tm = new JSONObject();
        tm.put("parseSampleMs", parseSampleMs);
        tm.put("paginateSampleMs", paginateSampleMs);
        tm.put("samplePages", totalPages);
        tm.put("sampleLines", lineCount);
        tm.put("pngCount", pngCount);
        tm.put("pngFailed", pngFailed);

        // 1MB 合成中文 TXT 性能（不落盘，内存生成）
        String perfText = buildPerfText(1024 * 1024);
        byte[] perfBytes = perfText.getBytes(StandardCharsets.UTF_8);
        long q0 = SystemClock.uptimeMillis();
        Book pb = TxtParser.parse(perfBytes, "性能测试");
        long perfParseMs = SystemClock.uptimeMillis() - q0;
        Section ps = pb.sections.get(0);
        long q1 = SystemClock.uptimeMillis();
        TextEngine pe1 = new TextEngine(ctx, ps, typo, theme, contentW);
        pe1.paginate(contentH, 1);
        long perfFirstPageMs = SystemClock.uptimeMillis() - q1;
        long q2 = SystemClock.uptimeMillis();
        TextEngine pe2 = new TextEngine(ctx, ps, typo, theme, contentW);
        PageList ppl = pe2.paginate(contentH, Integer.MAX_VALUE);
        long perfFirstSectionMs = SystemClock.uptimeMillis() - q2;
        tm.put("perf1MB_fileBytes", perfBytes.length);
        tm.put("perf1MB_chars", perfText.length());
        tm.put("perf1MB_sections", pb.sections.size());
        tm.put("perf1MB_firstSectionChars", ps.textLength());
        tm.put("perf1MB_parseMs", perfParseMs);
        tm.put("perf1MB_firstPageMs", perfFirstPageMs);
        tm.put("perf1MB_firstSectionPages", ppl.size());
        tm.put("perf1MB_firstSectionPaginateMs", perfFirstSectionMs);
        Runtime rt = Runtime.getRuntime();
        tm.put("heapUsedKB", (rt.totalMemory() - rt.freeMemory()) / 1024);
        tm.put("wallMs", SystemClock.uptimeMillis() - wallStart);
        meta.put("timings", tm);

        Downloads.putBytes(ctx, rel, "meta.json", "application/json",
                meta.toString(1).getBytes(StandardCharsets.UTF_8));

        Log.line("sample", "样张已生成 Download/" + rel + " pages=" + totalPages + " png=" + pngCount
                + " parseSampleMs=" + parseSampleMs + " paginateSampleMs=" + paginateSampleMs
                + " | perf1MB: parse=" + perfParseMs + "ms firstPage=" + perfFirstPageMs
                + "ms firstSection(" + ps.textLength() + "字)=" + perfFirstSectionMs + "ms/" + ppl.size() + "p"
                + " | font=" + typo.fontName() + " " + typo.fontSizeSp + "sp line=" + typo.lineSpacing
                + " contentW=" + (int) contentW + " contentH=" + (int) contentH);
        return rel;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /** 生成约 target 个字符的中文 TXT（带章节标题，段落 ~190 字）。 */
    public static String buildPerfText(int target) {
        StringBuilder sb = new StringBuilder(target + 4096);
        int chapter = 1;
        while (sb.length() < target) {
            sb.append('第').append(chapter).append("章 性能测试章节\n");
            long chapterEnd = sb.length() + 19000L;
            while (sb.length() < chapterEnd && sb.length() < target) {
                sb.append("　　这是一段用于性能测试的中文正文，句子里包含常用的标点和 English words 以及数字 12345。");
                sb.append("阅读的舒适来自稳定的翻页速度与清晰的分页结果，我们在这里重复足够多的文字以逼近真实的章节长度。\n");
            }
            chapter++;
        }
        return sb.toString();
    }
}
