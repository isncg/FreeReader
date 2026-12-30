import com.freereader.android.core.finder.BookQuery;
import com.freereader.android.core.finder.Candidate;
import com.freereader.android.core.finder.FinderSearch;
import com.freereader.android.core.finder.SourceDef;
import com.freereader.android.core.ir.Book;
import com.freereader.android.core.text.TxtParser;
import com.freereader.android.finder.Downloader;
import com.freereader.android.finder.FileVerifier;
import com.freereader.android.finder.Http;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/**
 * 真网络端到端探针（JVM，不在 run-tests 里）：搜索 → 解析/打分/去重 → 下载 → 校验 → TXT 解析。
 * 走的是 FinderActivity 同一套 core/finder/Http/Downloader/FileVerifier 代码，只是没有 SQLite。
 * 用法: tools/finder-probe.sh ["查询词"] [输出目录]
 */
public final class FinderProbe {

    public static void main(String[] args) throws Exception {
        String query = args.length > 0 ? args[0] : "Pride and Prejudice";
        String outDir = args.length > 1 ? args[1] : System.getProperty("java.io.tmpdir", ".");
        String json = new String(Files.readAllBytes(Paths.get("app/src/main/assets/finder/sources.json")),
                StandardCharsets.UTF_8);
        List<SourceDef> defs = SourceDef.parse(json);
        long t0 = System.currentTimeMillis();
        FinderSearch.Result res = FinderSearch.search(BookQuery.parse(query), defs, new String[]{"txt"},
                url -> Http.getString(url, 4L * 1024 * 1024));
        System.out.println("search ms=" + (System.currentTimeMillis() - t0) + " candidates=" + res.candidates.size()
                + " errors=" + res.errors);
        if (res.candidates.isEmpty()) {
            System.out.println("NO CANDIDATES");
            System.exit(2);
        }
        int n = Math.min(res.candidates.size(), 5);
        for (int i = 0; i < n; i++) {
            Candidate c = res.candidates.get(i);
            System.out.println("  #" + i + " score=" + c.score + " 《" + c.title + "》 " + c.author
                    + " [" + c.format + "] " + c.sourceName + " url=" + c.downloadUrl + " page=" + c.pageUrl);
        }
        Candidate top = res.candidates.get(0);
        File dest = new File(outDir, "probe-" + top.itemId + ".part");
        long d0 = System.currentTimeMillis();
        long bytes = Downloader.download(top.downloadUrl, dest, 64L * 1024 * 1024, new Downloader.Listener() {
            @Override
            public void onProgress(long got, long total) {
            }

            @Override
            public boolean cancelled() {
                return false;
            }
        });
        byte[] data = Files.readAllBytes(dest.toPath());
        FileVerifier.Result v = FileVerifier.verifyTxt(data, top.title);
        System.out.println("download bytes=" + bytes + " ms=" + (System.currentTimeMillis() - d0)
                + " verify.ok=" + v.ok + " code=" + v.code + " detail=" + v.detail);
        if (v.ok) {
            Book b = TxtParser.parse(data, top.title);
            String head = b.sections.get(0).flatText;
            head = head.substring(0, Math.min(60, head.length())).replace('\n', ' ').replace(' ', '·');
            System.out.println("parsed title=《" + b.title + "》 sections=" + b.sections.size()
                    + " chars=" + b.totalChars() + " head=" + head);
        }
        dest.delete();
        if (!v.ok) System.exit(3);
        System.out.println("LIVE PROBE OK");
    }
}
