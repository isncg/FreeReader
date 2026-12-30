package com.freereader.android.finder;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.util.Base64;
import android.widget.ImageView;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.WebView;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.freereader.android.core.ai.AiClient;
import com.freereader.android.core.ai.AiConfig;
import com.freereader.android.core.excerpt.ExcerptStore;
import com.freereader.android.core.finder.AgentSession;
import com.freereader.android.core.finder.AgentTranscript;
import com.freereader.android.core.finder.BookQuery;
import com.freereader.android.core.finder.Candidate;
import com.freereader.android.core.finder.CandidateLinks;
import com.freereader.android.core.finder.ChatStore;
import com.freereader.android.core.finder.ChatTitle;
import com.freereader.android.core.finder.DownloadCheck;
import com.freereader.android.core.format.epub.EpubParser;
import com.freereader.android.core.ir.Block;
import com.freereader.android.core.ir.Book;
import com.freereader.android.core.ir.Section;
import com.freereader.android.core.pdf.PdfBook;
import com.freereader.android.core.text.TxtParser;
import com.freereader.android.core.util.Archives;
import com.freereader.android.core.finder.UserAgents;
import com.freereader.android.core.finder.TitleCleaner;
import com.freereader.android.diag.Downloads;
import com.freereader.android.diag.Log;
import com.freereader.android.store.BookFiles;
import com.freereader.android.store.BookFormats;
import com.freereader.android.store.BookImporter;
import com.freereader.android.store.LibraryStore;
import com.freereader.android.store.Prefs;
import com.freereader.android.ui.BottomNav;
import com.freereader.android.ui.ReaderActivity;
import com.freereader.android.ui.SettingsActivity;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * AI 找书（F1 + 浏览器 Agent）：模型（OpenAI 兼容，用户自配 key）通过工具（open/click/click_text/back/
 * snapshot/wait_login/finish/give_up）驱动内置 WebView 浏览公开网页；需要登录时把页面交给用户本人操作。
 * 找到候选后：txt 直链直接下载校验入库；网盘链接在页面里打开，登录由用户完成，下载被 WebView 捕获（带 Cookie）。
 * 全工程唯一允许联网的 Activity；网络代码在 finder 包（Http / Downloader / AiHttp / WebBrowser）。
 */
public final class FinderActivity extends Activity {

    private LibraryStore store;
    private Prefs prefs;
    private ExecutorService worker;
    private EditText input;
    private TextView status;
    private ListView transcriptList;
    private TextView emptyView;
    private WebView webView;
    private WebBrowser browser;
    private LinearLayout loginBar;
    private TextView loginHint;
    private Button continueBtn;          // 登录交接条上的按钮（网盘=「继续」交给 AI；公开页面=「返回」回消息列表）
    private ExcerptStore excerptStore;            // AI 自动摘抄的本地存储（没有界面：模型用 excerpt 工具写入）
    private AgentSession.ExcerptSink excerptSink; // 把 excerpt 工具调用落盘（AgentExcerpts）
    private volatile boolean publicPage; // 当前打开的是公开页面（GitHub/jsDelivr…），不走登录交接流程
    private final AgentTranscript transcript = new AgentTranscript();
    /** 聊天多轮：同一会话的模型历史（含工具调用/结果），跨多次发送保留。 */
    private final AgentSession.Chat chat = new AgentSession.Chat();
    private TranscriptAdapter adapter;
    private TextView titleView;
    private ChatStore chatStore;
    private ExecutorService titleWorker;
    private String chatId = "";
    private String chatTitle = "";
    private long chatCreatedAt;
    private boolean followTail = true; // 消息列表跟随尾部；用户往上滚后暂停，滚回底部恢复

    private volatile boolean activityResumed;      // 界面在前台（下载确认/压缩包选择要等回到找书页再弹）
    private PendingImport dialogShownFor;          // 已经弹过确认框的待确认项（避免重复弹）
    // 下载任务不随 Activity 销毁而丢：待确认文件/压缩包选择放进程级静态，新开的找书页 onResume 也能接上
    private static volatile ArchivePending pendingArchivePicker;   // 下载页在前台时暂存的压缩包多文件选择
    private static volatile FinderActivity foreground;             // 当前在前台的找书页实例（下载线程完成时通知它）
    private static volatile FinderActivity lastInstance;           // 最近创建的找书页实例（下载管理页点失败任务重试时用）
    private volatile boolean busy; // 正在跑 agent 或下载
    private volatile boolean agentRunning;
    private volatile String lastQuery = "";
    private volatile String pendingHandoffNote = "";
    private volatile Capture pendingCapture;
    private volatile String handoffFormat = "";      // 交接候选标注的格式（用来提醒“标注 EPUB 实际下到 TXT”）
    private volatile String lastMismatchNote = "";   // 本次下载的格式不一致说明（写进完成弹窗）
    private static volatile PendingImport pendingImport;     // 下载并核验完、等用户确认是否加入书架的文件
    private static final int REQ_PICK_IMAGE = 4101;
    private static final int MAX_IMAGE_SIDE = 1280;   // 图片最长边（px）：再大模型也用不上，还费流量/token
    private String pendingImage = null;               // 待发送图片的 data URL（data:image/jpeg;base64,...）
    private final List<String> chatImages = new ArrayList<>(); // 本对话里发过的图片（按出现顺序，含历史加载），image_search 用
    private LinearLayout imageBar;
    private ImageView imageThumb;
    private TextView imageHint;
    // 左侧历史对话侧边栏（占屏宽 4/5）
    private FrameLayout drawerLayer;
    private LinearLayout drawerPanel;
    private ListView historyList;
    private BaseAdapter historyAdapter;
    private final List<ChatStore.Session> historyItems = new ArrayList<>();
    private int drawerWidth = 0;

    /** 下载完成但还没确认入库的文件（默认名 / 改名 / 放弃 三选一）。 */
    static final class PendingImport {
        byte[] data;
        /** 非空 = 大 PDF 文件版待确认（字节没进内存，文件在 tmp 里，确认/放弃后删）。 */
        File srcFile;
        int pages;
        String fileName = "";
        String title = "";     // 默认书名（AI 识别/元数据/文件名）
        String author = "";
        String report = "";    // AI 核验的简短报告
        boolean ok;            // 核验是否通过
        String format = "txt";
        String tid = "";
        String url = "";
        int bytes;
        int chars;
        long t0;
    }

    private static final class Capture {
        final String url;
        final String cookie;
        final String name;

        Capture(String url, String cookie, String name) {
            this.url = url;
            this.cookie = cookie;
            this.name = name;
        }
    }

    /** 下载到压缩包后的中间状态：列条目 → （多文件时让用户选）→ 解出选中的条目再核验入库。 */
    private static final class ArchivePending {
        byte[] data;
        long archiveBytes;
        String archiveName = "";
        int entries;
        List<Archives.Entry> candidates = new ArrayList<>();
        String tid = "";
        String url = "";
        String title = "";
        String format = "";
        long t0;
    }

