/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web.core

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI

/**
 * Background reader for the data Next.js and Nuxt hide inside the page itself:
 * __NEXT_DATA__, Nuxt's __NUXT_DATA__ payload and window.__NUXT__ state.
 *
 * Many such sites render few or no video links as anchors, but the full list
 * (title, picture, length, page, sometimes the stream itself) sits in that
 * data. This only reads it; nothing new is shown to the user and no quality
 * is ever asked for — cards and streams join the normal background paths.
 */
object FrameworkData {

    private val TITLE_KEYS = listOf("title", "name", "headline", "caption", "videoTitle", "video_title")
    private val THUMB_KEYS = listOf(
        "thumbnail", "thumbnailUrl", "thumbnail_url", "thumb", "thumbUrl", "thumb_url",
        "poster", "posterUrl", "image", "imageUrl", "cover", "coverUrl", "previewImage",
        "preview_image", "screenshot", "picture",
    )
    private val PAGE_KEYS = listOf(
        "url", "href", "link", "permalink", "pageUrl", "page_url", "shareUrl", "share_url",
        "canonicalUrl", "canonical", "path", "uri",
    )
    private val DURATION_KEYS = listOf(
        "durationSec", "duration_sec", "durationSeconds", "duration_seconds", "lengthSeconds",
        "length_sec", "duration", "length", "runtime", "videoLength",
    )
    private val STREAM_KEYS = listOf(
        "playbackUrl", "playback_url", "hlsUrl", "hls_url", "hls", "dashUrl", "dash_url", "dash",
        "manifestUrl", "manifest_url", "manifest", "masterPlaylist", "master_playlist",
        "progressiveUrl", "progressive_url", "contentUrl", "content_url", "videoUrl", "video_url",
        "streamUrl", "stream_url", "stream", "file", "src", "source", "mp4", "webm",
    )
    private val NON_VIDEO = setOf(
        "tag", "tags", "category", "categories", "cat", "genre", "genres", "channel", "channels",
        "model", "models", "user", "users", "profile", "member", "members", "login", "signin",
        "signup", "register", "search", "playlist", "playlists", "album", "albums", "collection",
        "collections", "contact", "about", "privacy", "terms", "faq", "help", "blog", "news",
        "forum", "photos", "photo", "gallery", "galleries", "upload", "account", "premium",
        "shop", "store", "feed", "rss", "sitemap", "studio", "studios", "creator", "creators",
    )
    private val VIDEO_CONTEXT = Regex("(?i)video|clip|movie|episode|media|watch|film")
    private val MEDIA = Regex("""(?i)(\.(m3u8|mpd|mp4|webm|m4v)(\?|$)|/hls/|/dash/|/manifest|master\.txt|index\.txt)""")
    private val IMAGE = Regex("""(?i)\.(jpe?g|png|webp|avif|gif)(\?|$)""")

    /** Cards hidden in the page's Next/Nuxt data, in the order the site listed them. */
    fun cards(doc: Document, base: String): List<Card> {
        val out = LinkedHashMap<String, Card>()
        for (root in roots(doc)) collectCards(root, base, out)
        return out.values.toList()
    }

    /** Cards from an already-parsed JSON answer (a Next data endpoint, a load-more API). */
    fun cardsFromJson(root: Any?, base: String): List<Card> {
        val out = LinkedHashMap<String, Card>()
        if (root != null) collectCards(root, base, out)
        return out.values.toList()
    }

    /** Streams hidden in the page's Next/Nuxt data, best height first per link. */
    fun streams(doc: Document, page: String): List<Stream> {
        val out = LinkedHashMap<String, Stream>()
        for (root in roots(doc)) collectStreams(root, page, out)
        return out.values.toList()
    }

    // ------------------------------------------------------------------ roots

