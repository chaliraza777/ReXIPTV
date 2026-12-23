/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.rex.iptv.web.core.Page
import com.rex.iptv.web.core.StreamFinder
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

/** Hidden WebViews: one renders pages that need JavaScript or a browser check, one catches the stream a player requests. */
object Web {
    private val main = Handler(Looper.getMainLooper())
    private val CHALLENGE = listOf("just a moment", "attention required", "checking your browser", "ddos-guard", "please wait", "verifying you are human", "one moment")

    @SuppressLint("SetJavaScriptEnabled")
    /** A hidden WebView. Only the stream sniffer lets videos start by themselves ([autoplay]); lists and scrolling keep previews still. */
    fun make(host: ViewGroup, autoplay: Boolean = false): WebView {
        val w = WebView(host.context)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = !autoplay
        w.settings.loadsImagesAutomatically = true
        w.settings.userAgentString = App.net(host.context).userAgent
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        w.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onReceivedIcon(v: WebView, icon: Bitmap?) { SiteIcon.keep(v.context, v.url, icon) }
        }
        // Sits under the app's own screen (covered, not hidden), so players run as if on screen.
        host.addView(w, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        return w
    }

    /** Gets the address of every ordinary HLS list a page's own player reads (called on a background thread). */
    class Hook(private val on: (String) -> Unit) {
        @android.webkit.JavascriptInterface fun list(u: String?) { if (u != null && u.startsWith("http")) on(u.substringBefore('#') + "#m3u8") }
    }

