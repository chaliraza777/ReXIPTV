/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web.core

import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/** One page of a site read through its own public API. [next] is the cursor for the next page, empty at the end. */
class ApiPage(val cards: List<Card>, val next: String)

/**
 * Sites that have a public API for their videos, so the grid does not depend on the page layout:
 * Dailymotion (its public REST API, no key) and Reddit (the public .json of a subreddit).
 */
interface Provider {
    fun handles(url: String): Boolean
    fun categories(siteUrl: String): List<Scraper.Category>
    /** [listUrl] is the site address, or a category's address from [categories]. */
    fun page(net: Net, listUrl: String, cursor: String): ApiPage
    fun search(net: Net, siteUrl: String, query: String, cursor: String): ApiPage
    /** The stream of one video, when the API gives it directly (null: find it the usual way). */
    fun stream(net: Net, card: Card): Stream? = null

    companion object {
        val all: List<Provider> = listOf(Dailymotion, Reddit)
        fun of(url: String): Provider? = all.firstOrNull { it.handles(url) }
    }
}

object Dailymotion : Provider {
    private const val API = "https://api.dailymotion.com"
    private const val FIELDS = "id,title,duration,thumbnail_480_url,thumbnail_360_url,url,allow_embed,private,mode"
    private val CHANNELS = listOf(
        "news" to "News", "sport" to "Sport", "music" to "Music", "fun" to "Funny", "tv" to "TV", "videogames" to "Gaming",
        "auto" to "Cars", "animals" to "Animals", "kids" to "Kids", "people" to "People", "lifestyle" to "Lifestyle",
        "tech" to "Tech", "travel" to "Travel", "shortfilms" to "Short films", "creation" to "Creative", "school" to "Learning",
    )

    override fun handles(url: String) = Scraper.host(url).let { it == "dailymotion.com" || it.endsWith(".dailymotion.com") || it == "dai.ly" }

    override fun categories(siteUrl: String) =
        listOf(Scraper.Category("Latest", "https://www.dailymotion.com/?rex=recent"), Scraper.Category("Trending", "https://www.dailymotion.com/?rex=trending")) +
            CHANNELS.map { (id, name) -> Scraper.Category(name, "https://www.dailymotion.com/?rex=channel&c=$id") }

    /** API address for a Dailymotion page: home, a channel chip, a user page, a playlist. */
    fun apiUrl(listUrl: String, page: Int, search: String? = null): String {
        val base = "fields=$FIELDS&limit=48&page=$page&family_filter=false"
        if (search != null) return "$API/videos?$base&search=${URLEncoder.encode(search, "UTF-8")}&sort=relevance"
        val u = try { URI(listUrl) } catch (_: Throwable) { null }
        val q = u?.rawQuery.orEmpty()
        val path = u?.rawPath.orEmpty().trim('/')
        return when {
            q.contains("rex=channel") -> "$API/videos?$base&channel=" + q.substringAfter("c=").substringBefore('&') + "&sort=recent"
            q.contains("rex=trending") -> "$API/videos?$base&sort=trending"
            path.startsWith("playlist/") -> "$API/playlist/" + path.substringAfter("playlist/").substringBefore('/') + "/videos?$base"
            path.isNotEmpty() && !path.startsWith("video") && !path.contains('/') -> "$API/user/$path/videos?$base&sort=recent"
            else -> "$API/videos?$base&sort=recent"
        }
    }

    fun parse(json: String): ApiPage {
        val o = JSONObject(json)
        val list = o.optJSONArray("list")
        val cards = ArrayList<Card>()
        if (list != null) for (i in 0 until list.length()) {
            val v = list.optJSONObject(i) ?: continue
            if (v.optBoolean("private") || v.optString("mode") == "live" && v.optInt("duration") == 0) continue
            val id = v.optString("id"); if (id.isEmpty()) continue
            cards.add(Card("https://www.dailymotion.com/video/$id", v.optString("title"),
                v.optString("thumbnail_480_url").ifEmpty { v.optString("thumbnail_360_url") }, v.optInt("duration")))
        }
        val next = if (o.optBoolean("has_more")) (o.optInt("page", 1) + 1).toString() else ""
        return ApiPage(cards, next)
    }

    override fun page(net: Net, listUrl: String, cursor: String): ApiPage {
        val p = net.get(apiUrl(listUrl, cursor.toIntOrNull() ?: 1), null, mapOf("Accept" to "application/json"))
        return parse(p.body)
    }

    override fun search(net: Net, siteUrl: String, query: String, cursor: String): ApiPage {
        val p = net.get(apiUrl(siteUrl, cursor.toIntOrNull() ?: 1, query), null, mapOf("Accept" to "application/json"))
        return parse(p.body)
    }

    fun videoId(url: String): String =
        Regex("""(?:/video/|dai\.ly/|/embed/video/)([a-z0-9]+)""", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1).orEmpty()