    private fun roots(doc: Document): List<Any> {
        val out = ArrayList<Any>()
        for (s in doc.select(
            "script#__NEXT_DATA__, script#__NUXT_DATA__, script[data-nuxt-data], " +
                "script[type=application/json][id*=next i], script[type=application/json][id*=nuxt i]"
        )) {
            parseJson(s.data())?.let { out.add(unwrap(it)) }
        }
        for (s in doc.select("script:not([src])")) {
            val t = s.data()
            if (t.length < 20 || t.length > 4_000_000) continue
            for (marker in listOf("window.__NUXT__", "__NUXT__", "window.__NEXT_DATA__")) {
                val at = t.indexOf(marker)
                if (at < 0) continue
                val eq = t.indexOf('=', at + marker.length)
                if (eq < 0) continue
                val json = balancedJson(t, eq + 1) ?: continue
                parseJson(json)?.let { out.add(unwrap(it)) }
                break
            }
        }
        return out
    }

    private fun parseJson(t: String): Any? = try {
        val s = t.trim()
        if (s.isEmpty()) null else JSONTokener(s).nextValue()
    } catch (_: Throwable) { null }

    /** The first balanced {…} or […] starting at or after [from], honouring strings. */
    private fun balancedJson(t: String, from: Int): String? {
        var i = from
        while (i < t.length && t[i] != '{' && t[i] != '[') i++
        if (i >= t.length) return null
        val open = t[i]; val close = if (open == '{') '}' else ']'
        var depth = 0; var inStr = false; var esc = false
        for (j in i until t.length) {
            val c = t[j]
            if (inStr) {
                if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false
                continue
            }
            when (c) {
                '"' -> inStr = true
                open -> depth++
                close -> { depth--; if (depth == 0) return t.substring(i, j + 1) }
            }
        }
        return null
    }

    /**
     * Nuxt 3 stores its payload devalue-style: one flat array where objects and
     * arrays hold indexes into the same array instead of the values themselves.
     * Rebuild the real tree; anything else passes through untouched.
     */
    private fun unwrap(root: Any): Any {
        if (root !is JSONArray || root.length() < 2) return root
        val first = root.opt(0)
        val looksDevalue = (first is JSONObject || first is JSONArray) &&
            (1 until minOf(root.length(), 40)).any { root.opt(it) is JSONObject || root.opt(it) is JSONArray }
        if (!looksDevalue) return root
        val memo = HashMap<Int, Any?>()
        fun resolve(idx: Int, depth: Int): Any? {
            if (idx < 0 || idx >= root.length() || depth > 40) return null
            if (memo.containsKey(idx)) return memo[idx]
            val v = root.opt(idx)
            val built: Any? = when (v) {
                is JSONObject -> {
                    val o = JSONObject()
                    memo[idx] = o
                    for (k in v.keys()) {
                        val ref = v.opt(k)
                        o.put(k, if (ref is Number) resolve(ref.toInt(), depth + 1) ?: JSONObject.NULL else ref)
                    }
                    o
                }
                is JSONArray -> {
                    // Typed wrappers like ["ShallowReactive", 3] point at the real value.
                    val tag = v.opt(0)
                    if (tag is String && v.length() == 2 && v.opt(1) is Number &&
                        tag in setOf("ShallowReactive", "Reactive", "Ref", "ShallowRef", "Readonly")
                    ) {
                        resolve((v.opt(1) as Number).toInt(), depth + 1)
                    } else {
                        val a = JSONArray()
                        memo[idx] = a
                        for (i in 0 until v.length()) {
                            val ref = v.opt(i)
                            a.put(if (ref is Number) resolve(ref.toInt(), depth + 1) ?: JSONObject.NULL else ref)
                        }
                        a
                    }
                }
                else -> v
            }
            memo[idx] = built
            return built
        }
        return resolve(0, 0) ?: root
    }

    // ------------------------------------------------------------------ cards

