/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web.core

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

/** One video on a site's list page. [page] is the video's own page; the stream is found there on tap. */
data class Card(
    val page: String,
    val title: String,
    val thumb: String,
    val durationSec: Int = 0,
    /** A stream the site's API already gave (Reddit), played without searching the page. */
    val stream: String = "",
)

/**
 * Reads a site's list page and returns the cards that link to real video pages.
 *
 * Why this works where the first version did not: a list page's only playable files are
 * hover previews and ads, so we never take media from it. We take the links that point
 * to video pages (grouped by their URL shape, so menus, tags and ads drop out) and find
 * the full stream on the video page itself when the user taps.
 */
object Scraper {

    private val DURATION = Regex("""(?<![\d:])(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?![\d:])""")
    private val DURATION_MIN = Regex("""(?i)\b(\d{1,3})\s*(?:min|mins|minutes)\b""")
    private val NON_VIDEO_WORDS = setOf(
        "tag", "tags", "category", "categories", "cat", "genre", "genres", "channel", "channels",
        "model", "models", "pornstar", "pornstars", "star", "stars", "actor", "actors", "user", "users",
        "profile", "member", "members", "login", "signin", "sign-in", "signup", "register", "search",
        "playlist", "playlists", "page", "contact", "about", "privacy", "terms", "dmca", "faq", "help",
        "blog", "news", "forum", "photos", "photo", "albums", "album", "gallery", "galleries", "pics",
        "upload", "account", "premium", "shop", "store", "feed", "rss", "sitemap", "network", "sites",
        "studio", "studios", "creators", "creator", "live", "cams", "cam", "games", "game", "app", "apps",
        "advertise", "partners", "lang", "language",
    )
    private val IMG_ATTRS = listOf(
        "data-src", "data-original", "data-lazy-src", "data-lazy", "data-thumb", "data-thumb_url",
        "data-thumbnail", "data-webp", "data-image", "data-poster", "data-mediumthumb", "data-echo",
        "data-url", "src",
    )

    fun host(url: String): String = try {
        (URI(url).host ?: "").lowercase().removePrefix("www.").removePrefix("m.")
    } catch (_: Exception) { "" }

    /** Two hosts belong to the same site when they share the last two labels (or three for co.uk style). */
    fun sameSite(a: String, b: String): Boolean {
        val ha = host(a); val hb = host(b)
        if (ha.isEmpty() || hb.isEmpty()) return false
        return root(ha) == root(hb)
    }

    private fun root(h: String): String {
        val p = h.split('.')
        if (p.size <= 2) return h
        val two = p.takeLast(2).joinToString(".")
        return if (p[p.size - 2].length <= 3 && p.last().length == 2) p.takeLast(3).joinToString(".") else two
    }

    fun abs(base: String, href: String?): String {
        val h = href?.trim().orEmpty()
        if (h.isEmpty() || h.startsWith("javascript:") || h.startsWith("data:") || h.startsWith("mailto:") || h == "#") return ""
        return try {
            val u = URI(base).resolve(h.replace(" ", "%20")).toString()
            u.substringBefore('#')
        } catch (_: Exception) { "" }
    }

    fun parseDuration(text: String): Int {
        DURATION.find(text)?.let { m ->
            val h = m.groupValues[1].toIntOrNull() ?: 0
            val mi = m.groupValues[2].toIntOrNull() ?: 0
            val s = m.groupValues[3].toIntOrNull() ?: 0
            if (s < 60) return h * 3600 + mi * 60 + s
        }
        DURATION_MIN.find(text)?.let { return (it.groupValues[1].toIntOrNull() ?: 0) * 60 }
        return 0
    }

    /** ISO-8601 duration like PT1H2M3S. */
    fun isoDuration(s: String): Int {
        val m = Regex("""(?i)P(?:\d+D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?""").find(s.trim()) ?: return 0
        val h = m.groupValues[1].toIntOrNull() ?: 0
        val mi = m.groupValues[2].toIntOrNull() ?: 0
        val se = m.groupValues[3].toDoubleOrNull()?.toInt() ?: 0
        return h * 3600 + mi * 60 + se
    }

