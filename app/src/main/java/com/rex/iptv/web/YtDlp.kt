/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 *
 * Uses yt-dlp (Unlicense, https://github.com/yt-dlp/yt-dlp) through youtubedl-android
 * (GPL-3.0, https://github.com/JunkFood02/youtubedl-android), as ReX IPTV does.
 */
package com.rex.iptv.web

import android.content.Context
import android.webkit.CookieManager
import com.rex.iptv.web.core.Card
import com.rex.iptv.web.core.Scraper
import com.rex.iptv.web.core.Stream
import com.rex.iptv.web.core.StreamFinder
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * yt-dlp knows thousands of sites (VK and its numbered videos, Dailymotion, Reddit, OK, Vimeo,
 * social sites and many more) and a generic page reader. ReX IPTV asks it when its own finder
 * does not get the full video, and for the video lists of channels, users and playlists.
 * yt-dlp updates itself once a week, so new site changes keep working.
 */
object YtDlp {
    @Volatile private var ready = false
    private val lock = Any()
    private val pool = Executors.newCachedThreadPool()

    /** Hosts where yt-dlp goes first (its extractors know these sites better than any page reading). */
    private val FIRST = listOf(
        "vk.com", "vkvideo.ru", "vk.ru", "ok.ru", "dailymotion.com", "dai.ly", "youtube.com", "youtu.be", "vimeo.com", "rumble.com",
        "twitch.tv", "x.com", "twitter.com", "tiktok.com", "instagram.com", "facebook.com", "fb.watch", "bilibili.com", "bilibili.tv",
        "odysee.com", "bitchute.com", "streamable.com", "redgifs.com", "reddit.com", "v.redd.it", "imgur.com", "rutube.ru", "nicovideo.jp",
        "pinterest.com", "tumblr.com", "vlive.tv", "kick.com", "peertube", "coub.com", "9gag.com", "liveleak.com", "archive.org",
        "soundcloud.com", "mixcloud.com", "bandcamp.com", "veoh.com", "metacafe.com", "zdf.de", "arte.tv", "bbc.co.uk", "cnn.com",
    )

    fun first(url: String): Boolean { val h = Scraper.host(url); return FIRST.any { h == it || h.endsWith(".$it") || h.contains(it) } }

    fun init(c: Context): Boolean = synchronized(lock) {
        if (!ready) try { YoutubeDL.getInstance().init(c.applicationContext); ready = true } catch (_: Throwable) { }
        ready
    }

    /** Weekly self-update of yt-dlp (new sites, site changes). */
    fun updateWeekly(c: Context) {
        val sp = c.getSharedPreferences("rex_web", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - sp.getLong("ytdlp_update", 0) < 7L * 86400_000L) return
        if (!init(c)) return
        try {
            YoutubeDL.getInstance().updateYoutubeDL(c.applicationContext, YoutubeDL.UpdateChannel.STABLE)
            sp.edit().putLong("ytdlp_update", System.currentTimeMillis()).apply()
        } catch (_: Throwable) { }
    }

    /** Settings → Update the deep finder. */
    @JvmStatic fun updateNow(c: Context): Boolean {
        if (!init(c)) return false
        return try {
            YoutubeDL.getInstance().updateYoutubeDL(c.applicationContext, YoutubeDL.UpdateChannel.STABLE)
            c.getSharedPreferences("rex_web", Context.MODE_PRIVATE).edit().putLong("ytdlp_update", System.currentTimeMillis()).apply()
            true
        } catch (_: Throwable) { false }
    }

    fun interface Progress { fun on(percent: Float, etaSec: Long, line: String) }
    fun interface Stop { fun now(): Boolean }

    /**
     * Saves a stream yt-dlp can read (DASH with separate picture and sound, and other kinds) as one MP4,
     * joined by ffmpeg. Protected (DRM) streams are refused, never opened. Returns the saved file.
     */
    @JvmStatic @Throws(Exception::class)
    fun save(c: Context, url: String, referer: String?, ua: String?, outDir: java.io.File, parts: Int, limitBps: Long, stop: Stop, progress: Progress): java.io.File {
        if (!init(c)) throw Exception("The stream saver could not start")
        // ffmpeg (shipped with the downloader) joins picture and sound
        try { val f = Class.forName("com.yausername.ffmpeg.FFmpeg"); val inst = try { f.getField("INSTANCE").get(null) } catch (_: Throwable) { f.getMethod("getInstance").invoke(null) }
            f.getMethod("init", Context::class.java).invoke(inst, c.applicationContext) } catch (_: Throwable) { }
        outDir.mkdirs()
        val id = "rexdl" + System.nanoTime()
        val req = YoutubeDLRequest(url)
        req.addOption("-o", java.io.File(outDir, "video.%(ext)s").absolutePath)
        req.addOption("-f", "bv*+ba/b")
        req.addOption("--merge-output-format", "mp4")
        req.addOption("--no-playlist"); req.addOption("--no-warnings"); req.addOption("--no-check-certificates"); req.addOption("--newline")
        req.addOption("--retries", "10"); req.addOption("--fragment-retries", "10"); req.addOption("-N", parts.toString())
        if (limitBps > 0) req.addOption("-r", limitBps.toString())
        req.addOption("--user-agent", ua?.takeIf { it.isNotBlank() } ?: App.net(c).userAgent)
        if (!referer.isNullOrEmpty()) { req.addOption("--referer", referer); req.addOption("--add-header", "Origin:" + com.rex.iptv.web.core.Probe.origin(referer)) }
        val ck = try { CookieManager.getInstance().getCookie(url) } catch (_: Exception) { null }
        if (!ck.isNullOrEmpty()) req.addOption("--add-header", "Cookie:$ck")
        val f = pool.submit(Callable { YoutubeDL.getInstance().execute(req, id) { p: Float, eta: Long, l: String -> progress.on(p, eta, l) } })
        try {
            while (true) {
                try { f.get(700, TimeUnit.MILLISECONDS); break } catch (_: java.util.concurrent.TimeoutException) { }
                if (stop.now()) { try { YoutubeDL.getInstance().destroyProcessById(id) } catch (_: Throwable) { }; f.cancel(true); throw Exception("Stopped") }
            }
        } catch (e: java.util.concurrent.ExecutionException) {
            val m = (e.cause?.message ?: "").lowercase()
            if (m.contains("drm")) throw com.rex.iptv.web.core.Hls.ProtectedException()
            if (m.contains("403") || m.contains("410") || m.contains("401")) throw com.rex.iptv.web.core.Hls.ExpiredException(403)
            throw Exception("This stream could not be saved")
        }
        return outDir.listFiles()?.filter { it.isFile && it.name.startsWith("video.") && !it.name.endsWith(".part") && !it.name.contains(".f") }
            ?.maxByOrNull { it.length() } ?: throw Exception("This stream could not be saved")
    }

    private val reading = java.util.Collections.synchronizedSet(HashSet<String>())
    /** Ends the page readings still running (the video was found another way); downloads go on. */
    fun stopReading() { Thread { synchronized(reading) { reading.toList() }.forEach { try { YoutubeDL.getInstance().destroyProcessById(it) } catch (_: Throwable) { } } }.start() }

    private fun run(c: Context, url: String, args: List<String>, timeoutSec: Long): JSONObject? {
        if (!init(c)) return null
        val id = "rex" + System.nanoTime()
        reading.add(id)
        val req = YoutubeDLRequest(url)
        args.forEach { req.addOption(it) }
        req.addOption("--no-warnings")
        req.addOption("--no-check-certificates")
        req.addOption("--user-agent", App.net(c).userAgent)
        val ck = try { CookieManager.getInstance().getCookie(url) } catch (_: Exception) { null }
        if (!ck.isNullOrEmpty()) req.addOption("--add-header", "Cookie:$ck")
        val f = pool.submit(Callable { YoutubeDL.getInstance().execute(req, id) })
        return try {
            val out = f.get(timeoutSec, TimeUnit.SECONDS).out
            val line = out.lines().lastOrNull { it.trimStart().startsWith("{") } ?: return null
            JSONObject(line)
        } catch (_: Throwable) {
            try { YoutubeDL.getInstance().destroyProcessById(id) } catch (_: Throwable) { }
            f.cancel(true)
            null
        } finally { reading.remove(id) }
    }

    /** The video's streams, best first (with the headers the site wants). */
    fun streams(c: Context, pageUrl: String, referer: String?): List<Stream> {
        val args = ArrayList(listOf("-J", "--no-playlist", "-f", "b[vcodec!=none][acodec!=none]/b/bv*+ba"))
        if (!referer.isNullOrEmpty()) { args.add("--referer"); args.add(referer) }
        val o = run(c, pageUrl, args, 60) ?: return emptyList()
        val dur = o.optDouble("duration", 0.0).toInt()
        val live = o.optBoolean("is_live")
        val out = ArrayList<Stream>()
        fun add(f: JSONObject) {
            val u = f.optString("url"); if (!u.startsWith("http")) return
            if (StreamFinder.isAd(u)) return
            val h = f.optJSONObject("http_headers")
            val ref = h?.optString("Referer").orEmpty().ifEmpty { referer ?: pageUrl }
            val s = Stream(u, ref, "yt-dlp", durationSec = dur, height = f.optInt("height"), live = live, checked = true,
                userAgent = h?.optString("User-Agent").orEmpty(), cookie = h?.optString("Cookie").orEmpty())
            if (out.none { it.url == s.url }) out.add(s)
        }
        // the format yt-dlp chose first, then other formats that have both picture and sound
        if (o.has("url")) add(o)
        o.optJSONArray("requested_formats")?.let { if (it.length() == 1) add(it.getJSONObject(0)) }
        val fs = o.optJSONArray("formats")
        if (fs != null) {
            val list = (0 until fs.length()).mapNotNull { fs.optJSONObject(it) }
                .filter { it.optString("vcodec") != "none" && it.optString("acodec") != "none" && it.optString("url").startsWith("http") }
                .sortedByDescending { it.optInt("height") }
            list.take(6).forEach { add(it) }
        }
        return out
    }

    /** Videos of a channel, user, playlist or list page (yt-dlp's flat playlist). */
    fun list(c: Context, listUrl: String, max: Int = 80): List<Card> {
        val o = run(c, listUrl, listOf("-J", "--flat-playlist", "--playlist-end", max.toString()), 90) ?: return emptyList()
        val e = o.optJSONArray("entries") ?: return emptyList()
        val out = ArrayList<Card>()
        for (i in 0 until e.length()) {
            val v = e.optJSONObject(i) ?: continue
            val u = v.optString("url").ifEmpty { v.optString("webpage_url") }
            val page = if (u.startsWith("http")) u else v.optString("webpage_url")
            if (!page.startsWith("http")) continue
            val th = v.optJSONArray("thumbnails")?.let { t -> if (t.length() > 0) t.optJSONObject(t.length() - 1)?.optString("url") else null }
                ?: v.optString("thumbnail")
            out.add(Card(page, v.optString("title").ifEmpty { "Video " + v.optString("id") }, th.orEmpty(), v.optDouble("duration", 0.0).toInt()))
        }
        return out
    }
}