    private fun collectCards(root: Any, base: String, out: MutableMap<String, Card>) {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        fun walk(v: Any?, context: String, depth: Int) {
            if (v == null || depth > 14 || out.size >= 600) return
            when (v) {
                is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i), context, depth + 1)
                is JSONObject -> {
                    if (!seen.add(v)) return
                    cardOf(v, context, base)?.let { c ->
                        val old = out[c.page]
                        out[c.page] = if (old == null) c else old.copy(
                            title = if (old.title.length >= c.title.length) old.title else c.title,
                            thumb = old.thumb.ifEmpty { c.thumb },
                            durationSec = maxOf(old.durationSec, c.durationSec),
                            stream = old.stream.ifEmpty { c.stream },
                        )
                    }
                    for (k in v.keys()) {
                        val child = v.opt(k)
                        if (child is JSONObject || child is JSONArray) walk(child, k, depth + 1)
                    }
                }
            }
        }
        walk(root, "", 0)
    }

    private fun cardOf(o: JSONObject, context: String, base: String): Card? {
        val title = clean(str(o, TITLE_KEYS))
        if (title.length < 3) return null
        val type = o.optString("@type").lowercase() + " " + o.optString("type").lowercase()
        if (NON_VIDEO.any { type.contains(it) }) return null
        val pageRaw = str(o, PAGE_KEYS)
        if (pageRaw.isEmpty() || MEDIA.containsMatchIn(pageRaw) || IMAGE.containsMatchIn(pageRaw)) return null
        val page = Scraper.abs(base, pageRaw)
        if (page.isEmpty() || !page.startsWith("http") || !Scraper.sameSite(page, base)) return null
        if (page.trimEnd('/') == base.trimEnd('/')) return null
        val path = try { URI(page).rawPath ?: "" } catch (_: Throwable) { "" }
        if (path.isEmpty() || path == "/") return null
        if (path.lowercase().split('/', '-', '_').any { it in NON_VIDEO }) return null
        val thumb = Scraper.abs(base, str(o, THUMB_KEYS))
        val dur = durationOf(o)
        val stream = streamOf(o, base)
        // A bare title+link+picture is as often an article or a menu entry as a
        // video. Believe it only with a length, a stream, a video-shaped link,
        // or a parent key that says these are videos.
        val videoLink = Scraper.numericIdOf(page).isNotEmpty() ||
            path.lowercase().split('/').any { it in setOf("video", "videos", "watch", "v", "embed", "movie", "movies", "clip", "clips", "film", "play", "vid") || it.startsWith("video") }
        val evidence = dur > 0 || stream.isNotEmpty() || videoLink || VIDEO_CONTEXT.containsMatchIn(context)
        if (!evidence) return null
        if (thumb.isEmpty() && dur == 0 && stream.isEmpty() && !videoLink) return null
        return Card(page, title, if (IMAGE.containsMatchIn(thumb) || thumb.startsWith("http")) thumb else "", dur, stream)
    }

    // ---------------------------------------------------------------- streams

    private fun collectStreams(root: Any, page: String, out: MutableMap<String, Stream>) {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        fun add(raw: String, height: Int, dur: Int) {
            var u = raw.trim().replace("\\/", "/").replace("\\u0026", "&")
            if (u.startsWith("//")) u = "https:$u"
            u = Scraper.abs(page, u)
            if (u.isEmpty() || !u.startsWith("http") || !MEDIA.containsMatchIn(u)) return
            if (StreamFinder.isAd(u) || StreamFinder.looksPreview(u)) return
            val old = out[u]
            if (old == null) {
                out[u] = Stream(u, page, "Page", durationSec = dur, height = if (height > 0) height else StreamFinder.heightOf(u))
            } else {
                if (height > old.height) old.height = height
                if (dur > old.durationSec) old.durationSec = dur
            }
        }
        fun walk(v: Any?, depth: Int, inheritedDur: Int = 0) {
            if (v == null || depth > 14 || out.size >= 64) return
            when (v) {
                is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i), depth + 1, inheritedDur)
                is JSONObject -> {
                    if (!seen.add(v)) return
                    val height = heightOf(o = v)
                    // The length usually sits on the parent video object, not on
                    // each rendition under it.
                    val dur = durationOf(v).takeIf { it > 0 } ?: inheritedDur
                    for (k in STREAM_KEYS) {
                        when (val s = v.opt(k)) {
                            is String -> add(s, height, dur)
                            is JSONArray -> for (i in 0 until s.length()) {
                                val e = s.opt(i)
                                if (e is String) add(e, height, dur)
                            }
                            is JSONObject -> {
                                val inner = str(s, listOf("url", "src", "file", "href"))
                                if (inner.isNotEmpty()) add(inner, heightOf(s).takeIf { it > 0 } ?: height, dur)
                            }
                        }
                    }
                    // Rendition lists: {"height":1080,"url":"…"} under any key.
                    val anyUrl = str(v, listOf("url", "src", "file"))
                    if (anyUrl.isNotEmpty() && MEDIA.containsMatchIn(anyUrl)) add(anyUrl, height, dur)
                    for (k in v.keys()) {
                        val child = v.opt(k)
                        if (child is JSONObject || child is JSONArray) {
                            // Length inherits only into rendition lists, never into
                            // related/other videos nested under the same object.
                            val inherit = if (Regex("(?i)source|rendition|file|stream|qualit|playback|format|media").containsMatchIn(k)) dur else 0
                            walk(child, depth + 1, inherit)
                        }
                    }
                }
            }
        }
        walk(root, 0)
    }

    // ---------------------------------------------------------------- helpers

    private fun str(o: JSONObject, keys: List<String>): String {
        for (k in keys) {
            when (val v = o.opt(k)) {
                is String -> if (v.isNotBlank()) return v.trim()
                is JSONObject -> {
                    val s = v.optString("url").ifEmpty { v.optString("src") }.ifEmpty { v.optString("href") }
                    if (s.isNotBlank()) return s.trim()
                }
                is JSONArray -> for (i in 0 until v.length()) {
                    val e = v.opt(i)
                    if (e is String && e.isNotBlank()) return e.trim()
                    if (e is JSONObject) {
                        val s = e.optString("url").ifEmpty { e.optString("src") }
                        if (s.isNotBlank()) return s.trim()
                    }
                }
            }
        }
        return ""
    }

    private fun streamOf(o: JSONObject, base: String): String {
        for (k in STREAM_KEYS) {
            val v = o.opt(k)
            val raw = when (v) {
                is String -> v
                is JSONObject -> str(v, listOf("url", "src", "file"))
                is JSONArray -> {
                    var best = ""; var bestH = -1
                    for (i in 0 until v.length()) {
                        val e = v.opt(i)
                        val u = if (e is String) e else if (e is JSONObject) str(e, listOf("url", "src", "file")) else ""
                        val h = if (e is JSONObject) heightOf(e) else StreamFinder.heightOf(u)
                        if (u.isNotEmpty() && MEDIA.containsMatchIn(u) && h >= bestH) { best = u; bestH = h }
                    }
                    best
                }
                else -> ""
            }
            if (raw.isNotBlank() && MEDIA.containsMatchIn(raw) && !StreamFinder.looksPreview(raw) && !StreamFinder.isAd(raw)) {
                val abs = Scraper.abs(base, if (raw.startsWith("//")) "https:$raw" else raw)
                if (abs.startsWith("http")) return abs
            }
        }
        return ""
    }

    private fun durationOf(o: JSONObject): Int {
        for (k in DURATION_KEYS) {
            val d = when (val v = o.opt(k)) {
                is Number -> v.toLong()
                is String -> {
                    val s = v.trim()
                    s.toLongOrNull() ?: Scraper.parseDuration(s).takeIf { it > 0 }?.toLong()
                        ?: Scraper.isoDuration(s).takeIf { it > 0 }?.toLong() ?: 0L
                }
                else -> 0L
            }
            if (d > 0) return if (d > 86400L * 2) (d / 1000).toInt() else d.toInt()
        }
        return 0
    }

    private fun heightOf(o: JSONObject): Int {
        for (k in listOf("height", "quality", "resolution", "label", "name")) {
            val v = o.opt(k) ?: continue
            val n = when (v) {
                is Number -> v.toInt()
                is String -> Regex("""(?i)(2160|1440|1080|720|540|480|360|240)\s*p?""").find(v)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                else -> 0
            }
            if (n in 144..4320) return n
        }
        return 0
    }

    private fun clean(s: String): String =
        Jsoup.parse(s).text().replace(Regex("\\s+"), " ").trim()
}
