package com.freereader.android.ui;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.OverScroller;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.freereader.android.core.format.epub.EpubParser;
import com.freereader.android.core.ir.Book;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.paginate.Page;
import com.freereader.android.core.paginate.PageList;
import com.freereader.android.core.pdf.PdfBook;
import com.freereader.android.core.pdf.PdfLink;
import com.freereader.android.core.pdf.PdfLinkIndex;
import com.freereader.android.core.pdf.PdfScroll;
import com.freereader.android.core.pdf.PdfStrips;
import com.freereader.android.core.pdf.PdfView;
import com.freereader.android.core.shelf.ProgressIo;
import com.freereader.android.core.text.TxtParser;
import com.freereader.android.core.tts.TtsController;
import com.freereader.android.diag.Log;
import com.freereader.android.engine.PdfSource;
import com.freereader.android.engine.TextEngine;
import com.freereader.android.engine.Theme;
import com.freereader.android.engine.TtsService;
import com.freereader.android.engine.Typography;
import com.freereader.android.render.PagePainter;
import com.freereader.android.render.ReaderView;
import com.freereader.android.store.LibraryStore;
import com.freereader.android.store.Prefs;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 阅读页：解析/分页都在单线程 worker 里做，UI 线程只画已算好的页。
 * 触摸：左 ⅓ 上一页，右 ⅓ 下一页，中间呼出菜单；菜单里有 目录 / 设置。
 */
public final class ReaderActivity extends Activity implements ReaderView.Listener {

    public static final String EXTRA_BOOK_ID = "bookId";

    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService worker;
    private ReaderView readerView;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private TextView tvTitle;
    private TextView tvProgress;

    private LibraryStore store;
    private ProgressIo progressIo;
    private Prefs prefs;
    private String bookId;
    private Typography typo;
    private Theme theme;
    private Book book;
    private String bookTitle = "";
    private int totalChars = 0;
    private int sectionIndex = 0;
    /** 最近一次翻章方向（+1 向后 / -1 向前）：用来跳过空节时选方向。 */
    private int navDir = 1;
    private int pageIndex = 0;
    private TextEngine engine;
    private PageList pages;
    private Section curSection;
    private volatile int epoch = 0;
    private int viewW = 0;
    private int viewH = 0;
    /** 排版中的目标；sectionIndex、pages、pageIndex 始终一起指向已显示的节。 */
    private int pendingSection = -1;
    private int pendingAnchor = 0;
    private boolean barsVisible = false;
    private Runnable saveTask;

    // 固定版式（PDF）：系统 PdfRenderer 按页渲染；sectionIndex = 页码，无文字层（不能朗读/搜索）
    private PdfSource pdf;
    private PdfLinkIndex pdfLinks = PdfLinkIndex.empty();
    private PdfView pdfView;
    private Bitmap pdfBitmap;
    private volatile int pdfRenderSeq = 0;
    /** 手势渲染节流（主线程读写）：有一帧在渲染时，中间的捏合/拖动合并成最后一次（pdfPendingView）。 */
    private boolean pdfInFlight = false;
    private boolean pdfPendingView = false;

