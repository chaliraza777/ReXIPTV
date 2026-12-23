/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import coil.ImageLoader
import com.rex.iptv.web.core.Net
import com.rex.iptv.AdFilter
import com.rex.iptv.Core
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared parts of the Websites section. Nothing here starts with the app: [start] runs when a website
 * screen opens, so watching a playlist stays as light as before.
 */
object App {
    @Volatile private var net: Net? = null
    private var started = false
    /** A fault while looking for videos ends that search, never the app; the reason is kept for the next start. */
    val safe = kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.w("ReXWeb", "search stopped", e) }

    @JvmStatic fun net(c: Context): Net = net ?: synchronized(this) {
        net ?: run {
            val app = c.applicationContext
            val ua = try { WebSettings.getDefaultUserAgent(app) } catch (_: Throwable) { Net.DEFAULT_UA }
            Net(WebCookies, ua, java.io.File(app.cacheDir, "web_http")).also { net = it }
        }
    }

    @JvmStatic fun start(c: Context) {
        if (started) return
        started = true
        val app = c.applicationContext
        // pictures stay on the phone and in memory, so lists open fast the next time (less on low-end phones)
        coil.Coil.setImageLoader {
            ImageLoader.Builder(app)
                .okHttpClient(net(app).client)
                .crossfade(true)
                .respectCacheHeaders(false)
                .memoryCache { coil.memory.MemoryCache.Builder(app).maxSizePercent(if (low(app)) 0.10 else 0.20).build() }
                .diskCache { coil.disk.DiskCache.Builder().directory(app.cacheDir.resolve("web_images")).maxSizeBytes(200L * 1024 * 1024).build() }
                .build()
        }
        // what the version before noted about each site's lists is learned again, once
        val sp = app.getSharedPreferences("rex_web", Context.MODE_PRIVATE)
        if (sp.getInt("finder", 0) < 81) { SiteMemory.clear(app); sp.edit().putInt("finder", 81).apply() }
        AdFilter.readSwitch(app)
        com.rex.iptv.web.core.StreamFinder.extraAd = { h, u -> AdFilter.enabled && AdFilter.loaded && AdFilter.blocked(h, u) }
        Thread {
            try {
                val st = Core.Store(app)
                AdFilter.load(app, st)
                AdFilter.update(app, st, false) // weekly
            } catch (_: Throwable) { }
            // yt-dlp: unpacked once, updated weekly (new sites and site changes)
            try { YtDlp.init(app); YtDlp.updateWeekly(app) } catch (_: Throwable) { }
        }.start()
    }

    private fun low(c: Context) = c.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true || Runtime.getRuntime().maxMemory() <= (256L shl 20)
}

/** Shares cookies between OkHttp and the WebView, so a site that the WebView opened also opens for the app. */
object WebCookies : CookieJar {
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val cm = CookieManager.getInstance()
        for (c in cookies) cm.setCookie(url.toString(), c.toString())
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val raw = try { CookieManager.getInstance().getCookie(url.toString()) } catch (_: Throwable) { null } ?: return emptyList()
        return raw.split(';').mapNotNull { Cookie.parse(url, it.trim()) }
    }
}

data class Site(val name: String, val url: String)

object Sites {
    private const val KEY = "sites"

    @JvmStatic fun all(c: Context): MutableList<Site> {
        val raw = c.getSharedPreferences("rex_web", Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val a = try { JSONArray(raw) } catch (_: Throwable) { JSONArray() }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Site(it.optString("n"), it.optString("u")) }.toMutableList()
    }

    @JvmStatic fun save(c: Context, list: List<Site>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("n", it.name).put("u", it.url)) }
        c.getSharedPreferences("rex_web", Context.MODE_PRIVATE).edit().putString(KEY, a.toString()).apply()
    }

    @JvmStatic fun normalize(input: String): String {
        var u = input.trim()
        if (u.isEmpty()) return ""
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
        return u
    }
}

object Prefs {
    @JvmStatic fun hideShort(c: Context) = c.getSharedPreferences("rex_web", Context.MODE_PRIVATE).getBoolean("hide_short", true)
    @JvmStatic fun setHideShort(c: Context, v: Boolean) = c.getSharedPreferences("rex_web", Context.MODE_PRIVATE).edit().putBoolean("hide_short", v).apply()
    @JvmStatic fun askSource(c: Context) = c.getSharedPreferences("rex_web", Context.MODE_PRIVATE).getBoolean("ask_source", false)
    @JvmStatic fun setAskSource(c: Context, v: Boolean) = c.getSharedPreferences("rex_web", Context.MODE_PRIVATE).edit().putBoolean("ask_source", v).apply()
}
