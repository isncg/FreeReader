package com.freereader.android.finder;

import android.app.Activity;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.freereader.android.core.finder.AgentSession;
import com.freereader.android.core.util.Json;
import com.freereader.android.core.util.JsonOut;
import com.freereader.android.diag.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Agent 的浏览器：可控 WebView，可见、可触摸（用户可随时接管登录）。
 * 所有 WebView 调用都在主线程；Agent 线程通过 evaluateJavascript + latch 同步取快照。
 */
public final class WebBrowser implements AgentSession.Browser {

    public interface DownloadHandler {
        void onDownload(String url, String cookie, String name);
    }

    public static final class Link {
        public int i;
        public String t = "";
        public String u = "";
    }

    private static final long LOAD_TIMEOUT_MS = 25000;

    private final Activity act;
    private final WebView wv;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final DownloadHandler dl;
    private final Object lock = new Object();
    private final List<Link> links = new ArrayList<>();
    private volatile boolean loaded;
    private volatile String loadError = "";
    private volatile String lastSnapshot = "";
    /** 当前页面完整正文（不截断，只给「分段抄录」用，不进入模型上下文）。 */
    private volatile String lastFullText = "";
    /** 当前页面完整正文（分段抄录用）。 */
    public String pageText() {
        String s = lastFullText;
        return s == null ? "" : s;
    }
    private volatile List<String> conversationImages = new ArrayList<>(); // 本对话里的图片（data URL，按出现顺序）
    private volatile Uri pendingSearchFileUri;    // 页面文件选择器兜底（onShowFileChooser 注入）
    private volatile CountDownLatch loginLatch;
    private volatile Runnable onLoginPrompt;
    private volatile Runnable onLoginDone;
    private volatile boolean autoNav;      // Agent 自动浏览中：不把 raw 链接当下载（避免打断自动流程）

    public WebBrowser(Activity act, WebView wv, DownloadHandler dl) {
        this.act = act;
        this.wv = wv;
        this.dl = dl;
        initWebView();
    }

    /** 设置当前对话里的图片（按出现顺序的 data URL，跨轮累积）；image_search 可按 index 搜任意一张（含历史图片）。 */
    public void setConversationImages(List<String> dataUrls) {
        this.conversationImages = dataUrls == null ? new ArrayList<String>() : new ArrayList<>(dataUrls);
    }

    public void setLoginUi(Runnable onPrompt, Runnable onDone) {
        this.onLoginPrompt = onPrompt;
        this.onLoginDone = onDone;
    }

    /** 切换 UA：有些网盘在手机 UA 下只给「打开 App」下载页，切成桌面 UA 才能留在网页里。已打开的页面会重载。 */
    public void setUserAgent(String ua) {
        if (ua == null || ua.trim().isEmpty()) return;
        String want = ua.trim();
        WebSettings s = wv.getSettings();
        String cur = s.getUserAgentString();
        if (want.equals(cur)) return;
        s.setUserAgentString(want);
        Log.line("finder", "UA 切换 desktop=" + want.contains("Windows NT") + " mobile=" + want.contains("Mobile")
                + " len=" + want.length());
        String u = wv.getUrl();
        if (u != null && !u.isEmpty() && !"about:blank".equals(u)) wv.reload();
    }

    public String userAgent() {
        return wv.getSettings().getUserAgentString();
    }

