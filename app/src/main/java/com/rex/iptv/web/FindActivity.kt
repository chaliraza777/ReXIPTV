/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import com.rex.iptv.R
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import com.rex.iptv.web.core.Page
import com.rex.iptv.web.core.Probe
import com.rex.iptv.web.core.Resolver
import com.rex.iptv.web.core.Stream
import com.rex.iptv.web.core.StreamFinder
import com.rex.iptv.PlayerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.Collections

/** Finds the full video on a video page, then opens it in the player. */
class FindActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var action: TextView
    private lateinit var webHost: FrameLayout
    private var pageUrl = ""
    private var referer = ""
    private var title = ""
    private var thumb = ""
    private var direct = ""
    /** Opened again because the old link expired: play the first fresh source at once. */
    private var fresh = false
    /** Opened from "Download": asks for the quality and saves it instead of playing. */
    private var save = false
    /** [direct] is a link the user pasted. */
    private var pasted = false
    private var stopSniff: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.start(this)
        setContentView(R.layout.activity_find)
        Ui.setup(this, findViewById(R.id.root))
        pageUrl = intent.getStringExtra("page").orEmpty()
        referer = intent.getStringExtra("referer").orEmpty()
        title = intent.getStringExtra("title").orEmpty()
        thumb = intent.getStringExtra("thumb").orEmpty()
        direct = intent.getStringExtra("stream").orEmpty()
        fresh = intent.getBooleanExtra("fresh", false)
        save = intent.getBooleanExtra("download", false)
        pasted = intent.getBooleanExtra("pasted", false)
        if (save) Saver.ask(this)
        status = findViewById(R.id.status)
        action = findViewById(R.id.action)
        webHost = findViewById(R.id.webHost)
        findViewById<TextView>(R.id.title).text = title
        if (thumb.isNotEmpty()) findViewById<ImageView>(R.id.poster).load(thumb) { addHeader("Referer", referer.ifEmpty { pageUrl }) }
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        action.setOnClickListener { startActivity(Intent(this, BrowserActivity::class.java).putExtra("url", pageUrl).putExtra("watch", true)) }
        find()
    }

    private fun say(t: String, busy: Boolean = true, showAction: Boolean = false) {
        status.text = t
        findViewById<View>(R.id.spin).visibility = if (busy) View.VISIBLE else View.GONE
        action.visibility = if (showAction) View.VISIBLE else View.GONE
    }

    private fun find() {
        val net = App.net(this)
        lifecycleScope.launch(App.safe) {
            say("Finding the full video…")
            val loader: (String, String?) -> Page? = { u, r ->
                val p = try { net.get(u, r) } catch (_: Throwable) { null }
                if (p == null || Web.isChallenge(p)) runBlocking(Dispatchers.Main) { Web.render(webHost, u) } ?: p else p
            }
            Related.referer = referer.ifEmpty { pageUrl }
            val card = com.rex.iptv.web.core.Card(pageUrl, title, thumb, 0, direct)
            // 1. the site's own API (Reddit, Dailymotion) gives the stream straight away
            val provider = com.rex.iptv.web.core.Provider.of(pageUrl) ?: com.rex.iptv.web.core.Provider.of(referer)
            if (provider != null) {
                // a link saved earlier (favourites, recent) may have expired: check it now, else find a fresh one
                val s = withContext(Dispatchers.IO) {
                    try { provider.stream(net, card)?.takeIf { direct.isEmpty() || net.head(it.url, it.referer, 2048).third != -2L } } catch (_: Throwable) { null }
                }
                if (s != null) { Related.cards = Related.build(pageUrl, title, null); done(listOf(s)); return@launch }
            }
            // a stream link you pasted: played when it still answers, else a fresh one from its page
            if (pasted && direct.isNotEmpty()) {
                val s = withContext(Dispatchers.IO) { Probe.check(net, Stream(direct, pageUrl, "Link")) }
                if (s.checked && (s.durationSec > 0 || s.live)) { Related.cards = Related.build(pageUrl, title, null); done(listOf(s)); return@launch }
            }
            // sites that give their link only to their own player: straight there
            var sniffedBefore = false
            if (SiteMemory.byPlayer(this@FindActivity, pageUrl)) {
                sniffedBefore = true
                val s = Resolver.pick(sniff(), 60)
                if (s.isNotEmpty() && (s[0].durationSec >= 60 || s[0].live)) { Related.cards = Related.build(pageUrl, title, null); done(s); return@launch }
                SiteMemory.setByPlayer(this@FindActivity, pageUrl, false)
            }
            // 2. sites yt-dlp knows best (VK and numbered ids, OK, social sites…)
            var deepTried = false
            if (YtDlp.first(pageUrl)) {
                say("Finding the full video (deep finder)…")
                deepTried = true
                val y = withContext(Dispatchers.IO) { try { YtDlp.streams(this@FindActivity, pageUrl, referer) } catch (_: Throwable) { emptyList() } }
                if (y.isNotEmpty()) { Related.cards = Related.build(pageUrl, title, null); done(y); return@launch }
                say("Finding the full video…")
            }
            // 3. our own finder: the page, its players, known player hosts, measured
            val resolver = Resolver(net, loader)
            val found = withContext(Dispatchers.IO) { try { resolver.resolve(pageUrl) } catch (_: Throwable) { emptyList() } }
            val html = resolver.mainPage?.body
            Related.cards = withContext(Dispatchers.Default) { Related.build(resolver.mainPage?.url ?: pageUrl, title, html) }
            if (found.isNotEmpty() && (found[0].durationSec >= 60 || found[0].live)) { done(found); return@launch }
            // 4. the site's own player in a hidden browser and yt-dlp, side by side: whichever has the full video first
            say("Opening the site's player…")
            val deep: kotlinx.coroutines.Deferred<List<Stream>>? = if (deepTried) null else async(Dispatchers.IO) { try { YtDlp.streams(this@FindActivity, pageUrl, referer) } catch (_: Throwable) { emptyList<Stream>() } }
            val watch: kotlinx.coroutines.Deferred<List<Stream>>? = if (sniffedBefore) null else async { sniff() }
            fun full(l: List<Stream>) = l.any { it.durationSec >= 60 || it.live }
            var sniffed: List<Stream> = emptyList()
            while (true) {
                if (watch != null && watch.isCompleted) {
                    sniffed = watch.await()
                    if (full(sniffed.filter { it.checked })) { SiteMemory.setByPlayer(this@FindActivity, pageUrl, true); YtDlp.stopReading(); break }
                }
                if (deep != null && deep.isCompleted) {
                    val y = deep.await().filter { it.durationSec >= 60 || it.live || it.durationSec == 0 }
                    if (y.isNotEmpty()) { stopSniff?.invoke(); stopSniff = null; done(y + found); return@launch }
                }
                if ((watch == null || watch.isCompleted) && (deep == null || deep.isCompleted)) break
                if (watch == null || watch.isCompleted) say("Finding the full video (deep finder)…")
                delay(250)
            }
            val merged = Resolver.pick((found + sniffed).distinctBy { it.url }, 60)
            if (merged.isEmpty()) say("No video found on this page.", busy = false, showAction = true) else done(merged)
        }
    }

    /** Lets the site's own player run in a hidden browser and measures every stream it asks for. */
    private suspend fun sniff(): List<Stream> {
        val net = App.net(this)
        val got = Collections.synchronizedMap(LinkedHashMap<String, Stream>())
        val probing = Collections.synchronizedSet(HashSet<String>())
        stopSniff = Web.sniff(webHost, pageUrl, referer) { u, ref ->
            if (StreamFinder.looksPreview(u) || StreamFinder.isAd(u) || !probing.add(u)) return@sniff
            lifecycleScope.launch(Dispatchers.IO + App.safe) { got[u] = Probe.check(net, Stream(u, ref, "Player")) }
        }
        var waited = 0
        while (waited < 22_000) {
            delay(500); waited += 500
            val long = synchronized(got) { got.values.any { it.checked && (it.durationSec >= 60 || it.live) } }
            if (long && waited >= 3000) break
        }
        stopSniff?.invoke(); stopSniff = null
        return synchronized(got) { got.values.toList() }
    }

    private fun done(list: List<Stream>) {
        // More than one real source: let the user pick, the best one first.
        val distinct = list.filter { it.durationSec >= 60 || it.live || !it.checked }.ifEmpty { list }
        if (save) { say("Reading the qualities…"); Saver.choose(this, distinct, pageUrl, title, thumb) { finish() }; return }
        if (!fresh && distinct.size > 1 && distinct[1].durationSec > 0 && Prefs.askSource(this)) {
            say("Choose a source", busy = false)
            val labels = distinct.mapIndexed { i, s -> (if (i == 0) "★ " else "") + s.label() }.toTypedArray()
            AlertDialog.Builder(this).setTitle("Sources").setItems(labels) { _, w -> play(distinct[w]) }
                .setOnCancelListener { play(distinct[0]) }.show()
        } else play(distinct[0])
    }

    private fun play(s: Stream) {
        Library.addRecent(this, com.rex.iptv.web.core.Card(pageUrl, title, thumb, s.durationSec, direct))
        val cookie = try { CookieManager.getInstance().getCookie(s.url) } catch (_: Throwable) { null }
        startActivity(Intent(this, PlayerActivity::class.java)
            .putExtra("url", s.url)
            .putExtra("title", title)
            .putExtra("kind", if (s.live) "live" else "movie")
            .putExtra("key", "web:" + Integer.toHexString(pageUrl.hashCode()))
            .putExtra("streamId", "")
            .putExtra("logo", thumb)
            .putExtra("userAgent", s.userAgent.ifEmpty { App.net(this).userAgent })
            .putExtra("referer", s.referer)
            .putExtra("origin", Probe.origin(s.referer))
            .putExtra("cookie", s.cookie.ifEmpty { cookie ?: "" })
            .putExtra("mime", if (s.kind == "hls" || s.kind == "dash") s.kind else null)
            .putExtra("noMini", true)
            .putExtra("fresh", fresh)
            .putExtra("page", pageUrl))
        finish()
    }

    override fun onDestroy() {
        stopSniff?.invoke()
        super.onDestroy()
    }
}
