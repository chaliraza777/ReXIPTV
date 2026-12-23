/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web.core

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URI

/**
 * The deep finder's readers (no network here):
 * the site's own maps (robots.txt, sitemaps, video sitemaps, RSS/Atom feeds),
 * "load more" answers (JSON or HTML pieces), and the next address of such an API.
 */
object Deep {
    data class MapResult(val cards: List<Card>, val pages: List<String>, val children: List<String>)

    fun root(u: String): String = try { URI(u).let { "${it.scheme}://${it.host}" } } catch (_: Exception) { u.trimEnd('/') }

    /** Sitemap addresses named in robots.txt. */
    fun sitemapsFromRobots(robots: String, base: String): List<String> =
        robots.lines().mapNotNull { l -> Regex("""(?i)^\s*sitemap:\s*(\S+)""").find(l)?.groupValues?.get(1) }
            .map { Scraper.abs(base, it) }.filter { it.startsWith("http") && Scraper.sameSite(it, base) }.distinct()

    /** The usual places when robots.txt names none. */
    fun sitemapGuesses(base: String): List<String> {
        val r = root(base)
        return listOf("/video-sitemap.xml", "/sitemap-video.xml", "/sitemap_video.xml", "/sitemap.xml", "/sitemap_index.xml", "/wp-sitemap.xml").map { r + it }
    }

    /** RSS / Atom feeds the page links to, then the usual places. */
    fun feeds(html: String?, base: String): List<String> {
        val out = LinkedHashSet<String>()
        if (html != null) try {
            Jsoup.parse(html, base).select("link[rel=alternate][type~=(?i)rss|atom]").forEach {
                val u = Scraper.abs(base, it.attr("href")); if (u.startsWith("http") && Scraper.sameSite(u, base)) out.add(u)
            }
        } catch (_: Exception) { }
        val r = root(base)
        out.add("$r/feed"); out.add("$r/rss"); out.add("$r/feed.xml"); out.add("$r/rss.xml")
        return out.toList().take(5)
    }

    /**
     * Reads a sitemap or a sitemap index. Video sitemap entries become cards (title, picture, length).
     * Plain entries come back as pages (addresses only), and an index gives its child sitemaps,
     * video ones first.
     */
    fun sitemap(xml: String, base: String): MapResult {
        val doc = try { Jsoup.parse(xml, base, Parser.xmlParser()) } catch (_: Exception) { return MapResult(emptyList(), emptyList(), emptyList()) }
        val children = doc.select("sitemapindex > sitemap > loc").map { it.text().trim() }
            .filter { it.startsWith("http") && Scraper.sameSite(it, base) }
            .sortedByDescending { c -> val l = c.lowercase(); (if (l.contains("video")) 4 else 0) + (if (l.contains("post") || l.contains("movie") || l.contains("clip")) 1 else 0) - (if (Regex("(tag|categor|author|page|user|image)").containsMatchIn(l)) 3 else 0) }
        val cards = ArrayList<Card>(); val pages = ArrayList<String>()
        for (u in doc.select("urlset > url")) {
            val loc = u.selectFirst("loc")?.text()?.trim().orEmpty()
            if (!loc.startsWith("http") || !Scraper.sameSite(loc, base)) continue
            val v = u.getElementsByTag("video:video").firstOrNull()
            if (v != null) {
                val title = v.getElementsByTag("video:title").firstOrNull()?.text()?.trim().orEmpty()
                val thumb = v.getElementsByTag("video:thumbnail_loc").firstOrNull()?.text()?.trim().orEmpty()
                val dur = v.getElementsByTag("video:duration").firstOrNull()?.text()?.trim()?.toIntOrNull() ?: 0
                cards.add(Card(loc, title.ifEmpty { slugTitle(loc) }, thumb, dur))
            } else pages.add(loc)
        }
        return MapResult(cards, pages, children)
    }

