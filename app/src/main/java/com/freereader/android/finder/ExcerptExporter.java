package com.freereader.android.finder;

import android.content.Context;
import android.os.Environment;

import com.freereader.android.core.excerpt.Excerpt;
import com.freereader.android.core.excerpt.ExcerptMarkdown;
import com.freereader.android.core.excerpt.ExcerptParts;
import com.freereader.android.core.excerpt.ExcerptStore;
import com.freereader.android.diag.Downloads;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 摘抄导出（android 层）：把摘抄写成 Markdown 到「下载/FreeReader/摘抄/<书名或标题>-摘抄.md」，
 * 同一来源（同一网址）一份文件、每次重写整份（带出处与版权声明，见 ExcerptMarkdown）。
 */
public final class ExcerptExporter {

    private ExcerptExporter() {
    }

    public static final String REL_DIR = "FreeReader/摘抄";

    private static final String MIME = "text/markdown";

    /** 给用户看的路径：真实绝对路径（/storage/emulated/0/Download/FreeReader/摘抄/xxx.md）。 */
    public static String displayPath(String fileName) {
        File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        return new File(new File(dl, REL_DIR), fileName).getAbsolutePath();
    }

    /** 导出某个来源（target 所在来源）的整份摘抄文件；返回给用户看的路径。 */
    public static String exportSource(Context ctx, List<Excerpt> all, Excerpt target) throws IOException {
        String name = ExcerptMarkdown.exportFileName(target, all);
        String md = ExcerptMarkdown.render(target, all, ExcerptMarkdown.fmt(System.currentTimeMillis()));
        Downloads.putOrOverwriteBytes(ctx, REL_DIR, name, MIME, md.getBytes(StandardCharsets.UTF_8));
        return displayPath(name);
    }

    /** 整书分段抄录合并后导出：Download/FreeReader/摘抄/<书名>-抄录(-<会话标签>).md（带出处与版权声明）。 */
    public static String exportBookCopy(Context ctx, ExcerptParts.Notebook nb, List<ExcerptParts.PartMeta> parts,
                                        String mergedText) throws IOException {
        return exportBookCopy(ctx, nb, parts, mergedText, "");
    }

    /** 同上，带当前会话标签：文件名与头部都带会话标签，不同会话的抄录文件互不覆盖。 */
    public static String exportBookCopy(Context ctx, ExcerptParts.Notebook nb, List<ExcerptParts.PartMeta> parts,
                                        String mergedText, String sessionTag) throws IOException {
        String book = nb == null ? "" : nb.book;
        String name = ExcerptMarkdown.copyFileName(book, sessionTag);
        String md = ExcerptMarkdown.renderBookCopy(nb, parts, mergedText, ExcerptMarkdown.fmt(System.currentTimeMillis()), sessionTag);
        Downloads.putOrOverwriteBytes(ctx, REL_DIR, name, MIME, md.getBytes(StandardCharsets.UTF_8));
        return displayPath(name);
    }

    /** 导出全部来源（每个来源一份文件）；返回导出的来源数。 */
    public static int exportAll(Context ctx, List<Excerpt> all) throws IOException {
        LinkedHashMap<String, Excerpt> firsts = new LinkedHashMap<>();
        for (Excerpt e : all) {
            String k = ExcerptStore.sourceKey(e);
            if (!firsts.containsKey(k)) firsts.put(k, e);
        }
        int n = 0;
        for (Excerpt first : firsts.values()) {
            exportSource(ctx, all, first);
            n++;
        }
        return n;
    }

    /** 删除一条摘抄后同步文件：该来源还有摘抄就重写文件，没有就删掉导出文件。 */
    public static void syncAfterDelete(Context ctx, List<Excerpt> remaining, Excerpt removed) throws IOException {
        String key = ExcerptStore.sourceKey(removed);
        Excerpt first = null;
        for (Excerpt e : remaining) {
            if (ExcerptStore.sourceKey(e).equals(key)) {
                first = e;
                break;
            }
        }
        if (first != null) {
            exportSource(ctx, remaining, first);
            return;
        }
        String name = ExcerptMarkdown.exportFileName(removed, remaining);
        Downloads.deleteIfExists(ctx, REL_DIR, name);
    }
}
