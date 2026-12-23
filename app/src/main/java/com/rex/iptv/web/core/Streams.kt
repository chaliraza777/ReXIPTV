/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web.core

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI

data class Stream(
    val url: String,
    val referer: String,
    val source: String,
    var durationSec: Int = 0,
    var height: Int = 0,
    var live: Boolean = false,
    var checked: Boolean = false,
    /** Headers a stream wants beside the referer (yt-dlp gives them). */
    var userAgent: String = "",
    var cookie: String = "",
) {
    val kind: String get() = kindOf(url)
    fun label(): String {
        val sb = StringBuilder(source)
        if (height > 0) sb.append(" • ").append(height).append('p')
        if (durationSec > 0) sb.append(" • ").append(clock(durationSec))
        else if (live) sb.append(" • Live")
        sb.append(" • ").append(kind.uppercase())
        return sb.toString()
    }

    companion object {
        fun kindOf(u: String): String {
            val l = u.lowercase().substringBefore('?')
            return when {
                l.contains(".m3u8") || u.lowercase().contains("m3u8") -> "hls"
                l.endsWith(".mpd") -> "dash"
                l.endsWith(".webm") -> "webm"
                else -> "mp4"
            }
        }

        fun clock(s: Int): String {
            val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
        }
    }
}

/** Finds stream links and player iframes inside a video page's HTML (no network). */
object StreamFinder {
    private val MEDIA_URL = Regex("""(?i)((?:https?:)?//[^\s"'<>\\]+?\.(?:m3u8|mp4|webm|mpd|m4v)(?:\?[^\s"'<>\\]*)?)(?=["'\s<>\\]|$)""")
    private val KEYED_URL = Regex("""(?i)["']?(?:file|src|source|hls|hlsUrl|hls_url|videoUrl|video_url|contentUrl|stream|streamUrl|playlist|mp4|url)["']?\s*[:=]\s*["']((?:https?:)?//[^"']{8,})["']""")
    private val SETTER = Regex("""(?i)set(?:VideoUrl(?:High|Low)?|VideoHLS)\s*\(\s*['"]([^'"]+)['"]""")