    /** 压缩包内多文件时最多列多少个让用户选（按大小降序）。 */
    private static final int MAX_ARCHIVE_PICK = 30;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new LibraryStore(this);
        prefs = new Prefs(this);
        worker = Executors.newSingleThreadExecutor();
        titleWorker = Executors.newSingleThreadExecutor();
        excerptStore = new ExcerptStore(new File(getFilesDir(), "excerpts"));
        chatStore = new ChatStore(new File(new File(getFilesDir(), "finder"), "chats"));
        DownloadStore.init(this);
        setContentView(buildUi());
        browser = new WebBrowser(this, webView, new WebBrowser.DownloadHandler() {
            @Override
            public void onDownload(String url, String cookie, String name) {
                onDownloadCaptured(url, cookie, name);
            }
        });
        // 摘抄落盘要在 browser 创建之后接上页面快照（之前在这里用 browser::lastSnapshot 时 browser 还是 null → 点找书闪退）
        excerptSink = new AgentExcerpts(this, excerptStore, new AgentExcerpts.PageSource() {
            @Override
            public String snapshotJson() {
                return browser == null ? "" : browser.lastSnapshot();
            }

            @Override
            public String fullText() {
                return browser == null ? "" : browser.pageText();
            }
        }, new AgentExcerpts.SessionSource() {
            @Override
            public String sessionId() {
                return chatId; // 每个会话的摘抄/抄录文件互相独立（文件名带会话时间标签）
            }
        });
        browser.setUserAgent(UserAgents.resolve(prefs.uaMode(), prefs.uaCustom()));
        browser.setLoginUi(new Runnable() {
            @Override
            public void run() {
                // 需要用户操作了：这时才把浏览器页面显示出来
                publicPage = false;
                if (continueBtn != null) continueBtn.setText("继续");
                showWebView();
                loginBar.setVisibility(View.VISIBLE);
                loginHint.setText("页面已交给你：请在页面上自行完成登录/操作（扫码或账号密码），App 不读取你的输入。"
                        + "若整页只给「打开 App」下载提示，到底部「设置」里把 UA 切到桌面再点【继续】。");
            }
        }, new Runnable() {
            @Override
            public void run() {
                loginBar.setVisibility(View.GONE);
                transcript.notice("已点【继续】，页面交回 AI");
                refreshTranscript(true);
                hideWebView(); // 交回给 AI 继续，页面不再占屏
            }
        });
        lastInstance = this;
        status.setText(modelLine());
        // 默认直接开一个新对话（历史对话不再自动恢复：老对话可能很长，载入会卡；
        // 想接着聊的从顶栏「历史」里点开）
        startNewChat();
        Log.line("finder", "默认新对话 id=" + chatId);
        Log.line("finder", "打开 AI 找书 v=" + Log.version() + " endpoint=" + prefs.aiEndpoint()
                + " model=" + prefs.aiModel() + " keyLen=" + prefs.aiKey().length());
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        foreground = this;
        // 设置页可能改了 UA / 模型配置：回到找书页立即生效
        if (browser != null) {
            browser.setUserAgent(UserAgents.resolve(prefs.uaMode(), prefs.uaCustom()));
        }
        if (status != null && status.getText() != null && status.getText().toString().startsWith("模型：")) {
            status.setText(modelLine());
        }
        // 下载页在前台期间完成的下载/压缩包选择：回到找书页再处理
        if (!isFinishing()) deliverPending();
    }

    /** 把进程级待处理（压缩包多文件选择 / 核验完待确认）交给当前前台页面；下载线程完成后也会调它。 */
    private void deliverPending() {
        if (isFinishing() || isDestroyed() || !activityResumed) return;
        if (pendingArchivePicker != null) {
            ArchivePending ap = pendingArchivePicker;
            pendingArchivePicker = null;
            if (DownloadStore.has(this, ap.tid)) showArchivePicker(ap);
            return;
        }
        PendingImport pi = pendingImport;
        if (pi != null && !DownloadStore.has(this, pi.tid)) {
            pendingImport = null;
            return;
        }
        if (pi != null && pi != dialogShownFor) {
            dialogShownFor = pi;
            refreshTranscript(true);
            status.setText("下载完成，等待确认是否加入书架。");
            showImportConfirmDialog(pi);
        }
    }

    /** 下载线程完成（或失败/压缩包需要选择）时通知当前前台页面；页面不在前台则等它 onResume 再处理。 */
    private static void notifyPendingReady() {
        final FinderActivity fa = foreground;
        if (fa == null) return;
        fa.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (fa.isFinishing() || fa.isDestroyed()) return;
                fa.refreshTranscript(true);
                fa.deliverPending();
            }
        });
    }

    private String modelLine() {
        return "模型：" + prefs.aiModel() + " @ " + prefs.aiEndpoint()
                + (prefs.aiKey().isEmpty() ? "（未配 key，去底部「设置」里填）" : "");
    }

    @Override
    public void onBackPressed() {
        if (drawerLayer != null && drawerLayer.getVisibility() == View.VISIBLE) {
            closeHistoryDrawer();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        activityResumed = false;
        if (foreground == this) foreground = null;
        dialogShownFor = null;
        persist(); // 离开页面就落盘（agent 跑到一半被抓走也不丢消息列表）
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (foreground == this) foreground = null;
        if (lastInstance == this) lastInstance = null;
        persist();
        browser.userContinue();
        worker.shutdownNow();
        if (titleWorker != null) titleWorker.shutdownNow();
        store.close();
    }

    // ---------- 对话历史 ----------

    private static final String GREETING =
            "想找什么书？可以直接说书名或作者，也可以说想看什么样的书（题材、风格、类似哪本书）。";

    private View iconButton(int kind, int sizeDp, int color, View.OnClickListener l) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setClickable(true);
        wrap.setFocusable(true);
        BottomNav.IconView iv = new BottomNav.IconView(this, kind, color);
        wrap.addView(iv, new FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp), Gravity.CENTER));
        wrap.setOnClickListener(l);
        return wrap;
    }

    private void openSettings() {
        toast("请先在「设置」里配置模型 API Key");
        startActivity(new Intent(this, SettingsActivity.class));
    }

    /** 开一个新对话：先把当前对话落盘（历史里能找到），再清空消息列表与模型历史。 */
    private void startNewChat() {
        startNewChat(true);
    }

    private void startNewChat(boolean saveCurrent) {
        if (busy || agentRunning) {
            toast("正在找书，等这一轮结束再开新对话");
            return;
        }
        if (saveCurrent && !chatId.isEmpty()) persist();
        chatId = chatStore.newId();
        chatImages.clear();
        if (browser != null) browser.setConversationImages(new ArrayList<>());
        chatTitle = "新对话";
        chatCreatedAt = System.currentTimeMillis();
        chat.reset();
        transcript.clear();
        transcript.assistant(0, GREETING);
        titleView.setText(chatTitle);
        followTail = true;
        refreshTranscript(true);
        hideWebView();
        closeHistoryDrawer();
        Log.line("finder", "新对话 id=" + chatId);
    }

    /** 载入一个历史对话（消息列表 + 模型历史都恢复，可以接着聊）。 */
    private void loadSession(String id, boolean announce) {
        if (announce && (busy || agentRunning)) {
            toast("正在找书，等这一轮结束再切换对话");
            return;
        }
        ChatStore.Session s = chatStore.load(id);
        if (s == null) {
            toast("这个历史对话读不出来");
            return;
        }
        if (announce && !chatId.isEmpty() && !chatId.equals(id)) persist(); // 切走前保存当前对话
        chatId = s.id;
        chatTitle = s.title == null || s.title.isEmpty() ? "新对话" : s.title;
        chatCreatedAt = s.createdAt > 0 ? s.createdAt : System.currentTimeMillis();
        chat.reset();
        chat.history.addAll(s.messages);
        // 历史对话里的图片也从侧存文件恢复：既给 image_search 用，也挂回对应的用户气泡行显示
        chatImages.clear();
        final List<List<String>> perUser = new ArrayList<>();
        for (AiClient.Message m : s.messages) {
            if (!"user".equals(m.role) || m.internal) continue;
            List<String> imgs = new ArrayList<>();
            for (String f : m.imageFiles) {
                String du = chatStore.imageDataUrl(s.id, f);
                if (!du.isEmpty()) {
                    imgs.add(du);
                    chatImages.add(du);
                }
            }
            perUser.add(imgs);
        }
        if (browser != null) browser.setConversationImages(new ArrayList<>(chatImages));
        transcript.clear();
        for (AgentTranscript.Row r : s.rows) transcript.restore(r);
        {
            // 按用户消息顺序，把图片挂回用户气泡行（第 n 条用户消息 ↔ 第 n 个用户气泡）
            int ui = 0;
            for (AgentTranscript.Row r : transcript.rows()) {
                if (r.kind != AgentTranscript.KIND_USER) continue;
                if (ui < perUser.size() && !perUser.get(ui).isEmpty()) {
                    r.images.clear();
                    r.images.addAll(perUser.get(ui));
                }
                ui++;
            }
        }
        transcript.finishRestore();
        if (transcript.size() == 0) transcript.assistant(0, GREETING);
        titleView.setText(chatTitle);
        followTail = true;
        refreshTranscript(true);
        hideWebView();
        closeHistoryDrawer();
        if (announce) {
            toast("已打开：" + chatTitle);
            Log.line("finder", "打开历史对话 id=" + chatId + " 《" + chatTitle + "》 rows=" + s.rows.size()
                    + " messages=" + s.messages.size());
        }
    }

    /** 保存当前对话（消息历史 + 消息列表 + 标题）。 */
    private void persist() {
        if (chatId == null || chatId.isEmpty() || chatStore == null) return;
        try {
            int turns = 0;
            for (AgentTranscript.Row r : transcript.rows()) {
                if (r.kind == AgentTranscript.KIND_USER) turns++;
            }
            if (turns == 0) return; // 还没说过话的空对话不落盘，免得历史列表里堆一排「新对话」
            ChatStore.Session s = new ChatStore.Session();
            s.id = chatId;
            s.title = chatTitle == null ? "" : chatTitle;
            s.createdAt = chatCreatedAt > 0 ? chatCreatedAt : System.currentTimeMillis();
            s.updatedAt = System.currentTimeMillis();
            s.turns = turns;
            s.messages.addAll(chat.history);
            s.rows.addAll(transcript.rows());
            if (!chatStore.save(s)) Log.line("finder", "保存对话失败 id=" + chatId);
        } catch (Throwable t) {
            Log.line("finder", "保存对话异常 " + t);
        }
    }

    /** 每轮结束让 AI 总结/更新对话标题（标题显示在顶部，也存进历史列表）。 */
    private void refreshTitleAsync() {
        final String idAt = chatId;
        final String fallbackText = lastQuery;
        final List<AiClient.Message> snapshot = new ArrayList<>(chat.history);
        titleWorker.execute(() -> {
            String t;
            try {
                t = ChatTitle.generate(loadCfg(), snapshot, fallbackText, new AiHttp());
            } catch (Throwable e) {
                t = ChatTitle.fallback(fallbackText);
            }
            final String title = t;
            Log.line("finder", "对话标题=" + title + " id=" + idAt);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || !idAt.equals(chatId)) return;
                chatTitle = title;
                titleView.setText(title);
                persist();
            });
        });
    }

    /** 打开左侧历史对话侧边栏（占屏宽 4/5）：点打开，长按删除。 */
    private void openHistoryDrawer() {
        if (drawerLayer == null) return;
        reloadHistory();
        drawerPanel.setTranslationX(-drawerWidth);
        drawerLayer.setVisibility(View.VISIBLE);
        drawerPanel.animate().translationX(0f).setDuration(180).start();
    }

    private void closeHistoryDrawer() {
        if (drawerLayer == null || drawerLayer.getVisibility() != View.VISIBLE) return;
        drawerPanel.animate().translationX(-drawerWidth).setDuration(160)
                .withEndAction(() -> {
                    if (drawerLayer != null) drawerLayer.setVisibility(View.GONE);
                }).start();
    }

    private void reloadHistory() {
        try {
            historyItems.clear();
            historyItems.addAll(chatStore.list());
        } catch (Throwable t) {
            Log.line("finder", "读取历史对话失败 " + t);
        }
        if (historyAdapter != null) historyAdapter.notifyDataSetChanged();
    }

    private static String sessionTitle(ChatStore.Session m) {
        return m.title == null || m.title.isEmpty() ? "新对话" : m.title;
    }

    /** 构建历史对话侧边栏（左侧 4/5 屏宽面板 + 右侧遮罩）。 */
    private View buildHistoryDrawer() {
        final SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
        drawerWidth = Math.round(getResources().getDisplayMetrics().widthPixels * 0.8f);

        drawerLayer = new FrameLayout(this);
        drawerLayer.setVisibility(View.GONE);

        View scrim = new View(this);
        scrim.setBackgroundColor(0x80000000);
        scrim.setOnClickListener(v -> closeHistoryDrawer());
        drawerLayer.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        drawerPanel = new LinearLayout(this);
        drawerPanel.setOrientation(LinearLayout.VERTICAL);
        drawerPanel.setBackgroundColor(0xFFFFFFFF);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(14), dp(12), dp(6));
        TextView hTitle = new TextView(this);
        hTitle.setText("历史对话");
        hTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        hTitle.setTypeface(Typeface.DEFAULT_BOLD);
        hTitle.setTextColor(0xFF1A1A1A);
        head.addView(hTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView hClose = new TextView(this);
        hClose.setText("关闭");
        hClose.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        hClose.setTextColor(0xFF2F6B4F);
        hClose.setPadding(dp(10), dp(4), dp(6), dp(4));
        hClose.setOnClickListener(v -> closeHistoryDrawer());
        head.addView(hClose);
        drawerPanel.addView(head);

        TextView hint = new TextView(this);
        hint.setText("点按打开对话 · 长按删除");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hint.setTextColor(0xFF999999);
        hint.setPadding(dp(16), 0, dp(16), dp(8));
        drawerPanel.addView(hint);

        historyAdapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return historyItems.size();
            }

            @Override
            public Object getItem(int pos) {
                return historyItems.get(pos);
            }

            @Override
            public long getItemId(int pos) {
                return pos;
            }

            @Override
            public View getView(int pos, View cv, ViewGroup parent) {
                LinearLayout ll = new LinearLayout(FinderActivity.this);
                ll.setOrientation(LinearLayout.VERTICAL);
                ll.setPadding(dp(16), dp(10), dp(16), dp(10));
                ChatStore.Session m = historyItems.get(pos);
                TextView t = new TextView(FinderActivity.this);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                t.setTextColor(0xFF1A1A1A);
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                t.setText(sessionTitle(m));
                ll.addView(t);
                TextView s = new TextView(FinderActivity.this);
                s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                s.setTextColor(0xFF888888);
                s.setText(fmt.format(new Date(m.updatedAt)) + " · " + m.turns + " 轮"
                        + (m.id.equals(chatId) ? " · 当前" : ""));
                ll.addView(s);
                return ll;
            }
        };

        historyList = new ListView(this);
        historyList.setDivider(new ColorDrawable(0xFFEEEEEE));
        historyList.setDividerHeight(1);
        historyList.setAdapter(historyAdapter);
        historyList.setOnItemClickListener((parent, view, pos, id) -> {
            ChatStore.Session m = historyItems.get(pos);
            closeHistoryDrawer();
            loadSession(m.id, true);
        });
        historyList.setOnItemLongClickListener((parent, view, pos, id) -> {
            final ChatStore.Session m = historyItems.get(pos);
            new AlertDialog.Builder(this)
                    .setTitle("删除对话")
                    .setMessage("删除「" + sessionTitle(m) + "」？")
                    .setPositiveButton("删除", (dd, ww) -> {
                        chatStore.delete(m.id);
                        if (m.id.equals(chatId)) {
                            chatId = ""; // 防止 startNewChat 把刚删的对话又存回去
                            chatTitle = "";
                            startNewChat(false);
                        }
                        toast("已删除");
                        reloadHistory();
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return true;
        });
        drawerPanel.addView(historyList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(drawerWidth,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START);
        drawerLayer.addView(drawerPanel, plp);
        return drawerLayer;
    }

    // ---------- UI ----------

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private View buildUi() {
        FrameLayout outer = new FrameLayout(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFFFFFFF);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(4), dp(4), dp(4), dp(2));

        // 左上角：历史对话按钮（点开左侧侧边栏）
        View history = iconButton(BottomNav.IconView.HISTORY, 22, 0xFF333333, v -> openHistoryDrawer());
        header.addView(history, new LinearLayout.LayoutParams(dp(44), dp(44)));

        // 标题 = 当前对话的标题（AI 总结并随对话更新）
        titleView = new TextView(this);
        titleView.setText("AI 找书");
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(0xFF1A1A1A);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMargins(dp(4), 0, dp(4), 0);
        header.addView(titleView, tlp);

        // 下载管理（浏览器按钮左侧）
        View downloads = iconButton(BottomNav.IconView.DOWNLOAD, 22, 0xFF333333, v -> openDownloads());
        header.addView(downloads, new LinearLayout.LayoutParams(dp(42), dp(44)));

        // 右上角：新对话（不加圆圈的加号）；其左侧：切换 web 页面（浏览器图标）
        View page = iconButton(BottomNav.IconView.BROWSER, 22, 0xFF333333, v -> togglePage());
        header.addView(page, new LinearLayout.LayoutParams(dp(42), dp(44)));

        View newChat = iconButton(BottomNav.IconView.PLUS, 22, 0xFF2F6B4F, v -> startNewChat());
        header.addView(newChat, new LinearLayout.LayoutParams(dp(42), dp(44)));
        root.addView(header);

        outer.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout fl = new FrameLayout(this);
        fl.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        webView = new WebView(this);
        // 默认不显示：INVISIBLE 仍照常参与布局（视口尺寸真实、JS 行为正常），只是不画出来。
        // Agent 自动浏览时保持隐藏，只在需要用户操作（wait_login / 网盘交接）时切到 VISIBLE。
        webView.setVisibility(View.INVISIBLE);
        fl.addView(webView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        transcriptList = new ListView(this);
        transcriptList.setDivider(null);
        transcriptList.setDividerHeight(0);
        transcriptList.setSelector(new ColorDrawable(0x00000000));
        transcriptList.setItemsCanFocus(true); // 行内有可点区域（工具卡展开、候选行）
        transcriptList.setVisibility(View.GONE);
        fl.addView(transcriptList, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = new TextView(this);
        emptyView.setTextColor(0xFF888888);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(32), dp(24), dp(32), dp(24));
        emptyView.setText("和找书助手聊天：可以说书名/作者，也可以说想看什么样的书（如「轻松的悬疑小说」）。\nAI 的每一步都记在消息列表里（步骤可折叠、工具行可展开）；\n需要你登录/操作时会自动把页面显示出来（也可以点右上角浏览器图标自己看）。");
        fl.addView(emptyView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(fl);
        status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        status.setTextColor(0xFF666666);
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setPadding(dp(14), dp(4), dp(14), dp(2));
        root.addView(status);

        loginBar = new LinearLayout(this);
        loginBar.setOrientation(LinearLayout.HORIZONTAL);
        loginBar.setGravity(Gravity.CENTER_VERTICAL);
        loginBar.setBackgroundColor(0xFFFFF3CD);
        loginBar.setPadding(dp(12), dp(6), dp(8), dp(6));
        loginBar.setVisibility(View.GONE);
        loginHint = new TextView(this);
        loginHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        loginHint.setTextColor(0xFF5C4A00);
        loginHint.setText("页面已交给你：请完成登录/操作后点【继续】。");
        loginBar.addView(loginHint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button cont = new Button(this);
        cont.setText("继续");
        cont.setAllCaps(false);
        cont.setOnClickListener(v -> onContinueClicked());
        continueBtn = cont;
        loginBar.addView(cont);
        root.addView(loginBar);

        // 已选图片预览条（选图后显示在输入栏上方，点一下移除）
        imageBar = new LinearLayout(this);
        imageBar.setOrientation(LinearLayout.HORIZONTAL);
        imageBar.setGravity(Gravity.CENTER_VERTICAL);
        imageBar.setPadding(dp(12), dp(2), dp(12), 0);
        imageBar.setVisibility(View.GONE);
        imageThumb = new ImageView(this);
        imageThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        imageBar.addView(imageThumb, new LinearLayout.LayoutParams(dp(48), dp(48)));
        imageHint = new TextView(this);
        imageHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        imageHint.setTextColor(0xFF555555);
        imageHint.setText("已选图片（点此移除）");
        imageHint.setPadding(dp(8), 0, 0, 0);
        imageBar.addView(imageHint);
        imageBar.setOnClickListener(v -> clearPendingImage());
        root.addView(imageBar);

        // 聊天输入栏（底部）：说书名/作者，或描述想看什么样的书；也可以发一张图片
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(4), dp(8), dp(8));

        input = new EditText(this);
        input.setHint("说书名/作者，或想看什么样的书…");
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_SEARCH) {
                startSearch();
                return true;
            }
            return false;
        });
        row.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 图片附件：输入栏右侧，带圆圈加号
        View picBtn = iconButton(BottomNav.IconView.PLUS_CIRCLE, 24, 0xFF333333, v -> pickImage());
        row.addView(picBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));

        // 发送：纯图标（纸飞机）
        View go = iconButton(BottomNav.IconView.SEND, 24, 0xFF2F6B4F, v -> startSearch());
        row.addView(go, new LinearLayout.LayoutParams(dp(44), dp(44)));
        root.addView(row);

        // 底部主菜单：书架 / 找书 / 设置
        root.addView(BottomNav.create(this, BottomNav.TAB_FIND),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        // 历史对话侧边栏浮在最上层（盖住内容与底部导航）
        outer.addView(buildHistoryDrawer(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        adapter = new TranscriptAdapter(this, transcript, new TranscriptAdapter.Host() {
            @Override
            public void onRowTap(AgentTranscript.Row row) {
                if (row.kind != AgentTranscript.KIND_STEP && row.kind != AgentTranscript.KIND_TOOL
                        && !AgentTranscript.isThought(row)) return;
                transcript.toggle(row.id);
                refreshTranscript(false);
            }

            @Override
            public void onCandidateTap(Candidate c) {
                onPick(c);
            }

            @Override
            public void onUserTap(AgentTranscript.Row row) {
                editUserMessageRow(row);
            }
        });
        transcriptList.setAdapter(adapter);
        transcriptList.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int firstVisible, int visibleCount, int total) {
                if (total == 0) return;
                // DeepSeek Harness 的贴尾规则：没往上滚就一直跟尾部，滚到下面再恢复
                followTail = firstVisible + visibleCount >= total - 1;
            }
        });
        return outer;
    }

    /** 显示浏览器页面：只在需要用户操作（登录/网盘交接）或用户主动点「页面」时调用。 */
    private void showWebView() {
        emptyView.setVisibility(View.GONE);
        transcriptList.setVisibility(View.GONE);
        webView.setVisibility(View.VISIBLE);
    }

    /** 隐藏浏览器页面（不销毁、仍照常加载/执行 JS）：回到消息列表或空状态。 */
    private void hideWebView() {
        webView.setVisibility(View.INVISIBLE);
        boolean has = transcript.size() > 0;
        emptyView.setVisibility(has ? View.GONE : View.VISIBLE);
        transcriptList.setVisibility(has ? View.VISIBLE : View.GONE);
    }

    private void togglePage() {
        if (webView.getVisibility() == View.VISIBLE) {
            loginBar.setVisibility(View.GONE);
            publicPage = false;
            if (continueBtn != null) continueBtn.setText("继续");
            hideWebView();
            return;
        }
        if (browser.lastSnapshot() == null || browser.lastSnapshot().isEmpty()) {
            toast("还没有打开过页面");
            return;
        }
        showWebView();
    }

    /** 重画消息列表；tail=true 且仍贴尾时滚到最新一行（用户往上翻过就不抢滚动）。 */
    private void refreshTranscript(boolean tail) {
        if (isFinishing() || isDestroyed()) return;
        adapter.refresh();
        if (tail && followTail && adapter.getCount() > 0) {
            final int last = adapter.getCount() - 1;
            transcriptList.post(() -> {
                if (!isFinishing() && !isDestroyed() && transcriptList.getCount() > last) {
                    transcriptList.setSelection(last);
                }
            });
        }
    }

    private void setStatus(String s) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) status.setText(s);
        });
    }

    private void toast(String s) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
        });
    }

    private AiConfig loadCfg() {
        AiConfig c = new AiConfig();
        c.baseUrl = prefs.aiEndpoint();
        c.apiKey = prefs.aiKey();
        c.model = prefs.aiModel();
        c.maxSteps = AiConfig.DEFAULT_MAX_STEPS;
        return c;
    }

    // ---------- 搜索 / Agent ----------

    private void startSearch() {
        sendUserMessage(input.getText().toString().trim());
    }

    /** 发一条用户消息给 AI（输入栏 / 「让 AI 找 TXT 版」按钮都走这里）；带图片时可以只有图片没有文字。 */
    private void sendUserMessage(final String text) {
        if (busy) {
            toast("正在处理，请稍候");
            return;
        }
        final String img = pendingImage;
        String raw = text == null ? "" : text;
        if (raw.isEmpty() && img == null) {
            toast("先输入书名或作者，或发一张图片");
            return;
        }
        AiConfig cfg = loadCfg();
        if (!cfg.ready()) {
            openSettings();
            return;
        }
        clearPendingImage();
        if (img != null) chatImages.add(img);
        browser.setConversationImages(new ArrayList<>(chatImages)); // 对话里全部图片交给 WebBrowser：image_search 可搜最新或历史任意一张
        final List<String> images = img == null ? null : java.util.Collections.singletonList(img);
        lastQuery = raw;
        // 书名已经明确：会话标题立即用书名（不必等这一轮 AI 结束）
        String explicitNow = ChatTitle.explicitTitle(raw);
        if (!explicitNow.isEmpty()) {
            chatTitle = explicitNow;
            if (titleView != null) titleView.setText(explicitNow);
        }
        pendingCapture = null;
        pendingImport = null; // 上一份等确认的文件作废
        busy = true;
        agentRunning = true;
        input.setText(""); // 聊天：发出后清空输入框，历史留在消息列表
        AgentTranscript.Row urow = transcript.user(raw);
        if (img != null && urow != null) urow.images.add(img); // 气泡里直接显示图片（不再转义成 [图片]）
        followTail = true;
        refreshTranscript(true);
        persist(); // 先落盘：用户的问题不能丢
        hideWebView(); // 自动搜索期间不显示页面，只在消息列表里看进度
        setStatus(img == null ? "正在找书…" : "正在看图…");
        worker.execute(() -> runAgent(raw, null, images));
    }

    /** 点自己的消息：编辑后重新发送（截断这条及其之后的对话历史/消息行，再按新内容重发；原附带的图片保留）。 */
    private void editUserMessageRow(AgentTranscript.Row row) {
        if (busy || agentRunning) {
            toast("正在处理，等这一轮结束再编辑");
            return;
        }
        int k = 0; // 第几条用户消息（0 基）
        for (AgentTranscript.Row r : transcript.rows()) {
            if (r.kind != AgentTranscript.KIND_USER) continue;
            if (r.id == row.id) break;
            k++;
        }
        int msgIdx = -1;
        int seen = 0;
        for (int i = 0; i < chat.history.size(); i++) {
            AiClient.Message m = chat.history.get(i);
            if (!"user".equals(m.role) || m.internal) continue;
            if (seen == k) {
                msgIdx = i;
                break;
            }
            seen++;
        }
        if (msgIdx < 0) {
            toast("找不到这条消息对应的对话记录");
            return;
        }
        int imagesBefore = 0;
        int imagesHere = 0;
        int ucount = 0;
        for (int i = 0; i < chat.history.size(); i++) {
            AiClient.Message m = chat.history.get(i);
            if (!"user".equals(m.role) || m.internal) continue;
            int cnt = m.imageFiles.size() > 0 ? m.imageFiles.size() : m.images.size();
            if (ucount < k) imagesBefore += cnt;
            else if (ucount == k) imagesHere += cnt;
            ucount++;
        }
        String orig = row.text == null ? "" : row.text;
        if (orig.startsWith("[图片] ")) orig = orig.substring(5);
        else if (orig.startsWith("[图片]")) orig = orig.substring(4).trim();
        final String origText = orig;
        final int cutIdx = msgIdx;
        final int imgBefore = imagesBefore;
        final int imgHere = imagesHere;
        final int kFinal = k;

        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setText(origText);
        et.setSelection(origText.length());
        et.setHint("输入要重新发送的内容");
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("编辑消息")
                .setMessage(imgHere > 0 ? "这条消息带图片，重发时会一起发给 AI。" : null)
                .setView(wrap)
                .setPositiveButton("重新发送", (d, w) -> {
                    String newText = et.getText().toString().trim();
                    String img = null;
                    if (imgHere > 0 && imgBefore < chatImages.size()) img = chatImages.get(imgBefore);
                    if (newText.isEmpty() && img == null) {
                        toast("内容不能为空");
                        return;
                    }
                    // 截断模型历史、消息列表、对话图片列表（图片位置与 chatImages 对应）
                    while (chat.history.size() > cutIdx) chat.history.remove(chat.history.size() - 1);
                    transcript.truncateFrom(row.id);
                    while (chatImages.size() > imgBefore) chatImages.remove(chatImages.size() - 1);
                    pendingImage = img;
                    if (img != null && !img.isEmpty()) {
                        imageThumb.setImageBitmap(decodeThumb(img));
                        imageBar.setVisibility(View.VISIBLE);
                    } else {
                        clearPendingImage();
                    }
                    refreshTranscript(true);
                    Log.line("finder", "编辑消息重发 k=" + kFinal + " 截断到 msg=" + cutIdx + " 图片=" + imgHere);
                    sendUserMessage(newText);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------- 图片输入 ----------

    private void pickImage() {
        if (busy) {
            toast("正在处理，请稍候");
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("image/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(i, "选择图片"), REQ_PICK_IMAGE);
        } catch (Throwable t) {
            toast("打不开图片选择器：" + t.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_IMAGE) return;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        setStatus("正在读取图片…");
        worker.execute(() -> {
            try {
                final String url = loadImageDataUrl(uri);
                final Bitmap bmp = decodeThumb(url);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    pendingImage = url;
                    imageThumb.setImageBitmap(bmp);
                    imageBar.setVisibility(View.VISIBLE);
                    status.setText("已添加图片，可补充一句想做什么，或直接发送。");
                    Log.line("finder", "选择图片 bytes≈" + (url.length() * 3 / 4));
                });
            } catch (Throwable t) {
                Log.line("finder", "读取图片失败 " + Log.stack(t));
                setStatus("读取图片失败：" + t.getMessage());
                toast("读取图片失败：" + t.getMessage());
            }
        });
    }

    private void clearPendingImage() {
        pendingImage = null;
        if (imageBar != null) imageBar.setVisibility(View.GONE);
        if (imageThumb != null) imageThumb.setImageBitmap(null);
    }

    /** 把选中的图片缩放/压成 JPEG data URL（最长边 ≤ 1280，质量 80，>700KB 再压到 60）。 */
    private String loadImageDataUrl(Uri uri) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("无法读取图片");
        BitmapFactory.decodeStream(in, null, o);
        in.close();
        int w = o.outWidth, h = o.outHeight;
        if (w <= 0 || h <= 0) throw new IOException("不是有效图片");
        int sample = 1;
        while (Math.max(w, h) / sample > MAX_IMAGE_SIDE * 2) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        in = getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("无法读取图片");
        Bitmap bmp = BitmapFactory.decodeStream(in, null, o2);
        in.close();
        if (bmp == null) throw new IOException("图片解码失败");
        int bw = bmp.getWidth(), bh = bmp.getHeight();
        float scale = Math.min(1f, MAX_IMAGE_SIDE / (float) Math.max(bw, bh));
        if (scale < 1f) {
            bmp = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(bw * scale)),
                    Math.max(1, Math.round(bh * scale)), true);
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, bos);
        byte[] jpg = bos.toByteArray();
        if (jpg.length > 700 * 1024) {
            bos.reset();
            bmp.compress(Bitmap.CompressFormat.JPEG, 60, bos);
            jpg = bos.toByteArray();
        }
        return "data:image/jpeg;base64," + Base64.encodeToString(jpg, Base64.NO_WRAP);
    }

    private static Bitmap decodeThumb(String dataUrl) {
        try {
            int comma = dataUrl.indexOf(',');
            if (comma < 0) return null;
            byte[] b = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
            return BitmapFactory.decodeByteArray(b, 0, b.length);
        } catch (Throwable t) {
            return null;
        }
    }

    private void runAgent(final String text, final String bootstrap) {
        runAgent(text, bootstrap, null);
    }

    private void runAgent(final String text, final String bootstrap, final List<String> images) {
        final AiConfig cfg = loadCfg();
        if (!cfg.ready()) {
            busy = false;
            agentRunning = false;
            runOnUiThread(() -> openSettings());
            return;
        }
        final long t0 = System.currentTimeMillis();
        BookQuery q = BookQuery.parse(text);
        Log.line("finder", "agent 开始 text=" + text + (bootstrap == null ? "" : " (bootstrap)")
                + (images == null || images.isEmpty() ? "" : " 图片=" + images.size())
                + " endpoint=" + cfg.endpoint() + " model=" + cfg.model
                + " maxSteps=" + AgentSession.effectiveMaxSteps(cfg.maxSteps, text, chat, excerptSink != null)
                + " (cfg=" + cfg.maxSteps + ")");
        AgentSession.Listener listener = new AgentSession.Listener() {
            @Override
            public void onStep(int step, String msg) {
                if (msg == null || msg.isEmpty()) return;
                setStatus(msg); // 顶部一行当前动作；完整过程在下方消息列表
            }

            @Override
            public void onStepStart(final int step) {
                runOnUiThread(() -> {
                    transcript.beginStep(step);
                    refreshTranscript(true);
                });
            }

            @Override
            public void onAssistant(final int step, final String content, final String reasoning) {
                runOnUiThread(() -> {
                    boolean changed = false;
                    if (content != null && !content.trim().isEmpty()) {
                        changed |= transcript.assistant(step, content) != null;
                    }
                    if (reasoning != null && !reasoning.trim().isEmpty()) {
                        changed |= transcript.reasoning(step, reasoning) != null;
                    }
                    if (changed) refreshTranscript(true);
                });
            }

            @Override
            public void onToolCall(final int step, final String name, final String arguments) {
                runOnUiThread(() -> {
                    transcript.tool(step, name, arguments);
                    refreshTranscript(true);
                });
            }

            @Override
            public void onToolResult(final int step, final String name, final String arguments,
                                     final String result) {
                runOnUiThread(() -> {
                    transcript.toolResult(step, name, result);
                    refreshTranscript(true);
                });
            }

            @Override
            public void onTool(String name, String summary) {
                Log.line("finder", "  tool " + name + " " + summary);
            }
        };
        final AgentSession.Outcome o = AgentSession.turn(chat, q, text, bootstrap, images, cfg, browser, new AiHttp(), listener, excerptSink);
        Log.line("finder", "agent 结束 status=" + o.status + " steps=" + o.steps + " 候选=" + o.candidates.size()
                + " note=" + o.note + " error=" + o.error + " 耗时=" + (System.currentTimeMillis() - t0) + "ms");
        for (String tr : o.trace) Log.line("finder", "  trace " + tr);
        for (Candidate c : o.candidates) {
            Log.line("finder", "  候选 《" + c.title + "》 " + c.author + " [" + c.format + "] "
                    + WebBrowser.hostOf(c.downloadUrl) + (c.needsLogin ? " 需登录" : ""));
        }
        runOnUiThread(() -> handleOutcome(o));
    }

    private void handleOutcome(AgentSession.Outcome o) {
        agentRunning = false;
        busy = false;
        if (isFinishing() || isDestroyed()) return;
        if ("ANSWERED".equals(o.status)) {
            // 模型直接输出文字（没调 answer 工具）时文字已经作为 assistant 消息显示过，不再追加「回答」行
            if (!o.answeredInline) transcript.answer(o.answer);
            status.setText("已回答。可继续提问，或让我找这本书的下载。");
        } else if ("DONE".equals(o.status)) {
            transcript.finish(o.candidates, o.note);
            status.setText("找到 " + o.candidates.size() + " 个候选"
                    + (o.note == null || o.note.isEmpty() ? "" : "：" + o.note));
        } else if ("GAVE_UP".equals(o.status)) {
            transcript.gaveUp(o.note);
            status.setText("没找到：" + (o.note == null || o.note.isEmpty() ? "（无说明）" : o.note));
        } else if ("PAUSED".equals(o.status)) {
            // 摘抄/抄录任务到步数上限：不算出错，提示回「继续」接着抄
            transcript.notice(o.answer == null || o.answer.isEmpty() ? "已达到本轮步数上限，回复「继续」接着抄。" : o.answer);
            status.setText("已暂停：回复「继续」接着抄");
        } else {
            transcript.error(o.error);
            status.setText("出错：" + o.error);
        }
        loginBar.setVisibility(View.GONE);
        publicPage = false;
        if (continueBtn != null) continueBtn.setText("继续");
        followTail = true; // 结果出来回到尾部
        hideWebView();
        refreshTranscript(true);
        persist();             // 消息列表 + 模型历史落盘
        refreshTitleAsync();   // AI 总结/更新对话标题
        Capture pc = pendingCapture;
        pendingCapture = null;
        if (pc != null) tryStartCaptured(pc);
    }

    private void onPick(Candidate c) {
        if (busy) {
            toast("正在处理，请稍候");
            return;
        }
        // GitHub 文件页（/blob/、/raw/、raw.githubusercontent.com）换成 jsDelivr 直链再判断：能直接下载就不必开页面
        String target = c.downloadUrl;
        if (!c.needsLogin) {
            String direct = CandidateLinks.directDownloadUrl(c.downloadUrl);
            if (direct != null && !direct.isEmpty()) {
                if (!direct.equals(c.downloadUrl)) {
                    Log.line("finder", "代码托管直链 " + WebBrowser.hostOf(c.downloadUrl) + " → "
                            + WebBrowser.hostOf(direct));
                }
                target = direct;
            }
        }
        int action = CandidateLinks.actionFor(c.format, target, c.needsLogin, BookFormats.acceptedExt());
        if (action == CandidateLinks.ACT_DOWNLOAD) {
            handoffFormat = "";
            lastMismatchNote = "";
            startDownload(target, null, c.title, CandidateLinks.normalizeFormat(c.format, target));
            return;
        }
        if (action == CandidateLinks.ACT_PAGE) {
            // 网盘页 / 书籍详情页 / 格式未知的链接：打开页面交给用户（可登录/点页面里的下载）和 AI 继续找
            startHandoff(c);
            return;
        }
        String fmt = CandidateLinks.normalizeFormat(c.format, target);
        toast("当前版本打不开 " + (fmt.isEmpty() ? "该" : fmt.toUpperCase(Locale.ROOT)) + " 文件（支持："
                + BookFormats.acceptedLabel() + "；ZIP 自动解压）；可以让 AI 继续找 TXT 或 ZIP 版本");
    }

    /** 网盘/分享页：把页面打开交给用户；用户在页面里操作，完成后点【继续】让 AI 接着找。 */
    private void startHandoff(Candidate c) {
        busy = true;
        persist();
        handoffFormat = CandidateLinks.normalizeFormat(c.format, c.downloadUrl);
        lastMismatchNote = "";
        // 公开站（GitHub / jsDelivr / Gitee…）不需要登录：只把页面显示出来让用户自己点文件（点文件下载仍会被 App 接管），
        // 不显示登录提示、也不触发「交给 AI 继续找」。
        final boolean open = CandidateLinks.isPublicHost(c.downloadUrl);
        publicPage = open;
        if (continueBtn != null) continueBtn.setText(open ? "返回" : "继续");
        if (open) {
            pendingHandoffNote = "";
            transcript.notice("打开页面 " + WebBrowser.hostOf(c.downloadUrl) + "（无需登录，点页面里的文件即可下载）");
            refreshTranscript(true);
            showWebView();
            loginBar.setVisibility(View.VISIBLE);
            loginHint.setText("公开页面，不用登录：点页面里的文件即可下载（下载由 App 接管）。看完点【返回】回到消息列表。");
            status.setText("打开 " + WebBrowser.hostOf(c.downloadUrl) + " …");
            Log.line("finder", "打开公开页面 host=" + WebBrowser.hostOf(c.downloadUrl) + " 《" + c.title + "》");
            worker.execute(() -> {
                String res = null;
                try {
                    res = browser.open(c.downloadUrl);
                } catch (Throwable t) {
                    Log.line("finder", "打开公开页面失败 " + t);
                    res = null;
                }
                final String problem = com.freereader.android.core.finder.PageCheck.openProblem(res);
                runOnUiThread(() -> {
                    busy = false;
                    if (isFinishing() || isDestroyed()) return;
                    if (!problem.isEmpty()) {
                        Log.line("finder", "打开公开页面未成功 host=" + WebBrowser.hostOf(c.downloadUrl)
                                + " 原因=" + problem);
                        status.setText("页面打开失败：" + problem);
                        loginHint.setText("页面没有打开成功（" + problem + "）。可能是网络不稳：点【返回】回到消息列表，稍后再点这个链接重试。");
                        transcript.notice("页面打开失败：" + problem + "（可能是网络不稳；稍后可再点这个链接重试）");
                        refreshTranscript(true);
                        persist();
                    } else {
                        status.setText("页面已就绪：点页面里的文件即可下载；看完点【返回】。");
                    }
                });
            });
            return;
        }
        pendingHandoffNote = "用户点了候选《" + c.title + "》并已打开它的页面（当前页面就是该候选链接）。"
                + "请用 snapshot 看当前页面，接着找可下载的 txt 链接（可能需要登录）；如果找不到，就把这个页面链接作为候选提交。";
        transcript.notice("打开页面 " + WebBrowser.hostOf(c.downloadUrl) + "，登录/操作后点【继续】");
        refreshTranscript(true);
        showWebView();
        loginBar.setVisibility(View.VISIBLE);
        loginHint.setText("页面已打开：如需登录请直接在页面上操作（扫码或账号密码），点页面里的下载也会被 App 接管。"
                + "若页面只让你「打开 App 下载」，到底部「设置」→「切换 UA」到桌面版再看。完成后点【继续】让 AI 接着找。");
        status.setText("打开 " + WebBrowser.hostOf(c.downloadUrl) + " …");
        Log.line("finder", "登录交接 打开 host=" + WebBrowser.hostOf(c.downloadUrl) + " 《" + c.title + "》");
        worker.execute(() -> {
            String res = null;
            try {
                res = browser.open(c.downloadUrl);
            } catch (Throwable t) {
                Log.line("finder", "登录交接打开失败 " + t);
                res = null;
            }
            final String problem = com.freereader.android.core.finder.PageCheck.openProblem(res);
            runOnUiThread(() -> {
                busy = false;
                if (isFinishing() || isDestroyed()) return;
                if (!problem.isEmpty()) {
                    Log.line("finder", "登录交接打开未成功 host=" + WebBrowser.hostOf(c.downloadUrl)
                            + " 原因=" + problem);
                    status.setText("页面打开失败：" + problem);
                    loginHint.setText("页面没有打开成功（" + problem + "）。可能是网络不稳：点【继续】让 AI 换别的链接，或退出稍后再点。");
                    transcript.notice("页面打开失败：" + problem + "（可能是网络不稳；稍后可再点这个链接重试）");
                    refreshTranscript(true);
                    persist();
                } else {
                    status.setText("页面已就绪：需要登录/转存请在页面上完成；完成后点【继续】。");
                }
            });
        });
    }

    private void onContinueClicked() {
        // 公开页面（GitHub 等）：按钮只是「返回」消息列表，不触发 AI 重新找书
        if (publicPage) {
            publicPage = false;
            if (continueBtn != null) continueBtn.setText("继续");
            loginBar.setVisibility(View.GONE);
            hideWebView();
            return;
        }
        // Agent 用 wait_login 把页面交给用户时：这个【继续】只是放行，让 agent 带着最新快照接着跑
        if (browser.waitingForUser()) {
            loginBar.setVisibility(View.GONE);
            Log.line("finder", "用户点【继续】放行 wait_login");
            browser.userContinue();
            return;
        }
        if (busy || agentRunning) {
            toast("正在处理，请稍候");
            return;
        }
        loginBar.setVisibility(View.GONE);
        if (lastQuery.isEmpty()) {
            toast("先在输入框写书名再点「找书」");
            return;
        }
        busy = true;
        agentRunning = true;
        transcript.notice("已交回 AI 继续找…");
        followTail = true;
        refreshTranscript(true);
        hideWebView();
        setStatus("继续找书…");
        final String note = pendingHandoffNote;
        pendingHandoffNote = "";
        worker.execute(() -> {
            if (note != null && !note.isEmpty()) {
                runAgent(lastQuery, note);
                return;
            }
            String snap;
            try {
                snap = browser.snapshotNow();
            } catch (Throwable t) {
                snap = "{\"error\":\"读取页面失败\"}";
            }
            runAgent(lastQuery, "用户已在浏览器页面完成操作（可能已登录或已转存）。当前页面快照：\n"
                    + snap + "\n请继续：找到可下载链接就 finish；若还需要登录，再调用 wait_login。");
        });
    }

    // ---------- 下载 / 入库 ----------

    private void onDownloadCaptured(String url, String cookie, String name) {
        if (url == null || url.isEmpty()) return;
        if (busy) {
            pendingCapture = new Capture(url, cookie, name);
            return;
        }
        tryStartCaptured(new Capture(url, cookie, name));
    }

    private void tryStartCaptured(Capture pc) {
        String ext = BookFormats.ext(pc.name);
        if (BookFormats.isUnsupportedArchiveExt(ext)) {
            askForUnsupportedArchive(pc.name, ext);
            return;
        }
        if (!BookFormats.isAcceptedExt(ext) && !BookFormats.isSniffableExt(ext)) {
            askForSupportedFormat(pc.name, ext);
            return;
        }
        // 候选标注的格式和网盘实际给的文件不一致（例如候选写 EPUB，网盘里下到的是 .txt）：如实告知，别让用户以为是转换。
        // 实际是压缩包（ZIP/GZ）时不走这句——解压报告里会如实写明「压缩包 → 提取 xxx.txt」。
        String want = handoffFormat == null ? "" : handoffFormat;
        if (!want.isEmpty() && !want.equals(ext) && BookFormats.isSupportedExt(ext)) {
            lastMismatchNote = "注：候选标注的是 " + want.toUpperCase(Locale.ROOT) + "，网盘里实际下载到的是 "
                    + ext.toUpperCase(Locale.ROOT) + " 文件（" + pc.name + "），已按 "
                    + ext.toUpperCase(Locale.ROOT) + " 入库。";
            Log.line("finder", "下载格式与候选不一致 候选=" + want + " 实际=" + ext + " name=" + pc.name);
            transcript.notice(lastMismatchNote);
            refreshTranscript(true);
            persist();
        } else {
            lastMismatchNote = "";
        }
        startDownload(pc.url, pc.cookie, TitleCleaner.clean(stripExt(pc.name)), ext);
    }

    /** 去掉文件名的扩展名（标题用）。 */
    private static String stripExt(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** 捕获到的文件当前版本打不开（EPUB/PDF/…）：明确告诉用户，并可选让 AI 继续找 TXT 版。 */
    private void askForSupportedFormat(String name, String ext) {
        final String label = ext == null || ext.isEmpty() ? "无扩展名文件" : ext.toUpperCase(Locale.ROOT) + " 文件";
        Log.line("finder", "捕获到当前版本打不开的文件 name=" + name + " ext=" + ext);
        setStatus("捕获到 " + label + "（" + name + "）：当前版本只读 " + BookFormats.acceptedLabel() + "，未下载。");
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            new AlertDialog.Builder(this)
                    .setTitle("这个文件当前版本打不开")
                    .setMessage("下载到的是 " + label + "（" + name + "）。\n当前版本支持 "
                            + BookFormats.supportedLabel() + " 和 ZIP/GZ 压缩包（会自动解压提取里面的 TXT）；"
                            + "可以让 AI 继续找这本书的 TXT 或 ZIP 版本，或在网盘里改选 TXT/ZIP 文件下载。")
                    .setPositiveButton("让 AI 找 TXT/ZIP 版", (d, w) -> sendUserMessage(
                            "网盘里是 " + label + "（" + name + "），当前版本读不了，请继续找这本书的 TXT 或 ZIP 版本"))
                    .setNegativeButton("知道了", null)
                    .show();
        });
    }

    /** 捕获到 RAR/7Z 这类不支持自动解压的压缩包：不下载，明确说明并可选让 AI 继续找 TXT/ZIP。 */
    private void askForUnsupportedArchive(String name, String ext) {
        final String label = ext.toUpperCase(Locale.ROOT);
        Log.line("finder", "捕获到不支持解压的压缩包 name=" + name + " ext=" + ext);
        setStatus("捕获到 " + label + " 压缩包（" + name + "）：当前版本不支持解压这类压缩包，未下载。");
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            new AlertDialog.Builder(this)
                    .setTitle("这个压缩包当前版本不支持解压")
                    .setMessage("下载到的是 " + label + " 压缩包（" + name + "）。\n当前版本支持自动解压 ZIP/GZ；"
                            + "可以让 AI 继续找这本书的 TXT 或 ZIP 版本。\n（也可以在电脑/其他 App 里解压后，把 TXT 放进手机再导入。）")
                    .setPositiveButton("让 AI 找 TXT/ZIP 版", (d, w) -> sendUserMessage(
                            "网盘里是 " + label + " 压缩包（" + name + "），当前版本不支持解压，请继续找这本书的 TXT 或 ZIP 版本"))
                    .setNegativeButton("知道了", null)
                    .show();
        });
    }

    /**
     * 下载管理页点击失败任务：用内存里保存的下载信息重启同一个下载任务。
     * 返回 "" 表示已开始重试；否则返回给用户看的提示。
     */
    public static String retryFailed(String tid) {
        FinderActivity fa = lastInstance;
        if (fa == null || fa.isFinishing() || fa.isDestroyed()) {
            return "找书页面已关闭，请先回到「找书」页再重试。";
        }
        DownloadJobs.Retry r = DownloadJobs.retry(tid);
        if (r == null) {
            return "无法继续：这个任务的下载地址没有保留到本次运行之外（App 重启后会清空），请重新找书下载。";
        }
        return fa.beginRetry(tid, r);
    }

    private String beginRetry(final String tid, final DownloadJobs.Retry r) {
        return beginTask(tid, r, "重试");
    }

    /** 下载管理页点击已暂停任务：用同一 tid/原下载信息继续（.part 存在时由 Downloader 用 Range 续传）。 */
    public static String resumePaused(String tid) {
        FinderActivity fa = lastInstance;
        if (fa == null || fa.isFinishing() || fa.isDestroyed()) {
            return "找书页面已关闭，请先回到「找书」页再继续。";
        }
        DownloadJobs.Retry r = DownloadJobs.retry(tid);
        if (r == null) {
            return "无法继续：这个任务的下载地址没有保留到本次运行之外（App 重启后会清空），请重新找书下载。";
        }
        return fa.beginTask(tid, r, "继续");
    }

    private String beginTask(final String tid, final DownloadJobs.Retry r, String verb) {
        if (isFinishing() || isDestroyed()) return "找书页面已关闭，请先回到「找书」页再" + verb + "。";
        if (busy || agentRunning) return "正在处理其它任务，请等它结束后再" + verb + "。";
        busy = true;
        lastMismatchNote = "";
        DownloadStore.restart(this, tid, verb.equals("继续") ? "正在继续下载…" : "正在重试下载…");
        DownloadJobs.beginRun(tid);
        Log.line("finder", "任务 " + tid + " 手动" + verb + " 《" + r.title + "》 fmt=" + r.format
                + " host=" + WebBrowser.hostOf(r.url) + " cookie=" + (!r.cookie.isEmpty()));
        DownloadJobs.submit(() -> doDownload(r.url, r.cookie, r.title, r.format, tid));
        return "";
    }

    /** 删除下载任务：取消/停止进行中的下载、清理 .part 与待确认数据；只删记录，已入库的书不动。 */
    public static void deleteTask(Context ctx, DownloadStore.Item it) {
        if (it == null || ctx == null) return;
        final String tid = it.id;
        DownloadJobs.requestCancel(tid);
        DownloadJobs.Retry r = DownloadJobs.retry(tid);
        if (r != null) {
            File part = partFileFor(ctx, r.url, r.title);
            if (part.exists()) part.delete();
        }
        DownloadJobs.forgetRetry(tid);
        PendingImport pi = pendingImport;
        if (pi != null && tid.equals(pi.tid)) pendingImport = null;
        ArchivePending ap = pendingArchivePicker;
        if (ap != null && tid.equals(ap.tid)) pendingArchivePicker = null;
        boolean removed = DownloadStore.remove(ctx, tid);
        Log.line("finder", "任务 " + tid + " 删除记录 removed=" + removed);
        final FinderActivity fa = foreground;
        if (fa != null) {
            fa.runOnUiThread(() -> {
                if (fa.isFinishing() || fa.isDestroyed()) return;
                if (fa.dialogShownFor != null && tid.equals(fa.dialogShownFor.tid)) fa.dialogShownFor = null;
                fa.refreshTranscript(true);
            });
        }
    }

    private static File partFileFor(Context ctx, String url, String title) {
        File tmpDir = new File(new File(ctx.getFilesDir(), "finder"), "tmp");
        String key = BookFiles.sha1Hex((url + "|" + title).getBytes(StandardCharsets.UTF_8)).substring(0, 12);
        return new File(tmpDir, key + ".part");
    }

    private void startDownload(String url, String cookie, String title, String format) {
        busy = true;
        loginBar.setVisibility(View.GONE);
        publicPage = false;
        if (continueBtn != null) continueBtn.setText("继续");
        final String tid = Long.toString(System.currentTimeMillis());
        setStatus("正在下载《" + title + "》…");
        Log.line("finder", "任务 " + tid + " state=QUEUED 《" + title + "》 fmt=" + format
                + " host=" + WebBrowser.hostOf(url) + " cookie=" + (cookie != null && !cookie.isEmpty()));
        DownloadStore.Item di = new DownloadStore.Item();
        di.id = tid;
        di.title = title;
        di.fileName = title + "." + format;
        di.host = WebBrowser.hostOf(url);
        di.state = DownloadStore.ST_DOWNLOADING;
        di.startedAt = System.currentTimeMillis();
        di.updatedAt = di.startedAt;
        DownloadStore.add(this, di);
        DownloadJobs.rememberRetry(tid, url, cookie, title, format);
        DownloadJobs.beginRun(tid);
        DownloadJobs.submit(() -> doDownload(url, cookie, title, format, tid));
        // 点击链接开始下载后自动打开下载管理页面
        runOnUiThread(this::openDownloads);
    }

    /** 打开下载管理页面（展示下载进度与历史记录）。 */
    private void openDownloads() {
        try {
            startActivity(new Intent(this, DownloadActivity.class));
        } catch (Throwable t) {
            Log.line("finder", "打开下载管理失败 " + t);
        }
    }

    private void doDownload(String url, String cookie, String title, String format, String tid) {
        DownloadJobs.beginRun(tid);
        long t0 = System.currentTimeMillis();
        File part = partFileFor(this, url, title);
        String failCode = "";
        String failDetail = "";
        long bytes = 0;
        boolean keepPart = false;
        try {
            Log.line("finder", "任务 " + tid + " state=RESOLVING host=" + WebBrowser.hostOf(url));
            // jsDelivr 镜像逐个试（cdn.jsdelivr.net 在部分网络会被重置，失败就换下一个镜像；非 jsDelivr 链接只有原地址）
            List<String> urls = CandidateLinks.downloadCandidates(url);
            IOException lastErr = null;
            for (int ui = 0; ui < urls.size(); ui++) {
                final String u = urls.get(ui);
                if (ui > 0) {
                    try {
                        part.delete();
                    } catch (Throwable ignored) {
                    }
                    Log.line("finder", "任务 " + tid + " 换 jsDelivr 镜像 " + WebBrowser.hostOf(u));
                }
                try {
                    long maxBytes = "pdf".equalsIgnoreCase(format == null ? "" : format)
                            ? BookFiles.MAX_PDF_BYTES : BookFiles.MAX_IMPORT_BYTES;
                    bytes = Downloader.download(u, cookie, part, maxBytes, new Downloader.Listener() {
                        @Override
                        public void onProgress(long got, long total) {
                            DownloadStore.progress(tid, got, total);
                            if (total > 0) {
                                final int pct = (int) (got * 100 / total);
                                setStatus("正在下载《" + title + "》 " + pct + "%（" + (got / 1024) + " KB / " + (total / 1024) + " KB）");
                            } else {
                                setStatus("正在下载《" + title + "》 " + (got / 1024) + " KB");
                            }
                        }

                        @Override
                        public boolean cancelled() {
                            return DownloadJobs.isCancelled(tid) || DownloadJobs.isPaused(tid);
                        }
                    });
                    if (ui > 0) {
                        Log.line("finder", "任务 " + tid + " jsDelivr 镜像可用 " + WebBrowser.hostOf(u)
                                + " bytes=" + bytes);
                        url = u;
                    }
                    lastErr = null;
                    break;
                } catch (IOException e) {
                    lastErr = e;
                    if (ui + 1 >= urls.size() || DownloadJobs.isCancelled(tid) || DownloadJobs.isPaused(tid)
                            || e instanceof Downloader.TooLargeException) throw e;
                    Log.line("finder", "任务 " + tid + " 下载失败 " + WebBrowser.hostOf(u) + "："
                            + e.getMessage() + "，试下一个镜像");
                }
            }
            if (lastErr != null) throw lastErr;
            Log.line("finder", "任务 " + tid + " state=DOWNLOADING→VERIFYING bytes=" + bytes
                    + " 耗时=" + (System.currentTimeMillis() - t0) + "ms");
            setStatus("正在校验《" + title + "》…");
            DownloadStore.update(this, tid, DownloadStore.ST_VERIFYING,
                    "已下载 " + DownloadCheck.fmtBytes(fitInt(bytes)) + "，正在校验/核验内容…");
            // PDF（含大文件）：按文件校验+确认，不把整份读进内存；part 文件保留到确认/放弃
            boolean pdfExt = "pdf".equals(BookFormats.ext(title + "." + format));
            if (pdfExt || PdfBook.looksLikePdf(BookFiles.readHead(part, 1024))) {
                String fn = title + ".pdf";
                Log.line("finder", "任务 " + tid + " pdf file bytes=" + bytes + " file=" + fn);
                keepPart = verifyDownloadedPdfFile(part, bytes, fn, tid, url, title, format, t0);
                return;
            }
            byte[] data = BookFiles.readFile(part);
            // 按文件内容（魔数）判断是不是压缩包：服务器给的扩展名可能是 .bin / .txt，不能只信后缀
            int kind = Archives.detect(data);
            if (Archives.isUnsupportedArchive(kind)) {
                failCode = "UNSUPPORTED_FORMAT";
                failDetail = Archives.kindLabel(kind) + " 压缩包暂不支持解压，请找 " + BookFormats.supportedLabel() + " 或 ZIP 版本";
                throw new IOException(failDetail);
            }
            // EPUB 也是 ZIP 容器：按内容魔数/扩展名先分流，不能当普通压缩包去找里面的 TXT
            if (EpubParser.looksLikeEpub(data) || "epub".equals(BookFormats.ext(title + "." + format))) {
                String fn = title + ".epub";
                ArchivePending ap = archivePending(data, bytes, fn, 1, tid, url, title, format, t0);
                Log.line("finder", "任务 " + tid + " epub bytes=" + bytes + " file=" + fn);
                verifyDownloaded(ap, data, fn, "");
                return;
            }
            if (kind == Archives.KIND_ZIP) {
                Archives.ZipList zl = Archives.listZip(data);
                if (!zl.ok) {
                    failCode = "CORRUPT";
                    failDetail = "压缩包无法读取：" + zl.detail;
                    throw new IOException(failDetail);
                }
                List<Archives.Entry> cands = Archives.bookCandidates(zl.entries, BookFormats.SUPPORTED_EXT);
                if (cands.isEmpty()) {
                    if (Archives.hasEncrypted(zl.entries)) {
                        failCode = "ARCHIVE_ENCRYPTED";
                        failDetail = "压缩包有密码保护，无法解压";
                    } else {
                        failCode = "NO_BOOK_IN_ARCHIVE";
                        failDetail = "压缩包内没有 " + BookFormats.supportedLabel() + " 文件（" + Archives.describeNames(zl.entries, 4) + "）";
                    }
                    throw new IOException(failDetail);
                }
                final ArchivePending ap = new ArchivePending();
                ap.data = data;
                ap.archiveBytes = bytes;
                ap.archiveName = title + "." + format;
                ap.entries = zl.entries.size();
                ap.candidates = cands;
                ap.tid = tid;
                ap.url = url;
                ap.title = title;
                ap.format = format;
                ap.t0 = t0;
                Log.line("finder", "任务 " + tid + " 压缩包 zip bytes=" + bytes + " entries=" + zl.entries.size()
                        + " 候选=" + cands.size() + " 最大=" + Archives.entryBase(cands.get(0).name));
                if (cands.size() == 1) {
                    extractAndVerify(ap, cands.get(0));
                } else {
                    pendingArchivePicker = ap;
                    DownloadStore.update(this, tid, DownloadStore.ST_CHECKED,
                            "压缩包内有 " + cands.size() + " 个 " + BookFormats.supportedLabel() + "，等待选择");
                    notifyPendingReady();
                }
                return; // busy 保持 true，等用户选完/放弃后由 extractAndVerify/showArchivePicker 收尾
            }
            if (kind == Archives.KIND_GZIP) {
                Archives.Extract ex = Archives.extractGzip(data, title + "." + format, BookFiles.MAX_IMPORT_BYTES);
                if (!ex.ok) {
                    failCode = "TOO_LARGE".equals(ex.error) ? "TOO_LARGE" : "CORRUPT";
                    failDetail = "GZIP 解压失败：" + ex.detail;
                    throw new IOException(failDetail);
                }
                String entryName = ex.name == null || ex.name.isEmpty() ? title + ".txt" : ex.name;
                if (BookFormats.ext(entryName).isEmpty()) entryName = entryName + ".txt";
                String note = "压缩包：" + title + "." + format + "（GZIP，" + DownloadCheck.fmtBytes(fitInt(bytes))
                        + "）\n已提取：" + entryName + "（" + DownloadCheck.fmtBytes(ex.data.length) + "）";
                Log.line("finder", "任务 " + tid + " 压缩包 gzip bytes=" + bytes + " → " + entryName
                        + " entryBytes=" + ex.data.length);
                ArchivePending ap = archivePending(data, bytes, title + "." + format, 1, tid, url, title, format, t0);
                verifyDownloaded(ap, ex.data, entryName, note);
                return;
            }
            // 普通文件（TXT，或后缀 .bin/无后缀但内容其实是文本）
            ArchivePending ap = archivePending(data, bytes, title + "." + format, 1, tid, url, title, format, t0);
            verifyDownloaded(ap, data, title + "." + format, "");
        } catch (Throwable t) {
            if (DownloadJobs.isCancelled(tid)) {
                Log.line("finder", "任务 " + tid + " state=DELETED（用户删除/取消）");
                busy = false;
                return;
            }
            if (DownloadJobs.isPaused(tid)) {
                keepPart = true;
                busy = false;
                DownloadStore.update(this, tid, DownloadStore.ST_PAUSED, "已暂停，点继续下载接着下");
                Log.line("finder", "任务 " + tid + " state=PAUSED 《" + title + "》 part="
                        + (part.exists() ? part.length() : 0) + " bytes");
                return;
            }
            if (failCode.isEmpty()) {
                if (t instanceof Downloader.TooLargeException) failCode = "TOO_LARGE";
                else failCode = "NETWORK";
            }
            failDetail = t.getMessage() == null ? t.toString() : t.getMessage();
            Log.line("finder", "任务 " + tid + " state=FAILED code=" + failCode + " detail=" + failDetail
                    + " " + Log.stack(t));
            finishFail(tid, title, format, url, failCode, failDetail, bytes, t0);
        } finally {
            boolean cancelled = DownloadJobs.isCancelled(tid);
            DownloadJobs.endRun(tid);
            if (cancelled || !keepPart) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
            }
        }
    }

    private static ArchivePending archivePending(byte[] data, long archiveBytes, String archiveName, int entries,
                                                 String tid, String url, String title, String format, long t0) {
        ArchivePending ap = new ArchivePending();
        ap.data = data;
        ap.archiveBytes = archiveBytes;
        ap.archiveName = archiveName;
        ap.entries = entries;
        ap.tid = tid;
        ap.url = url;
        ap.title = title;
        ap.format = format;
        ap.t0 = t0;
        return ap;
    }

    private static int fitInt(long v) {
        return v > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) v;
    }

    /** 压缩包里多个 TXT：列出（按大小降序）让用户选一本；放弃则不写任何文件。 */
    private void showArchivePicker(final ArchivePending ap) {
        if (isFinishing() || isDestroyed()) {
            busy = false;
            return;
        }
        if (!activityResumed) {
            // 下载管理页在前台：等回到找书页再让用户选
            pendingArchivePicker = ap;
            DownloadStore.update(this, ap.tid, DownloadStore.ST_CHECKED,
                    "压缩包内有 " + ap.candidates.size() + " 个 " + BookFormats.supportedLabel()
                            + "，点此回到找书页选择");
            return;
        }
        DownloadStore.update(this, ap.tid, DownloadStore.ST_CHECKED,
                "压缩包内有 " + ap.candidates.size() + " 个 " + BookFormats.supportedLabel() + "，等待选择");
        status.setText("压缩包内有 " + ap.candidates.size() + " 个 " + BookFormats.supportedLabel()
                + " 文件，请选择要加入书架的一本。");
        final List<Archives.Entry> shown = ap.candidates.size() > MAX_ARCHIVE_PICK
                ? new ArrayList<>(ap.candidates.subList(0, MAX_ARCHIVE_PICK)) : ap.candidates;
        final String[] items = new String[shown.size()];
        for (int i = 0; i < shown.size(); i++) {
            Archives.Entry e = shown.get(i);
            items[i] = Archives.entryBase(e.name) + "（" + DownloadCheck.fmtBytes(fitInt(e.size)) + "）";
        }
        new AlertDialog.Builder(this)
                .setTitle("压缩包内有 " + ap.candidates.size() + " 个文件（按大小排序）"
                        + (ap.candidates.size() > shown.size() ? "，列出前 " + shown.size() + " 个" : ""))
                .setItems(items, (d, which) -> {
                    final Archives.Entry pick = shown.get(which);
                    setStatus("正在提取《" + Archives.entryBase(pick.name) + "》…");
                    DownloadJobs.submit(() -> extractAndVerify(ap, pick));
                })
                .setNegativeButton("放弃", (d, w) -> {
                    busy = false;
                    DownloadJobs.forgetRetry(ap.tid);
                    DownloadStore.update(this, ap.tid, DownloadStore.ST_DISCARDED, "压缩包内多文件未选择（未入库）");
                    Log.line("finder", "任务 " + ap.tid + " state=DISCARDED 压缩包未选择文件 archive=" + ap.archiveName
                            + " entries=" + ap.entries + " 候选=" + ap.candidates.size());
                    transcript.notice("已放弃：" + ap.archiveName + " 内有 " + ap.candidates.size()
                            + " 个 " + BookFormats.supportedLabel() + " 文件，未选择任何一本（未写入任何文件）");
                    persist();
                    refreshTranscript(true);
                    setStatus("已放弃选择，未写入任何文件。可继续找书。");
                    DownloadJobs.submit(() -> writeTaskJson(ap.tid, ap.title, ap.format, ap.url, "DISCARDED", "",
                            "压缩包内多文件未选择", ap.archiveBytes, "", ap.t0));
                })
                .setCancelable(false)
                .show();
    }

    /** 解出压缩包里选中的条目并继续核验（worker 线程）。 */
    private void extractAndVerify(final ArchivePending ap, final Archives.Entry e) {
        if (DownloadJobs.isCancelled(ap.tid)) {
            busy = false;
            return;
        }
        try {
            Archives.Extract ex = Archives.extractZipEntry(ap.data, e, BookFiles.MAX_IMPORT_BYTES);
            if (!ex.ok) {
                String code = "TOO_LARGE".equals(ex.error) ? "TOO_LARGE" : "CORRUPT";
                Log.line("finder", "任务 " + ap.tid + " 解压失败 entry=" + e.name + " error=" + ex.error
                        + " detail=" + ex.detail);
                finishFail(ap.tid, ap.title, ap.format, ap.url, code,
                        "解压 " + Archives.entryBase(e.name) + " 失败：" + ex.detail, ap.archiveBytes, ap.t0);
                return;
            }
            String base = Archives.entryBase(e.name);
            String note = "压缩包：" + ap.archiveName + "（ZIP，" + DownloadCheck.fmtBytes(fitInt(ap.archiveBytes))
                    + "，内含 " + ap.entries + " 个条目）\n已提取：" + base + "（"
                    + DownloadCheck.fmtBytes(ex.data.length) + "）";
            Log.line("finder", "任务 " + ap.tid + " state=EXTRACTED archive=" + ap.archiveName + " entry=" + base
                    + " entryBytes=" + ex.data.length + " entries=" + ap.entries);
            verifyDownloaded(ap, ex.data, base, note);
        } catch (Throwable t) {
            Log.line("finder", "任务 " + ap.tid + " state=FAILED code=EXTRACT detail=" + t + " " + Log.stack(t));
            finishFail(ap.tid, ap.title, ap.format, ap.url, "CORRUPT",
                    t.getMessage() == null ? t.toString() : t.getMessage(), ap.archiveBytes, ap.t0);
        }
    }

    /**
     * PDF 文件版校验（大文件不读进内存）：按文件开 PdfRenderer 验页数 → AI 核验 → 待确认（保留 part 文件）。
     * 返回 true 表示已进入待确认（part 文件要保留到确认/放弃），false 表示失败/取消（调用方删 part）。
     */
    private boolean verifyDownloadedPdfFile(File part, long bytes, String fileName, String tid, String url,
                                            String title, String format, long t0) {
        if (DownloadJobs.isCancelled(tid)) {
            busy = false;
            return false;
        }
        try {
            String entryTitle = TitleCleaner.clean(stripExt(fileName));
            if (entryTitle.isEmpty()) entryTitle = title;
            FileVerifier.Result v = FileVerifier.verifyPdfFile(part, entryTitle);
            if (!v.ok) {
                Log.line("finder", "任务 " + tid + " PDF 校验失败 code=" + v.code + " detail=" + v.detail);
                finishFail(tid, title, format, url, v.code, v.detail, bytes, t0);
                return false;
            }
            int pages = v.book == null ? 0 : v.book.sections.size();
            String want = lastQuery == null || lastQuery.isEmpty() ? title : lastQuery;
            setStatus("正在核验《" + entryTitle + "》内容…");
            DownloadCheck.Result cr = DownloadCheck.verify(loadCfg(), new AiHttp(), want, fileName,
                    fitInt(bytes), 0, pages, "", entryTitle, "", true);
            String report = DownloadCheck.report(cr, fileName, fitInt(bytes), 0, pages)
                    + (lastMismatchNote == null || lastMismatchNote.isEmpty() ? "" : "\n" + lastMismatchNote);
            Log.line("finder", "任务 " + tid + " state=VERIFYING→CHECKED ok=" + cr.ok + " ai=" + cr.aiUsed
                    + " file=" + fileName + " title=《" + cr.title + "》 pages=" + pages
                    + " bytes=" + bytes + " 核验耗时=" + (System.currentTimeMillis() - t0) + "ms");
            if (DownloadJobs.isCancelled(tid)) {
                Log.line("finder", "任务 " + tid + " 已删除，忽略核验结果");
                busy = false;
                return false;
            }
            final PendingImport pi = new PendingImport();
            pi.srcFile = part;
            pi.pages = pages;
            pi.fileName = fileName;
            pi.title = cr.title == null || cr.title.isEmpty() ? entryTitle : cr.title;
            pi.author = cr.author == null ? "" : cr.author;
            pi.report = report;
            pi.ok = cr.ok;
            pi.format = "pdf";
            pi.tid = tid;
            pi.url = url;
            pi.bytes = fitInt(bytes);
            pi.chars = 0;
            pi.t0 = t0;
            pendingImport = pi;
            busy = false;
            if (!isFinishing() && !isDestroyed()) {
                transcript.notice(report);
                persist();
            }
            DownloadStore.update(this, tid, pi.title, DownloadStore.ST_CHECKED,
                    "内容核验" + (cr.ok ? "通过" : "未通过") + " · " + fileName + " · "
                            + DownloadCheck.fmtBytes(fitInt(bytes)) + " · 待确认是否加入书架",
                    null);
            notifyPendingReady();
            return true;
        } catch (Throwable t) {
            Log.line("finder", "任务 " + tid + " state=FAILED code=VERIFY detail=" + t + " " + Log.stack(t));
            finishFail(tid, title, format, url, "CORRUPT",
                    t.getMessage() == null ? t.toString() : t.getMessage(), bytes, t0);
            return false;
        }
    }

    /** 校验（TXT 解析）→ AI 核验 → 消息列表报告 + 确认弹窗（默认名/改名/放弃）。 */
    private void verifyDownloaded(ArchivePending ap, byte[] data, String fileName, String archiveNote) {
        String tid = ap.tid, url = ap.url, title = ap.title, format = ap.format;
        long t0 = ap.t0;
        if (DownloadJobs.isCancelled(tid)) {
            busy = false;
            return;
        }
        try {
            String entryTitle = TitleCleaner.clean(stripExt(fileName));
            if (entryTitle.isEmpty()) entryTitle = title;
            String fmt = BookFormats.ext(fileName);
            if (!BookFormats.isSupportedExt(fmt)) fmt = "txt";
            if (EpubParser.looksLikeEpub(data, fileName)) fmt = "epub";
            if (PdfBook.looksLikePdf(data)) fmt = "pdf";
            FileVerifier.Result v = "epub".equals(fmt)
                    ? FileVerifier.verifyEpub(data, entryTitle)
                    : "pdf".equals(fmt)
                    ? FileVerifier.verifyPdf(getCacheDir(), data, entryTitle)
                    : FileVerifier.verifyTxt(data, entryTitle);
            if (!v.ok) {
                finishFail(tid, title, format, url, v.code, v.detail, ap.archiveBytes, t0);
                return;
            }
            // 下载并校验通过后不直接入库：先由 AI 核验内容，给出简短报告，再由用户确认（默认名/改名/放弃）
            Book parsed = v.book != null ? v.book : TxtParser.parse(data, entryTitle);
            int chars = parsed.totalChars();
            int pages = parsed.isFixedLayout() ? parsed.sections.size() : 0;
            String excerpt = pages > 0 ? "" : excerptOf(parsed, 700);
            String want = lastQuery == null || lastQuery.isEmpty() ? title : lastQuery;
            setStatus("正在核验《" + entryTitle + "》内容…");
            DownloadCheck.Result cr = DownloadCheck.verify(loadCfg(), new AiHttp(), want, fileName,
                    data.length, chars, pages, excerpt,
                    parsed.title == null ? "" : parsed.title, parsed.author == null ? "" : parsed.author, true);
            String report = (archiveNote == null || archiveNote.isEmpty() ? "" : archiveNote + "\n")
                    + DownloadCheck.report(cr, fileName, data.length, chars, pages)
                    + (lastMismatchNote == null || lastMismatchNote.isEmpty() ? "" : "\n" + lastMismatchNote);
            Log.line("finder", "任务 " + tid + " state=VERIFYING→CHECKED ok=" + cr.ok + " ai=" + cr.aiUsed
                    + " file=" + fileName + " title=《" + cr.title + "》 author=" + cr.author + " chars=" + chars
                    + " bytes=" + data.length + " 核验耗时=" + (System.currentTimeMillis() - t0) + "ms");
            if (DownloadJobs.isCancelled(tid)) {
                Log.line("finder", "任务 " + tid + " 已删除，忽略核验结果");
                busy = false;
                return;
            }
            final PendingImport pi = new PendingImport();
            pi.data = data;
            pi.fileName = fileName;
            pi.title = cr.title == null || cr.title.isEmpty() ? entryTitle : cr.title;
            pi.author = cr.author == null ? "" : cr.author;
            pi.report = report;
            pi.ok = cr.ok;
            pi.format = fmt;
            pi.tid = tid;
            pi.url = url;
            pi.bytes = data.length;
            pi.chars = chars;
            pi.t0 = t0;
            pendingImport = pi;
            busy = false;
            if (!isFinishing() && !isDestroyed()) {
                transcript.notice(report);
                persist();
            }
            DownloadStore.update(this, tid, pi.title, DownloadStore.ST_CHECKED,
                    "内容核验" + (cr.ok ? "通过" : "未通过") + " · " + fileName + " · "
                            + DownloadCheck.fmtBytes(fitInt(data.length)) + " · 待确认是否加入书架",
                    null);
            // 页面可能已经离开/被销毁：通知当前前台找书页弹确认框；不在前台则等它 onResume 再弹
            notifyPendingReady();
        } catch (Throwable t) {
            Log.line("finder", "任务 " + tid + " state=FAILED code=VERIFY detail=" + t + " " + Log.stack(t));
            finishFail(tid, title, format, url, "CORRUPT",
                    t.getMessage() == null ? t.toString() : t.getMessage(), ap.archiveBytes, t0);
        }
    }

    /** 下载/解压/核验失败的统一收尾（写任务 JSON、消息列表提示、清 busy、更新状态栏）。 */
    private void finishFail(String tid, String title, String format, String url, String code, String detail,
                            long bytes, long t0) {
        if (DownloadJobs.isCancelled(tid)) {
            busy = false;
            return;
        }
        writeTaskJson(tid, title, format, url, "FAILED", code, detail, bytes, "", t0);
        final String msg = detail == null || detail.isEmpty() ? code : detail;
        DownloadStore.update(this, tid, DownloadStore.ST_FAILED, "失败（" + code + "）：" + msg);
        busy = false;
        if (!isFinishing() && !isDestroyed()) {
            transcript.notice("下载失败（" + code + "）：" + msg);
            persist();
        }
        final FinderActivity fa = foreground;
        if (fa != null) {
            fa.runOnUiThread(() -> {
                if (!fa.isFinishing() && !fa.isDestroyed()) {
                    fa.refreshTranscript(true);
                    fa.status.setText("失败（" + code + "）：" + msg + "\n可换一条候选，或在页面里手动下载后导入。");
                }
            });
        }
    }

    /** 取正文开头若干字给 AI 核验（跳过空块）。 */
    private static String excerptOf(Book b, int max) {
        if (b == null) return "";
        StringBuilder sb = new StringBuilder();
        for (Section s : b.sections) {
            for (Block blk : s.blocks) {
                String t = blk.plainText();
                if (t == null || t.trim().isEmpty()) continue;
                if (sb.length() > 0) sb.append("\n");
                sb.append(t.trim());
                if (sb.length() >= max) break;
            }
            if (sb.length() >= max) break;
        }
        if (sb.length() > max) sb.setLength(max);
        return sb.toString();
    }

    /** 下载核验完的确认框：默认名加入 / 更改名字 / 放弃。 */
    private void showImportConfirmDialog(final PendingImport pi) {
        if (isFinishing() || isDestroyed()) return;
        dialogShownFor = pi;
        String msg = pi.report + "\n\n默认书名：《" + pi.title + "》\n要加入书架吗？";
        new AlertDialog.Builder(this)
                .setTitle(pi.ok ? "下载完成" : "内容核验未通过")
                .setMessage(msg)
                .setPositiveButton(pi.ok ? "用默认名加入" : "仍然加入（默认名）",
                        (d, w) -> importPending(pi, pi.title))
                .setNeutralButton("更改名字", (d, w) -> promptRename(pi))
                .setNegativeButton("放弃", (d, w) -> discardPending(pi, "用户放弃"))
                .show();
    }

    /** 更改书名后再加入。 */
    private void promptRename(final PendingImport pi) {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setSingleLine(true);
        et.setText(pi.title);
        et.setSelection(pi.title.length());
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("更改书名")
                .setView(wrap)
                .setPositiveButton("用这个书名加入", (d, w) ->
                        importPending(pi, DownloadCheck.sanitizeTitle(et.getText().toString(), pi.title)))
                .setNegativeButton("取消", (d, w) -> showImportConfirmDialog(pi))
                .show();
    }

    /** 确认加入书架（title 为最终书名；默认名或用户改名）。 */
    private void importPending(final PendingImport pi, final String title) {
        if (pi == null || pendingImport != pi) return;
        pendingImport = null;
        final String useTitle = DownloadCheck.sanitizeTitle(title, pi.title);
        busy = true;
        setStatus("正在加入书架《" + useTitle + "》…");
        DownloadJobs.submit(() -> {
            LibraryStore ls = new LibraryStore(getApplicationContext());
            try {
                BookImporter.Result ir = pi.srcFile != null
                        ? BookImporter.importPdfFile(getApplicationContext(), ls, pi.srcFile, pi.fileName, useTitle)
                        : BookImporter.importBook(getApplicationContext(), ls, pi.data, pi.fileName, useTitle);
                if (pi.srcFile != null) {
                    //noinspection ResultOfMethodCallIgnored
                    pi.srcFile.delete();
                }
                if (ir.status == BookImporter.FAIL) {
                    Log.line("finder", "任务 " + pi.tid + " state=FAILED code=CORRUPT detail=" + ir.message);
                    writeTaskJson(pi.tid, pi.title, pi.format, pi.url, "FAILED", "CORRUPT", ir.message, pi.bytes, "", pi.t0);
                    DownloadStore.update(this, pi.tid, DownloadStore.ST_FAILED, "加入书架失败：" + ir.message);
                    transcript.notice("加入书架失败：" + ir.message);
                    busy = false;
                    persist();
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        refreshTranscript(true);
                        status.setText("加入书架失败：" + ir.message);
                    });
                    return;
                }
                boolean already = ir.status == BookImporter.SKIP;
                DownloadJobs.forgetRetry(pi.tid);
                Log.line("finder", "任务 " + pi.tid + " state=VERIFYING→IMPORTED id=" + ir.id + " 《" + ir.title
                        + "》 sections=" + ir.sections + " already=" + already
                        + " 改名=" + !useTitle.equals(pi.title)
                        + " totalMs=" + (System.currentTimeMillis() - pi.t0));
                writeTaskJson(pi.tid, pi.title, pi.format, pi.url, "IMPORTED", "", "", pi.bytes, ir.id, pi.t0);
                DownloadStore.update(this, pi.tid, ir.title, DownloadStore.ST_IMPORTED,
                        (already ? "已在书架" : "已加入书架") + "（" + ir.sections + " 节），点此打开阅读", ir.id);
                transcript.notice("已加入书架：《" + ir.title + "》（" + ir.sections + " 节）");
                busy = false;
                persist();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    refreshTranscript(true);
                    status.setText((already ? "已在书架：" : "已加入书架：") + "《" + ir.title + "》");
                    showDoneDialog(ir.title, ir.id, already);
                });
            } catch (Throwable t) {
                Log.line("finder", "任务 " + pi.tid + " state=FAILED code=IMPORT detail=" + t + " " + Log.stack(t));
                writeTaskJson(pi.tid, pi.title, pi.format, pi.url, "FAILED", "IMPORT",
                        t.getMessage() == null ? t.toString() : t.getMessage(), pi.bytes, "", pi.t0);
                DownloadStore.update(this, pi.tid, DownloadStore.ST_FAILED, "加入书架失败：" + t.getMessage());
                transcript.notice("加入书架失败：" + t.getMessage());
                busy = false;
                persist();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    refreshTranscript(true);
                    status.setText("加入书架失败：" + t.getMessage());
                });
            } finally {
                ls.close();
            }
        });
    }

    /** 放弃加入书架：不写任何文件，只留一条消息记录。 */
    private void discardPending(final PendingImport pi, final String why) {
        if (pi == null || pendingImport != pi) return;
        pendingImport = null;
        busy = false;
        if (pi.srcFile != null) {
            //noinspection ResultOfMethodCallIgnored
            pi.srcFile.delete();
        }
        DownloadJobs.forgetRetry(pi.tid);
        Log.line("finder", "任务 " + pi.tid + " state=DISCARDED 《" + pi.title + "》 bytes=" + pi.bytes + " " + why);
        DownloadStore.update(this, pi.tid, DownloadStore.ST_DISCARDED, "已放弃加入书架（未入库）：" + why);
        transcript.notice("已放弃加入书架：《" + pi.title + "》（" + pi.fileName + "，未入库）");
        persist();
        refreshTranscript(true);
        setStatus("已放弃加入书架，未写入任何文件。可继续找书。");
        DownloadJobs.submit(() -> writeTaskJson(pi.tid, pi.title, pi.format, pi.url, "DISCARDED", "", why,
                pi.bytes, "", pi.t0));
    }

    private void showDoneDialog(String title, String bookId, boolean already) {
        if (isFinishing() || isDestroyed()) return;
        String extra = lastMismatchNote == null || lastMismatchNote.isEmpty() ? "" : "\n\n" + lastMismatchNote;
        new AlertDialog.Builder(this)
                .setTitle(already ? "已在书架" : "已加入书架")
                .setMessage("《" + title + "》\n" + (already ? "这份文件之前已导入过，可直接打开。" : "文件已通过校验并导入私有目录。")
                        + extra)
                .setPositiveButton("打开阅读", (d, w) -> {
                    Intent i = new Intent(FinderActivity.this, ReaderActivity.class);
                    i.putExtra(ReaderActivity.EXTRA_BOOK_ID, bookId);
                    startActivity(i);
                    finish();
                })
                .setNegativeButton("继续找书", (d, w) -> {
                    input.setText("");
                    status.setText("可继续搜索下一本。");
                })
                .show();
    }

    private void writeTaskJson(String tid, String title, String format, String url, String state, String failCode,
                               String failDetail, long bytes, String bookId, long t0) {
        try {
            String j = "{\"task\":\"" + esc(tid) + "\",\"version\":\"" + esc(Log.version()) + "\","
                    + "\"source\":\"ai\",\"title\":\"" + esc(title) + "\","
                    + "\"format\":\"" + esc(format) + "\",\"url\":\"" + esc(redact(url)) + "\","
                    + "\"state\":\"" + esc(state) + "\","
                    + "\"failCode\":\"" + esc(failCode) + "\",\"detail\":\"" + esc(failDetail) + "\","
                    + "\"bytes\":" + bytes + ",\"bookId\":\"" + esc(bookId) + "\","
                    + "\"ms\":" + (System.currentTimeMillis() - t0) + "}";
            Downloads.putBytes(getApplicationContext(), "FreeReader/finder", "task-" + tid + ".json", "application/json",
                    j.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            Log.line("finder", "写任务记录失败 " + t);
        }
    }

    /** 日志里只留 scheme+host，路径/分享码不落盘。 */
    static String redact(String url) {
        if (url == null) return "";
        try {
            URI u = new URI(url);
            String host = u.getHost();
            if (host == null) return "(invalid)";
            return (u.getScheme() == null ? "https" : u.getScheme()) + "://" + host;
        } catch (Throwable t) {
            return "(invalid)";
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (ch < 0x20) sb.append(' ');
                    else sb.append(ch);
            }
        }
        return sb.toString();
    }
}
