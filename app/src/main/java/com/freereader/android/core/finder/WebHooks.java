package com.freereader.android.core.finder;

/**
 * 注入到网页里的脚本（纯 Java 字符串，JVM 可断言）。
 */
public final class WebHooks {

    private WebHooks() {
    }

    /**
     * GitHub 文件页的下载入口都是 JS 驱动的（不是普通 &lt;a href&gt; 链接）：
     *  - 文件页右上角的下载图标：&lt;button data-testid="download-raw-button" aria-label="Download raw file"&gt;
     *  - 文件页「…」菜单（more-file-actions-button）里的「Download」菜单项（文本形如 "Download control ⌃ shift"）
     * 点了会由页面自己 fetch raw.githubusercontent.com 再存 blob——本机连不通 raw.githubusercontent.com，
     * 所以点了毫无反应（shouldOverrideUrlLoading / DownloadListener 都不会触发）。
     * 这段脚本在页面里装一个捕获阶段的点击监听：命中下载控件就拦下来，优先通过 App 注入的 window.__FR.download()
     * 交给 App（换成 jsDelivr 直链下载），没有桥时兜底导航到 github.com/&lt;o&gt;/&lt;r&gt;/raw/&lt;ref&gt;/&lt;path&gt;
     * 由 shouldOverrideUrlLoading 接管。每次点击都用 console.log 留一行诊断（fr-click / fr-dl hit）。
     * Agent 自动操作（window.__frAuto=1）期间不拦截，避免打断自动浏览。
     */
    public static final String GITHUB_DL_HOOK_JS = "(function(){try{"
            + "if(window.__frDlHook)return 'skip';window.__frDlHook=1;"
            + "function norm(s){return String(s||'').split(/\\s+/).join(' ').trim();}"
            + "function describe(el){try{return (el.tagName||'')+' testid='+(el.getAttribute('data-testid')||'')"
            + "+' aria='+(el.getAttribute('aria-label')||'')+' text='+norm(el.innerText).slice(0,24);}"
            + "catch(x){return '';}}"
            + "function rawUrlFor(el){"
            + "var href=(el.getAttribute&&el.getAttribute('href'))||'';"
            + "if(href&&href.indexOf('/raw/')>=0)return new URL(href,location.href).href;"
            + "var m=location.pathname.match(/^\\/([^\\/]+)\\/([^\\/]+)\\/blob\\/(.+)$/);"
            + "if(m)return location.origin+'/'+m[1]+'/'+m[2]+'/raw/'+m[3];"
            + "return '';}"
            + "function isDownloadControl(el){"
            + "var tid=(el.getAttribute&&(el.getAttribute('data-testid')||''))||'';"
            + "var aria=(el.getAttribute&&(el.getAttribute('aria-label')||''))||'';"
            + "var txt=norm(el.innerText||el.textContent);"
            + "if(/download-raw/i.test(tid))return true;"
            + "if(/download raw file/i.test(aria))return true;"
            + "if(/^download\\b/i.test(txt)&&txt.length<=32)return true;"
            + "if(/^raw$/i.test(txt))return true;"
            + "if(el.hasAttribute&&el.hasAttribute('download')&&/raw|blob/i.test(location.pathname))return true;"
            + "return false;}"
            + "document.addEventListener('click',function(e){try{"
            + "if(window.__frAuto)return;"
            + "var t=e.target;"
            + "var el=(t&&t.closest)?t.closest('a,button,[role=\"button\"],[role=\"menuitem\"]'):null;"
            + "if(!el)return;"
            + "var d=describe(el);"
            + "try{console.log('fr-click '+d+' | '+location.pathname);}catch(y){}"
            + "if(!isDownloadControl(el))return;"
            + "var u=rawUrlFor(el);"
            + "try{console.log('fr-dl hit '+d+' -> '+u);}catch(y){}"
            + "if(!u)return;"
            + "e.preventDefault();e.stopPropagation();if(e.stopImmediatePropagation)e.stopImmediatePropagation();"
            + "if(window.__FR&&window.__FR.download){window.__FR.download(u);return;}"
            + "location.href=u;"
            + "}catch(x){try{console.log('fr-dl err '+x);}catch(y){}}},true);"
            + "return 'ok';}catch(e){return 'err:'+e;}})()";
}