    /** RSS 2.0 / Atom items with a picture become cards. */
    fun feed(xml: String, base: String): List<Card> {
        val doc = try { Jsoup.parse(xml, base, Parser.xmlParser()) } catch (_: Exception) { return emptyList() }
        val out = ArrayList<Card>()
        val items = doc.select("item").ifEmpty { doc.select("entry") }
        for (it in items) {
            var link = it.selectFirst("link")?.let { l -> l.attr("href").ifEmpty { l.text() } }?.trim().orEmpty()
            if (link.isEmpty()) link = it.selectFirst("guid")?.text()?.trim().orEmpty()
            if (!link.startsWith("http") || !Scraper.sameSite(link, base)) continue
            val title = it.selectFirst("title")?.text()?.trim().orEmpty()
            var thumb = it.getElementsByTag("media:thumbnail").firstOrNull()?.attr("url").orEmpty()
            if (thumb.isEmpty()) thumb = it.getElementsByTag("media:content").firstOrNull { m -> m.attr("medium") == "image" || m.attr("type").startsWith("image") }?.attr("url").orEmpty()
            if (thumb.isEmpty()) thumb = it.select("enclosure[type^=image]").firstOrNull()?.attr("url").orEmpty()
            if (thumb.isEmpty()) {
                val desc = (it.selectFirst("description") ?: it.selectFirst("content") ?: it.getElementsByTag("content:encoded").firstOrNull())?.text().orEmpty()
                thumb = Regex("""<img[^>]+src=["']([^"']+)""", RegexOption.IGNORE_CASE).find(desc)?.groupValues?.get(1).orEmpty()
            }
            val dur = it.getElementsByTag("media:content").firstOrNull()?.attr("duration")?.toIntOrNull()
                ?: it.getElementsByTag("itunes:duration").firstOrNull()?.text()?.let { d -> Scraper.parseDuration(d) } ?: 0
            if (thumb.isEmpty()) continue
            out.add(Card(link, title.ifEmpty { slugTitle(link) }, Scraper.abs(link, thumb), dur))
        }
        return out
    }

    /** A video page's own card: og/twitter tags and JSON-LD (for sitemap pages without pictures). */
    fun pageCard(html: String, pageUrl: String): Card? {
        val doc = try { Jsoup.parse(html, pageUrl) } catch (_: Exception) { return null }
        fun meta(p: String) = (doc.selectFirst("meta[property=$p]") ?: doc.selectFirst("meta[name=$p]"))?.attr("content")?.trim().orEmpty()
        var thumb = meta("og:image").ifEmpty { meta("twitter:image") }
        var title = meta("og:title").ifEmpty { doc.title().trim() }
        var dur = meta("video:duration").toIntOrNull() ?: meta("og:video:duration").toIntOrNull() ?: 0
        val type = meta("og:type").lowercase()
        var isVideo = type.startsWith("video") || meta("og:video").isNotEmpty() || meta("og:video:url").isNotEmpty() || doc.selectFirst("video") != null
        for (s in doc.select("script[type=application/ld+json]")) {
            try {
                val j = org.json.JSONTokener(s.data()).nextValue()
                val objs = ArrayList<JSONObject>()
                fun walk(x: Any?) {
                    when (x) {
                        is JSONObject -> { objs.add(x); x.keys().forEach { k -> walk(x.opt(k)) } }
                        is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
                    }
                }
                walk(j)
                val v = objs.firstOrNull { it.optString("@type").equals("VideoObject", true) } ?: continue
                isVideo = true
                if (title.isEmpty()) title = v.optString("name")
                if (thumb.isEmpty()) thumb = v.opt("thumbnailUrl").let { t -> if (t is JSONArray) t.optString(0) else t?.toString().orEmpty() }
                if (dur == 0) dur = Scraper.isoDuration(v.optString("duration"))
            } catch (_: Exception) { }
        }
        if (!isVideo || thumb.isEmpty()) return null
        return Card(pageUrl, title.ifEmpty { slugTitle(pageUrl) }, Scraper.abs(pageUrl, thumb), dur)
    }