    private fun imageOf(el: Element, base: String): String {
        val imgs = if (el.tagName() == "img") listOf(el) else el.select("img, video[poster], source[srcset], [data-src], [data-original], [data-thumb], [style*=background]")
        for (img in imgs) {
            for (a in IMG_ATTRS) {
                val v = img.attr(a)
                if (looksLikeImage(v)) return abs(base, v)
            }
            for (a in listOf("data-srcset", "srcset")) {
                val v = img.attr(a).split(',').firstOrNull()?.trim()?.split(' ')?.firstOrNull().orEmpty()
                if (looksLikeImage(v)) return abs(base, v)
            }
            img.attr("poster").takeIf { looksLikeImage(it) }?.let { return abs(base, it) }
            Regex("""url\((['"]?)([^'")]+)\1\)""").find(img.attr("style"))?.groupValues?.get(2)
                ?.takeIf { looksLikeImage(it) }?.let { return abs(base, it) }
        }
        return ""
    }

    private fun looksLikeImage(v: String): Boolean {
        val s = v.trim()
        if (s.isEmpty() || s.startsWith("data:") || s.startsWith("blob:")) return false
        val l = s.lowercase()
        if (l.contains("blank.") || l.contains("placeholder") || l.contains("spacer.") || l.contains("pixel.") || l.contains("lazy.") || l.contains("loading.")) return false
        if (l.endsWith(".svg")) return false
        return l.startsWith("http") || l.startsWith("//") || l.startsWith("/") || Regex("""\.(jpe?g|png|webp|avif|gif)(\?|$)""").containsMatchIn(l)
    }

    private val COUNT = Regex("""(?i)^\(?[\d,.]+\s*[kKmM]?\)?\s*(videos?|clips|views?|items)?$""")

    /** First own text in [a] that is a name, not a count or a length ("Funny" in Funny / 1,234 videos). */
    fun nameOf(a: Element): String {
        for (e in a.allElements) {
            val t = clean(e.ownText())
            if (t.length < 2 || COUNT.matches(t) || parseDuration(t) > 0 && t.length <= 8) continue
            return t
        }
        return ""
    }

    private fun clean(s: String?): String = s.orEmpty().replace(Regex("\\s+"), " ").trim()

    /** The nearest box around [a] that holds no other video link: thumbnail, title and duration live there. */
    private fun cardBox(a: Element, href: String, base: String): Element {
        var box: Element = a
        var cur: Element? = a.parent()
        var depth = 0
        while (cur != null && depth < 4 && cur.tagName() != "body") {
            val others = cur.select("a[href]").map { abs(base, it.attr("href")) }.filter { it.isNotEmpty() && it != href }.toSet()
            val withImg = cur.select("img").size
            if (others.size > 2 || withImg > 3) break
            box = cur
            cur = cur.parent()
            depth++
        }
        return box
    }

    /** Shape of a link path: digits become #, long slugs become *, so all video pages of a site share one key. */
    fun shapeOf(url: String): String {
        val path = try { URI(url).rawPath ?: "" } catch (_: Exception) { "" }
        val segs = path.split('/').filter { it.isNotEmpty() }
        if (segs.isEmpty()) return "/"
        val out = segs.mapIndexed { i, s ->
            val noExt = s.substringBeforeLast('.', s)
            when {
                noExt.matches(Regex("-?\\d+")) -> "#"
                s.length >= 5 && s.any { it.isDigit() } -> "*"
                noExt.length >= 12 && (noExt.contains('-') || noExt.contains('_')) -> "*"
                i == segs.lastIndex && segs.size >= 2 && noExt.length >= 6 -> "*"
                else -> s.lowercase()
            }
        }
        val q = try { URI(url).rawQuery } catch (_: Exception) { null }
        val qKeys = q?.split('&')?.map { it.substringBefore('=') }?.sorted()?.joinToString("&")
        return "/" + out.joinToString("/") + (if (qKeys.isNullOrEmpty()) "" else "?$qKeys") + "|${segs.size}"
    }