    private void initWebView() {
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true); // 搜索页/网盘都是 SPA，必须开
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUserAgentString(com.freereader.android.core.finder.UserAgents.MOBILE);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(wv, true);
        // JS 桥：页面里的钩子脚本（GitHub 下载按钮等）可以直接把链接交给 App 换取直链下载。
        // 只接受代码托管直链（CandidateLinks 校验），其它 URL 一律忽略。
        wv.addJavascriptInterface(new DownloadBridge(), "__FR");
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String u = request.getUrl() == null ? "" : request.getUrl().toString();
                if (u.startsWith("http://") || u.startsWith("https://")) {
                    if (!autoNav) Log.line("finder", "页面跳转 host=" + hostOf(u) + " path=" + shortenLog(pathOf(u)));
                    // GitHub 等代码托管站的文件页/Raw/直链（用户点页面里的「Raw」「Download raw file」，或页内脚本换成的
                    // raw 链接）：raw.githubusercontent.com 本机不通，WebView 自己打开只会白屏/无反应 → 换成 jsDelivr 直链下载。
                    String direct = autoNav ? null
                            : com.freereader.android.core.finder.CandidateLinks.rawDownloadUrl(u);
                    if (direct != null && !direct.isEmpty() && dl != null && !autoNav) {
                        String cookie = CookieManager.getInstance().getCookie(u);
                        String rawName = android.webkit.URLUtil.guessFileName(direct, null, null);
                        String name = com.freereader.android.core.finder.DownloadNames.cleanName(rawName, direct);
                        Log.line("finder", "WebView 拦截代码托管文件链接 host=" + hostOf(u) + " → " + hostOf(direct)
                                + " name=" + name);
                        dl.onDownload(direct, cookie, name);
                        return true;
                    }
                    return false;
                }
                Log.line("finder", "拦截非 http 跳转 scheme=" + schemeOf(u));
                return true; // 不交给外部 App（baiduyun:// 之类）
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                synchronized (lock) {
                    loaded = false;
                }
                if (!autoNav) Log.line("finder", "页面开始 host=" + hostOf(url) + " path=" + shortenLog(pathOf(url)));
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                // 单页应用的 pushState 导航不会触发 onPageFinished：这里也补一次钩子注入（幂等，靠 __frDlHook 防重复）
                installGithubDownloadHook(view, url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                synchronized (lock) {
                    loaded = true;
                    lock.notifyAll();
                }
                installGithubDownloadHook(view, url);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    loadError = error == null ? "load error" : String.valueOf(error.getDescription());
                }
            }
        });
        // 兜底：有些识图页用 input[type=file] 的真实选择器触发上传；若页面自己调 click() 就注入我们的图片
        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage msg) {
                if (msg != null && msg.message() != null && msg.message().startsWith("fr-")) {
                    Log.line("finder", "页面脚本 " + msg.message());
                }
                return false;
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                Uri u = pendingSearchFileUri;
                if (u == null) return false;
                pendingSearchFileUri = null;
                cb.onReceiveValue(new Uri[]{u});
                Log.line("finder", "识图：向页面文件选择器注入图片");
                return true;
            }
        });
        wv.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimetype, long contentLength) {
                String cookie = url == null ? null : CookieManager.getInstance().getCookie(url);
                String rawName = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimetype);
                // 百度网盘等会给 `%E4%B8%89...txt;filename*=UTF-8''%E4%B8%89...txt` 这样的脏名 → 解出真正的文件名
                String name = com.freereader.android.core.finder.DownloadNames.cleanName(rawName, url);
                if (!name.equals(rawName)) {
                    Log.line("finder", "捕获文件名清洗 raw=" + rawName + " → " + name);
                }
                Log.line("finder", "WebView 捕获下载 host=" + hostOf(url) + " name=" + name + " mime=" + mimetype);
                // GitHub 的 raw 链接（github.com/.../raw/... 或 raw.githubusercontent.com）本机不通 → 换成 jsDelivr 直链
                String direct = com.freereader.android.core.finder.CandidateLinks.directDownloadUrl(url);
                if (direct != null && !direct.isEmpty() && !direct.equals(url)) {
                    Log.line("finder", "下载链接换 jsDelivr 直链 host=" + hostOf(url) + " → " + hostOf(direct));
                    url = direct;
                }
                if (dl != null) dl.onDownload(url, cookie, name);
            }
        });
    }

    // ---------- AgentSession.Browser ----------

    @Override
    public String open(String url) throws Exception {
        loadAndWait(url);
        if (loadError != null && !loadError.isEmpty()) {
            String err = loadError;
            loadError = "";
            return "{\"error\":" + JsonOut.quote("页面加载失败：" + err) + ",\"url\":" + JsonOut.quote(url) + "}";
        }
        return snapshotNow();
    }

    @Override
    public String click(int index) throws Exception {
        String url = null;
        int count;
        synchronized (links) {
            count = links.size();
            for (Link l : links) {
                if (l.i == index) {
                    url = l.u;
                    break;
                }
            }
        }
        if (url == null) {
            return "{\"error\":" + JsonOut.quote("没有编号为 " + index + " 的链接（当前页面共 " + count
                    + " 个链接；可先 snapshot 再看 links）") + "}";
        }
        return open(url);
    }

    @Override
    public String clickText(String text) throws Exception {
        String js = "(function(){try{var want=" + JsonOut.quote(text == null ? "" : text) + ";"
                + "var els=document.querySelectorAll('a,button,input[type=button],input[type=submit],[role=button]');"
                + "for(var i=0;i<els.length;i++){var e=els[i];"
                + "var t=(e.innerText||e.textContent||e.value||e.getAttribute('aria-label')||'').replace(/\\s+/g,' ').trim();"
                + "if(t&&t.indexOf(want)>=0){e.click();return JSON.stringify({ok:true,text:t});}}"
                + "return JSON.stringify({ok:false,error:'没有文字包含该字符串的链接/按钮'});}catch(e){return JSON.stringify({ok:false,error:String(e)});}})()";
        autoNav = true;
        try {
            evalJs("window.__frAuto=1");
        } catch (Throwable ignored) {
        }
        String r = evalJs(js);
        if (r == null) return errJson("点击脚本没有返回");
        // 等待可能的跳转
        try {
            Thread.sleep(1500);
            waitLoaded(8000);
        } finally {
            autoNav = false;
            try {
                evalJs("window.__frAuto=0");
            } catch (Throwable ignored) {
            }
        }
        return snapshotNow();
    }

    @Override
    public String back() throws Exception {
        final boolean can = wv.canGoBack();
        if (!can) return errJson("当前页面没有上一页");
        synchronized (lock) {
            loaded = false;
        }
        autoNav = true;
        post(new Runnable() {
            @Override
            public void run() {
                wv.goBack();
            }
        });
        try {
            waitLoaded(12000);
            Thread.sleep(600);
        } finally {
            autoNav = false;
        }
        return snapshotNow();
    }

    @Override
    public String snapshot() throws Exception {
        return snapshotNow();
    }

    @Override
    public void waitLogin() throws Exception {
        final CountDownLatch latch = new CountDownLatch(1);
        loginLatch = latch;
        post(new Runnable() {
            @Override
            public void run() {
                if (onLoginPrompt != null) onLoginPrompt.run();
            }
        });
        boolean ok = latch.await(15, TimeUnit.MINUTES);
        loginLatch = null;
        post(new Runnable() {
            @Override
            public void run() {
                if (onLoginDone != null) onLoginDone.run();
            }
        });
        if (!ok) throw new IOException("等待用户操作超时");
        Thread.sleep(700);
    }

    /** UI：用户点了“继续”。 */
    public void userContinue() {
        CountDownLatch l = loginLatch;
        if (l != null) l.countDown();
    }

    public boolean waitingForUser() {
        return loginLatch != null;
    }

    // ---------- 以图搜图 ----------

    /** 识图引擎页（按可用性排序）：百度识图 PC 页、搜狗图片、Yandex 图片。 */
    static final String[] IMAGE_SEARCH_ENGINES = {
            "https://graph.baidu.com/pcpage/index?tpl_from=pc",
            "https://pic.sogou.com/",
            "https://yandex.com/images/"
    };

    /**
     * 把用户发来的图片本体交给识图页上传：不弹文件选择器，直接用 JS 把图片构造成 File
     * 塞进页面上的 input[type=file]（DataTransfer）并派发 input/change/drop 事件，让页面自己的上传逻辑跑起来；
     * 等结果页变化后返回快照（与 open 同样格式）。
     */
    @Override
    public String imageSearch(int imageIndex) throws Exception {
        List<String> imgs = conversationImages;
        if (imgs == null || imgs.isEmpty()) {
            Log.line("finder", "以图搜图 无可搜图片（对话里没保存图片，可能是旧版本发的）");
            return softErr("对话里还没有保存下来的图片可搜（可能是旧版本发的或历史未保存）。请直接用 answer 告诉用户这个情况并请其重新发一张图片，本轮结束；不要改用 open 搜索别的内容");
        }
        int pick = imageIndex <= 0 ? imgs.size() - 1 : imageIndex - 1;
        if (pick < 0 || pick >= imgs.size()) {
            return softErr("对话里只有 " + imgs.size() + " 张图片可搜（index 从 1 开始按出现顺序，不填搜最新一张）；请用已有序号再试，或直接用 answer 告诉用户没有更多图片并请其重新发一张");
        }
        String dataUrl = imgs.get(pick);
        if (dataUrl == null || dataUrl.isEmpty()) return errJson("第 " + (pick + 1) + " 张图片不可用");
        Log.line("finder", "以图搜图 选图 index=" + (pick + 1) + "/" + imgs.size());
        String b64 = dataUrl;
        int comma = b64.indexOf(',');
        if (comma >= 0) b64 = b64.substring(comma + 1);
        b64 = b64.replaceAll("\\s+", "");
        byte[] bytes;
        try {
            bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
        } catch (Throwable t) {
            return errJson("图片数据无效");
        }
        if (bytes == null || bytes.length == 0) return errJson("图片数据为空");
        File dir = new File(new File(act.getFilesDir(), "finder"), "img");
        if (!dir.isDirectory()) dir.mkdirs();
        // 清理上次识图留下的临时文件
        File[] old = dir.listFiles();
        if (old != null) for (File o : old) o.delete();
        File imgFile = new File(dir, "search.jpg");
        FileOutputStream out = new FileOutputStream(imgFile);
        try {
            out.write(bytes);
        } finally {
            try {
                out.close();
            } catch (IOException ignored) {
            }
        }
        String lastErr = "";
        try {
            for (String engine : IMAGE_SEARCH_ENGINES) {
                loadAndWait(engine);
                // 等 SPA 渲染出文件输入框（最多 8 秒）；没有就试着点一下页面上的「上传/选择图片」按钮让输入框出现
                boolean hasInput = false;
                for (int i = 0; i < 16 && !hasInput; i++) {
                    String cnt = evalJs("(function(){return document.querySelectorAll('input[type=file]').length+'|'+document.querySelectorAll('*').length;})()");
                    if (cnt != null && !cnt.startsWith("0|")) {
                        hasInput = true;
                        break;
                    }
                    if (i == 2 || i == 5 || i == 9) evalJs(CLICK_UPLOAD_JS);
                    Thread.sleep(500);
                }
                if (!hasInput) {
                    lastErr = hostOf(engine) + " 页面上没有上传图片入口";
                    Log.line("finder", "以图搜图 无上传入口 host=" + hostOf(engine));
                    continue;
                }
                String before = snapshotNow();
                Object bo = Json.parse(before);
                String startUrl = Json.firstString(bo, "url");
                String startText = Json.firstString(bo, "text");
                pendingSearchFileUri = Uri.fromFile(imgFile);
                String injected = evalJs(buildInjectJs(b64));
                Log.line("finder", "以图搜图 注入 host=" + hostOf(engine) + " result=" + shortenLog(injected));
                if (injected == null || !injected.startsWith("set")) {
                    lastErr = hostOf(engine) + " 注入图片失败：" + injected;
                    continue;
                }
                // 等页面识别：URL 变化或正文变化（最多 20 秒）
                boolean changed = false;
                long end = System.currentTimeMillis() + 20000;
                while (System.currentTimeMillis() < end) {
                    Thread.sleep(1500);
                    String s = snapshotNow();
                    Object o = Json.parse(s);
                    String u = Json.firstString(o, "url");
                    String t = Json.firstString(o, "text");
                    if (!u.equals(startUrl) || !t.equals(startText)) {
                        changed = true;
                        break;
                    }
                }
                if (!changed) {
                    lastErr = hostOf(engine) + " 以图搜图没有返回结果";
                    Log.line("finder", "以图搜图 无结果 host=" + hostOf(engine));
                    continue;
                }
                Thread.sleep(1800); // 等结果渲染
                String snap = snapshotNow();
                Log.line("finder", "以图搜图 成功 host=" + hostOf(engine)
                        + " resultHost=" + hostOf(Json.firstString(Json.parse(snap), "url")));
                return snap;
            }
        } finally {
            pendingSearchFileUri = null;
            //noinspection ResultOfMethodCallIgnored
            imgFile.delete();
        }
        return errJson("以图搜图失败：" + lastErr + "。可以改用从图片里读到的文字做 open 搜索，或用 answer 问用户");
    }

    /** 点页面上「上传图片 / 选择图片 / 上传 / 拖拽」这类按钮，让隐藏的文件输入框渲染/激活。 */
    static final String CLICK_UPLOAD_JS = "(function(){try{var els=document.querySelectorAll('button,a,div,span,label,input[type=button]');"
            + "var n=0;for(var i=0;i<els.length&&n<3;i++){var e=els[i];"
            + "var t=(e.innerText||e.textContent||e.value||'').replace(/\\s+/g,'').trim();"
            + "if(t.length>0&&t.length<=8&&(t.indexOf('上传图片')>=0||t.indexOf('选择图片')>=0||t.indexOf('上传')>=0||t.indexOf('拖拽')>=0)){"
            + "try{e.click();n++;}catch(x){}}}return n;}catch(e){return -1;}})()";

    /** 把 base64 图片构造成 File 塞进页面 input[type=file] 并触发页面自己的上传逻辑。 */
    static String buildInjectJs(String base64) {
        return "(function(){try{"
                + "var b64=" + JsonOut.quote(base64) + ";"
                + "var bin=atob(b64),n=bin.length,arr=new Uint8Array(n);"
                + "for(var i=0;i<n;i++)arr[i]=bin.charCodeAt(i);"
                + "var file=new File([arr],'photo.jpg',{type:'image/jpeg'});"
                + "var dt=new DataTransfer();dt.items.add(file);"
                + "var ins=document.querySelectorAll('input[type=file]');"
                + "if(!ins.length)return 'nofile';"
                + "var el=null;"
                + "for(var j=0;j<ins.length;j++){var a=ins[j].getAttribute('accept')||'';if(!el&&a.indexOf('image')>=0)el=ins[j];}"
                + "if(!el)el=ins[0];"
                + "try{el.files=dt.files;}catch(e){}"
                + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                + "try{var dz=document.querySelector('[class*=upload],[class*=drop],[id*=upload],[id*=drop]')||document.body;"
                + "dz.dispatchEvent(new DragEvent('drop',{bubbles:true,cancelable:true,dataTransfer:dt}));}catch(e){}"
                + "return 'set:'+(el.id||el.name||el.className||'file');"
                + "}catch(e){return 'error:'+String(e);}})()";
    }

    private static String shortenLog(String s) {
        if (s == null) return "null";
        return s.length() <= 120 ? s : s.substring(0, 120) + "…";
    }

    // ---------- 快照 ----------

    public String snapshotNow() throws Exception {
        String json = evalJs(EXTRACT_JS);
        if (json == null || json.trim().isEmpty() || "null".equals(json.trim())) {
            lastFullText = "";
            return errJson("读取页面失败（evaluateJavascript 无返回）");
        }
        String cleaned = json;
        String full = "";
        try {
            Object o = Json.parse(json);
            if (o instanceof java.util.Map) {
                java.util.Map<?, ?> mo = (java.util.Map<?, ?>) o;
                full = Json.firstString(o, "full");
                mo.remove("full");
                // 去掉 full：模型只看到 text 摘要（≤3500 字），整页正文留在本地给 excerpt_page 抄（省上下文）
                cleaned = JsonOut.write(o);
                List<Object> ls = Json.select(o, "links[]");
                List<Link> parsed = new ArrayList<>();
                for (Object lo : ls) {
                    if (!(lo instanceof java.util.Map)) continue;
                    Link l = new Link();
                    String i = Json.firstString(lo, "i");
                    String u = Json.firstString(lo, "u");
                    l.i = parseInt(i);
                    l.t = Json.firstString(lo, "t");
                    l.u = u;
                    if (l.i > 0 && !l.u.isEmpty()) parsed.add(l);
                }
                synchronized (links) {
                    links.clear();
                    links.addAll(parsed);
                }
            }
        } catch (RuntimeException ignored) {
        }
        lastFullText = full == null ? "" : full;
        lastSnapshot = cleaned;
        return cleaned;
    }

    static final String EXTRACT_JS = "(function(){try{"
            + "var maxText=3500,maxLinks=60;"
            + "var title=document.title||'';"
            + "var clone=document.body?document.body.cloneNode(true):document.createElement('div');"
            + "var junk=clone.querySelectorAll('script,style,noscript,svg,canvas,iframe,template');"
            + "for(var i=0;i<junk.length;i++)junk[i].parentNode.removeChild(junk[i]);"
            + "var full=(clone.textContent||'').replace(/\\u00a0/g,' ');"
            + "full=full.replace(/[ \\t]+/g,' ').replace(/\\n[ \\t]*/g,'\\n').replace(/\\n{2,}/g,'\\n').trim();"
            + "var text=full.length>maxText?full.substring(0,maxText)+'…':full;"
            + "var links=[],seen={};"
            + "var as=document.querySelectorAll('a[href]');"
            + "for(var j=0;j<as.length&&links.length<maxLinks;j++){"
            + "var a=as[j],href=a.href;if(!href||href.indexOf('javascript:')===0)continue;"
            + "if(seen[href])continue;seen[href]=1;"
            + "var t=(a.innerText||a.textContent||'').replace(/\\s+/g,' ').trim();"
            + "if(!t)t=a.getAttribute('title')||a.getAttribute('aria-label')||href;"
            + "if(t.length>60)t=t.substring(0,60);"
            + "links.push({i:links.length+1,t:t,u:href});}"
            + "return JSON.stringify({title:title,url:location.href,text:text,links:links,full:full});"
            + "}catch(e){return JSON.stringify({error:String(e)});}})()";

    // ---------- 内部工具 ----------

    private void installGithubDownloadHook(WebView view, String url) {
        if (url == null || !url.contains("github.com")) return;
        try {
            view.evaluateJavascript(com.freereader.android.core.finder.WebHooks.GITHUB_DL_HOOK_JS,
                    value -> {
                        if (value != null && value.contains("skip")) return; // 已装过，不重复刷日志
                        Log.line("finder", "GitHub 下载钩子注入 host=" + hostOf(url) + " result=" + value);
                    });
        } catch (Throwable t) {
            Log.line("finder", "GitHub 下载钩子注入失败 " + t);
        }
    }

    /** 页面脚本通过 __FR.download(url) 交来的代码托管直链（JS 桥，在 JavaBridge 线程上调用）。 */
    private final class DownloadBridge {
        @android.webkit.JavascriptInterface
        public void download(final String rawUrl) {
            final String converted = com.freereader.android.core.finder.CandidateLinks.rawDownloadUrl(rawUrl);
            Log.line("finder", "JS 桥下载请求 host=" + hostOf(rawUrl) + " → "
                    + (converted == null ? "(不识别)" : hostOf(converted)));
            if (converted == null || converted.isEmpty() || dl == null) return;
            main.post(new Runnable() {
                @Override
                public void run() {
                    String cookie = rawUrl == null ? null : CookieManager.getInstance().getCookie(rawUrl);
                    String rawName = android.webkit.URLUtil.guessFileName(converted, null, null);
                    String name = com.freereader.android.core.finder.DownloadNames.cleanName(rawName, converted);
                    dl.onDownload(converted, cookie, name);
                }
            });
        }
    }

    private static String pathOf(String url) {
        try {
            String p = new java.net.URI(url).getRawPath();
            return p == null ? "" : p;
        } catch (Throwable t) {
            return "";
        }
    }

    private void loadAndWait(String url) throws Exception {
        synchronized (lock) {
            loaded = false;
            loadError = "";
        }
        autoNav = true;
        final String u = url;
        post(new Runnable() {
            @Override
            public void run() {
                try {
                    wv.loadUrl(u);
                } catch (Throwable t) {
                    loadError = String.valueOf(t.getMessage());
                    synchronized (lock) {
                        loaded = true;
                        lock.notifyAll();
                    }
                }
            }
        });
        try {
            waitLoaded(LOAD_TIMEOUT_MS);
            Thread.sleep(1000); // 给 SPA 一点渲染时间
        } finally {
            autoNav = false;
        }
    }

    private void waitLoaded(long timeoutMs) throws Exception {
        long end = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (!loaded && System.currentTimeMillis() < end) lock.wait(200);
        }
        Thread.sleep(150);
    }

    /** 执行 JS 表达式，结果应为字符串（JS 里 JSON.stringify 过了）；返回该字符串内容。失败 null。 */
    private String evalJs(String js) throws Exception {
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] result = new String[1];
        post(new Runnable() {
            @Override
            public void run() {
                try {
                    wv.evaluateJavascript(js, value -> {
                        try {
                            if (value != null && !"null".equals(value)) {
                                // value 是 JS 字符串的 JSON 字面量
                                Object parsed = Json.parse(value);
                                if (parsed instanceof String) result[0] = (String) parsed;
                                else if (parsed instanceof java.util.Map) result[0] = JsonOut.write(parsed);
                                else result[0] = value;
                            }
                        } catch (Throwable t) {
                            result[0] = null;
                        } finally {
                            latch.countDown();
                        }
                    });
                } catch (Throwable t) {
                    latch.countDown();
                }
            }
        });
        boolean done = latch.await(12, TimeUnit.SECONDS);
        if (!done) return null;
        return result[0];
    }

    public String lastSnapshot() {
        return lastSnapshot;
    }

    private void post(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else main.post(r);
    }

    private static String errJson(String msg) {
        return "{\"error\":" + JsonOut.quote(msg) + "}";
    }

    /** 软错误：不是失败，只是做不了（如没有图片可搜），消息列表不标“失败”。 */
    private static String softErr(String msg) {
        return "{\"error\":" + JsonOut.quote(msg) + ",\"soft\":true}";
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    static String hostOf(String url) {
        try {
            String h = new java.net.URI(url).getHost();
            return h == null ? "(none)" : h;
        } catch (Throwable t) {
            return "(invalid)";
        }
    }

    static String schemeOf(String url) {
        int i = url == null ? -1 : url.indexOf(':');
        return i <= 0 ? "(none)" : url.substring(0, i);
    }
}