    private fun isMedia(u: String) = Regex("""(?i)\.(mp4|m3u8|mpd|webm|jpe?g|png|gif|webp)(\?|$)""").containsMatchIn(u)

    fun slugTitle(u: String): String {
        val seg = try { URI(u).path.trimEnd('/').substringAfterLast('/') } catch (_: Exception) { "" }
        val t = seg.substringBeforeLast('.').replace(Regex("[-_+]+"), " ").replace(Regex("""\b\d{5,}\b"""), "").trim()
        return t.replaceFirstChar { it.uppercase() }.ifEmpty { "Video" }
    }

    private val URL_KEYS = listOf("url", "link", "href", "permalink", "page_url", "pageUrl", "video_url", "videoUrl", "share_url", "canonical", "uri", "slug", "path")
    private val THUMB_KEYS = listOf("thumb", "thumbnail", "thumb_url", "thumbUrl", "thumbnail_url", "thumbnailUrl", "image", "img", "poster", "preview", "cover", "picture", "screenshot", "default_thumb", "main_thumb")
    private val TITLE_KEYS = listOf("title", "name", "caption", "headline", "video_title")
    private val DUR_KEYS = listOf("duration", "length", "duration_sec", "durationSec", "lengthSeconds", "length_sec", "time")

    /**
     * Cards from a "load more" answer: HTML pieces inside JSON ({"html": "..."}), plain HTML,
     * or JSON lists of objects that have a same-site link, a picture and a title.
     */
    fun cardsFromAnswer(body: String, base: String): List<Card> {
        val t = body.trim()
        if (t.startsWith("<")) return Scraper.parseListing(t, base)
        val j = try { org.json.JSONTokener(t).nextValue() } catch (_: Exception) { return emptyList() }
        val out = LinkedHashMap<String, Card>()
        fun str(o: JSONObject, keys: List<String>): String {
            for (k in keys) { val v = o.opt(k); when (v) {
                is String -> if (v.isNotBlank()) return v
                is JSONObject -> { val s = v.optString("url").ifEmpty { v.optString("src") }; if (s.isNotBlank()) return s }
                is JSONArray -> { val f = v.opt(0); if (f is String && f.isNotBlank()) return f; if (f is JSONObject) { val s = f.optString("url").ifEmpty { f.optString("src") }; if (s.isNotBlank()) return s } }
            } }
            return ""
        }
        fun walk(x: Any?, depth: Int) {
            if (depth > 8) return
            when (x) {
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i), depth + 1)
                is JSONObject -> {
                    val link = str(x, URL_KEYS); val thumb = str(x, THUMB_KEYS); val title = str(x, TITLE_KEYS)
                    if (link.isNotEmpty() && thumb.isNotEmpty() && title.isNotEmpty()) {
                        val page = Scraper.abs(base, if (!link.startsWith("http") && !link.startsWith("/") && !link.contains('/')) "/$link" else link)
                        if (page.startsWith("http") && Scraper.sameSite(page, base) && !isMedia(page)) {
                            var d = 0
                            for (k in DUR_KEYS) { val v = x.opt(k); d = when (v) { is Number -> v.toInt(); is String -> v.toIntOrNull() ?: Scraper.parseDuration(v).takeIf { it > 0 } ?: Scraper.isoDuration(v); else -> 0 }; if (d > 0) break }
                            if (d > 86400 * 2) d /= 1000 // milliseconds
                            out.putIfAbsent(page, Card(page, Jsoup.parse(title).text().trim(), Scraper.abs(base, thumb), d))
                        }
                    }
                    for (k in x.keys()) {
                        val v = x.opt(k)
                        if (v is String && v.length > 200 && v.contains("<a") && v.contains("href")) Scraper.parseListing(v, base).forEach { c -> out.putIfAbsent(c.page, c) }
                        else if (v is JSONObject || v is JSONArray) walk(v, depth + 1)
                    }
                }
            }
        }
        walk(j, 0)
        // A Next/Nuxt data answer carries the same hidden list as the page data.
        try {
            for (c in FrameworkData.cardsFromJson(j, base)) {
                val old = out[c.page]
                out[c.page] = if (old == null) c else old.copy(
                    title = if (old.title.length >= c.title.length) old.title else c.title,
                    thumb = old.thumb.ifEmpty { c.thumb },
                    durationSec = maxOf(old.durationSec, c.durationSec),
                    stream = old.stream.ifEmpty { c.stream },
                )
            }
        } catch (_: Exception) { }
        return out.values.toList()
    }

    private val PAGE_Q = Regex("""([?&](?:page|p|pg|paged|pagenum|page_num|pageNumber|pn)=)(\d+)""", RegexOption.IGNORE_CASE)
    private val OFFSET_Q = Regex("""([?&](?:offset|start|from|skip|begin|cursor_offset)=)(\d+)""", RegexOption.IGNORE_CASE)

    /** Is this request worth trying as the page's "load more" address? */
    fun looksApi(u: String, pageUrl: String): Boolean {
        if (!u.startsWith("http") || !Scraper.sameSite(u, pageUrl)) return false
        val l = u.lowercase().substringBefore('#')
        val path = l.substringBefore('?')
        if (Regex("""\.(css|js|mjs|png|jpe?g|gif|webp|svg|ico|woff2?|ttf|otf|mp4|m3u8|ts|m4s|mpd|webm|mp3|vtt|map)$""").containsMatchIn(path)) return false
        if (l.contains("analytics") || l.contains("/collect") || l.contains("beacon") || l.contains("pixel") || l.contains("/log") || l.contains("track")) return false
        val hasPage = PAGE_Q.containsMatchIn(l) || OFFSET_Q.containsMatchIn(l) || Regex("""/page/\d+""").containsMatchIn(l)
        val apiish = path.contains("/api/") || path.contains("ajax") || path.contains("load") || path.contains("more") || path.endsWith(".json") ||
            path.contains("graphql") || path.contains("/wp-json/") || l.contains("action=") || path.contains("list") || path.contains("feed")
        return hasPage && (apiish || l != pageUrl.lowercase())
    }

    /** A list request to another host than the page's own (many sites keep their lists on an API host). */
    fun looksOtherApi(u: String, pageUrl: String): Boolean {
        if (!u.startsWith("http") || Scraper.sameSite(u, pageUrl)) return false
        val l = u.lowercase().substringBefore('#'); val path = l.substringBefore('?')
        if (Regex("""\.(css|js|mjs|png|jpe?g|gif|webp|svg|ico|woff2?|ttf|otf|mp4|m3u8|ts|m4s|mpd|webm|mp3|vtt|map)$""").containsMatchIn(path)) return false
        if (listOf("analytics", "/collect", "beacon", "pixel", "/log", "track", "banner", "/ads").any { l.contains(it) }) return false
        return PAGE_Q.containsMatchIn(l) || OFFSET_Q.containsMatchIn(l)
    }

    /** The next address of a paged API: page=3 → 4, offset=24 → 48 (by [step] items), /page/3 → /page/4. */
    fun nextApi(u: String, step: Int): String? {
        PAGE_Q.find(u)?.let { m -> return u.replaceRange(m.range, m.groupValues[1] + (m.groupValues[2].toLong() + 1)) }
        OFFSET_Q.find(u)?.let { m -> return u.replaceRange(m.range, m.groupValues[1] + (m.groupValues[2].toLong() + maxOf(1, step))) }
        Regex("""/page/(\d+)""").find(u)?.let { m -> return u.replaceRange(m.range, "/page/" + (m.groupValues[1].toLong() + 1)) }
        return null
    }
}