    /**
     * Many players read a list whose address says nothing (no .m3u8) or get it from an API answer. This looks
     * at the text the page itself receives, in all its frames, and reports the lists. Call before loading a page.
     */
    fun hook(w: WebView, on: (String) -> Unit) {
        w.addJavascriptInterface(Hook(on), "RexHook")
        try {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT))
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(w, HOOK_JS, setOf("*"))
        } catch (_: Throwable) { }
    }

    const val HOOK_JS = """(function(){if(window.__rexH)return;window.__rexH=1;
        var L=/^\s*#EXTM3U/,M=/https?:(?:\\?\/){2}[^"'\s<>]+?\.m3u8[^"'\s<>]*/g;
        function rep(u){try{u=new URL(u,location.href).href;if(u.indexOf('http')===0)RexHook.list(u);}catch(e){}}
        function look(t,u){try{if(!t)return;if(L.test(t)){rep(u);return;}if(t.length<2000000&&t.indexOf('.m3u8')>0){(t.match(M)||[]).slice(0,6).forEach(function(x){rep(x.replace(/\\\//g,'/').replace(/\\u0026/g,'&'));});}}catch(e){}}
        try{var f=window.fetch;if(f)window.fetch=function(){return f.apply(this,arguments).then(function(r){try{
          var c=(r.headers.get('content-type')||'').toLowerCase(),n=+(r.headers.get('content-length')||0);
          if(c.indexOf('mpegurl')>=0)rep(r.url);
          else if(/json|text\/plain|text\/html/.test(c)&&n<2000000||(/octet-stream/.test(c)||!c)&&n>0&&n<300000)r.clone().text().then(function(t){look(t,r.url);}).catch(function(){});
          }catch(e){}return r;});};}catch(e){}
        try{var P=XMLHttpRequest.prototype,s=P.send;P.send=function(){try{this.addEventListener('load',function(){try{
          var u=this.responseURL,t=this.responseType;
          if(t===''||t==='text')look(this.responseText,u);
          else if(t==='json')look(JSON.stringify(this.response),u);
          else if(t==='arraybuffer'&&this.response&&this.response.byteLength>7&&this.response.byteLength<300000){var h=String.fromCharCode.apply(null,new Uint8Array(this.response,0,8));if(L.test(h))rep(u);}
          }catch(e){}});}catch(e){}return s.apply(this,arguments);};}catch(e){}
        })()"""

    private val PIC = Regex("""(?i)\.(jpe?g|png|webp|avif|gif)(\?|$)""")
    private val DOT = android.util.Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", android.util.Base64.DEFAULT)
    /** Hidden list pages are only read: a dot stands in for their pictures (less memory and data, and the grid scrolls freely). */
    private fun noPicture(u: String): WebResourceResponse? =
        if (PIC.containsMatchIn(u) && !u.contains("icon", true) && !u.contains("captcha", true) && !u.contains("challenge", true)) WebResourceResponse("image/gif", null, ByteArrayInputStream(DOT)) else null

    fun blank(): WebResourceResponse = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    /** Loads [url] in a hidden WebView and returns the page as the browser built it (after scripts and lazy images). */
    suspend fun render(host: ViewGroup, url: String, timeoutMs: Long = 25_000): Page? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { cont ->
            main.post {
                val w = make(host)
                var done = false
                fun finish(p: Page?) {
                    if (done) return
                    done = true
                    try { host.removeView(w); w.stopLoading(); w.destroy() } catch (_: Throwable) { }
                    if (cont.isActive) cont.resume(p)
                }
                fun grab(tries: Int) {
                    if (done) return
                    val title = (w.title ?: "").lowercase()
                    if (tries < 16 && CHALLENGE.any { title.contains(it) }) { main.postDelayed({ grab(tries + 1) }, 1000); return }
                    w.evaluateJavascript("(function(){var y=0;var t=setInterval(function(){y+=900;window.scrollTo(0,y);},150);setTimeout(function(){clearInterval(t)},1200);})()", null)
                    main.postDelayed({
                        w.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                            val html = try { JSONTokener(raw).nextValue() as? String } catch (_: Throwable) { null }
                            CookieManager.getInstance().flush()
                            finish(if (html.isNullOrEmpty()) null else Page(w.url ?: url, 200, html, "text/html"))
                        }
                    }, 1600)
                }
                w.webViewClient = object : WebViewClient() {
                    var started = false
                    // the page's process was stopped (little memory): only this page is given up, the app goes on
                    override fun onRenderProcessGone(view: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean { finish(null); return true }
                    override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? =
                        if (StreamFinder.isAd(req.url.toString())) blank() else noPicture(req.url.toString())
                    override fun onPageFinished(view: WebView, u: String) {
                        if (started) return
                        started = true
                        main.postDelayed({ grab(0) }, 1800)
                    }
                }
                w.loadUrl(url)
                cont.invokeOnCancellation { main.post { finish(null) } }
            }
        }
    }

    /**
     * Opens a video page and reports every media request its player makes. Ads are blocked;
     * players are muted and started so they ask for their stream.
     */
    fun sniff(host: ViewGroup, url: String, referer: String?, onMedia: (String, String) -> Unit): () -> Unit {
        var w: WebView? = null
        var stopped = false
        val playJs = """(function(){try{document.querySelectorAll('video').forEach(function(v){v.muted=true;var p=v.play();if(p&&p.catch)p.catch(function(){});});
            var s=['.vjs-big-play-button','.jw-display-icon-container','.jw-icon-display','.plyr__control--overlaid','.fp-play','.play-button','.playbutton','.btn-play','.big-play','#play','[aria-label=Play]','.mejs-overlay-play','[class*=play-btn]','[class*=playBtn]'];
            for(var i=0;i<s.length;i++){var e=document.querySelector(s[i]);if(e){e.click();break;}}}catch(e){}})()"""
        fun tick() {
            val v = w ?: return
            if (stopped) return
            v.evaluateJavascript(playJs, null)
            // the link the <video> really plays (currentSrc), when it is a real address and not a blob
            v.evaluateJavascript("(function(){var o=[];document.querySelectorAll('video').forEach(function(x){var s=x.currentSrc||x.src;if(s&&s.indexOf('http')===0)o.push(s);});return o.join('\\n');})()") { r ->
                val t = try { JSONTokener(r).nextValue() as? String } catch (_: Throwable) { null }
                t?.split('\n')?.filter { it.startsWith("http") && !StreamFinder.isAd(it) }?.forEach { onMedia(it, v.url ?: url) }
            }
            main.postDelayed({ tick() }, 2500)
        }
        main.post {
            if (stopped) return@post
            val v = make(host, autoplay = true)
            w = v
            hook(v) { u -> if (!stopped && !StreamFinder.isAd(u)) main.post { onMedia(u, v.url ?: url) } }
            v.webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(view: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean { stopped = true; w = null; try { host.removeView(view); view.destroy() } catch (_: Throwable) { }; return true }
                override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                    val u = req.url.toString()
                    if (StreamFinder.isAd(u)) return blank()
                    val l = u.lowercase()
                    if (l.contains(".m3u8") || l.contains("mpegurl") || l.contains(".mpd") || Regex("""\.(mp4|webm|m4v|mov|mkv)(\?|$)""").containsMatchIn(l) || l.contains("videoplayback") ||
                        l.contains("/get_video") || l.contains("master.txt") || l.contains("mime=video") || l.contains("format=m3u8") || l.contains("/manifest/hls") ||
                        l.contains("/manifest/dash") || l.contains("type=hls") || (l.contains("/hls/") && l.contains("playlist"))) {
                        val ref = req.requestHeaders["Referer"] ?: view.url ?: url
                        onMedia(u, ref)
                    }
                    return null
                }
                override fun onPageStarted(view: WebView, u: String, favicon: Bitmap?) {}
                override fun onPageFinished(view: WebView, u: String) { main.postDelayed({ tick() }, 1500) }
            }
            if (referer != null) v.loadUrl(url, mapOf("Referer" to referer)) else v.loadUrl(url)
        }
        return {
            stopped = true
            main.post { w?.let { try { host.removeView(it); it.stopLoading(); it.destroy() } catch (_: Throwable) { } }; w = null }
        }
    }

    /** The same without a screen (a download that needs a fresh link while the app is in the background). Not on the main thread. */
    fun sniffQuiet(c: android.content.Context, url: String, maxMs: Long): com.rex.iptv.web.core.Stream? {
        val app = c.applicationContext; val net = App.net(app)
        val got = java.util.concurrent.LinkedBlockingQueue<Pair<String, String>>()
        var stop: (() -> Unit)? = null
        val ready = java.util.concurrent.CountDownLatch(1)
        main.post {
            try {
                val host = FrameLayout(app)
                stop = sniff(host, url, url) { u, ref -> got.offer(u to ref) }
                main.post { try {
                    host.measure(android.view.View.MeasureSpec.makeMeasureSpec(720, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(1280, android.view.View.MeasureSpec.EXACTLY))
                    host.layout(0, 0, 720, 1280) } catch (_: Throwable) { } }
            } catch (_: Throwable) { } finally { ready.countDown() }
        }
        val seen = HashSet<String>(); val end = System.currentTimeMillis() + maxMs
        val ok = ArrayList<com.rex.iptv.web.core.Stream>(); var first = 0L
        try {
            ready.await(5, java.util.concurrent.TimeUnit.SECONDS)
            while (System.currentTimeMillis() < end && !(first > 0 && System.currentTimeMillis() - first > 2500)) {
                val (u, ref) = got.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                if (StreamFinder.looksPreview(u) || StreamFinder.isAd(u) || !seen.add(u)) continue
                val s = com.rex.iptv.web.core.Probe.check(net, com.rex.iptv.web.core.Stream(u, ref, "Player"))
                if (s.checked && (s.durationSec >= 60 || s.live)) { ok.add(s); if (first == 0L) first = System.currentTimeMillis() }
            }
        } finally { stop?.invoke() }
        return com.rex.iptv.web.core.Resolver.pick(ok, 60).firstOrNull()
    }

    /**
     * Keeps a list page open in a hidden browser and scrolls it, pressing "load more" style buttons,
     * so pages that add videos with JavaScript give them all. Every round hands the page's HTML to
     * [onHtml]; it returns how many new videos it found, and three empty rounds in a row end it.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun scroller(host: ViewGroup, url: String, maxRounds: Int, onHtml: (String, String) -> Int, onEnd: () -> Unit,
                 onRequest: ((String) -> Unit)? = null): () -> Unit {
        var w: WebView? = null
        var stopped = false
        var empty = 0
        var rounds = 0
        var fresh = false
        val js = """(function(){try{var h=document.body?document.body.scrollHeight:0;window.scrollTo(0,h);
            try{window.dispatchEvent(new Event('scroll'))}catch(e){}
            var els=document.querySelectorAll('button,a,[role=button],div[class*=more],span[class*=more]');
            for(var i=0;i<els.length;i++){var t=(els[i].innerText||'').trim().toLowerCase();var c=(''+(els[i].className||'')).toLowerCase();
            if(t.length<30&&(t==='load more'||t==='show more'||t==='more videos'||t==='load more videos'||t==='show more videos'||t==='view more'||t==='more'||t==='see more'||t.indexOf('load more')>=0||t.indexOf('show more')>=0||c.indexOf('load-more')>=0||c.indexOf('loadmore')>=0||c.indexOf('show-more')>=0||c.indexOf('showmore')>=0)){
              var hr=els[i].getAttribute&&els[i].getAttribute('href');if(hr&&hr.length>1&&hr.charAt(0)!=='#'&&hr.indexOf('javascript')!==0)continue;els[i].click();break;}}}catch(e){}})()"""
        fun finish() {
            if (stopped) return
            stopped = true
            w?.let { try { host.removeView(it); it.stopLoading(); it.destroy() } catch (_: Throwable) { } }
            w = null
            onEnd()
        }
        fun round() {
            val v = w ?: return
            if (stopped) return
            fresh = false
            v.evaluateJavascript(OBSERVE_JS, null)
            v.evaluateJavascript(js, null)
            // grab as soon as the page added new links (MutationObserver), at the latest after 1.7 s
            var waited = 0
            lateinit var wait: Runnable
            wait = Runnable {
                if (stopped) return@Runnable
                waited += 300
                if (!(fresh && waited >= 600) && waited < 1700) { main.postDelayed(wait, 300); return@Runnable }
                val v2 = w ?: return@Runnable
                v2.evaluateJavascript(TAKE_JS) { raw ->
                    if (stopped) return@evaluateJavascript
                    val html = try { JSONTokener(raw).nextValue() as? String } catch (_: Throwable) { null }
                    Thread {
                        val n = if (html.isNullOrEmpty()) 0 else try { onHtml(html, v2.url ?: url) } catch (_: Throwable) { 0 }
                        main.post {
                            rounds++
                            empty = if (n > 0) 0 else empty + 1
                            if (empty >= 3 || rounds >= maxRounds) finish() else round()
                        }
                    }.start()
                }
            }
            main.postDelayed(wait, 300)
        }
        main.post {
            if (stopped) return@post
            val v = make(host)
            w = v
            v.addJavascriptInterface(object {
                @android.webkit.JavascriptInterface fun changed() { fresh = true }
            }, "RexScan")
            v.webViewClient = object : WebViewClient() {
                var started = false
                override fun onRenderProcessGone(view: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean { finish(); return true }
                override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                    val u = req.url.toString()
                    if (StreamFinder.isAd(u)) return blank()
                    // the page's own "load more" requests: the finder can then ask for the next pages itself
                    if (onRequest != null && !req.isForMainFrame && (com.rex.iptv.web.core.Deep.looksApi(u, url) || com.rex.iptv.web.core.Deep.looksOtherApi(u, url))) try { onRequest(u) } catch (_: Throwable) { }
                    return noPicture(u)
                }
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean =
                    !com.rex.iptv.web.core.Scraper.sameSite(req.url.toString(), url)
                override fun onPageFinished(view: WebView, u: String) {
                    if (started) return
                    started = true
                    main.postDelayed({ round() }, 1800)
                }
            }
            v.loadUrl(url)
        }
        return { main.post { if (!stopped) { stopped = true; w?.let { try { host.removeView(it); it.stopLoading(); it.destroy() } catch (_: Throwable) { } }; w = null } } }
    }

    /** Tells the hidden scroller the moment the page adds links (new video cards). */
    private const val OBSERVE_JS = """(function(){if(window.__rexO)return;window.__rexO=1;window.__rexN=[];try{new MutationObserver(function(ms){var n=0;
        ms.forEach(function(m){m.addedNodes.forEach(function(x){if(x.nodeType===1){if(x.tagName==='A')n++;else if(x.querySelectorAll)n+=x.querySelectorAll('a[href]').length;}});});
        ms.forEach(function(m){m.addedNodes.forEach(function(x){if(x.nodeType===1&&(x.tagName==='A'||(x.querySelector&&x.querySelector('a[href]')))&&window.__rexN.length<3000)window.__rexN.push(x);});});
        if(n>=3)try{RexScan.changed();}catch(e){}}).observe(document.documentElement,{childList:true,subtree:true});}catch(e){}})()"""

    /** The first time the whole page, then only what the page added since (a long page is not read again and again). */
    private const val TAKE_JS = """(function(){try{var a=window.__rexN;if(!window.__rexT||!a){window.__rexT=1;window.__rexN=[];var h=document.documentElement.outerHTML;return h.length>6000000?h.substring(0,6000000):h;}
        window.__rexN=[];var o='',s=new Set(a);for(var i=0;i<a.length&&o.length<3000000;i++){var x=a[i],p=x.parentNode,in_=false;while(p){if(s.has(p)){in_=true;break;}p=p.parentNode;}
        if(!in_&&x.isConnected)o+=x.outerHTML;}return '<html><body>'+o+'</body></html>';}catch(e){return document.documentElement.outerHTML;}})()"""

    fun isChallenge(p: Page): Boolean {
        if (p.code == 403 || p.code == 503 || p.code == 429) return true
        val head = p.body.take(4000).lowercase()
        return CHALLENGE.any { head.contains("<title>$it") } || head.contains("cf-browser-verification") || head.contains("challenge-platform")
    }
}
