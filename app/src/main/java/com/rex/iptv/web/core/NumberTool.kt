/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web.core

import java.net.URI

/**
 * The number tool for the four-letter sites (abcd.com, bccd.onl, …).
 *
 * On those sites every video lives at the same address shape and only the number
 * after the minus changes: abcd.com/-0872287197041644, abcd.com/-0872287197041650, …
 * The front page often does not list them as normal cards, so this tool reads the
 * page itself (links, JSON, data attributes, escaped script text), pulls out every
 * changing number, and turns each one into a video card for the front grid.
 * Opening those pages then finds the next numbers, and so on.
 */
object NumberTool {

    // A signed long number: the minus is part of the id, leading zeroes stay.
    private const val NUM = """-\d{10,}(?:_\d+)?"""

    private val PATH_ID = Regex("""(?i)(https?://[a-z0-9.-]+)?/($NUM)(?=[/?#"'\\\s<>\]]|$)""")
    private val VIDEO_ID = Regex("""(?i)(?:/video|video)($NUM)(?=[/?#"'\\\s<>\]&]|$)""")
    private val JSON_ID = Regex("""(?i)(?<![a-z_])["']?(?:video[_-]?id|vid|id)["']?\s*[:=]\s*["']?($NUM)["']?""")
    private val DATA_ID = Regex("""(?i)data-(?:video-?id|vid|id)\s*=\s*["']($NUM)["']""")
    private val OID_PAIR = Regex("""(?i)["']?(?:oid|owner[_-]?id)["']?\s*[:=]\s*["']?(-\d{5,})["']?\s*,\s*["']?(?:video[_-]?id|vid|id)["']?\s*[:=]\s*["']?(\d{5,})["']?""")
    private val TITLE = Regex("""(?i)["']?(?:title|name|caption)["']?\s*[:=]\s*["']([^"']{3,120})["']""")
    private val THUMB = Regex("""(?i)["']?(?:thumb(?:nail)?(?:_url)?|poster|image|preview)["']?\s*[:=]\s*["']([^"']+\.(?:jpe?g|png|webp|avif)(?:\?[^"']*)?)["']""")
    private val DUR = Regex("""(?i)["']?(?:duration|length|runtime)["']?\s*[:=]\s*["']?(\d{1,3}:\d{2}(?::\d{2})?|\d{2,6})["']?""")

    private data class Hit(val id: String, val at: Int, val page: String, val enrich: Boolean)

    /** abcd.com / bccd.onl style: a four-letter name, .com or .onl (www/m/sub allowed). */
    fun isFourLetterSite(url: String): Boolean {
        val host = Scraper.host(url)
        val p = host.split('.').filter { it.isNotEmpty() }
        if (p.size < 2) return false
        val tld = p.last()
        val name = p[p.size - 2]
        return (tld == "com" || tld == "onl") && name.length == 4 && name.all { it.isLetter() }
    }

    /** The changing number in an address like /-0872287197041644 (empty when there is none). */
    fun seedId(url: String): String {
        val path = try { URI(url).rawPath ?: "" } catch (_: Exception) { "" }
        Regex("""^/($NUM)/?$""").find(path)?.let { return it.groupValues[1] }
        Regex("""(?i)^/video($NUM)/?$""").find(path)?.let { return it.groupValues[1] }
        return ""
    }

    fun isNumberSite(url: String): Boolean = isFourLetterSite(url) && seedId(url).isNotEmpty()

    /** Same website, new number: keep the site's own address shape, swap only the number. */
    fun pageFor(baseUrl: String, id: String): String {
        val u = try { URI(baseUrl) } catch (_: Exception) { return "" }
        val scheme = u.scheme ?: "https"
        val host = u.host ?: return ""
        val port = if (u.port > 0) ":${u.port}" else ""
        val path = u.rawPath ?: ""
        val shape = when {
            path.startsWith("/video-", true) || path.startsWith("/video", true) && seedId(baseUrl).contains('_') -> "/video$id"
            else -> "/$id"
        }
        return "$scheme://$host$port$shape"
    }