    val AD_HOSTS = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com", "adnxs.com",
        "amazon-adsystem.com", "taboola.com", "outbrain.com", "criteo.com", "pubmatic.com", "rubiconproject.com",
        "openx.net", "smartadserver.com", "adsrvr.org", "moatads.com", "adform.net", "popads.net", "popcash.net",
        "propellerads.com", "adsterra.com", "exoclick.com", "exosrv.com", "juicyads.com", "mgid.com", "revcontent.com",
        "adcash.com", "bidvertiser.com", "trafficjunky.net", "trafficstars.com", "tsyndicate.com", "realsrv.com",
        "magsrv.com", "a-ads.com", "hilltopads.net", "clickadu.com", "onclickads.net", "adspyglass.com",
        "imasdk.googleapis.com", "vast", "vpaid", "spotxchange.com", "springserve.com", "aniview.com",
        "jads.co", "twinrdsrv.com", "highperformanceformat.com", "profitablecpmrate.com",
    )
    private val PREVIEW_WORDS = setOf(
        "preview", "previews", "trailer", "trailers", "teaser", "teasers", "thumb", "thumbs", "thumbnail",
        "thumbnails", "sample", "samples", "intro", "promo", "promos", "hover", "mediabook", "vidthumb",
        "preroll", "pre-roll", "ad", "ads", "advert", "adverts", "commercial", "sprite", "sprites", "storyboard",
    )

    /** Extra ad check the app plugs in (downloaded filter lists). */
    @Volatile var extraAd: ((String, String) -> Boolean)? = null

    fun isAd(url: String): Boolean {
        val l = url.lowercase()
        val h = Scraper.host(url)
        if (extraAd?.invoke(h, url) == true) return true
        return AD_HOSTS.any { h.endsWith(it) || (it == "vast" || it == "vpaid") && l.contains("/$it") }
    }

    /** True when the link's own path says it is a preview, thumbnail clip, intro or ad. */
    fun looksPreview(url: String): Boolean {
        val path = try { URI(url.replace(" ", "%20")).rawPath ?: url } catch (_: Throwable) { url }.lowercase()
        val parts = path.split('/', '-', '_', '.').filter { it.isNotEmpty() }
        return parts.any { it in PREVIEW_WORDS }
    }

    fun unescape(s: String): String = s.replace("\\/", "/").replace("\\u0026", "&").replace("\\u002F", "/")
        .replace("&amp;", "&").replace("\\u003d", "=").replace("\\x2f", "/")

    data class Found(val streams: List<Stream>, val iframes: List<String>)

    fun find(html: String, pageUrl: String): Found {
        val streams = LinkedHashMap<String, Stream>()
        val iframes = LinkedHashSet<String>()
        fun add(u0: String, src: String, height: Int = 0, durationSec: Int = 0) {
            var u = unescape(u0.trim())
            if (u.startsWith("//")) u = "https:$u"
            u = Scraper.abs(pageUrl, u)
            if (u.isEmpty() || !u.startsWith("http")) return
            if (isAd(u) || looksPreview(u)) return
            if (Regex("""(?i)\.(jpe?g|png|gif|webp|css|js|svg|ico)(\?|$)""").containsMatchIn(u)) return
            val old = streams[u]
            if (old == null) {
                streams[u] = Stream(u, pageUrl, src, durationSec = durationSec,
                    height = if (height > 0) height else heightOf(u))
            } else {
                if (height > old.height) old.height = height
                if (durationSec > old.durationSec) old.durationSec = durationSec
            }
        }
        val doc = Jsoup.parse(html, pageUrl)

        // Structured data and meta tags.
        for (s in doc.select("script[type=application/ld+json]")) {
            try {
                val t = s.data().trim()
                val list = ArrayList<JSONObject>()
                fun walk(v: Any?) {
                    when (v) {
                        is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i))
                        is JSONObject -> { list.add(v); walk(v.opt("@graph")); walk(v.opt("video")) }
                    }
                }
                walk(if (t.startsWith("[")) JSONArray(t) else JSONObject(t))
                for (o in list) {
                    if (!o.optString("@type").contains("VideoObject")) continue
                    o.optString("contentUrl").takeIf { it.isNotEmpty() }?.let { add(it, "Page") }
                    o.optString("embedUrl").takeIf { it.isNotEmpty() }?.let { iframes.add(Scraper.abs(pageUrl, it)) }
                }
            } catch (_: Throwable) { }
        }
        for (m in doc.select("meta[property~=og:video(:url|:secure_url)?$], meta[name=twitter:player:stream], meta[itemprop=contentUrl]")) {
            val c = m.attr("content")
            if (Stream.kindOf(c) == "hls" || Regex("""(?i)\.(mp4|webm|m3u8|mpd|m4v)""").containsMatchIn(c)) add(c, "Page") else if (c.startsWith("http")) iframes.add(c)
        }
        for (v in doc.select("video[src], video source[src], video[data-src], source[data-src]")) {
            add(v.attr("src").ifEmpty { v.attr("data-src") }, "Page")
        }
        for (f in doc.select("iframe[src], iframe[data-src], iframe[data-lazy-src], [data-embed], [data-video-url]")) {
            val u = Scraper.abs(pageUrl, f.attr("src").ifEmpty { f.attr("data-src") }.ifEmpty { f.attr("data-lazy-src") }.ifEmpty { f.attr("data-embed") }.ifEmpty { f.attr("data-video-url") })
            if (u.startsWith("http") && !isAd(u)) {
                if (Regex("""(?i)\.(mp4|m3u8|webm)""").containsMatchIn(u)) add(u, "Page") else iframes.add(u)
            }
        }

        // Next.js / Nuxt page data: relative and keyed stream links the plain
        // text scan below cannot see, with their heights. Background only.
        try {
            for (s in FrameworkData.streams(doc, pageUrl)) add(s.url, s.source, s.height, s.durationSec)
        } catch (_: Throwable) { }

        // Script text: plain links, player setups, packed players.
        val text = unescape(html) + "\n" + unescape(JsUnpacker.unpackAll(html))
        MEDIA_URL.findAll(text).forEach { add(it.groupValues[1], "Page") }
        KEYED_URL.findAll(text).forEach {
            val u = it.groupValues[1]
            if (Regex("""(?i)(m3u8|\.mp4|\.webm|\.mpd|/hls/|/manifest|master\.txt|index\.txt)""").containsMatchIn(u)) add(u, "Player")
        }
        SETTER.findAll(text).forEach { add(it.groupValues[1], "Player") }
        return Found(streams.values.toList(), iframes.filter { it != pageUrl }.toList())
    }

    /** Height from a link like .../720p.mp4 or _1080.m3u8 (0 when unknown). */
    fun heightOf(url: String): Int {
        val m = Regex("""(?i)(?<![0-9])(2160|1440|1080|720|540|480|360|240)(?:p|_|\.|/|-|$)""").findAll(url).lastOrNull()
        return m?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }
}
