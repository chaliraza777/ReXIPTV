/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import android.app.Activity
import android.content.Intent
import com.rex.iptv.web.core.Card
import com.rex.iptv.web.core.Net
import com.rex.iptv.web.core.Scraper

/**
 * Videos from the same website for the list under the player (read by the ReX IPTV player).
 * It is a feed: the player takes a few at a time and asks for more as you scroll. Every video is
 * shown once, only from the playing video's own site, and never the video that is playing.
 */
object Related {
    @JvmField var cards: List<Card> = emptyList()
    @JvmField var referer: String = ""
    /** The grid the user came from, kept for ranking when a page shows no related list of its own. */
    @JvmField var siteCards: List<Card> = emptyList()

    private val HTTP = Regex("^https?://"); private val WWW = Regex("^(www\\d?|m)\\.")
    private var page = ""
    private var words: Set<String> = emptySet()
    private val pool = ArrayList<Card>()
    private val shown = HashSet<String>()
    /** Pictures and titles already shown (picture → its title, title → its picture), to drop the same video under another address. */
    private val shownThumbs = HashMap<String, String>()
    private val shownTitles = HashMap<String, String>()
    /** How many different videos use each picture: a picture many videos share is a placeholder, not a match. */
    private val thumbUse = HashMap<String, HashSet<String>>()
    /** The same for titles: many videos with one title (numbered sites) are different videos. */
    private val titleUse = HashMap<String, HashSet<String>>()
    private val queued = HashSet<String>()
    private val harvest = ArrayDeque<String>()
    private val harvested = HashSet<String>()
    /** Videos played lately, so going from one to the next never offers the earlier ones again. */
    private val played = LinkedHashSet<String>()
    private var listUrl = ""
    private var listHtml = ""
    private var listNo = 0
    private var listMisses = 0

    /** One key per video, whatever the link's dress: no scheme, no www/m., no trailing slash or #part. */
    @JvmStatic
    fun key(u: String): String {
        val s = u.substringBefore('#').trim().lowercase()
            .replaceFirst(HTTP, "").replaceFirst(WWW, "")
        val path = s.substringBefore('?').trimEnd('/')
        val q = s.substringAfter('?', "").split('&')
            .filter { it.isNotEmpty() && !it.startsWith("utm_") && !it.startsWith("ref=") && !it.startsWith("from=") }.sorted()
        return if (q.isEmpty()) path else path + "?" + q.joinToString("&")
    }