    fun origin(url: String): String {
        val u = try { URI(url) } catch (_: Exception) { return "" }
        val host = u.host ?: return ""
        val port = if (u.port > 0) ":${u.port}" else ""
        return "${u.scheme ?: "https"}://$host$port"
    }

    private fun unescape(s: String): String = s
        .replace("\\/", "/").replace("\\u002f", "/").replace("\\u002F", "/")
        .replace("&amp;", "&").replace("\\\"", "\"").replace("\\'", "'")

    /**
     * Every changing number on the page as a front-grid card, each number once.
     * Title, picture and length are read from the text around the number when the
     * page carries them; a bare number still becomes a card so no video is lost.
     */
    fun cards(html: String, baseUrl: String): List<Card> {
        if (html.isEmpty()) return emptyList()
        val text = unescape(html)
        val found = LinkedHashMap<String, Card>()
        fun put(id: String, at: Int, explicitPage: String = "", enrich: Boolean = false) {
            val cleanId = id.trim()
            if (cleanId.isEmpty()) return
            val page = explicitPage.ifEmpty { pageFor(baseUrl, cleanId) }
            if (page.isEmpty() || !Scraper.sameSite(page, baseUrl)) return
            val key = cleanId.substringBefore('_') + "|" + cleanId.substringAfter('_', "")
            if (found.containsKey(key)) return
            // Only this number's own JSON object may name it; a wide window would
            // give every card the first title/picture on the page.
            val objStart = text.lastIndexOf('{', at)
            val objEnd = text.indexOf('}', at)
            val near = if (!enrich) ""
            else if (objStart >= 0 && objEnd > at && objEnd - objStart < 2500 && at - objStart < 1200)
                text.substring(objStart, objEnd + 1)
            else ""
            val title = TITLE.find(near)?.groupValues?.get(1)
                ?.replace(Regex("""\\u[0-9a-fA-F]{4}""")) { m ->
                    try { m.value.substring(2).toInt(16).toChar().toString() } catch (_: Exception) { "" }
                }?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            val thumbRaw = THUMB.find(near)?.groupValues?.get(1).orEmpty()
            val thumb = if (thumbRaw.isEmpty()) "" else Scraper.abs(baseUrl, thumbRaw)
            val durRaw = DUR.find(near)?.groupValues?.get(1).orEmpty()
            val dur = when {
                durRaw.contains(':') -> Scraper.parseDuration(durRaw)
                else -> durRaw.toIntOrNull()?.takeIf { it in 1..86_400 } ?: 0
            }
            val label = "Video …" + cleanId.removePrefix("-").takeLast(6)
            found[key] = Card(page, title.ifEmpty { label }, thumb, dur)
        }
        val hits = ArrayList<Hit>()
        for (m in PATH_ID.findAll(text)) {
            val hostPart = m.groupValues[1]
            if (hostPart.isNotEmpty() && !Scraper.sameSite(hostPart + "/", baseUrl)) continue
            hits.add(Hit(m.groupValues[2], m.range.first, "", false))
        }
        for (m in VIDEO_ID.findAll(text)) {
            val id = m.groupValues[1]
            // /video-123_456 keeps its own shape; a plain /-number site keeps /-number.
            hits.add(Hit(id, m.range.first, if (id.contains('_')) origin(baseUrl) + "/video" + id else "", false))
        }
        for (m in DATA_ID.findAll(text)) hits.add(Hit(m.groupValues[1], m.range.first, "", true))
        for (m in JSON_ID.findAll(text)) hits.add(Hit(m.groupValues[1], m.range.first, "", true))
        for (m in OID_PAIR.findAll(text)) {
            val id = m.groupValues[1] + "_" + m.groupValues[2]
            hits.add(Hit(id, m.range.first, origin(baseUrl) + "/video" + id, true))
        }
        // Front order is the page's own order, each changing number once.
        for (h in hits.sortedBy { it.at }) put(h.id, h.at, h.page, h.enrich)
        return found.values.toList()
    }

    /** Just the numbers, in the order the page shows them. */
    fun ids(html: String, baseUrl: String): List<String> =
        cards(html, baseUrl).map { seedId(it.page) }.filter { it.isNotEmpty() }.distinct()
}
