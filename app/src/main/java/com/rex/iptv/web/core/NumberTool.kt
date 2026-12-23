/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web.core

import org.json.JSONArray
import org.json.JSONObject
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

    /** No name yet, only the number ("Video …041644"). */
    fun isBare(title: String): Boolean = title.isBlank() || title.startsWith("Video …")

    /** abcd.com / bccd.onl style: a four-letter name, .com or .onl (www/m/sub allowed). */
    fun isFourLetterSite(url: String): Boolean {
        val host = Scraper.host(url)
        val p = host.split('.').filter { it.isNotEmpty() }
        if (p.size < 2) return false
        val tld = p.last()
        val name = p[p.size - 2]
        return (tld == "com" || tld == "onl") && name.length == 4 && name.all { it.isLetter() }
    }

    /** Any site whose page links three or more long signed numbers works the same way as the four-letter ones. */
    fun looksNumbered(html: String, baseUrl: String): Boolean =
        isFourLetterSite(baseUrl) || PATH_ID.findAll(unescape(html)).filter { val h = it.groupValues[1]; h.isEmpty() || Scraper.sameSite("$h/", baseUrl) }
            .map { it.groupValues[2] }.distinct().take(3).count() >= 3

    /** The changing number in an address like /-0872287197041644 (empty when there is none). */
    fun seedId(url: String): String {
        val path = try { URI(url).rawPath ?: "" } catch (_: Throwable) { "" }
        Regex("""^/($NUM)(?:/[^/]*)?/?$""").find(path)?.let { return it.groupValues[1] }
        Regex("""(?i)^/video($NUM)/?$""").find(path)?.let { return it.groupValues[1] }
        return ""
    }

    /** One key per numbered video: /-0872…44, /-872…44?x=1 and /-0872…44/title are the same one ("" when not numbered). */
    fun videoKey(url: String): String {
        val id = seedId(url); if (id.isEmpty()) return ""
        return Scraper.host(url) + "/#" + id.removePrefix("-").trimStart('0')
    }

    fun isNumberSite(url: String): Boolean = isFourLetterSite(url) && seedId(url).isNotEmpty()

    /** Same website, new number: keep the site's own address shape, swap only the number. */
    fun pageFor(baseUrl: String, id: String): String {
        val u = try { URI(baseUrl) } catch (_: Throwable) { return "" }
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
        val u = try { URI(url) } catch (_: Throwable) { return "" }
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
                    try { m.value.substring(2).toInt(16).toChar().toString() } catch (_: Throwable) { "" }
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

    // ---- numbers in the site's own list answers ----

    /**
     * How a site turns the number in its list answers into a page: "id": 872287197041644 → /-0872287197041644.
     * Learned from videos the page itself linked, so nothing about any site is built in.
     */
    class Spec(val key: String, val origin: String, val prefix: String, val pad: Int, val thumbBefore: String, val thumbAfter: String) {
        fun page(digits: String): String = origin + "/" + prefix + (if (pad > 0) digits.padStart(pad, '0') else digits)
    }

    private val PAGE_PARTS = Regex("""^/(-?)(0*)([1-9]\d{7,})(?:/[^/]*)?/?$""")
    private fun digitsOf(v: Any?): String = when (v) {
        is Number -> v.toString().takeIf { it.matches(Regex("""-?\d{8,}""")) }?.removePrefix("-").orEmpty()
        is String -> v.takeIf { it.length < 30 && it.matches(Regex("""-?0*[1-9]\d{7,}""")) }?.removePrefix("-")?.trimStart('0').orEmpty()
        else -> ""
    }

    /** Which key of [json] holds the numbers of the videos already known ([known] from the page's links). */
    fun learn(json: Any?, known: List<Card>): Spec? {
        class P(val sign: String, val zeros: String, val digits: String, val card: Card)
        val parts = known.mapNotNull { c ->
            val u = try { URI(c.page) } catch (_: Throwable) { return@mapNotNull null }
            PAGE_PARTS.find(u.rawPath ?: "")?.let { P(it.groupValues[1], it.groupValues[2], it.groupValues[3], c) }
        }
        if (parts.size < 2) return null
        val byDigits = parts.associateBy { it.digits }
        val hits = HashMap<String, HashSet<String>>()
        fun walk(x: Any?, depth: Int) {
            if (depth > 10) return
            when (x) {
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i), depth + 1)
                is JSONObject -> for (k in x.keys()) { val v = x.opt(k)
                    if (v is JSONObject || v is JSONArray) walk(v, depth + 1)
                    else { val d = digitsOf(v); if (d.isNotEmpty() && d in byDigits) hits.getOrPut(k) { HashSet() }.add(d) } }
            }
        }
        walk(json, 0)
        val key = hits.maxByOrNull { it.value.size }?.takeIf { it.value.size >= 2 }?.key ?: return null
        val fronts = parts.map { it.sign + it.zeros }.toSet()
        val lens = parts.map { it.zeros.length + it.digits.length }.toSet()
        val (prefix, pad) = if (fronts.size == 1) fronts.first() to 0 else if (lens.size == 1) parts[0].sign to lens.first() else return null
        // pictures whose address carries the number too
        var before = ""; var after = ""
        val th = parts.mapNotNull { p -> p.card.thumb.indexOf(p.digits).takeIf { it > 0 }?.let { p.card.thumb.substring(0, it) to p.card.thumb.substring(it + p.digits.length) } }
        th.groupingBy { it }.eachCount().maxByOrNull { it.value }?.takeIf { it.value >= 2 }?.key?.let { before = it.first; after = it.second }
        return Spec(key, origin(parts[0].card.page), prefix, pad, before, after)
    }

    private val T_KEY = Regex("""(?i)(^|_|[a-z])(title|name|caption|headline)$""")
    private val D_KEY = Regex("""(?i)(^|_|[a-z])(duration|length|runtime)(_?(sec|seconds|s))?$""")
    private val I_KEY = Regex("""(?i)thumb|poster|preview|image|cover|picture|screenshot""")
    private val I_URL = Regex("""(?i)^(https?:)?//?[^\s]+\.(jpe?g|png|webp|avif)(\?|$)""")

    /** Cards from a list answer, using what [learn] found. One card per list entry that holds one number. */
    fun cardsFromJson(json: Any?, s: Spec): List<Card> {
        val out = LinkedHashMap<String, Card>()
        fun ids(x: Any?, depth: Int, into: MutableSet<String>) {
            if (depth > 8 || into.size > 1) return
            when (x) {
                is JSONArray -> for (i in 0 until x.length()) ids(x.opt(i), depth + 1, into)
                is JSONObject -> { digitsOf(x.opt(s.key)).takeIf { it.isNotEmpty() }?.let { into.add(it) }; for (k in x.keys()) ids(x.opt(k), depth + 1, into) }
            }
        }
        fun card(o: JSONObject, id: String) {
            var title = ""; var dur = 0; var thumb = ""
            var level: List<Any> = listOf(o)
            for (d in 0 until 7) {
                val next = ArrayList<Any>()
                for (x in level) when (x) {
                    is JSONArray -> for (i in 0 until minOf(x.length(), 40)) x.opt(i)?.let { if (it is JSONObject || it is JSONArray) next.add(it) }
                    is JSONObject -> for (k in x.keys()) { val v = x.opt(k)
                        if (v is JSONObject || v is JSONArray) { next.add(v)
                            if (v is JSONArray && thumb.isEmpty() && I_KEY.containsMatchIn(k)) (v.opt(0) as? String)?.takeIf { I_URL.containsMatchIn(it) }?.let { thumb = it }
                            continue }
                        if (title.isEmpty() && v is String && v.length in 3..300 && !v.startsWith("http") && T_KEY.containsMatchIn(k)) title = v
                        if (dur == 0 && D_KEY.containsMatchIn(k)) dur = when (v) { is Number -> v.toInt(); is String -> v.toIntOrNull() ?: Scraper.parseDuration(v); else -> 0 }
                        if (thumb.isEmpty() && v is String && I_KEY.containsMatchIn(k) && I_URL.containsMatchIn(v)) thumb = v }
                }
                level = next
            }
            if (dur > 172_800) dur /= 1000
            if (thumb.isEmpty() && s.thumbBefore.isNotEmpty()) thumb = s.thumbBefore + id + s.thumbAfter
            val page = s.page(id)
            out.putIfAbsent(page, Card(page, org.jsoup.Jsoup.parse(title).text().trim().ifEmpty { "Video …" + id.takeLast(6) }, if (thumb.isEmpty()) "" else Scraper.abs(s.origin + "/", thumb), maxOf(0, dur)))
        }
        fun walk(x: Any?, depth: Int) {
            if (depth > 10) return
            when (x) {
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i), depth + 1)
                is JSONObject -> {
                    val f = LinkedHashSet<String>(); ids(x, 0, f)
                    if (f.size == 1) card(x, f.first()) else if (f.size > 1) for (k in x.keys()) walk(x.opt(k), depth + 1)
                }
            }
        }
        walk(json, 0)
        return out.values.toList()
    }

    /**
     * A stream address of such a site names its video: …/872287197041644.mp4.m3u8 → its page /-0872287197041644
     * ([prefix] as learned from the site's links). The page gives a fresh link when this one has expired.
     */
    fun pageForStream(stream: String, prefix: String = "-0"): String {
        val u = try { URI(stream.substringBefore('#')) } catch (_: Throwable) { return "" }
        val d = Regex("""/(\d{10,})\.(?:mp4|m3u8|webm|mpd)[^/]*$""").find(u.rawPath ?: "")?.groupValues?.get(1) ?: return ""
        val p = Scraper.host(stream).split('.')
        if (p.size < 2) return ""
        val root = if (p.size > 2 && p[p.size - 2].length <= 3 && p.last().length == 2) p.takeLast(3) else p.takeLast(2)
        return "${u.scheme}://${root.joinToString(".")}/$prefix$d"
    }

    /** "-0" for a site whose pages look like /-0872287197041644 (empty when the cards are not numbered). */
    fun prefixOf(cards: List<Card>): String {
        val f = cards.mapNotNull { c -> PAGE_PARTS.find(try { URI(c.page).rawPath ?: "" } catch (_: Throwable) { "" })?.let { it.groupValues[1] + it.groupValues[2] } }
        return f.groupingBy { it }.eachCount().maxByOrNull { it.value }?.takeIf { it.value >= 2 }?.key.orEmpty()
    }

    /** Just the numbers, in the order the page shows them. */
    fun ids(html: String, baseUrl: String): List<String> =
        cards(html, baseUrl).map { seedId(it.page) }.filter { it.isNotEmpty() }.distinct()
}