    private fun thumbKey(t: String) = if (t.isBlank()) "" else key(t)
    private fun titleKey(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().let { if (it.length >= 16) it else "" }

    /** Starts the list for a new video: its page's own related list first, then the site's grid. */
    @Synchronized
    fun build(pageUrl: String, title: String, pageHtml: String?): List<Card> {
        page = pageUrl
        words = Scraper.words(title)
        pool.clear(); shown.clear(); shownThumbs.clear(); shownTitles.clear(); thumbUse.clear(); titleUse.clear(); queued.clear()
        harvest.clear(); harvested.clear()
        played.remove(key(pageUrl)); played.add(key(pageUrl))
        while (played.size > 60) played.remove(played.first())
        shown.add(key(pageUrl))
        listUrl = referer.takeIf { it.startsWith("http") && Scraper.sameSite(it, pageUrl) } ?: pageUrl
        listHtml = ""; listNo = 0; listMisses = 0
        harvested.add(key(pageUrl))
        if (pageHtml != null) try { add(Scraper.related(pageHtml, pageUrl)) } catch (_: Throwable) { }
        add(siteCards.sortedByDescending { (Scraper.words(it.title) intersect words).size })
        cards = pool.take(40)
        return cards
    }

    private fun add(list: List<Card>) {
        for (c in list) {
            val k = key(c.page)
            if (!c.page.startsWith("http") || !Scraper.sameSite(c.page, page)) continue
            if (k in shown || k in queued || k in played) continue
            queued.add(k)
            thumbKey(c.thumb).takeIf { it.isNotEmpty() }?.let { thumbUse.getOrPut(it) { HashSet() }.add(k) }
            titleKey(c.title).takeIf { it.isNotEmpty() }?.let { titleUse.getOrPut(it) { HashSet() }.add(k) }
            pool.add(c)
            if (harvest.size < 400) harvest.addLast(c.page)
        }
    }

    /** The next videos to show; each one only once. */
    @JvmStatic
    @Synchronized
    fun next(n: Int): List<Card> {
        val out = ArrayList<Card>()
        val it = pool.iterator()
        while (it.hasNext() && out.size < n) {
            val c = it.next(); it.remove()
            val k = key(c.page)
            val tk = thumbKey(c.thumb); val nk = titleKey(c.title)
            if (k in shown) continue
            // The same video under another address: same picture and the titles don't disagree, or the same
            // long title and the pictures don't disagree. Shared placeholder pictures and "Video 123" titles never match.
            val realThumb = tk.isNotEmpty() && (thumbUse[tk]?.size ?: 0) < 3
            val realTitle = nk.isNotEmpty() && (titleUse[nk]?.size ?: 0) < 3 && !Regex("^(video|clip|movie|untitled)( \\d+)?$").matches(nk)
            val sameThumb = realThumb && shownThumbs.containsKey(tk) && shownThumbs[tk].let { it.isNullOrEmpty() || nk.isEmpty() || it == nk }
            val sameTitle = realTitle && shownTitles.containsKey(nk) && shownTitles[nk].let { it.isNullOrEmpty() || tk.isEmpty() || it == tk }
            if (sameThumb || sameTitle) { shown.add(k); continue }
            shown.add(k)
            if (realThumb) shownThumbs[tk] = if (realTitle) nk else ""
            if (realTitle) shownTitles[nk] = if (realThumb) tk else ""
            out.add(c)
        }
        return out
    }

    @JvmStatic @Synchronized fun waiting(): Int = pool.size

    /**
     * Finds more videos of the same site (call off the main thread): first the related lists on the
     * pages of videos already listed, then the next pages of the list the user came from.
     * Returns how many new videos it added.
     */
    @JvmStatic
    fun loadMore(net: Net): Int {
        val forPage = synchronized(this) { page }
        for (attempt in 0 until 8) {
            val target = synchronized(this) {
                var t: String? = null
                while (harvest.isNotEmpty()) { val u = harvest.removeFirst(); if (harvested.add(key(u))) { t = u; break } }
                t
            } ?: break
            try {
                val p = net.get(target, referer.ifEmpty { forPage })
                if (p.code < 400) {
                    val got = Scraper.related(p.body, p.url)
                    val added = synchronized(this) {
                        if (page != forPage) return 0
                        val before = pool.size; add(got); pool.size - before
                    }
                    if (added > 0) return added
                }
            } catch (_: Throwable) { }
        }
        // the list the user came from, page after page
        for (attempt in 0 until 5) {
            val url = synchronized(this) {
                if (listUrl.isEmpty() || listMisses >= 3) null
                else if (listNo == 0) listUrl else Scraper.nextPage(listHtml, listUrl, listNo)
            } ?: return 0
            try {
                val p = net.get(url, forPage)
                val got = if (p.code < 400) Scraper.parseListing(p.body, p.url) else emptyList()
                val added = synchronized(this) {
                    if (page != forPage) return 0
                    if (listNo > 0 && key(url) == key(listUrl)) { listMisses = 3; return 0 }
                    listUrl = p.url; listHtml = p.body; listNo++
                    val before = pool.size; add(got); val a = pool.size - before
                    if (a == 0) listMisses++ else listMisses = 0
                    a
                }
                if (added > 0) return added
            } catch (_: Throwable) { synchronized(this) { listMisses++ } }
        }
        return 0
    }

    @JvmStatic
    fun open(a: Activity, c: Card) {
        a.startActivity(Intent(a, FindActivity::class.java)
            .putExtra("page", c.page).putExtra("title", c.title).putExtra("thumb", c.thumb).putExtra("stream", c.stream).putExtra("referer", referer))
    }
}