    private val NUM_ID = listOf(
        Regex("""/(-?\d{5,}(?:_\d+)?)(?:/|\.[a-z0-9]+)?$"""),
        Regex("""/(?:video|watch|v|embed|player)/(-?\d{5,}(?:_\d+)?)(?:/|$)"""),
        Regex("""/video(-?\d{3,}_\d+)(?:/|$)"""),
        Regex("""^/(-\d{8,}(?:_\d+)?)/[^/]+/?$"""),
    )
    private val VIDEO_WORDS = setOf("video", "videos", "watch", "v", "embed", "movie", "movies", "clip", "clips", "film", "play", "vid")

    /**
     * Numeric video id in a link, like /video-92763839202_456239017 or /watch/123456
     * (the same patterns the first version used for numbered sites). Empty when none.
     */
    fun numericIdOf(url: String): String {
        val path = try { URI(url).rawPath ?: "" } catch (_: Exception) { "" }
        for (r in NUM_ID) r.find(path)?.let { return it.groupValues[1] }
        return ""
    }

    private fun hasVideoWord(url: String): Boolean {
        val path = try { URI(url).rawPath ?: "" } catch (_: Exception) { "" }
        return path.lowercase().split('/').any { seg -> VIDEO_WORDS.contains(seg) || seg.startsWith("video") || seg.startsWith("watch") }
    }

    /** A card that is a list of videos, not a video: "123 videos", playlists, albums. */
    private fun looksCollection(c: Card): Boolean {
        val t = c.title.lowercase()
        return Regex("""\b\d[\d,.]*\s*(videos|clips|movies|items)\b""").containsMatchIn(t)
    }

    private fun hasNonVideoWord(url: String): Boolean {
        val path = try { URI(url).rawPath ?: "" } catch (_: Exception) { "" }
        return path.lowercase().split('/', '-', '_').any { it in NON_VIDEO_WORDS }
    }

    fun parseListing(html: String, baseUrl: String): List<Card> {
        val doc = Jsoup.parse(html, baseUrl)
        return parseListing(doc, baseUrl)
    }

    fun parseListing(doc: Document, baseUrl: String): List<Card> = analyze(doc, baseUrl).first

    /** Videos and collections (categories, albums, playlists with a picture) of a list page. */
    fun analyze(html: String, baseUrl: String): Pair<List<Card>, List<Card>> = analyze(Jsoup.parse(html, baseUrl), baseUrl)