    /** Dailymotion's own player data gives an HLS address with every quality. */
    override fun stream(net: Net, card: Card): Stream? {
        val id = videoId(card.page); if (id.isEmpty()) return null
        val p = net.get("https://www.dailymotion.com/player/metadata/video/$id", "https://www.dailymotion.com/", mapOf("Accept" to "application/json"))
        val o = JSONObject(p.body)
        val auto = o.optJSONObject("qualities")?.optJSONArray("auto") ?: return null
        for (i in 0 until auto.length()) {
            val u = auto.optJSONObject(i)?.optString("url").orEmpty()
            if (u.isNotEmpty()) return Stream(u, "https://www.dailymotion.com/", "Dailymotion", durationSec = o.optInt("duration", card.durationSec), checked = true)
        }
        return null
    }
}

object Reddit : Provider {
    private val VIDEO_HOSTS = listOf("v.redd.it", "youtube.com", "youtu.be", "streamable.com", "redgifs.com", "gfycat.com", "imgur.com", "i.imgur.com",
        "vimeo.com", "dailymotion.com", "twitch.tv", "clips.twitch.tv", "tiktok.com", "x.com", "twitter.com", "rumble.com")

    override fun handles(url: String) = Scraper.host(url).let { it == "reddit.com" || it.endsWith(".reddit.com") || it == "old.reddit.com" }

    private fun sub(url: String): String {
        val path = try { URI(url).rawPath.orEmpty() } catch (_: Throwable) { "" }
        return Regex("""/(r|user|u)/([^/]+)""").find(path)?.let { "/${it.groupValues[1]}/${it.groupValues[2]}" } ?: "/r/videos"
    }

    override fun categories(siteUrl: String): List<Scraper.Category> {
        val s = sub(siteUrl)
        return listOf("hot" to "Hot", "new" to "New", "top&t=week" to "Top week", "top&t=all" to "Top all", "rising" to "Rising")
            .map { (k, n) -> Scraper.Category(n, "https://www.reddit.com$s/?rex=$k") }
    }

    fun apiUrl(listUrl: String, after: String, search: String? = null): String {
        val s = sub(listUrl)
        val q = try { URI(listUrl).rawQuery.orEmpty() } catch (_: Throwable) { "" }
        val sortRaw = q.substringAfter("rex=", "hot").ifEmpty { "hot" }
        val sort = sortRaw.substringBefore('&')
        val t = if (sortRaw.contains("t=")) "&t=" + sortRaw.substringAfter("t=").substringBefore('&') else ""
        val a = if (after.isNotEmpty()) "&after=$after" else ""
        if (search != null) return "https://www.reddit.com$s/search.json?q=${URLEncoder.encode(search, "UTF-8")}&restrict_sr=1&sort=relevance&limit=100&raw_json=1$a"
        return "https://www.reddit.com$s/$sort.json?limit=100&raw_json=1$t$a"
    }

    fun parse(json: String): ApiPage {
        val data = JSONObject(json).optJSONObject("data") ?: return ApiPage(emptyList(), "")
        val kids = data.optJSONArray("children")
        val cards = ArrayList<Card>()
        if (kids != null) for (i in 0 until kids.length()) {
            val d = kids.optJSONObject(i)?.optJSONObject("data") ?: continue
            if (d.optBoolean("is_self")) continue
            val title = d.optString("title")
            val page = "https://www.reddit.com" + d.optString("permalink")
            val rv = d.optJSONObject("secure_media")?.optJSONObject("reddit_video") ?: d.optJSONObject("media")?.optJSONObject("reddit_video")
                ?: d.optJSONObject("preview")?.optJSONObject("reddit_video_preview")
            val thumb = d.optJSONObject("preview")?.optJSONArray("images")?.optJSONObject(0)?.optJSONObject("source")?.optString("url")
                ?: d.optString("thumbnail").takeIf { it.startsWith("http") } ?: ""
            if (rv != null) {
                val hls = rv.optString("hls_url").ifEmpty { rv.optString("fallback_url") }
                if (hls.isNotEmpty()) cards.add(Card(page, title, thumb, rv.optInt("duration"), stream = hls))
                continue
            }
            val link = d.optString("url_overridden_by_dest").ifEmpty { d.optString("url") }
            val h = Scraper.host(link)
            if (VIDEO_HOSTS.any { h == it || h.endsWith(".$it") } || Regex("""(?i)\.(mp4|webm|gifv|m3u8)(\?|$)""").containsMatchIn(link))
                cards.add(Card(link.replace(".gifv", ".mp4"), title, thumb, 0))
        }
        return ApiPage(cards, data.optString("after").takeIf { it != "null" }.orEmpty())
    }

    private val HEAD = mapOf("Accept" to "application/json")

    override fun page(net: Net, listUrl: String, cursor: String) = parse(net.get(apiUrl(listUrl, cursor), null, HEAD).body)
    override fun search(net: Net, siteUrl: String, query: String, cursor: String) = parse(net.get(apiUrl(siteUrl, cursor, query), null, HEAD).body)

    override fun stream(net: Net, card: Card): Stream? =
        if (card.stream.isNotEmpty()) Stream(card.stream, "https://www.reddit.com/", "Reddit", durationSec = card.durationSec, checked = true) else null
}
