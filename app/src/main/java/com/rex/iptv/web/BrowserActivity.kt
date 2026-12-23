/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import com.rex.iptv.R
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import android.graphics.Color
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import coil.load
import com.rex.iptv.AdFilter
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.rex.iptv.web.core.Probe
import com.rex.iptv.web.core.Scraper
import com.rex.iptv.web.core.Stream
import com.rex.iptv.web.core.StreamFinder
import com.rex.iptv.Downloads
import com.rex.iptv.PlayerActivity
import java.util.concurrent.Executors

/**
 * The site itself, for pages that need you: a browser check, a cookie banner, or picking a
 * category. "Videos here" shows the current page's videos in the grid.
 * A round play button above the gold download pill. The pill slides up
 * a sheet with the video's picture, a card per quality with its size, and Play / Download / Share.
 * The shield turns ad blocking (AdGuard, EasyList…) on or off and picks the lists.
 */
class BrowserActivity : AppCompatActivity() {
    /** Called by the page's script (on a background thread). */
    inner class Bridge {
        @android.webkit.JavascriptInterface
        fun media(u: String?, playing: Boolean) {
            val url = u?.takeIf { it.startsWith("http") } ?: return
            runOnUiThread {
                if (!isMedia(url)) return@runOnUiThread
                catchUrl(url, web.url, playing)
                if (playing && !StreamFinder.isAd(url)) { playingUrl = url.substringBefore('#'); seenOn[playingUrl] = pageSeq; updateBtn() }
            }
        }
    }

    companion object {
        private var lastGone = -60_000L
        /**
         * Watches the page: every <video>/<source> added or changed (infinite scroll, players that
         * swap their link), the one that plays (its currentSrc), and media the page fetches.
         */
        private const val WATCH_JS = """(function(){if(window.__rexW)return;window.__rexW=1;
            var M=/\.(m3u8|mpd|mp4|webm|m4v|mov)(\?|$)|mime=video|format=m3u8|type=hls/i;
            function rep(u,p){try{if(u&&u.indexOf('http')===0)RexCatch.media(u,!!p);}catch(e){}}
            function hook(v){if(v.__rex)return;v.__rex=1;['play','playing','loadedmetadata'].forEach(function(e){v.addEventListener(e,function(){rep(v.currentSrc||v.src,!v.paused);});});}
            function scan(r){try{(r.querySelectorAll?r.querySelectorAll('video,source'):[]).forEach(function(v){if(v.tagName==='VIDEO'){hook(v);rep(v.currentSrc||v.src,!v.paused);}else rep(v.src,false);});}catch(e){}}
            scan(document);
            try{new MutationObserver(function(ms){ms.forEach(function(m){if(m.type==='attributes'){var t=m.target;if(t.tagName==='VIDEO'){hook(t);rep(t.currentSrc||t.src,!t.paused);}else if(t.tagName==='SOURCE')rep(t.src,false);}
              else m.addedNodes.forEach(function(n){if(n.nodeType===1){if(n.tagName==='VIDEO'||n.tagName==='SOURCE')scan(n.parentNode||document);else if(n.querySelector&&n.querySelector('video,source'))scan(n);}});});})
              .observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['src']});}catch(e){}
            try{new PerformanceObserver(function(l){l.getEntries().forEach(function(e){if(M.test(e.name))rep(e.name,false);});}).observe({type:'resource',buffered:true});}catch(e){}
            })()"""

        /** HLS/DASH pieces and init chunks: parts of a video, not videos. */
        private val SEGMENT = Regex("""(?i)(^|/)(seg|segment|frag|fragment|chunk|init)[-_]?\d*[-_a-z0-9]*\.(mp4|m4s|m4v)$|\.(ts|m4s|aac|vtt)$""")
    }