    // 横屏连续滚动（PDF 横屏：按适宽上下连续滚，不再左右翻页）
    // 页面按视口高度切成横带渲染（每带 ≤ 一屏 10MB），LRU 只留几带 → 再长的页面也不撑爆内存
    private static final int STRIP_CACHE_MAX = 8;
    private PdfScroll scrollLayout;
    private final LinkedHashMap<Long, Bitmap> scrollStrips = new LinkedHashMap<Long, Bitmap>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Bitmap> eldest) {
            if (size() > STRIP_CACHE_MAX) {
                Bitmap b = eldest.getValue();
                if (b != null && !b.isRecycled()) b.recycle();
                return true;
            }
            return false;
        }
    };
    private final Set<Long> scrollPending = new HashSet<>();
    private volatile int scrollSeq = 0;
    private int scrollW = 0, scrollH = 0;
    private OverScroller scroller;
    private boolean flinging = false;

    // 朗读（系统 TTS，前台服务 TtsService 持有播放状态；手动翻页不影响朗读进度）
    private static final float[] TTS_RATES = {0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f};
    private LinearLayout ttsBar;
    private TextView ttsPlayBtn;
    private TextView ttsRateBtn;
    private TextView ttsVoiceBtn;
    private TextView ttsTopBtn;
    private boolean ttsListenerOn = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new LibraryStore(this);
        progressIo = new ProgressIo(store::close);
        prefs = new Prefs(this);
        worker = Executors.newSingleThreadExecutor();
        typo = Typography.from(prefs, getResources().getDisplayMetrics());
        theme = Theme.of(typo.themeId);
        bookId = getIntent().getStringExtra(EXTRA_BOOK_ID);
        buildUi();
        enterImmersive();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        loadBook();
    }

    @Override
    protected void onResume() {
        super.onResume();
        TtsService.addListener(bookId, ttsListener);
        ttsListenerOn = true;
        syncTtsUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (ttsListenerOn) {
            TtsService.removeListener(ttsListener);
            ttsListenerOn = false;
        }
        saveProgressNow();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (ttsListenerOn) {
            TtsService.removeListener(ttsListener);
            ttsListenerOn = false;
        }
        // 返回书架（Activity 结束）时暂停朗读；锁屏/切到后台（onPause/onStop，不 finish）继续读
        if (isFinishing() && bookId != null && TtsService.isActiveFor(bookId)) {
            TtsService.pauseReading(this);
            Log.line("tts", "返回书架，暂停朗读");
        }
        if (saveTask != null) saveProgressNow();
        readerView.setListener(null);
        ++epoch;
        cancelFixedRender();
        exitScrollMode();
        if (pdfBitmap != null) {
            readerView.setPdfBitmap(null);
            pdfBitmap.recycle();
            pdfBitmap = null;
        }
        // PdfSource 归 worker 所有：即使还在 open 或 render，也在其后关闭，不在主线程等锁。
        worker.execute(this::closePdf);
        worker.shutdown();
        progressIo.close();
    }

    private void closePdf() {
        if (pdf != null) {
            pdf.close();
            pdf = null;
        }
    }

    /** 所有 worker 提交和 shutdown 都在主线程；先挡住迟到的 UI 回调。 */
    private boolean inactive() {
        return isFinishing() || isDestroyed() || worker.isShutdown();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF101010);

        readerView = new ReaderView(this);
        readerView.setListener(this);
        readerView.setStyle(typo, theme);
        root.addView(readerView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶部菜单
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xF0181818);
        topBar.setPadding(dp(8), dp(6), dp(4), dp(6));
        topBar.setVisibility(View.GONE);
        TextView back = barButton("‹ 返回");
        back.setOnClickListener(v -> finish());
        topBar.addView(back);
        tvTitle = new TextView(this);
        tvTitle.setTextColor(0xFFFFFFFF);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        topBar.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView tocBtn = barButton("目录");
        tocBtn.setOnClickListener(v -> showToc());
        topBar.addView(tocBtn);
        ttsTopBtn = barButton("朗读");
        ttsTopBtn.setOnClickListener(v -> toggleTts());
        topBar.addView(ttsTopBtn);
        TextView setBtn = barButton("设置");
        setBtn.setOnClickListener(v -> showSettings());
        topBar.addView(setBtn);
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        root.addView(topBar, topLp);

        // 底部进度/章节切换
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setBackgroundColor(0xF0181818);
        bottomBar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bottomBar.setVisibility(View.GONE);
        TextView prevCh = barButton("上一章");
        prevCh.setOnClickListener(v -> {
            if (pendingSection >= 0) return;
            navDir = -1;
            if (book != null && sectionIndex > 0) requestRelayout(sectionIndex - 1, Integer.MAX_VALUE);
        });
        bottomBar.addView(prevCh, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        tvProgress = new TextView(this);
        tvProgress.setTextColor(0xFFFFFFFF);
        tvProgress.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvProgress.setGravity(Gravity.CENTER);
        bottomBar.addView(tvProgress, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView nextCh = barButton("下一章");
        nextCh.setOnClickListener(v -> {
            if (pendingSection >= 0) return;
            navDir = 1;
            if (book != null && sectionIndex + 1 < book.sections.size()) requestRelayout(sectionIndex + 1, 0);
        });
        bottomBar.addView(nextCh, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // 朗读控制条（朗读时显示，位于底部进度条上方）
        ttsBar = new LinearLayout(this);
        ttsBar.setOrientation(LinearLayout.HORIZONTAL);
        ttsBar.setGravity(Gravity.CENTER_VERTICAL);
        ttsBar.setBackgroundColor(0xF0181818);
        ttsBar.setPadding(dp(2), dp(2), dp(2), dp(2));
        ttsBar.setVisibility(View.GONE);
        TextView prevS = ttsButton("上一句");
        prevS.setOnClickListener(v -> TtsService.prevSentence(this));
        ttsBar.addView(prevS);
        ttsPlayBtn = ttsButton("暂停");
        ttsPlayBtn.setOnClickListener(v -> TtsService.togglePlay(this));
        ttsBar.addView(ttsPlayBtn);
        TextView nextS = ttsButton("下一句");
        nextS.setOnClickListener(v -> TtsService.nextSentence(this));
        ttsBar.addView(nextS);
        ttsRateBtn = ttsButton("语速1.0x");
        ttsRateBtn.setOnClickListener(v -> cycleTtsRate());
        ttsBar.addView(ttsRateBtn);
        ttsVoiceBtn = ttsButton("音色");
        ttsVoiceBtn.setOnClickListener(v -> openVoiceManage());
        ttsBar.addView(ttsVoiceBtn);
        TextView stopS = ttsButton("停止");
        stopS.setOnClickListener(v -> TtsService.stopReading(this));
        ttsBar.addView(stopS);

        LinearLayout bottomStack = new LinearLayout(this);
        bottomStack.setOrientation(LinearLayout.VERTICAL);
        bottomStack.addView(ttsBar);
        bottomStack.addView(bottomBar);
        FrameLayout.LayoutParams botLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        root.addView(bottomStack, botLp);

        setContentView(root);
    }

    /** 朗读控制条按钮：比顶栏按钮窄一点，6 个按钮能挤进 360dp 宽的小屏。 */
    private TextView ttsButton(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setPadding(dp(7), dp(10), dp(7), dp(10));
        tv.setClickable(true);
        tv.setBackgroundColor(0x00000000);
        return tv;
    }

    private void openVoiceManage() {
        startActivity(new Intent(this, VoiceManageActivity.class));
    }

    private TextView barButton(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        tv.setClickable(true);
        tv.setBackgroundColor(0x00000000);
        return tv;
    }

    private void enterImmersive() {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            Api30.enter(w);
        } else {
            Api26.enter(w);
        }
    }

    @TargetApi(30)
    private static final class Api30 {
        static void enter(Window w) {
            w.setDecorFitsSystemWindows(false);
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    @TargetApi(26)
    private static final class Api26 {
        static void enter(Window w) {
            w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    // ---------- 打开书 ----------

    private static byte[] readFile(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream((int) Math.max(1024, f.length()));
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        }
    }

    private Book parseBook(LibraryStore.BookRecord rec, byte[] data) throws IOException {
        String fmt = rec.format == null ? "" : rec.format.toUpperCase(Locale.ROOT);
        if ("TXT".equals(fmt)) {
            return TxtParser.parse(data, rec.title);
        }
        if ("EPUB".equals(fmt)) {
            try {
                return EpubParser.parse(data, rec.title);
            } catch (EpubParser.EpubException e) {
                throw new IOException(e.getMessage() == null ? "EPUB 解析失败" : e.getMessage());
            }
        }
        throw new IOException("暂不支持的格式：" + rec.format);
    }

    private void loadBook() {
        final String id = bookId;
        progressIo.execute(() -> {
            try {
                LibraryStore.BookRecord rec = store.getBook(id);
                if (rec == null) throw new IOException("书不存在");
                LibraryStore.Progress pr = store.getProgress(id);
                main.post(() -> {
                    if (!inactive()) loadContent(rec, pr);
                });
            } catch (Throwable t) {
                reportOpenFailure(t);
            }
        });
    }

    private void loadContent(LibraryStore.BookRecord rec, LibraryStore.Progress pr) {
        worker.execute(() -> {
            if (worker.isShutdown()) return;
            try {
                // PDF（固定版式）：只用系统 PdfRenderer 打开文件读页数，不把整份文件读进内存
                if ("PDF".equals(rec.format == null ? "" : rec.format.toUpperCase(Locale.ROOT))) {
                    long t0 = SystemClock.uptimeMillis();
                    File pdfFile = new File(rec.path);
                    pdf = PdfSource.open(pdfFile);
                    if (worker.isShutdown()) return;
                    Book pb = PdfBook.model(rec.title, rec.author, pdf.pageCount());
                    long openMs = SystemClock.uptimeMillis() - t0;
                    // 链接注释（PdfRenderer 没有链接 API，自己解析）：大书可能要几百 ms，在 worker 里做
                    long t1 = SystemClock.uptimeMillis();
                    final PdfLinkIndex links = PdfLinkIndex.extract(pdfFile);
                    long linkMs = SystemClock.uptimeMillis() - t1;
                    int si = 0;
                    if (pr != null && pr.sectionIndex >= 0 && pr.sectionIndex < pb.sections.size()) {
                        si = pr.sectionIndex;
                    }
                    final int fsi = si;
                    Log.line("reader", "打开《" + rec.title + "》 format=PDF pages=" + pb.sections.size()
                            + " openMs=" + openMs + " links=" + links.totalLinks() + "(" + links.linkedPages()
                            + "页) linkMs=" + linkMs + (pr != null ? " resume=" + fsi : " 新书"));
                    main.post(() -> {
                        if (inactive()) return;
                        pdfLinks = links;
                        onBookLoaded(rec, pb, fsi, 0);
                    });
                    return;
                }
                byte[] data = readFile(new File(rec.path));
                long t0 = SystemClock.uptimeMillis();
                Book b = parseBook(rec, data);
                long parseMs = SystemClock.uptimeMillis() - t0;
                int si = 0;
                int off = 0;
                if (pr != null && pr.sectionIndex >= 0 && pr.sectionIndex < b.sections.size()) {
                    si = pr.sectionIndex;
                    off = pr.charOffset;
                }
                final int fsi = si;
                final int foff = off;
                Log.line("reader", "打开《" + rec.title + "》 format=" + rec.format + " size=" + data.length
                        + " sections=" + b.sections.size() + " parseMs=" + parseMs
                        + (pr != null ? " resume=" + fsi + ":" + foff : " 新书"));
                main.post(() -> onBookLoaded(rec, b, fsi, foff));
            } catch (Throwable t) {
                closePdf();
                reportOpenFailure(t);
            }
        });
    }

    private void reportOpenFailure(Throwable t) {
        Log.line("reader", "打开失败 " + Log.stack(t));
        final String msg = t.getMessage() == null ? t.toString() : t.getMessage();
        main.post(() -> {
            if (inactive()) return;
            readerView.setMessage("无法打开这本书\n" + msg);
            Toast.makeText(this, "打开失败：" + msg, Toast.LENGTH_LONG).show();
        });
    }

    private void onBookLoaded(LibraryStore.BookRecord rec, Book b, int si, int off) {
        if (inactive()) return;
        book = b;
        bookTitle = rec.title;
        boolean fixed = b.isFixedLayout();
        totalChars = fixed ? b.sections.size() : b.totalChars();
        if (fixed) {
            pdfModeOnUi();
            applyPdfOrientation();
        }
        TtsService.Snapshot ttsSn = TtsService.snapshot();
        if (ttsSn != null && bookId != null && bookId.equals(ttsSn.bookId) && TtsService.isActiveFor(bookId)
                && ttsSn.sectionIndex >= 0 && ttsSn.sectionIndex < b.sections.size()) {
            si = ttsSn.sectionIndex;
            off = ttsSn.sentenceStart;
        }
        sectionIndex = si;
        pendingAnchor = Math.max(0, off);
        tvTitle.setText(bookTitle);
        {
            // 书的结构写日志（节数 + 前 16 节标题/字数），排查章节切分问题用
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < b.sections.size() && i < 16; i++) {
                Section s = b.sections.get(i);
                if (i > 0) sb.append(" | ");
                sb.append(i).append(":").append(s.title).append("(").append(s.textLength()).append(")");
            }
            Log.line("reader", "结构 " + rec.title + " sections=" + b.sections.size() + " " + sb);
        }
        if (!fixed && totalChars == 0) {
            boolean hasAny = false;
            for (Section s : b.sections) {
                if (Book.hasContent(s)) {
                    hasAny = true;
                    break;
                }
            }
            if (!hasAny) {
                readerView.setMessage("这本书没有可显示的文本");
                Log.line("reader", "空书：" + rec.title);
                return;
            }
            // 只有图片等无文字内容的节：进度按 1 字保护除零
            totalChars = 1;
        }
        if (viewW > 0 && viewH > 0) {
            requestRelayout(sectionIndex, pendingAnchor);
        }
    }

    // ---------- 排版 ----------

    private int currentAnchor() {
        if (pages != null && !pages.pages.isEmpty()) {
            return pages.pages.get(Math.max(0, Math.min(pageIndex, pages.size() - 1))).startOffset;
        }
        return pendingAnchor;
    }

    @Override
    public void onSizeReady(int w, int h) {
        viewW = w;
        viewH = h;
        if (book != null && totalChars > 0) {
            if (pendingSection >= 0) requestRelayout(pendingSection, pendingAnchor);
            else requestRelayout(sectionIndex, currentAnchor());
        }
    }

    private void requestRelayout(int secIdx, int anchorOffset) {
        if (inactive() || book == null) return;
        if (book.isFixedLayout()) {
            // 固定版式（PDF）：一页一节，按页渲染（不依赖版心/字号）
            showFixedPage(secIdx);
            return;
        }
        if (viewW <= 0 || viewH <= 0) return;
        if (secIdx < 0 || secIdx >= book.sections.size()) return;
        // 只有标题没有正文的空节直接跳过，别停在“没有可显示的内容”
        int readable = book.readableSection(secIdx, navDir);
        if (readable >= 0 && readable != secIdx) {
            Log.line("layout", "跳过空节 sec=" + secIdx + " → " + readable + " dir=" + navDir);
            anchorOffset = navDir < 0 ? Integer.MAX_VALUE : 0;
            secIdx = readable;
        }
        final Typography t = typo;
        final Theme th = theme;
        final Section sec = book.sections.get(secIdx);
        final float cw = PagePainter.contentWidth(viewW, t);
        final float ch = PagePainter.contentHeight(viewH, t);
        if (cw < 40 || ch < 40) return;
        final int myEpoch = ++epoch;
        final int anchor = Math.max(0, anchorOffset);
        final int effSec = secIdx;
        pendingSection = effSec;
        pendingAnchor = anchor;
        Log.line("layout", "请求 sec=" + secIdx + " anchor=" + anchor + " cw=" + (int) cw + " ch=" + (int) ch
                + " font=" + t.fontName() + " " + t.fontSizeSp + "sp line=" + t.lineSpacing
                + " indent=" + t.indentEm + " marginH=" + t.marginHdp + " marginV=" + t.marginVdp
                + " align=" + t.alignName() + " theme=" + t.themeName() + " paraGap=" + t.paragraphSpacingEm);
        worker.execute(() -> {
            if (myEpoch != epoch) return;
            try {
                long t0 = SystemClock.uptimeMillis();
                TextEngine eng = new TextEngine(this, sec, t, th, cw, book != null ? book.resources : null);
                PageList pl = eng.paginate(ch, Integer.MAX_VALUE);
                int pi = pl.size() == 0 ? 0 : pl.findPage(anchor);
                long ms = SystemClock.uptimeMillis() - t0;
                main.post(() -> {
                    if (myEpoch != epoch || inactive()) return;
                    pendingSection = -1;
                    sectionIndex = effSec;
                    engine = eng;
                    pages = pl;
                    curSection = sec;
                    pageIndex = pi;
                    readerView.setStyle(t, th);
                    readerView.setContent(sec, eng, pl, pi, pl.size() == 0 ? "（没有可显示的内容）" : "正在排版…");
                    updateFooter();
                    syncTtsAfterLayout(pl, effSec);
                    Log.line("layout", "完成 sec=" + effSec + " pages=" + pl.size() + " page=" + pageIndex + " ms=" + ms);
                    scheduleSave();
                });
            } catch (Throwable ex) {
                Log.line("layout", "失败 " + Log.stack(ex));
                main.post(() -> {
                    if (myEpoch != epoch || inactive()) return;
                    pendingSection = -1;
                    Toast.makeText(this, "排版失败：" + ex, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    // ---------- 固定版式（PDF）渲染 ----------

    /** 固定版式的界面收尾：隐藏朗读按钮（无文字层）。 */
    private void pdfModeOnUi() {
        if (ttsTopBtn != null) ttsTopBtn.setVisibility(View.GONE);
        if (ttsBar != null) ttsBar.setVisibility(View.GONE);
        readerView.setStyle(typo, theme);
    }

    /** PDF 的屏幕方向：设置里选了「固定横屏连续滚动」就强制横屏，否则跟随系统（横屏时自动切连续滚动）。 */
    private void applyPdfOrientation() {
        if (book == null || !book.isFixedLayout()) return;
        setRequestedOrientation(prefs.pdfLandscape()
                ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    }

    /** 显示固定版式的某一页（一页一节）：重置为适页/适宽并异步渲染。 */
    private void showFixedPage(int req) {
        if (inactive() || book == null || pdf == null) return;
        int n = book.sections.size();
        int p = Math.max(0, Math.min(req, n - 1));
        sectionIndex = p;
        pageIndex = 0;
        pendingAnchor = 0;
        curSection = book.sections.get(p);
        PageList pl = new PageList();
        Page pg = new Page();
        pg.startOffset = 0;
        pg.endOffset = 1;
        pl.pages.add(pg);
        pages = pl;
        engine = null;
        if (viewW <= 0 || viewH <= 0) return; // 等 onSizeReady
        readerView.setStyle(typo, theme);
        updateFooter();
        scheduleSave();
        if (isLandscape()) {
            cancelFixedRender(); // 横屏布局还在准备时，竖屏位图和合并的手势也不得再上屏
            // 横屏：上下连续滚动（按适宽），不做左右翻页
            if (scrollLayout != null) {
                stopFling();
                if (scrollW != viewW || scrollH != viewH) {
                    ++scrollSeq;
                    scrollW = viewW;
                    scrollH = viewH;
                    scrollLayout.layout(viewW, viewH, pdfGapPx());
                    clearScrollStrips();
                    readerView.setScrollMode(scrollLayout, scrollStrips);
                }
                scrollLayout.scrollToPage(p);
                readerView.setScrollY(scrollLayout.scroll());
                sectionIndex = p;
                updateFooter();
                renderVisibleStrips();
                return;
            }
            enterScrollMode(p);
            return;
        }
        exitScrollMode();
        pdfView = null;
        renderFixedPage(false);
        Log.line("pdf", "显示 page=" + (p + 1) + "/" + n + " cw=" + viewW + " ch=" + viewH
                + " crop=" + prefs.pdfCrop() + " fit=" + (prefs.pdfFitWidth() ? "width" : "page"));
    }

    private boolean isLandscape() {
        return viewW > 0 && viewH > 0 && viewW > viewH;
    }

    private float pdfGapPx() {
        return 12f * typo.density;
    }

    // ---------- 横屏连续滚动（PDF） ----------

    /** 进入横屏连续滚动：worker 取齐各页尺寸（只读宽高）→ 主线程建布局、上屏、渲染可见页。 */
    private void enterScrollMode(int startPage) {
        if (inactive() || book == null || pdf == null || !isLandscape()) return;
        final int n = book.sections.size();
        final int page = Math.max(0, Math.min(startPage, n - 1));
        final int seq = ++scrollSeq;
        final long t0 = SystemClock.uptimeMillis();
        Log.line("pdf", "进入横屏连续滚动 start=" + (page + 1) + "/" + n + " cw=" + viewW + " ch=" + viewH);
        worker.execute(() -> {
            if (seq != scrollSeq) return;
            try {
                // 不逐页问尺寸（1727 页要 7 秒、3543 页要 14 秒）：先按首页尺寸假设所有页，只量首页与当前页；
                // 滚动到尺寸不同的页时再按实际尺寸修正（PdfScroll.setPageSize）
                int[] sz0 = pdf.pageSize(0);
                int[] szp = page == 0 ? sz0 : pdf.pageSize(page);
                long ms = SystemClock.uptimeMillis() - t0;
                float[] cw = new float[n];
                float[] ch = new float[n];
                java.util.Arrays.fill(cw, sz0[0]);
                java.util.Arrays.fill(ch, sz0[1]);
                final PdfScroll sl = new PdfScroll(cw, ch);
                if (page != 0) sl.setPageSize(page, szp[0], szp[1]);
                main.post(() -> {
                    if (seq != scrollSeq || inactive() || book == null || !book.isFixedLayout()) return;
                    if (!isLandscape()) return;
                    sl.layout(viewW, viewH, pdfGapPx());
                    sl.scrollToPage(page);
                    scrollLayout = sl;
                    scrollW = viewW;
                    scrollH = viewH;
                    clearScrollStrips();
                    readerView.setStyle(typo, theme);
                    readerView.setScrollMode(sl, scrollStrips);
                    if (pdfBitmap != null) {
                        pdfBitmap.recycle();
                        pdfBitmap = null;
                    }
                    readerView.setScrollY(sl.scroll());
                    sectionIndex = Math.max(0, Math.min(page, book.sections.size() - 1));
                    updateFooter();
                    scheduleSave();
                    renderVisibleStrips();
                    Log.line("pdf", "横屏滚动布局 pages=" + sl.pageCount() + " total=" + Math.round(sl.totalHeight())
                            + " maxScroll=" + Math.round(sl.maxScroll()) + " 量首页/当前页ms=" + ms);
                });
            } catch (Throwable e) {
                Log.line("pdf", "横屏滚动准备失败 " + Log.stack(e));
                final String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                main.post(() -> {
                    if (seq == scrollSeq && !inactive()) {
                        Toast.makeText(this, "PDF 进入连续滚动失败：" + msg, Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private void exitScrollMode() {
        scrollSeq++;
        stopFling();
        if (scrollLayout == null) return;
        scrollLayout = null;
        scrollW = 0;
        scrollH = 0;
        clearScrollStrips();
        readerView.setScrollMode(null, null);
    }

    private void clearScrollStrips() {
        for (Bitmap b : scrollStrips.values()) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
        scrollStrips.clear();
        scrollPending.clear();
    }

    /** 丢掉某一页已渲染的横带（该页尺寸被修正后重排用）。 */
    private void clearStripsForPage(int page) {
        long lo = ((long) page) << 32;
        long hi = ((long) (page + 1)) << 32;
        Iterator<Map.Entry<Long, Bitmap>> it = scrollStrips.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Bitmap> e = it.next();
            long k = e.getKey();
            if (k >= lo && k < hi) {
                it.remove();
                Bitmap b = e.getValue();
                if (b != null && !b.isRecycled()) b.recycle();
            }
        }
    }

    /** 为可见页（+ 下面预取一条横带）请求渲染；已完成或已排队的跳过。 */
    private void renderVisibleStrips() {
        renderVisibleStrips(true);
    }

    private void renderVisibleStrips(boolean prefetch) {
        final PdfScroll sl = scrollLayout;
        if (inactive() || sl == null || pdf == null || book == null) return;
        final int seq = scrollSeq;
        final float stripH = sl.viewHeight();
        if (stripH <= 0f) return;
        if (scrollPending.size() > 12) return; // 滚动太快：等队列消化，别无限排队
        final int first = sl.firstVisible();
        final int last = sl.lastVisible();
        for (int p = first; p <= last; p++) {
            float h = sl.pageHeight(p);
            float top = sl.pageTop(p);
            int s0 = PdfStrips.firstVisible(h, top, sl.scroll(), stripH, stripH);
            int s1 = PdfStrips.lastVisible(h, top, sl.scroll(), stripH, stripH);
            if (prefetch && p == last && s1 + 1 < PdfStrips.stripCount(h, stripH)) s1 = s1 + 1; // 预取下面一条
            for (int st = s0; st <= s1; st++) {
                final long key = PdfStrips.key(p, st);
                if (scrollStrips.containsKey(key) || scrollPending.contains(key)) continue;
                scrollPending.add(key);
                final int page = p;
                final int strip = st;
                final float expW = sl.pageWidthPt(page);
                final float expH = sl.pageHeightPt(page);
                final float scale = sl.pageScale(page);
                final int bh = Math.max(1, (int) Math.ceil(PdfStrips.stripHeight(h, strip, stripH)));
                final float offsetY = strip * stripH;
                final int w = viewW;
                worker.execute(() -> {
                    if (seq != scrollSeq) return;
                    try {
                        int[] sz = pdf.pageSize(page);
                        if (Math.abs(sz[0] - expW) > 0.01f || Math.abs(sz[1] - expH) > 0.01f) {
                            // 这页尺寸和首页假设不同：交给主线程改布局，再按新布局重排横带（罕见：混排尺寸的 PDF）
                            main.post(() -> {
                                if (seq != scrollSeq || inactive()) return;
                                scrollPending.remove(key);
                                if (sl.setPageSize(page, sz[0], sz[1])) {
                                    Log.line("pdf", "横屏滚动：第 " + (page + 1) + " 页尺寸 " + sz[0] + "x" + sz[1]
                                            + " 与首页不同，已修正布局");
                                    clearStripsForPage(page);
                                    readerView.setScrollY(sl.scroll());
                                }
                                renderVisibleStrips(false);
                            });
                            return;
                        }
                        long t0 = SystemClock.uptimeMillis();
                        Bitmap bmp = pdf.renderStrip(page, w, bh, scale, offsetY);
                        long ms = SystemClock.uptimeMillis() - t0;
                        // 日志在 worker 线程写（MediaStore 写文件在 UI 线程会卡滚动）
                        Log.line("pdf", "滚动横带 page=" + (page + 1) + " strip=" + strip + " h=" + bh + " ms=" + ms);
                        main.post(() -> {
                            if (seq != scrollSeq || inactive()) {
                                bmp.recycle();
                                return;
                            }
                            scrollPending.remove(key);
                            Bitmap old = scrollStrips.put(key, bmp);
                            if (old != null && old != bmp && !old.isRecycled()) old.recycle();
                            readerView.invalidate();
                            // 队列消化后补渲染：快滚时跳过的请求在这里接上，保证停下来后屏幕最终填满
                            // （不带预取，否则会一页接一页把整本书都渲染下去）
                            renderVisibleStrips(false);
                        });
                    } catch (Throwable e) {
                        Log.line("pdf", "滚动横带渲染失败 page=" + (page + 1) + " strip=" + strip + " " + Log.stack(e));
                        main.post(() -> {
                            if (seq == scrollSeq && !inactive()) scrollPending.remove(key);
                        });
                    }
                });
            }
        }
    }

    /** 滚动后：更新当前页（视口中心所在页）、页脚、保存进度，并补渲染新露出的横带。 */
    private void onFixedScrollChanged() {
        if (scrollLayout == null || book == null) return;
        int cp = scrollLayout.currentPage();
        if (cp != sectionIndex) {
            sectionIndex = cp;
            pendingAnchor = 0;
            if (cp >= 0 && cp < book.sections.size()) curSection = book.sections.get(cp);
            updateFooter();
            scheduleSave();
        }
        renderVisibleStrips();
    }

    @Override
    public void onPdfTap(float x, float y) {
        if (handlePdfLinkTap(x, y)) return;
        if (scrollLayout != null) {
            // 横屏滚动：没点到链接就单击呼出/收起菜单（不左右翻页）
            onTapCenter();
            return;
        }
        // 竖屏分页：左 ⅓ 上一页 / 右 ⅓ 下一页 / 中间呼菜单
        if (x < viewW * 0.33f) onTapPrev();
        else if (x > viewW * 0.67f) onTapNext();
        else onTapCenter();
    }

    /** 点在 PDF 链接注释上 → 执行（外部链接开浏览器 / 内部链接跳页），命中返回 true。 */
    private boolean handlePdfLinkTap(float x, float y) {
        if (pdfLinks == null || book == null || !book.isFixedLayout()) return false;
        float tolPx = 6f * typo.density;
        if (scrollLayout != null) {
            float contentY = scrollLayout.scroll() + y;
            int first = scrollLayout.firstVisible();
            int last = scrollLayout.lastVisible();
            for (int p = first; p <= last; p++) {
                List<PdfLink> ls = pdfLinks.linksForPage(p);
                if (ls.isEmpty()) continue;
                float top = scrollLayout.pageTop(p);
                float hgt = scrollLayout.pageHeight(p);
                if (contentY < top || contentY > top + hgt) continue;
                float scale = scrollLayout.pageScale(p);
                if (scale <= 0f) continue;
                float px = x / scale;
                float py = (contentY - top) / scale;
                PdfLink hit = PdfLinkIndex.hitTest(ls, px, py, tolPx / scale);
                if (hit != null) {
                    openPdfLink(hit);
                    return true;
                }
            }
            return false;
        }
        if (pdfView == null || pdfView.scale <= 0f) return false;
        List<PdfLink> ls = pdfLinks.linksForPage(sectionIndex);
        if (ls.isEmpty()) return false;
        // 视口像素 → 页面 pt（左上原点）
        float px = (x - pdfView.tx) / pdfView.scale + pdfView.originX;
        float py = (y - pdfView.ty) / pdfView.scale + pdfView.originY;
        PdfLink hit = PdfLinkIndex.hitTest(ls, px, py, tolPx / pdfView.scale);
        if (hit != null) {
            openPdfLink(hit);
            return true;
        }
        return false;
    }

    private void openPdfLink(PdfLink l) {
        if (l.isExternal()) {
            Log.line("pdf", "点击外部链接");
            String low = l.uri.toLowerCase(Locale.ROOT);
            if (low.startsWith("http://") || low.startsWith("https://")) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(l.uri)));
                } catch (Throwable t) {
                    Toast.makeText(this, "没有可用的浏览器打开这个链接", Toast.LENGTH_SHORT).show();
                }
            } else {
                Toast.makeText(this, "暂不支持打开这种链接：" + l.uri, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (l.targetPage >= 0 && book != null) {
            int n = book.sections.size();
            int p = Math.max(0, Math.min(l.targetPage, n - 1));
            Log.line("pdf", "点击内部链接 → 第 " + (p + 1) + " 页");
            navDir = p >= sectionIndex ? 1 : -1;
            requestRelayout(p, 0);
        }
    }

    @Override
    public void onPdfScrollBy(float dy) {
        if (scrollLayout == null) return;
        stopFling();
        // dy 是手指位移（往下拖为正）：内容跟着手指走 → 滚动位置反向变化
        scrollLayout.scrollBy(-dy);
        readerView.setScrollY(scrollLayout.scroll());
        onFixedScrollChanged();
    }

    @Override
    public void onPdfFling(float velocityY) {
        if (scrollLayout == null) return;
        if (scroller == null) scroller = new OverScroller(this);
        // velocityY 是手指速度（往上甩为负）：内容同向继续走 → 滚动位置用相反方向的速度
        scroller.fling(0, Math.round(scrollLayout.scroll()), 0, Math.round(-velocityY),
                0, 0, 0, Math.round(scrollLayout.maxScroll()));
        flinging = true;
        readerView.removeCallbacks(flingTick);
        readerView.postOnAnimation(flingTick);
    }

    private void stopFling() {
        flinging = false;
        readerView.removeCallbacks(flingTick);
        if (scroller != null) scroller.forceFinished(true);
    }

    private final Runnable flingTick = new Runnable() {
        @Override
        public void run() {
            if (inactive() || !flinging || scroller == null || scrollLayout == null) return;
            if (scroller.computeScrollOffset()) {
                scrollLayout.setScroll(scroller.getCurrY());
                readerView.setScrollY(scrollLayout.scroll());
                onFixedScrollChanged();
                readerView.postOnAnimation(this);
            } else {
                flinging = false;
                renderVisibleStrips();
            }
        }
    };

    private void cancelFixedRender() {
        ++pdfRenderSeq;
        pdfInFlight = false;
        pdfPendingView = false;
        pdfView = null;
    }

    /**
     * 渲染当前 PDF 页（后台线程出位图、主线程上屏）。keepView=true 时沿用当前缩放/平移（捏合、拖动），
     * 否则按适页/适宽重新适配。多次请求只认最后一次（pdfRenderSeq），旧的直接丢弃。
     */
    private void renderFixedPage(boolean keepView) {
        if (inactive() || isLandscape() || scrollLayout != null || book == null || pdf == null
                || viewW <= 0 || viewH <= 0) return;
        if (keepView && pdfInFlight) {
            pdfPendingView = true;
            return;
        }
        pdfInFlight = true;
        pdfPendingView = false;
        final int page = sectionIndex;
        final int w = viewW, h = viewH;
        final boolean crop = prefs.pdfCrop();
        final int fitMode = prefs.pdfFitWidth() ? PdfView.FIT_WIDTH : PdfView.FIT_PAGE;
        final PdfView keep = keepView ? pdfView : null;
        final int seq = ++pdfRenderSeq;
        final long t0 = SystemClock.uptimeMillis();
        worker.execute(() -> {
            if (seq != pdfRenderSeq) return; // 已有更新的请求（pdfInFlight 归最新那次管），丢弃本次
            try {
                int[] sz = pdf.pageSize(page);
                float[] cr = crop ? pdf.cropBox(page) : new float[]{0f, 0f, 1f, 1f};
                float cwPt = Math.max(1f, (cr[2] - cr[0]) * sz[0]);
                float chPt = Math.max(1f, (cr[3] - cr[1]) * sz[1]);
                PdfView v = keep;
                if (v == null) {
                    v = PdfView.fit(fitMode, w, h, cwPt, chPt, cr[0] * sz[0], cr[1] * sz[1]);
                }
                Bitmap bmp = pdf.render(page, w, h, v);
                long ms = SystemClock.uptimeMillis() - t0;
                // 日志在 worker 线程写（MediaStore 写文件别放 UI 线程）
                Log.line("pdf", "渲染 page=" + (page + 1) + " scale=" + String.format(Locale.US, "%.3f", v.scale)
                        + " tx=" + Math.round(v.tx) + " ty=" + Math.round(v.ty) + " crop=" + crop
                        + " fit=" + (fitMode == PdfView.FIT_WIDTH ? "width" : "page") + " ms=" + ms);
                final PdfView fv = v;
                main.post(() -> {
                    if (seq != pdfRenderSeq || inactive() || isLandscape() || sectionIndex != page) {
                        bmp.recycle();
                        return;
                    }
                    pdfInFlight = false;
                    Bitmap old = pdfBitmap;
                    pdfBitmap = bmp;
                    pdfView = fv;
                    readerView.setPdfBitmap(bmp);
                    if (old != null && old != bmp) old.recycle();
                    if (pdfPendingView) {
                        pdfPendingView = false;
                        renderFixedPage(true);
                    }
                });
            } catch (Throwable e) {
                Log.line("pdf", "渲染失败 page=" + (page + 1) + " " + Log.stack(e));
                final String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                main.post(() -> {
                    if (seq != pdfRenderSeq || inactive() || isLandscape()) return;
                    pdfInFlight = false;
                    pdfPendingView = false;
                    readerView.setPdfMessage("PDF 第 " + (page + 1) + " 页渲染失败\n" + msg);
                });
            }
        });
    }

    @Override
    public void onPdfZoom(float factor, float fx, float fy) {
        if (scrollLayout != null || pdfView == null) return;
        pdfView.zoomBy(factor, fx, fy);
        renderFixedPage(true);
    }

    @Override
    public void onPdfPan(float dx, float dy) {
        if (scrollLayout != null || pdfView == null) return;
        if (!pdfView.pannable()) return;
        pdfView.panBy(dx, dy);
        renderFixedPage(true);
    }

    /** PDF 设置：裁白边、缩放模式、主题。 */
    private void showPdfSettings() {
        ScrollView sv = new ScrollView(this);
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        ll.setPadding(pad, dp(8), pad, dp(8));

        addLabel(ll, "裁白边");
        RadioGroup gCrop = new RadioGroup(this);
        gCrop.setOrientation(RadioGroup.HORIZONTAL);
        String[] cropNames = {"开（裁掉页面四周白边）", "关（整页显示）"};
        for (int i = 0; i < cropNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(5000 + i);
            rb.setText(cropNames[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            rb.setChecked(prefs.pdfCrop() == (i == 0));
            gCrop.addView(rb);
        }
        gCrop.setOnCheckedChangeListener((group, id) -> {
            if (id >= 5000 && id <= 5001) {
                prefs.setPdfCrop(id == 5000);
                applySettingsNow();
            }
        });
        ll.addView(gCrop);

        addLabel(ll, "默认缩放（换页/改设置时）");
        RadioGroup gFit = new RadioGroup(this);
        gFit.setOrientation(RadioGroup.HORIZONTAL);
        String[] fitNames = {"适页（整页）", "适宽（左右铺满）"};
        for (int i = 0; i < fitNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(5100 + i);
            rb.setText(fitNames[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            rb.setChecked(prefs.pdfFitWidth() == (i == 1));
            gFit.addView(rb);
        }
        gFit.setOnCheckedChangeListener((group, id) -> {
            if (id >= 5100 && id <= 5101) {
                prefs.setPdfFitWidth(id == 5101);
                applySettingsNow();
            }
        });
        ll.addView(gFit);

        addLabel(ll, "屏幕方向（横屏 = 上下连续滚动）");
        RadioGroup gOri = new RadioGroup(this);
        gOri.setOrientation(RadioGroup.VERTICAL);
        String[] oriNames = {"跟随系统（手机横过来自动连续滚动）", "固定横屏连续滚动（系统锁了旋转也能用）"};
        for (int i = 0; i < oriNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(5300 + i);
            rb.setText(oriNames[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            rb.setChecked(prefs.pdfLandscape() == (i == 1));
            gOri.addView(rb);
        }
        gOri.setOnCheckedChangeListener((group, id) -> {
            if (id >= 5300 && id <= 5301) {
                prefs.setPdfLandscape(id == 5301);
                applyPdfOrientation();
            }
        });
        ll.addView(gOri);

        addLabel(ll, "主题");
        RadioGroup gTheme = new RadioGroup(this);
        gTheme.setOrientation(RadioGroup.HORIZONTAL);
        String[] themeNames = {"日间", "纸黄", "夜间", "纯黑"};
        for (int i = 0; i < themeNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(5200 + i);
            rb.setText(themeNames[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            rb.setChecked(prefs.theme() == i);
            gTheme.addView(rb);
        }
        gTheme.setOnCheckedChangeListener((group, id) -> {
            if (id >= 5200 && id <= 5203) {
                prefs.setTheme(id - 5200);
                applySettingsNow();
            }
        });
        ll.addView(gTheme);

        TextView hint = new TextView(this);
        hint.setText("PDF 是固定版式：竖屏按页显示（可双指捏合缩放、单指拖动平移，单击左右两侧翻页、中间呼出菜单）；"
                + "横屏是上下连续滚动（按页面宽度铺满屏幕，上下拖动/甩动，单击呼出菜单）。"
                + "裁白边与适页/适宽只在竖屏分页时生效。没有文字层，所以不支持改字号/行距、朗读、搜索。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        hint.setTextColor(0xFF666666);
        hint.setPadding(0, dp(10), 0, 0);
        ll.addView(hint);

        sv.addView(ll);
        new AlertDialog.Builder(this)
                .setTitle("PDF 设置")
                .setView(sv)
                .setPositiveButton("完成", null)
                .show();
    }

    private void updateFooter() {
        if (book == null || pages == null) return;
        String left;
        String right;
        if (book.isFixedLayout()) {
            int n = book.sections.size();
            left = bookTitle;
            float pct = PdfBook.percent(sectionIndex, n);
            right = "第 " + (sectionIndex + 1) + "/" + n + " 页 · " + String.format(Locale.US, "%.1f%%", pct);
        } else {
            left = book.titleOf(sectionIndex);
            int anchor = pages.pages.isEmpty() ? 0
                    : pages.pages.get(Math.max(0, Math.min(pageIndex, pages.size() - 1))).startOffset;
            float pct = totalChars <= 0 ? 0f
                    : (book.charsBefore(sectionIndex) + anchor) * 100f / totalChars;
            right = pages.pages.isEmpty() ? ""
                    : "第 " + (pageIndex + 1) + "/" + pages.size() + " 页 · " + String.format(Locale.US, "%.1f%%", pct);
        }
        readerView.setFooter(left, right);
        if (tvProgress != null) tvProgress.setText(left + "  " + right);
    }

    // ---------- 翻页 ----------

    @Override
    public void onTapNext() {
        if (inactive() || pendingSection >= 0 || pages == null || book == null) return;
        if (pageIndex + 1 < pages.size()) {
            pageIndex++;
            readerView.setPage(pageIndex);
            updateFooter();
            scheduleSave();
        } else if (sectionIndex + 1 < book.sections.size()) {
            navDir = 1;
            requestRelayout(sectionIndex + 1, 0);
        } else {
            Toast.makeText(this, "已经是全书最后一页", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onTapPrev() {
        if (inactive() || pendingSection >= 0 || pages == null || book == null) return;
        if (pageIndex > 0) {
            pageIndex--;
            readerView.setPage(pageIndex);
            updateFooter();
            scheduleSave();
        } else if (sectionIndex > 0) {
            navDir = -1;
            requestRelayout(sectionIndex - 1, Integer.MAX_VALUE); // findPage 越界 → 最后一页
        } else {
            Toast.makeText(this, "已经是第一页", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onTapCenter() {
        barsVisible = !barsVisible;
        topBar.setVisibility(barsVisible ? View.VISIBLE : View.GONE);
        bottomBar.setVisibility(barsVisible ? View.VISIBLE : View.GONE);
    }

    // ---------- 进度 ----------

    private void scheduleSave() {
        if (inactive()) return;
        if (saveTask != null) main.removeCallbacks(saveTask);
        saveTask = this::saveProgressNow;
        main.postDelayed(saveTask, 500);
    }

    private void saveProgressNow() {
        if (saveTask != null) main.removeCallbacks(saveTask);
        saveTask = null;
        if (worker.isShutdown()) return;
        if (book == null || pages == null || pages.pages.isEmpty() || bookId == null) return;
        int pi = Math.max(0, Math.min(pageIndex, pages.size() - 1));
        int si = sectionIndex;
        int anchor = pages.pages.get(pi).startOffset;
        TtsService.Snapshot ttsSn = TtsService.snapshot();
        if (ttsSn != null && bookId.equals(ttsSn.bookId) && TtsService.isActiveFor(bookId)
                && ttsSn.sectionIndex >= 0) {
            // 朗读进度以朗读句为准：手动翻页不影响进度
            si = ttsSn.sectionIndex;
            anchor = ttsSn.sentenceStart;
        }
        final int siF = si;
        final int anchorF = anchor;
        final float pct = book.isFixedLayout()
                ? PdfBook.percent(siF, book.sections.size())
                : (book.charsBefore(siF) + anchorF) * 100f / Math.max(1, totalChars);
        final LibraryStore st = store;
        final String id = bookId;
        progressIo.execute(() -> {
            try {
                st.saveProgress(id, siF, anchorF, pct);
            } catch (Throwable t) {
                Log.line("progress", "保存失败 " + Log.stack(t));
            }
        });
    }

    // ---------- 朗读（系统 TTS，前台服务） ----------

    private void toggleTts() {
        if (book != null && book.isFixedLayout()) {
            Toast.makeText(this, "PDF 没有文字层，暂不支持朗读", Toast.LENGTH_SHORT).show();
            return;
        }
        if (book == null || bookId == null || totalChars == 0) return;
        if (TtsService.isActiveFor(bookId)) {
            TtsService.stopReading(this);
            return;
        }
        requestNotificationPermissionIfNeeded();
        int anchor = currentAnchor();
        TtsService.startReading(this, bookId, bookTitle, book, sectionIndex, anchor, prefs.ttsRate());
        ttsBar.setVisibility(View.VISIBLE);
        updateTtsBar(TtsController.State.PLAYING);
        Log.line("tts", "界面发起朗读 sec=" + sectionIndex + " anchor=" + anchor + " rate=" + prefs.ttsRate());
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 91);
        }
    }

    private void cycleTtsRate() {
        float cur = prefs.ttsRate();
        float next = TTS_RATES[0];
        for (float r : TTS_RATES) {
            if (r > cur + 0.001f) {
                next = r;
                break;
            }
        }
        prefs.setTtsRate(next);
        TtsService s = TtsService.get();
        if (s != null) s.setRate(next);
        updateTtsBar(TtsService.snapshot() == null ? TtsController.State.IDLE : TtsService.snapshot().state);
        Log.line("tts", "语速 → " + next);
    }

    private void updateTtsBar(TtsController.State state) {
        if (ttsPlayBtn != null) {
            ttsPlayBtn.setText(state == TtsController.State.PLAYING ? "暂停" : "继续");
        }
        if (ttsRateBtn != null) {
            ttsRateBtn.setText("语速" + prefs.ttsRate() + "x");
        }
        if (ttsTopBtn != null) {
            boolean active = bookId != null && TtsService.isActiveFor(bookId);
            ttsTopBtn.setText(active ? "停读" : "朗读");
        }
        if (ttsBar != null) {
            ttsBar.setVisibility(state == TtsController.State.IDLE ? View.GONE : View.VISIBLE);
        }
    }

    /** 从后台/重进阅读页时把界面同步到正在进行的朗读。 */
    private void syncTtsUi() {
        TtsService.Snapshot sn = TtsService.snapshot();
        if (sn == null || bookId == null || !bookId.equals(sn.bookId) || !TtsService.isActiveFor(bookId)) {
            if (ttsBar != null) ttsBar.setVisibility(View.GONE);
            if (ttsTopBtn != null) ttsTopBtn.setText("朗读");
            if (readerView != null) readerView.setHighlight(-1, -1);
            return;
        }
        ttsBar.setVisibility(View.VISIBLE);
        updateTtsBar(sn.state);
        if (pages != null && !pages.pages.isEmpty() && sn.sectionIndex == sectionIndex) {
            pageIndex = pages.findPage(sn.sentenceStart);
            readerView.setPage(pageIndex);
            readerView.setHighlight(sn.sentenceStart, sn.sentenceEnd);
            updateFooter();
        }
    }

    /** 排版完成后：如果正在朗读这一节，页面与高亮跟着朗读句走。 */
    private void syncTtsAfterLayout(PageList pl, int sec) {
        TtsService.Snapshot sn = TtsService.snapshot();
        if (sn == null || bookId == null || !bookId.equals(sn.bookId) || !TtsService.isActiveFor(bookId)) return;
        if (sn.sectionIndex != sec || pl == null || pl.pages.isEmpty()) return;
        pageIndex = pl.findPage(sn.sentenceStart);
        readerView.setPage(pageIndex);
        readerView.setHighlight(sn.sentenceStart, sn.sentenceEnd);
        updateFooter();
    }

    private void onTtsSentenceUi(int sec, int start, int end) {
        if (book == null) return;
        if (sec == pendingSection) return; // 排版完成时同步最新句，不反复重排
        if (sec != sectionIndex || pendingSection >= 0) {
            navDir = 1;
            requestRelayout(sec, start);
            return;
        }
        if (pages == null || pages.pages.isEmpty()) return;
        int pi = pages.findPage(start);
        if (pi != pageIndex) {
            pageIndex = pi;
            readerView.setPage(pi);
            updateFooter();
        }
        readerView.setHighlight(start, end);
    }

    private final TtsService.Listener ttsListener = new TtsService.Listener() {
        @Override
        public void onTtsState(TtsController.State state) {
            if (state == TtsController.State.IDLE) {
                if (readerView != null) readerView.setHighlight(-1, -1);
            }
            updateTtsBar(state);
        }

        @Override
        public void onTtsSentence(int sectionIndex, int start, int end) {
            onTtsSentenceUi(sectionIndex, start, end);
        }

        @Override
        public void onTtsFinished() {
            Toast.makeText(ReaderActivity.this, "全书朗读完毕", Toast.LENGTH_SHORT).show();
            if (ttsBar != null) ttsBar.setVisibility(View.GONE);
            if (ttsTopBtn != null) ttsTopBtn.setText("朗读");
            if (readerView != null) readerView.setHighlight(-1, -1);
        }

        @Override
        public void onTtsError(String message) {
            Log.line("tts", "界面提示错误：" + message);
            if (ttsBar != null) ttsBar.setVisibility(View.GONE);
            if (ttsTopBtn != null) ttsTopBtn.setText("朗读");
            if (readerView != null) readerView.setHighlight(-1, -1);
            if (!isFinishing()) {
                new AlertDialog.Builder(ReaderActivity.this)
                        .setTitle("朗读")
                        .setMessage(message)
                        .setPositiveButton("知道了", null)
                        .show();
            }
        }
    };

    // ---------- 目录 ----------

    private void showToc() {
        if (book == null) return;
        final List<Integer> idx = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        for (int i = 0; i < book.sections.size(); i++) {
            if (book.sections.get(i).tocEntry) {
                idx.add(i);
                titles.add(book.titleOf(i));
            }
        }
        if (idx.isEmpty()) {
            Toast.makeText(this, "没有目录", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("目录")
                .setItems(titles.toArray(new String[0]), (d, which) -> {
                    int target = idx.get(which);
                    navDir = target >= sectionIndex ? 1 : -1;
                    requestRelayout(target, 0);
                })
                .show();
    }

    // ---------- 设置 ----------

    private interface FloatConsumer {
        void accept(float v);
    }

    private interface FloatFormatter {
        String format(float v);
    }

    private void applySettingsNow() {
        int target = pendingSection >= 0 ? pendingSection : sectionIndex;
        int anchor = pendingSection >= 0 ? pendingAnchor : currentAnchor();
        TtsService.Snapshot ttsSn = TtsService.snapshot();
        if (ttsSn != null && bookId != null && bookId.equals(ttsSn.bookId) && TtsService.isActiveFor(bookId)
                && ttsSn.sectionIndex == target) {
            // 朗读中改排版：锚点用朗读句位置（朗读进度不受翻页/重排影响）
            anchor = ttsSn.sentenceStart;
        }
        typo = Typography.from(prefs, getResources().getDisplayMetrics());
        theme = Theme.of(typo.themeId);
        readerView.setStyle(typo, theme);
        if (book != null && book.isFixedLayout()) {
            Log.line("settings", "pdf crop=" + prefs.pdfCrop() + " fitWidth=" + prefs.pdfFitWidth()
                    + " theme=" + typo.themeName() + " page=" + sectionIndex
                    + (scrollLayout != null ? " (横屏滚动)" : ""));
            if (scrollLayout != null && isLandscape()) {
                // 横屏连续滚动固定适宽、不裁白边：只有主题底色变化，不用重排版/重渲染
                readerView.setStyle(typo, theme);
                updateFooter();
                return;
            }
            pdfView = null; // 重新按适页/适宽适配
            showFixedPage(sectionIndex);
            return;
        }
        Log.line("settings", "font=" + typo.fontName() + " size=" + typo.fontSizeSp + " line=" + typo.lineSpacing
                + " indent=" + typo.indentEm + " paraGap=" + typo.paragraphSpacingEm
                + " marginH=" + typo.marginHdp + " marginV=" + typo.marginVdp
                + " align=" + typo.alignName() + " theme=" + typo.themeName() + " anchor=" + anchor);
        requestRelayout(target, anchor);
    }

    private void showSettings() {
        if (book != null && book.isFixedLayout()) {
            showPdfSettings();
            return;
        }
        ScrollView sv = new ScrollView(this);
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        ll.setPadding(pad, dp(8), pad, dp(8));

        addLabel(ll, "字体");
        RadioGroup gFont = new RadioGroup(this);
        gFont.setOrientation(RadioGroup.HORIZONTAL);
        String[] fontNames = {"内置宋体", "系统无衬线", "系统衬线"};
        for (int i = 0; i < fontNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(1000 + i);
            rb.setText(fontNames[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            rb.setChecked(prefs.font() == i);
            gFont.addView(rb);
        }
        gFont.setOnCheckedChangeListener((group, id) -> {
            if (id >= 1000 && id <= 1002) {
                prefs.setFont(id - 1000);
                applySettingsNow();
            }
        });
        ll.addView(gFont);

        addSeek(ll, "字号", prefs.fontSizeSp(), 14f, 32f, 1f,
                v -> String.format(Locale.US, "%.0f sp", v), v -> prefs.setFontSizeSp(v));
        addSeek(ll, "行距", prefs.lineSpacing(), 1.2f, 2.2f, 0.05f,
                v -> String.format(Locale.US, "%.2f", v), v -> prefs.setLineSpacing(v));
        addSeek(ll, "段间距", prefs.paragraphSpacingEm(), 0f, 1f, 0.1f,
                v -> String.format(Locale.US, "%.1f 字", v), v -> prefs.setParagraphSpacingEm(v));
        addSeek(ll, "首行缩进", prefs.indentEm(), 0f, 4f, 0.5f,
                v -> String.format(Locale.US, "%.1f 字", v), v -> prefs.setIndentEm(v));
        addSeek(ll, "左右边距", prefs.marginHdp(), 8f, 48f, 2f,
                v -> String.format(Locale.US, "%.0f dp", v), v -> prefs.setMarginHdp(v));
        addSeek(ll, "上下边距", prefs.marginVdp(), 12f, 64f, 2f,
                v -> String.format(Locale.US, "%.0f dp", v), v -> prefs.setMarginVdp(v));

        addLabel(ll, "对齐");
        RadioGroup gAlign = new RadioGroup(this);
        gAlign.setOrientation(RadioGroup.HORIZONTAL);
        String[] alignNames = {"两端对齐", "靠左"};
        int[] alignVals = {com.freereader.android.core.ir.Style.ALIGN_JUSTIFY,
                com.freereader.android.core.ir.Style.ALIGN_LEFT};
        for (int i = 0; i < alignVals.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(2000 + i);
            rb.setText(alignNames[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            rb.setChecked(prefs.align() == alignVals[i]);
            gAlign.addView(rb);
        }
        gAlign.setOnCheckedChangeListener((group, id) -> {
            if (id >= 2000 && id < 2000 + alignVals.length) {
                prefs.setAlign(alignVals[id - 2000]);
                applySettingsNow();
            }
        });
        ll.addView(gAlign);

        addLabel(ll, "章节标题");
        RadioGroup gTitle = new RadioGroup(this);
        gTitle.setOrientation(RadioGroup.HORIZONTAL);
        String[] titleNames = {"与下段同页", "单独一页"};
        for (int i = 0; i < titleNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(4000 + i);
            rb.setText(titleNames[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            rb.setChecked(prefs.titleOwnPage() == (i == 1));
            gTitle.addView(rb);
        }
        gTitle.setOnCheckedChangeListener((group, id) -> {
            if (id >= 4000 && id <= 4001) {
                prefs.setTitleOwnPage(id == 4001);
                applySettingsNow();
            }
        });
        ll.addView(gTitle);

        addLabel(ll, "主题");
        RadioGroup gTheme = new RadioGroup(this);
        gTheme.setOrientation(RadioGroup.HORIZONTAL);
        String[] themeNames = {"日间", "纸黄", "夜间", "纯黑"};
        for (int i = 0; i < themeNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(3000 + i);
            rb.setText(themeNames[i]);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            rb.setChecked(prefs.theme() == i);
            gTheme.addView(rb);
        }
        gTheme.setOnCheckedChangeListener((group, id) -> {
            if (id >= 3000 && id <= 3003) {
                prefs.setTheme(id - 3000);
                applySettingsNow();
            }
        });
        ll.addView(gTheme);

        addLabel(ll, "朗读音色");
        final TextView engRow = new TextView(this);
        engRow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        engRow.setTextColor(0xFF222222);
        engRow.setPadding(0, dp(6), 0, dp(4));
        engRow.setClickable(true);
        engRow.setText("当前音色：" + TtsService.modelLabel(this));
        engRow.setOnClickListener(v -> openVoiceManage());
        ll.addView(engRow);
        TextView engHint = new TextView(this);
        engHint.setText("朗读由 App 内置的开源引擎完成，音色是纯数据模型文件。在「音色管理」里下载、启用或切换音色。");
        engHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        engHint.setTextColor(0xFF666666);
        engHint.setPadding(0, 0, 0, dp(4));
        ll.addView(engHint);

        sv.addView(ll);
        new AlertDialog.Builder(this)
                .setTitle("排版设置")
                .setView(sv)
                .setPositiveButton("完成", null)
                .show();
    }

    private void addLabel(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTextColor(0xFF2F6B4F);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(10), 0, dp(2));
        parent.addView(tv);
    }

    private void addSeek(LinearLayout parent, String label, float value, float min, float max, float step,
                         FloatFormatter fmt, FloatConsumer onCommit) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTextColor(0xFF222222);
        row.addView(tv, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        final SeekBar sb = new SeekBar(this);
        int steps = Math.round((max - min) / step);
        sb.setMax(steps);
        sb.setProgress(Math.round((value - min) / step));
        row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView val = new TextView(this);
        val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        val.setTextColor(0xFF666666);
        val.setGravity(Gravity.END);
        val.setText(fmt.format(min + sb.getProgress() * step));
        row.addView(val, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                val.setText(fmt.format(min + p * step));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                onCommit.accept(min + s.getProgress() * step);
                applySettingsNow();
            }
        });
        parent.addView(row);
    }
}