    fun analyze(doc: Document, baseUrl: String): Pair<List<Card>, List<Card>> {
        val found = LinkedHashMap<String, Card>()

        // 1. Structured data (JSON-LD VideoObject / ItemList): exact titles, thumbnails, durations.
        for (s in doc.select("script[type=application/ld+json]")) {
            try { jsonLdCards(s.data(), baseUrl, found) } catch (_: Exception) { }
        }

        // 1b. Next.js / Nuxt page data: the full list often lives there even when
        // few or no video links were rendered as anchors. Background only.
        try {
            for (c in FrameworkData.cards(doc, baseUrl)) {
                val old = found[c.page]
                found[c.page] = if (old == null) c else old.copy(
                    title = if (old.title.length >= c.title.length) old.title else c.title,
                    thumb = old.thumb.ifEmpty { c.thumb },
                    durationSec = maxOf(old.durationSec, c.durationSec),
                    stream = old.stream.ifEmpty { c.stream },
                )
            }
        } catch (_: Exception) { }

        // 2. Links with a thumbnail, grouped by URL shape.
        val raw = LinkedHashMap<String, Card>()
        for (a in doc.select("a[href]")) {
            val href = abs(baseUrl, a.attr("href"))
            if (href.isEmpty() || !href.startsWith("http")) continue
            if (!sameSite(href, baseUrl)) continue
            val path = try { URI(href).rawPath ?: "" } catch (_: Exception) { "" }
            if (path.isEmpty() || path == "/") continue
            if (href.trimEnd('/') == baseUrl.trimEnd('/')) continue
            val box = cardBox(a, href, baseUrl)
            var thumb = imageOf(a, baseUrl).ifEmpty { imageOf(box, baseUrl) }
            if (thumb.isEmpty()) {
                // Border layout: picture/duration are siblings of the title link, not inside it.
                val sibs = listOfNotNull(a.previousElementSibling(), a.nextElementSibling(),
                    a.parent()?.previousElementSibling(), a.parent()?.nextElementSibling())
                for (sib in sibs) { thumb = imageOf(sib, baseUrl); if (thumb.isNotEmpty()) break }
            }
            val title = sequenceOf(
                a.attr("title"), a.attr("data-title"), a.attr("aria-label"),
                a.selectFirst("img")?.attr("alt"), box.selectFirst("[title]")?.attr("title"),
                box.selectFirst("h1,h2,h3,h4,h5,.title,[class*=title]")?.text(), nameOf(a), a.text(), box.selectFirst("img")?.attr("alt"),
            ).map { clean(it) }.firstOrNull { it.length >= 3 && parseDuration(it).let { d -> d == 0 || it.length > 8 } }.orEmpty()
            var dur = 0
            for (attr in listOf("data-duration", "data-length", "data-time")) {
                val v = box.select("[$attr]").firstOrNull()?.attr(attr).orEmpty()
                dur = v.toIntOrNull() ?: parseDuration(v)
                if (dur > 0) break
            }
            if (dur == 0) {
                val durEl = box.select("[class*=duration],[class*=time],[class*=length],time").firstOrNull { parseDuration(it.text()) > 0 }
                dur = durEl?.let { parseDuration(it.text()) } ?: parseDuration(clean(box.ownText() + " " + box.text()).take(400))
            }
            val strong = numericIdOf(href).isNotEmpty() || hasVideoWord(href)
            if (thumb.isEmpty() && !(strong && (dur > 0 || title.length >= 3))) continue
            if (title.isEmpty() && strong) {
                // keep the card; grid falls back to host/slug rather than dropping a real video
            }
            val old = raw[href]
            raw[href] = if (old == null) Card(href, title, thumb, dur)
            else old.copy(
                title = if (old.title.length >= title.length) old.title else title,
                thumb = old.thumb.ifEmpty { thumb },
                durationSec = maxOf(old.durationSec, dur),
            )
        }

        // JS/JSON cards: signed numeric ids and /videos/<slug> links that never became anchors.
        try {
            val html = doc.outerHtml().replace("\\/", "/")
            val linkRe = Regex("""(?i)["']((?:https?://[^"'\\s]+)?/(?:-\d{5,}(?:_\d+)?|videos/[a-z0-9][a-z0-9_-]{5,})(?:[/?#][^"'\\s]*)?)["']""")
            for (m in linkRe.findAll(html)) {
                val href = abs(baseUrl, m.groupValues[1])
                if (href.isEmpty() || !sameSite(href, baseUrl) || raw.containsKey(href)) continue
                if (href.trimEnd('/') == baseUrl.trimEnd('/')) continue
                raw[href] = Card(href, "", "", 0)
            }
            for (e in doc.select("[data-id], [data-video-id], [data-vid]")) {
                val id = listOf("data-id", "data-video-id", "data-vid").firstNotNullOfOrNull { e.attr(it).takeIf { v -> v.matches(Regex("-\\d{5,}(?:_\\d+)?")) } } ?: continue
                val href = abs(baseUrl, "/$id")
                if (href.isNotEmpty() && !raw.containsKey(href)) raw[href] = Card(href, clean(e.attr("title")), imageOf(e, baseUrl), parseDuration(e.text()))
            }
        } catch (_: Exception) { }

        // Group by URL shape; the biggest groups (weighted by cards that show a length) are the videos.
        val groups = raw.values.groupBy { shapeOf(it.page) }
        val scored = groups.map { (shape, list) ->
            val withDur = list.count { it.durationSec > 0 }
            val bad = list.count { hasNonVideoWord(it.page) || looksCollection(it) }
            val num = list.count { numericIdOf(it.page).isNotEmpty() }
            val vw = list.count { hasVideoWord(it.page) }
            Triple(shape, list, list.size + withDur * 2 + num * 2 + vw - bad * 3)
        }.sortedByDescending { it.third }
        val best = scored.firstOrNull()
        if (best != null && best.second.size >= 3) {
            val bar = maxOf(3, (best.third * 0.35).toInt())
            for ((_, list, score) in scored) {
                val evidence = list.count { numericIdOf(it.page).isNotEmpty() } >= 2 ||
                    list.count { hasVideoWord(it.page) && it.durationSec > 0 } >= 2 ||
                    list.count { it.durationSec > 0 } >= 3 && list.count { hasNonVideoWord(it.page) || looksCollection(it) } * 2 < list.size
                if (score < bar && !evidence) continue
                if (list.all { hasNonVideoWord(it.page) || looksCollection(it) } && list.none { it.durationSec > 0 }) continue
                for (c in list) if (!found.containsKey(c.page)) found[c.page] = c
            }
        } else {
            // Small page: keep every thumbnail link that isn't a menu/tag/login style link.
            for (c in raw.values) if (!hasNonVideoWord(c.page) && !looksCollection(c) && !found.containsKey(c.page)) found[c.page] = c
        }
        // What is left with a picture and no length is a category, album or playlist.
        val collections = ArrayList<Card>()
        for ((_, list, _) in scored) {
            val rest = list.filter { !found.containsKey(it.page) }
            if (rest.isEmpty() || rest.any { it.durationSec > 0 }) continue
            if (rest.count { numericIdOf(it.page).isNotEmpty() && !hasNonVideoWord(it.page) } * 2 > rest.size) continue
            if (rest.size >= 2 || rest.any { hasNonVideoWord(it.page) || looksCollection(it) }) collections.addAll(rest.filter { it.title.length >= 2 })
        }
        return found.values.toList() to collections
    }

