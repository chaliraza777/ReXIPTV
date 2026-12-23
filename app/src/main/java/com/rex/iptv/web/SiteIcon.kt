/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import com.rex.iptv.R
import com.rex.iptv.web.core.Probe
import com.rex.iptv.web.core.Scraper
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * A website's own icon: the one its page names (apple-touch-icon, icon links, web manifest), then /favicon.ico,
 * then the one the browser showed. Kept on the phone. Until it is here, a tile with the site's first letter.
 */
object SiteIcon {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2)
    private val mem = ConcurrentHashMap<String, Bitmap>()
    private val busy = ConcurrentHashMap.newKeySet<String>()
    /** Hosts that gave none since the app opened, not asked again and again. */
    private val none = ConcurrentHashMap.newKeySet<String>()

    private fun dir(c: Context) = File(c.filesDir, "site_icons").apply { mkdirs() }
    private fun file(c: Context, host: String) = File(dir(c), host.replace(Regex("[^a-z0-9.-]"), "_") + ".png")

    /** Puts the icon of [url]'s site into [im] (its letter first when it is not on the phone yet). */
    @JvmStatic
    fun load(im: ImageView, url: String, name: String) {
        val c = im.context.applicationContext
        val host = Scraper.host(url)
        if (host.isEmpty()) { im.setTag(R.id.favicon, ""); im.setImageResource(R.drawable.ic_l_globe); return }
        im.setTag(R.id.favicon, host)
        im.clearColorFilter()
        im.scaleType = ImageView.ScaleType.FIT_CENTER
        val hit = mem[host]
        if (hit != null) { im.setImageBitmap(hit); return }
        im.setImageBitmap(letter(name.ifEmpty { host }, host))
        val ref = java.lang.ref.WeakReference(im)
        pool.execute {
            val b = fromDisk(c, host) ?: if (host in none || !busy.add(host)) null else try { fetch(c, url).also { if (it == null) none.add(host) } } finally { busy.remove(host) }
            if (b != null) { mem[host] = b; main.post { ref.get()?.let { if (it.getTag(R.id.favicon) == host) it.setImageBitmap(b) } } }
        }
    }

    private fun fromDisk(c: Context, host: String): Bitmap? { val f = file(c, host); return if (f.exists()) BitmapFactory.decodeFile(f.path) else null }

    private fun save(c: Context, host: String, b: Bitmap): Bitmap {
        val s = if (b.width > 192 || b.height > 192) { val k = 192f / maxOf(b.width, b.height); Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true) } else b
        try { file(c, host).outputStream().use { s.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (_: Throwable) { }
        mem[host] = s; none.remove(host)
        return s
    }

    /** The icon a browser page showed: kept when there is none yet, or a smaller one. */
    fun keep(c: Context, url: String?, icon: Bitmap?) {
        if (url == null || icon == null || icon.width < 16) return
        val app = c.applicationContext; val host = Scraper.host(url); if (host.isEmpty()) return
        val copy = try { icon.copy(Bitmap.Config.ARGB_8888, false) } catch (_: Throwable) { null } ?: return
        pool.execute { val old = mem[host] ?: fromDisk(app, host); if (old == null || old.width < copy.width) save(app, host, copy) }
    }

    private fun bytes(c: Context, url: String, referer: String): ByteArray? = try {
        if (url.startsWith("data:")) url.substringAfter("base64,", "").takeIf { it.isNotEmpty() }?.let { android.util.Base64.decode(it, android.util.Base64.DEFAULT) }
        else {
            val net = App.net(c)
            net.client.newCall(Request.Builder().url(url).header("User-Agent", net.userAgent).header("Referer", referer).header("Accept", "image/avif,image/webp,image/png,image/*;q=0.8").build()).execute().use { r ->
                if (r.code >= 400) null else r.body?.source()?.let { s -> s.request(1_500_000); s.buffer.readByteArray(minOf(s.buffer.size, 1_500_000)) } }
        }
    } catch (_: Throwable) { null }

    private fun decode(b: ByteArray?): Bitmap? {
        if (b == null || b.size < 60) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, 0, b.size, o)
        if (o.outWidth < 8 || o.outHeight < 8) return null
        o.inJustDecodeBounds = false; o.inSampleSize = 1
        while (maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 512) o.inSampleSize *= 2
        return BitmapFactory.decodeByteArray(b, 0, b.size, o)
    }

    /** Icon addresses a page names, the biggest first ([html] of the page at [base]). */
    fun candidates(html: String, base: String): List<String> {
        val doc = Jsoup.parse(html, base); val out = ArrayList<Pair<Int, String>>()
        fun add(score: Int, href: String) {
            if (href.startsWith("data:image/") && !href.startsWith("data:image/svg")) { out.add(score to href); return }
            val u = Scraper.abs(base, href); if (u.startsWith("http") && !u.substringBefore('?').endsWith(".svg", true)) out.add(score to u)
        }
        for (l in doc.select("link[rel][href]")) {
            val rel = l.attr("rel").lowercase()
            val size = Regex("""(\d+)x\d+""").findAll(l.attr("sizes")).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 0
            when {
                rel.contains("mask-icon") -> {}
                rel.contains("apple-touch-icon") -> add(if (size > 0) minOf(size, 200) else 180, l.attr("href"))
                rel.split(' ').any { it == "icon" } -> add(if (size > 0) minOf(size, 200) else 40, l.attr("href"))
            }
        }
        doc.selectFirst("meta[name=msapplication-TileImage]")?.let { add(144, it.attr("content")) }
        return out.sortedByDescending { it.first }.map { it.second }.distinct()
    }

    private fun fetch(c: Context, url: String): Bitmap? {
        val origin = Probe.origin(url); val net = App.net(c); val host = Scraper.host(url)
        val page = try { net.get("$origin/", null, emptyMap(), 600_000) } catch (_: Throwable) { null }
        val base = page?.url ?: "$origin/"
        val list = LinkedHashSet<String>()
        if (page != null) try {
            list.addAll(candidates(page.body, base))
            Jsoup.parse(page.body, base).selectFirst("link[rel=manifest][href]")?.let { m ->
                val mu = Scraper.abs(base, m.attr("href"))
                val a = JSONObject(net.get(mu, base, emptyMap(), 200_000).body).optJSONArray("icons")
                if (a != null) for (i in 0 until a.length()) { val s = a.optJSONObject(i)?.optString("src").orEmpty(); val u = Scraper.abs(mu, s); if (u.isNotEmpty() && !u.endsWith(".svg")) list.add(u) }
            }
        } catch (_: Throwable) { }
        val o2 = Probe.origin(base)
        list.add("$o2/apple-touch-icon.png"); list.add("$o2/favicon.ico"); list.add("$o2/favicon.png"); list.add("$origin/favicon.ico")
        var small: Bitmap? = null
        for (u in list.take(10)) {
            val b = decode(bytes(c, u, base)) ?: continue
            if (b.width >= 48) return save(c, host, b)
            if (small == null || b.width > small.width) small = b
        }
        return small?.let { save(c, host, it) }
    }

    /** A round tile with the site's first letter, in a colour of its own. */
    private fun letter(name: String, host: String): Bitmap = mem.getOrPut("letter:$host:${name.take(1)}") {
        val n = 128; val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888); val cv = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.HSVToColor(floatArrayOf((host.hashCode() and 0x7fffffff) % 360f, 0.55f, 0.62f))
        cv.drawRoundRect(RectF(0f, 0f, n.toFloat(), n.toFloat()), 34f, 34f, p)
        p.color = Color.WHITE; p.textSize = 68f; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER
        cv.drawText((name.firstOrNull { it.isLetterOrDigit() } ?: 'W').uppercaseChar().toString(), n / 2f, n / 2f - (p.ascent() + p.descent()) / 2, p)
        b
    }

    fun clear(c: Context) { mem.clear(); none.clear(); dir(c).deleteRecursively() }
}