    private lateinit var web: WebView
    private var gone = false
    private lateinit var catchBtn: View
    private lateinit var catchCount: TextView
    private lateinit var catchInfo: TextView
    private lateinit var playFab: View
    private lateinit var shieldBtn: View
    private lateinit var shieldIcon: ImageView
    private lateinit var shieldText: TextView
    private lateinit var scrim: View
    private lateinit var sheet: LinearLayout
    private var pageThumb = ""
    /** The address the page's <video> is playing right now (its currentSrc), when it is a real link. */
    private var playingUrl = ""
    private var infoFor = ""
    private val caught = LinkedHashMap<String, Stream>()
    /** Which page each video was seen on: the buttons stay, and the newest page's videos come first. */
    private val seenOn = HashMap<String, Int>()
    private val caughtAt = HashMap<String, Long>()
    private var pageSeq = 0
    private val probes = Executors.newFixedThreadPool(3)
    private var pageNow = ""
    private val scanner = object : Runnable {
        override fun run() {
            scanPage()
            web.postDelayed(this, 2500)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.start(this)
        setContentView(R.layout.activity_browser)
        Ui.setup(this, findViewById(R.id.root))
        val start = intent.getStringExtra("url").orEmpty()
        val watch = intent.getBooleanExtra("watch", false)
        web = findViewById(R.id.web)
        val urlView = findViewById<TextView>(R.id.url)
        val bar = findViewById<ProgressBar>(R.id.bar)
        val grid = findViewById<TextView>(R.id.grid)
        if (watch) grid.visibility = View.GONE
        // pull down from the very top of the page to reload it
        val swipe = findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.swipe)
        swipe.setColorSchemeColors(getColor(R.color.web_gold))
        swipe.setProgressBackgroundColorSchemeColor(getColor(R.color.web_card2))
        swipe.setOnChildScrollUpCallback { _, _ -> web.scrollY > 0 || scrim.visibility == View.VISIBLE }
        swipe.setOnRefreshListener { web.reload(); web.postDelayed({ swipe.isRefreshing = false }, 1500) }
        catchBtn = findViewById(R.id.catchBtn)
        catchCount = findViewById(R.id.catchCount)
        catchInfo = findViewById(R.id.catchInfo)
        playFab = findViewById(R.id.playFab)
        shieldBtn = findViewById(R.id.shieldBtn)
        shieldIcon = findViewById(R.id.shieldIcon)
        shieldText = findViewById(R.id.shieldText)
        scrim = findViewById(R.id.sheetScrim)
        sheet = findViewById(R.id.sheet)
        catchBtn.setOnClickListener { showSheet() }
        playFab.setOnClickListener { current().firstOrNull()?.let { playIt(it) } ?: scanning() }
        AdFilter.readSwitch(this)
        styleShield()
        shieldBtn.setOnClickListener { AdFilter.showSettings(this) { styleShield(); web.reload() } }
        scrim.setOnClickListener { closeSheet() }
        web.settings.javaScriptEnabled = true
        // the page tells us about videos the moment they appear or start (MutationObserver + events)
        web.addJavascriptInterface(Bridge(), "RexCatch")
        Web.hook(web) { u -> runOnUiThread { if (!isFinishing) catchUrl(u, web.url) } }
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.settings.userAgentString = App.net(this).userAgent
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, p: Int) {
                bar.progress = p
                bar.visibility = if (p >= 100) View.INVISIBLE else View.VISIBLE
            }
            override fun onReceivedIcon(view: WebView, icon: Bitmap?) { SiteIcon.keep(this@BrowserActivity, view.url, icon) }
        }
        web.webViewClient = object : WebViewClient() {
            // the page's process was stopped (little memory): open the page again instead of closing the app
            override fun onRenderProcessGone(view: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean {
                gone = true
                try { (view.parent as? android.view.ViewGroup)?.removeView(view); view.destroy() } catch (_: Throwable) { }
                val again = android.os.SystemClock.elapsedRealtime() - lastGone > 20_000
                lastGone = android.os.SystemClock.elapsedRealtime()
                if (again) { intent.putExtra("url", pageNow.ifEmpty { start }); recreate() }
                else { Toast.makeText(this@BrowserActivity, "This page needs more memory than the phone has free", Toast.LENGTH_LONG).show(); finish() }
                return true
            }
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                val u = req.url.toString()
                if (AdFilter.enabled && StreamFinder.isAd(u)) return Web.blank()
                if (isMedia(u)) runOnUiThread { catchUrl(u, req.requestHeaders["Referer"]) }
                return null
            }
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url.toString()
                // Stay on the site: pop-ups and redirects to other sites (usually ads) are not opened.
                return !u.startsWith("http") || (!req.hasGesture() && !Scraper.sameSite(u, start))
            }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                urlView.text = url
                // a new page starts a new list
                if (url.substringBefore('#') != pageNow) newPage(url)
            }
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                // pages that change their address without loading (one-page sites)
                if (!isReload && pageKey(url) != pageKey(pageNow)) { urlView.text = url; newPage(url) }
            }
            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript(WATCH_JS, null)
                // hide ad boxes with the filter lists' CSS
                val css = if (AdFilter.enabled) AdFilter.css(Scraper.host(url)) else ""
                if (css.isNotEmpty()) {
                    val js = "(function(){var s=document.getElementById('rexads')||document.createElement('style');s.id='rexads';s.textContent=" +
                        org.json.JSONObject.quote(css) + ";(document.head||document.documentElement).appendChild(s);})()"
                    view.evaluateJavascript(js, null)
                }
            }
        }
        grid.setOnClickListener {
            CookieManager.getInstance().flush()
            setResult(RESULT_OK, Intent().putExtra("url", web.url ?: start))
            finish()
        }
        findViewById<View>(R.id.back).setOnClickListener { CookieManager.getInstance().flush(); finish() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (scrim.visibility == View.VISIBLE) closeSheet()
                else if (web.canGoBack()) web.goBack() else { CookieManager.getInstance().flush(); finish() }
            }
        })
        web.loadUrl(start)
        updateBtn()
    }

    override fun onResume() {
        super.onResume()
        if (gone) return
        web.onResume()
        web.removeCallbacks(scanner); web.postDelayed(scanner, 2500)
    }

    override fun onPause() {
        if (gone) { super.onPause(); return }
        web.removeCallbacks(scanner)
        web.onPause()
        super.onPause()
    }

    // ---- the video catcher ----

    private fun isMedia(u: String): Boolean {
        if (!u.startsWith("http")) return false
        if (u.endsWith("#m3u8")) return true
        val l = u.lowercase().substringBefore('#')
        val path = l.substringBefore('?')
        if (SEGMENT.containsMatchIn(path)) return false
        return path.endsWith(".m3u8") || path.endsWith(".mpd") || path.endsWith(".mp4") || path.endsWith(".webm") ||
            path.endsWith(".m4v") || path.endsWith(".mov") || l.contains(".m3u8?") || l.contains("/manifest.m3u8") ||
            l.contains("mime=video") || l.contains("type=m3u8")
    }

    /** The page without its ?query and #part: players often add a time or id there while the video loads. */
    private fun pathOf(u: String) = u.substringBefore('#').substringBefore('?').trimEnd('/').lowercase()
    /** SPA video change can be only ?id= or #/video/123: that is a new page, an anchor jump is not. */
    private fun pageKey(u: String): String {
        val base = u.substringBefore('#').trimEnd('/').lowercase()
        val hash = u.substringAfter('#', "")
        return if (hash.any { it.isDigit() } || hash.contains('/')) base + "#" + hash.lowercase() else base
    }

    /** A new page: the old page's videos stay in the list (behind the new ones), so the buttons never vanish. */
    private fun newPage(url: String) {
        pageNow = url.substringBefore('#'); pageSeq++; pageThumb = ""; infoFor = ""; playingUrl = ""
        updateBtn()
    }

    private fun catchUrl(raw: String, referer: String?, playing: Boolean = false) {
        val bare = raw.substringBefore('#')
        // a list the page's player read, whose address doesn't say so, keeps the mark that makes it one
        val u = if (raw.endsWith("#m3u8") && !bare.lowercase().contains("m3u8") && !caught.containsKey(bare)) raw else bare
        if (caught.containsKey(u)) { if (playing && seenOn[u] != pageSeq) { seenOn[u] = pageSeq; updateBtn() }; return }
        if (StreamFinder.isAd(u)) return
        if (caught.size >= 80) caught.keys.minByOrNull { seenOn[it] ?: 0 }?.let { caught.remove(it); seenOn.remove(it) }
        seenOn[u] = pageSeq
        caughtAt[u] = System.currentTimeMillis()
        val s = Stream(u, referer?.takeIf { it.startsWith("http") } ?: (web.url ?: pageNow), "This page")
        caught[u] = s
        updateBtn()
        probes.execute {
            try { Probe.check(App.net(this), s) } catch (_: Throwable) {}
            runOnUiThread { updateBtn() }
        }
    }

    /** Asks the page for its video tags and the media it fetched (players that hide requests). */
    private fun scanPage() {
        if (isFinishing || gone) return
        try { web.evaluateJavascript(WATCH_JS, null) } catch (_: Throwable) { } // pages that replace their body keep being watched
        val js = "(function(){var o=[];try{document.querySelectorAll('video,video source,audio source').forEach(function(v){" +
            "var s=v.currentSrc||v.src;if(s)o.push(s);});performance.getEntriesByType('resource').forEach(function(e){o.push(e.name);});" +
            "}catch(e){}return JSON.stringify(o.slice(-400));})()"
        try {
            web.evaluateJavascript(js) { res ->
                try {
                    val arr = org.json.JSONArray(org.json.JSONArray("[$res]").getString(0))
                    for (i in 0 until arr.length()) { val u = arr.optString(i); if (isMedia(u)) catchUrl(u, null) }
                } catch (_: Exception) {}
            }
        } catch (_: Throwable) {}
    }

    private fun styleShield() {
        val c = if (AdFilter.enabled) getColor(R.color.web_gold) else getColor(R.color.web_dim)
        shieldIcon.setColorFilter(c); shieldText.setTextColor(c)
        shieldText.text = if (AdFilter.enabled) "AdBlock" else "AdBlock off"
    }

    private fun updateBtn() {
        val here = current()
        val n = here.size
        // always on screen: dimmed while it is still looking for the video
        catchBtn.visibility = View.VISIBLE; playFab.visibility = View.VISIBLE
        catchBtn.alpha = if (n > 0) 1f else 0.6f; playFab.alpha = catchBtn.alpha
        catchCount.text = if (n > 99) "99+" else n.toString()
        catchCount.visibility = if (n > 1) View.VISIBLE else View.GONE
        // "720P · 331.8 MB" for the best video, like the old browser's download pill
        val best = here.firstOrNull()
        if (best == null) { catchInfo.text = "Scanning"; catchInfo.visibility = View.VISIBLE; return }
        val h = if (best.height > 0) "${best.height}P" else ""
        catchInfo.text = h.ifEmpty { if (best.durationSec > 0) Stream.clock(best.durationSec) else "" }
        catchInfo.visibility = if (catchInfo.text.isEmpty()) View.GONE else View.VISIBLE
        if (infoFor != best.url) {
            infoFor = best.url
            Downloads.get(this).probeSize(best.url, App.net(this).userAgent) { bytes, est ->
                runOnUiThread {
                    if (infoFor != best.url || bytes <= 0) return@runOnUiThread
                    catchInfo.text = listOf(h, (if (est) "≈ " else "") + Downloads.formatSizeLabel(bytes, false).removePrefix("≈ ")).filter { it.isNotEmpty() }.joinToString(" · ")
                    catchInfo.visibility = View.VISIBLE
                }
            }
        }
    }

    /** The videos of the page on screen now, best first. */
    private fun current(): List<Stream> = sorted().filter { seenOn[it.url] == pageSeq }

    private fun scanning() = Toast.makeText(this, "Still looking for the video: let it play on the page for a moment", Toast.LENGTH_SHORT).show()

    /** Longest and sharpest first; master playlists before their parts; previews and ads last. */
    private fun sorted(): List<Stream> = caught.values.sortedWith(
        compareBy<Stream>({ StreamFinder.looksPreview(it.url) }, { it.durationSec in 1..59 }, { it.url != playingUrl })
            .thenByDescending { it.durationSec }.thenByDescending { it.height }
            .thenBy { if (it.kind == "hls" || it.kind == "dash") 0 else 1 })

    private fun titleNow(): String {
        val t = web.title?.takeIf { it.isNotBlank() && !it.startsWith("http") } ?: Scraper.host(pageNow)
        return t.replace(Regex("""(?i)\s*[-|–•]\s*(YouTube|Facebook|Instagram|Dailymotion|Vimeo|X|Twitter|TikTok|Reddit)\s*$"""), "")
            .replace(Regex("""[\\/:*?"<>|]"""), " ").replace(Regex("""\s{2,}"""), " ").trim().ifEmpty { "Video" }
    }

    // ---- the slide-up video sheet ----

    /** [url] is shown and measured, [play] opens in the player, [save] goes to the downloader. */
    private class Row(val s: Stream, val url: String, var h: Int, var label: String, val play: String = url, val save: String = url) {
        var size = -1L; var est = false
    }

    private fun closeSheet() {
        if (scrim.visibility != View.VISIBLE) return
        sheet.animate().translationY(sheet.height.toFloat()).setDuration(180).start()
        scrim.animate().alpha(0f).setDuration(180).withEndAction { scrim.visibility = View.GONE; sheet.removeAllViews() }.start()
    }

    private fun tv(t: String, sp: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
        text = t; textSize = sp; setTextColor(color)
        typeface = if (bold) Ui.boldFace(this@BrowserActivity) else Ui.regularFace(this@BrowserActivity)
    }

    private fun round(color: Int, r: Int, stroke: Int = 0, sw: Int = 0) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = Ui.dp(this@BrowserActivity, r).toFloat(); if (sw > 0) setStroke(Ui.dp(this@BrowserActivity, sw), stroke)
    }

    /** Like the old ReX browser: picture + length + title, a card per quality with its size, then Close / Rename / Play / Download. */
    private fun showSheet() {
        val list = current()
        if (list.isEmpty()) { scanning(); return }
        // the page's picture and the playing video's length
        val js = "(function(){var v=null,vs=document.querySelectorAll('video');for(var i=0;i<vs.length;i++){if(!v||(!vs[i].paused&&v.paused))v=vs[i];}" +
            "var m=function(p){var e=document.querySelector('meta[property=\"'+p+'\"],meta[name=\"'+p+'\"]');return e?e.content:'';};" +
            "var p=(v&&v.poster)||m('og:image')||m('twitter:image')||'';try{p=p?new URL(p,location.href).href:'';}catch(e){}" +
            "return JSON.stringify({t:m('og:title')||document.title||'',p:p,d:(v&&isFinite(v.duration))?v.duration:0});})()"
        var opened = false
        val open = { title: String, pic: String, dur: Int -> if (!opened) { opened = true; buildSheet(list, title, pic, dur) } }
        web.postDelayed({ open("", pageThumb, 0) }, 700)
        web.evaluateJavascript(js) { r ->
            try {
                val o = org.json.JSONObject(org.json.JSONTokener(r).nextValue().toString())
                val pic = o.optString("p"); if (pic.startsWith("http")) pageThumb = pic
                open(o.optString("t"), pageThumb, o.optDouble("d", 0.0).toInt())
            } catch (_: Exception) { open("", pageThumb, 0) }
        }
    }

    private fun buildSheet(list: List<Stream>, pageTitle: String, pic: String, dur0: Int) {
        sheet.removeAllViews()
        val txt = getColor(R.color.web_text); val dim = getColor(R.color.web_dim); val gold = getColor(R.color.web_gold)
        val name = arrayOf(pageTitle.ifBlank { titleNow() }.let { t ->
            t.replace(Regex("""(?i)\s*[-|–•]\s*(YouTube|Facebook|Instagram|Dailymotion|Vimeo|X|Twitter|TikTok|Reddit)\s*$"""), "").trim().ifEmpty { titleNow() } })
        val handle = View(this).apply { background = round(0xFF3A3D45.toInt(), 3) }
        sheet.addView(handle, LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = Ui.dp(this@BrowserActivity, 14) })
        // top: picture with length, title, site
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val th = FrameLayout(this).apply { background = round(getColor(R.color.web_card2), 10); clipToOutline = true }
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        th.addView(img, FrameLayout.LayoutParams(-1, -1))
        val dur = if (dur0 > 0) dur0 else list.first().durationSec
        if (dur > 0) th.addView(tv(Stream.clock(dur), 11f, Color.WHITE, true).apply {
            setPadding(Ui.dp(this@BrowserActivity, 5), Ui.dp(this@BrowserActivity, 1), Ui.dp(this@BrowserActivity, 5), Ui.dp(this@BrowserActivity, 1)); setBackgroundColor(0xAA000000.toInt())
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END))
        if (pic.startsWith("http")) img.load(pic) { addHeader("Referer", pageNow) } else img.setImageResource(R.drawable.ic_play)
        top.addView(th, LinearLayout.LayoutParams(Ui.dp(this, 120), Ui.dp(this, 68)))
        val tcol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(this@BrowserActivity, 14), 0, 0, 0) }
        val nt = tv(name[0], 16f, txt, true).apply { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END }
        tcol.addView(nt); tcol.addView(tv(Scraper.host(pageNow), 12f, dim, false).apply { setPadding(0, Ui.dp(this@BrowserActivity, 3), 0, 0) })
        top.addView(tcol, LinearLayout.LayoutParams(0, -2, 1f))
        sheet.addView(top)
        val info = tv("Reading the qualities…", 12f, dim, false).apply { setPadding(Ui.dp(this@BrowserActivity, 2), Ui.dp(this@BrowserActivity, 12), 0, Ui.dp(this@BrowserActivity, 4)) }
        sheet.addView(info)
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val cards = LinearLayout(this).apply { setPadding(0, Ui.dp(this@BrowserActivity, 8), 0, Ui.dp(this@BrowserActivity, 4)) }
        hs.addView(cards); sheet.addView(hs, LinearLayout.LayoutParams(-1, -2))
        val rows = java.util.Collections.synchronizedList(ArrayList<Row>())
        var chosen: Row? = null
        val redraw = object : Runnable {
            override fun run() {
                if (scrim.visibility != View.VISIBLE) return
                val rs = synchronized(rows) { ArrayList(rows) }
                rs.removeAll { it.size in 0..299_999 && !it.est }
                // one card per resolution: the biggest file of each
                rs.sortWith(compareBy<Row> { it.s.url != playingUrl }.thenByDescending { it.h }.thenByDescending { it.size })
                val by = LinkedHashMap<String, Row>()
                for (r in rs) by.putIfAbsent(r.s.url + "|" + if (r.h > 0) r.h.toString() else r.label + r.url, r)
                val show = by.values.toList()
                if (chosen == null || chosen !in show) chosen = show.firstOrNull()
                info.text = when { show.isEmpty() -> "Reading the qualities…"; show.size == 1 -> "The source has only this quality"; else -> "Choose a video / quality" }
                cards.removeAllViews()
                val cw = (resources.displayMetrics.widthPixels - Ui.dp(this@BrowserActivity, 44)) / 3
                for (r in show) {
                    val on = r === chosen
                    val cardF = FrameLayout(this@BrowserActivity)
                    val c = LinearLayout(this@BrowserActivity).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                        background = round(getColor(R.color.web_card), 12, if (on) gold else getColor(R.color.web_line), if (on) 2 else 1)
                        setPadding(Ui.dp(this@BrowserActivity, 6), Ui.dp(this@BrowserActivity, 14), Ui.dp(this@BrowserActivity, 6), Ui.dp(this@BrowserActivity, 14))
                    }
                    cardF.addView(c, FrameLayout.LayoutParams(-1, -2).apply { setMargins(0, Ui.dp(this@BrowserActivity, 9), Ui.dp(this@BrowserActivity, 9), 0) })
                    if (on) cardF.addView(ImageView(this@BrowserActivity).apply {
                        setImageResource(R.drawable.ic_check); setColorFilter(0xFF111111.toInt())
                        setPadding(Ui.dp(this@BrowserActivity, 4), Ui.dp(this@BrowserActivity, 4), Ui.dp(this@BrowserActivity, 4), Ui.dp(this@BrowserActivity, 4))
                        background = round(gold, 11)
                    }, FrameLayout.LayoutParams(Ui.dp(this@BrowserActivity, 22), Ui.dp(this@BrowserActivity, 22), Gravity.TOP or Gravity.END))
                    c.addView(tv(if (r.h > 0) qLabel(r.h) else r.label, 17f, txt, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2))
                    val sz0 = when { r.size > 0 -> (if (r.est) "≈ " else "") + Downloads.formatSizeLabel(r.size, false).removePrefix("≈ "); else -> "Size ?" }
                    val sz = if (r.s.durationSec > 0) Stream.clock(r.s.durationSec) + " · " + sz0 else sz0
                    c.addView(tv(sz, 12f, dim, false).apply { gravity = Gravity.CENTER; setPadding(0, Ui.dp(this@BrowserActivity, 4), 0, 0) }, LinearLayout.LayoutParams(-1, -2))
                    cardF.setOnClickListener { chosen = r; run() }
                    cards.addView(cardF, LinearLayout.LayoutParams(cw, -2).apply { rightMargin = Ui.dp(this@BrowserActivity, 4) })
                }
            }
        }
        // actions
        val acts = LinearLayout(this).apply { setPadding(0, Ui.dp(this@BrowserActivity, 14), 0, Ui.dp(this@BrowserActivity, 4)) }
        val actions = listOf(
            Triple(R.drawable.ic_close, "Close", "close"), Triple(R.drawable.ic_edit, "Rename", "rename"),
            Triple(if (Library.isFav(this, web.url ?: pageNow)) R.drawable.ic_heart else R.drawable.ic_heart_border, "Favorite", "fav"),
            Triple(R.drawable.ic_play, "Play", "play"), Triple(R.drawable.ic_download, "Download", "dl"))
        for ((icon, label, key) in actions) {
            val b = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, Ui.dp(this@BrowserActivity, 6), 0, Ui.dp(this@BrowserActivity, 6)) }
            b.setBackgroundResource(android.R.drawable.list_selector_background)
            val iv = ImageView(this).apply { setImageResource(icon); setColorFilter(if (key == "dl") gold else txt) }
            b.addView(iv, LinearLayout.LayoutParams(Ui.dp(this, 26), Ui.dp(this, 26)))
            b.addView(tv(label, 13f, txt, false).apply { gravity = Gravity.CENTER; setPadding(0, Ui.dp(this@BrowserActivity, 5), 0, 0) })
            b.setOnClickListener {
                val r = chosen
                when (key) {
                    "close" -> closeSheet()
                    "fav" -> {
                        val page = web.url ?: pageNow; val on = !Library.isFav(this, page)
                        Library.setFav(this, page, name[0], pic, on)
                        iv.setImageResource(if (on) R.drawable.ic_heart else R.drawable.ic_heart_border)
                        Toast.makeText(this, if (on) "Favorite added" else "Favorite removed", Toast.LENGTH_SHORT).show()
                    }
                    "rename" -> {
                        val e = android.widget.EditText(this).apply { setText(name[0]); setSingleLine(); setTextColor(txt) }
                        val box = FrameLayout(this).apply { setPadding(Ui.dp(this@BrowserActivity, 20), Ui.dp(this@BrowserActivity, 8), Ui.dp(this@BrowserActivity, 20), 0); addView(e) }
                        android.app.AlertDialog.Builder(this, R.style.Theme_ReX_Dialog).setTitle("Rename").setView(box)
                            .setPositiveButton("OK") { _, _ -> val n = e.text.toString().trim(); if (n.isNotEmpty()) { name[0] = n; nt.text = n } }
                            .setNegativeButton("Cancel", null).show()
                    }
                    else -> {
                        if (r == null) { Toast.makeText(this, "Wait a moment: reading the qualities", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                        closeSheet()
                        if (key == "play") playIt(r.s, r.play, name[0])
                        else downloadIt(r.s, r.url, r.save, name[0] + (if (r.h > 0) " ${r.h}p" else ""), pic, if (r.est) 0 else r.size.coerceAtLeast(0))
                    }
                }
            }
            acts.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        sheet.addView(acts)
        // slide up
        scrim.alpha = 0f; scrim.visibility = View.VISIBLE
        scrim.animate().alpha(1f).setDuration(150).start()
        sheet.translationY = Ui.dp(this, 500).toFloat()
        sheet.animate().translationY(0f).setDuration(240).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        redraw.run()
        // qualities and sizes, off the main thread
        val ua = App.net(this).userAgent
        val dl = Downloads.get(this)
        val shortOk = list.none { it.durationSec >= 60 }
        probes.execute {
            for (s in list) {
                if (!shortOk && s.durationSec in 1..59) continue
                if (s.kind == "hls") {
                    val vars = try { Downloads.hlsVariants(s.url, s.referer, ua) } catch (_: Throwable) { emptyList() }
                    if (vars.isEmpty()) rows.add(Row(s, s.url, s.height, "Original"))
                    else rows.add(Row(s, s.url, 0, "Auto").also { it.size = -2 })
                    for (v in vars) {
                        val h = Regex("""^(\d+)p""").find(v[1])?.groupValues?.get(1)?.toIntOrNull() ?: 0
                        // a quality whose sound is a list of its own plays from the main list, or it would be silent
                        rows.add(Row(s, v[0], h, if (h > 0) "" else "Stream", if (v[4] == "1") s.url else v[0], v[3]))
                    }
                } else rows.add(Row(s, s.url, s.height, s.kind.uppercase()))
                runOnUiThread(redraw)
            }
            val all = synchronized(rows) { ArrayList(rows) }
            for (r in all) if (r.label != "Auto") dl.probeSize(r.url, ua) { bytes, est -> r.size = if (bytes > 0) bytes else -2; r.est = est; runOnUiThread(redraw) }
            runOnUiThread { if (rows.isEmpty()) info.text = "No video found on this page yet: let it play for a moment" }
        }
    }

    private fun qLabel(h: Int) = when { h >= 2000 -> "4K"; h >= 1400 -> "2K"; else -> "${h}P" }

    /**
     * Links with a token expire: one caught a while ago is checked at tap time, and if the site no
     * longer serves it the page is reloaded so it hands out a fresh one.
     */
    private fun whenFresh(s: Stream, url: String, go: () -> Unit) {
        val age = System.currentTimeMillis() - (caughtAt[s.url] ?: 0L)
        if (age < 3 * 60_000L) { go(); return }
        probes.execute {
            val ok = try { App.net(this).head(url, s.referer, 2048).third != -2L } catch (_: Exception) { false }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (ok) go() else {
                    caught.remove(s.url); seenOn.remove(s.url); updateBtn()
                    Toast.makeText(this, "That link expired: getting a fresh one, tap again in a moment", Toast.LENGTH_LONG).show()
                    web.reload()
                }
            }
        }
    }

    private fun playIt(s: Stream, url: String = s.url, title: String = titleNow()) = whenFresh(s, url) { playNow(s, url, title) }

    private fun playNow(s: Stream, url: String, title: String) {
        val page = web.url ?: pageNow
        val cookie = try { CookieManager.getInstance().getCookie(url) } catch (_: Exception) { null }
        Library.addRecent(this, com.rex.iptv.web.core.Card(page, title, pageThumb, s.durationSec, url))
        Related.referer = page
        if (Related.siteCards.any { !Scraper.sameSite(it.page, page) }) Related.siteCards = emptyList()
        Related.cards = Related.build(page, title, null)
        startActivity(Intent(this, PlayerActivity::class.java)
            .putExtra("url", url)
            .putExtra("title", title)
            .putExtra("kind", "movie")
            .putExtra("key", "web:" + Integer.toHexString(page.hashCode()))
            .putExtra("streamId", "")
            .putExtra("logo", pageThumb)
            .putExtra("userAgent", App.net(this).userAgent)
            .putExtra("referer", s.referer)
            .putExtra("origin", Probe.origin(s.referer))
            .putExtra("cookie", cookie ?: "")
            .putExtra("mime", if (s.kind == "hls" || s.kind == "dash") s.kind else null)
            .putExtra("noMini", true)
            .putExtra("page", page))
    }

    private fun downloadIt(s: Stream, url: String, save: String, title: String, pic: String, size: Long) = whenFresh(s, url) { downloadNow(s, url, save, title, pic, size) }

    private fun downloadNow(s: Stream, url: String, save: String, title: String, pic: String, size: Long) {
        Saver.ask(this)
        Saver.start(this, s.kind, save, "web:dl:" + Integer.toHexString(url.substringBefore('?').hashCode()), title, pic, size, s.referer, web.url ?: pageNow,
            s.userAgent.ifEmpty { App.net(this).userAgent })
    }

    override fun onDestroy() {
        probes.shutdownNow()
        if (!gone) { web.removeCallbacks(scanner); web.destroy() }
        super.onDestroy()
    }
}