    private fun jsonLdCards(json: String, base: String, out: MutableMap<String, Card>) {
        val t = json.trim()
        val items = ArrayList<JSONObject>()
        fun walk(v: Any?) {
            when (v) {
                is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i))
                is JSONObject -> {
                    items.add(v)
                    walk(v.opt("@graph")); walk(v.opt("itemListElement")); walk(v.opt("item"))
                }
            }
        }
        walk(if (t.startsWith("[")) JSONArray(t) else JSONObject(t))
        for (o in items) {
            val type = o.opt("@type")?.toString().orEmpty()
            if (!type.contains("VideoObject")) continue
            val page = abs(base, o.optString("url").ifEmpty { o.optString("@id") })
            if (page.isEmpty() || !sameSite(page, base) || page.trimEnd('/') == base.trimEnd('/')) continue
            val thumb = when (val th = o.opt("thumbnailUrl")) {
                is JSONArray -> th.optString(0)
                null -> ""
                else -> th.toString()
            }
            out[page] = Card(page, clean(o.optString("name")), abs(base, thumb), isoDuration(o.optString("duration")))
        }
    }

    private val PAGE_IN_PATH = Regex("""/page/(\d+)/?""")
    private val PAGE_IN_QUERY = Regex("""([?&](?:page|p|pg|paged|pagenum|start)=)(\d+)""")
    private val PAGE_TAIL = Regex("""/(\d{1,4})/?$""")

    /** Next list page: the site's own Next link first, then the next page number, then a guess. */
    fun nextPage(html: String, current: String, pageNo: Int): String {
        val doc = Jsoup.parse(html, current)
        val sel = doc.select("link[rel=next], a[rel=next], a.next, li.next a, a.next.page-numbers, .pagination .next a, a[aria-label~=(?i)next], a[class*=next]")
        for (e in sel) {
            val u = abs(current, e.attr("href"))
            if (u.isNotEmpty() && u != current && sameSite(u, current)) return u
        }
        for (a in doc.select("a[href]")) {
            val t = clean(a.text()).lowercase()
            if (t == "next" || t == "next page" || t == "›" || t == "»" || t == "next ›" || t == "next »" || t == ">") {
                val u = abs(current, a.attr("href"))
                if (u.isNotEmpty() && u != current && sameSite(u, current)) return u
            }
        }
        val want = (pageNo + 1).toString()
        for (a in doc.select("a[href]")) {
            if (clean(a.text()) == want) {
                val u = abs(current, a.attr("href"))
                if (u.isNotEmpty() && u != current && sameSite(u, current)) return u
            }
        }
        return guessPage(current, pageNo + 1)
    }

    fun guessPage(current: String, n: Int): String {
        // A watch page is not a list: /-0872287197041644/page/2 and /videos/<slug>/page/2 are inventions.
        if (numericIdOf(current).isNotEmpty()) return ""
        val segs = try { (URI(current).rawPath ?: "").split('/').filter { it.isNotEmpty() } } catch (_: Exception) { emptyList() }
        if (segs.size == 2 && segs[0].lowercase() in VIDEO_WORDS && segs[1].length >= 6) return ""
        PAGE_IN_PATH.find(current)?.let { return current.replaceRange(it.range, "/page/$n/") }
        PAGE_IN_QUERY.find(current)?.let { return current.replaceRange(it.range, it.groupValues[1] + n) }
        val q = current.contains('?')
        if (!q) {
            val path = try { URI(current).rawPath ?: "" } catch (_: Exception) { "" }
            if (path.isNotEmpty() && path != "/" && PAGE_TAIL.containsMatchIn(path)) {
                return current.replace(PAGE_TAIL, "/$n/")
            }
            return current.trimEnd('/') + "/page/$n/"
        }
        return "$current&page=$n"
    }

    /** Search addresses to try, most common shapes first. */
    fun searchUrls(base: String, query: String, html: String?): List<String> {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val qDash = query.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        val root = try { URI(base).let { "${it.scheme}://${it.host}" } } catch (_: Exception) { base.trimEnd('/') }
        val out = LinkedHashSet<String>()
        if (html != null) {
            val doc = Jsoup.parse(html, base)
            for (f in doc.select("form")) {
                val inp = f.selectFirst("input[type=search], input[name=q], input[name=s], input[name=search], input[name=k], input[name=query], input[name=keyword], input[type=text]") ?: continue
                val name = inp.attr("name")
                if (name.isEmpty()) continue
                val action = abs(base, f.attr("action").ifEmpty { base })
                if (action.isEmpty() || !sameSite(action, base)) continue
                val extra = f.select("input[type=hidden][name]").joinToString("") { "&" + it.attr("name") + "=" + java.net.URLEncoder.encode(it.attr("value"), "UTF-8") }
                out.add(action + (if (action.contains('?')) "&" else "?") + "$name=$q$extra")
            }
        }
        out.add("$root/search/$qDash/")
        out.add("$root/?s=$q")
        out.add("$root/search?q=$q")
        out.add("$root/search/?q=$q")
        out.add("$root/search?search=$q")
        out.add("$root/search?k=$q")
        out.add("$root/videos/search?q=$q")
        out.add("$root/search/videos/$qDash")
        return out.toList()
    }

    data class Category(val name: String, val url: String)

    private val CAT_WORDS = setOf("category", "categories", "cat", "tag", "tags", "genre", "genres", "channel", "channels",
        "playlist", "playlists", "album", "albums", "collection", "collections", "section", "topics", "topic", "c", "t")
    private val SKIP_NAV = setOf("home", "login", "log in", "sign in", "sign up", "signup", "register", "upload", "contact", "dmca",
        "privacy", "terms", "faq", "help", "about", "about us", "advertise", "blog", "search", "menu", "more", "language", "next", "prev", "previous")

    /** The site's categories: category/tag/channel/playlist links and its menu links, for the chips above the grid. */
    fun categories(html: String, baseUrl: String): List<Category> {
        val doc = Jsoup.parse(html, baseUrl)
        val out = LinkedHashMap<String, Category>()
        val (vids, cols) = analyze(doc, baseUrl)
        val videos = vids.map { it.page }.toSet()
        fun add(a: Element, fromMenu: Boolean) {
            val u = abs(baseUrl, a.attr("href"))
            if (u.isEmpty() || !u.startsWith("http") || !sameSite(u, baseUrl) || u in videos) return
            val path = try { URI(u).rawPath ?: "" } catch (_: Exception) { "" }
            if (path.isEmpty() || path == "/" || u.trimEnd('/') == baseUrl.trimEnd('/')) return
            val name = clean(a.attr("title").ifEmpty { nameOf(a).ifEmpty { a.text() } }).replace(Regex("""\s*(\(\s*[\d,.]+\s*[kKmM]?\s*\)|\s\d[\d,.]*\s*[kKmM]?\s*(videos?|clips))\s*$""", RegexOption.IGNORE_CASE), "").trim()
            if (name.length < 2 || name.length > 40 || name.lowercase() in SKIP_NAV || parseDuration(name) > 0) return
            val segs = path.lowercase().split('/').filter { it.isNotEmpty() }
            val isCat = segs.any { it in CAT_WORDS } || (segs.size <= 2 && numericIdOf(u).isEmpty() && fromMenu)
            if (!isCat) return
            if (segs.any { it in setOf("login", "signin", "signup", "register", "upload", "account", "user", "profile", "search") }) return
            val key = name.lowercase()
            if (!out.containsKey(key) && out.values.none { it.url == u }) out[key] = Category(name, u)
        }
        for (a in doc.select("nav a[href], header a[href], [class*=menu] a[href], [class*=nav] a[href], [id*=menu] a[href], [id*=nav] a[href]")) add(a, true)
        for (a in doc.select("a[href]")) add(a, false)
        for (c in cols) {
            val name = c.title.replace(Regex("""\s*(\(\s*[\d,.]+\s*[kKmM]?\s*\)|\s\d[\d,.]*\s*[kKmM]?\s*(videos?|clips))\s*$""", RegexOption.IGNORE_CASE), "").trim().take(40)
            if (name.length >= 2 && name.lowercase() !in SKIP_NAV && out.values.none { it.url == c.page }) out.putIfAbsent(name.lowercase(), Category(name, c.page))
        }
        return out.values.take(120)
    }

    /** The site's own "all categories" page (Categories, Tags, Channels, Playlists…), if it links one. */
    fun categoriesPage(html: String, baseUrl: String): List<String> {
        val doc = Jsoup.parse(html, baseUrl)
        val out = LinkedHashSet<String>()
        for (a in doc.select("a[href]")) {
            val t = clean(a.text()).lowercase()
            val u = abs(baseUrl, a.attr("href"))
            if (u.isEmpty() || !sameSite(u, baseUrl)) continue
            val path = try { URI(u).rawPath ?: "" } catch (_: Exception) { "" }
            val last = path.lowercase().trim('/').substringAfterLast('/')
            if (t in setOf("categories", "all categories", "category", "tags", "all tags", "channels", "playlists", "albums", "genres", "collections") ||
                last in setOf("categories", "category", "tags", "channels", "playlists", "albums", "genres", "collections")) out.add(u)
        }
        return out.take(3).toList()
    }

    /**
     * Videos to show under the player: the video page's own related list first (cards with the same
     * link shape or a numeric id), then the rest.
     */
    fun related(html: String, pageUrl: String): List<Card> {
        val cards = parseListing(html, pageUrl).filter { it.page.trimEnd('/') != pageUrl.trimEnd('/') }
        val self = numericIdOf(pageUrl)
        val shape = shapeOf(pageUrl)
        val (same, other) = cards.filter { self.isEmpty() || numericIdOf(it.page) != self }
            .partition { shapeOf(it.page) == shape || (self.isNotEmpty() && numericIdOf(it.page).isNotEmpty()) }
        return same + other.filter { numericIdOf(it.page).isNotEmpty() || hasVideoWord(it.page) || it.durationSec > 0 }
    }

    /** Words of a title, for ranking related videos. */
    fun words(t: String): Set<String> = t.lowercase().split(Regex("[^a-z0-9\u0600-\u06ff\u0900-\u097f]+"))
        .filter { it.length >= 3 && it !in setOf("the", "and", "for", "with", "from", "this", "that", "video", "full", "new", "hd") }.toSet()

    fun titleOf(html: String): String = clean(Jsoup.parse(html).title())
}
