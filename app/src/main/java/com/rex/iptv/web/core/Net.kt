/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web.core

import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class Page(val url: String, val code: Int, val body: String, val contentType: String)

/** Small HTTP helper. The app gives it the WebView's cookies and user agent so both look like one browser. */
class Net(cookieJar: CookieJar = CookieJar.NO_COOKIES, var userAgent: String = DEFAULT_UA, cacheDir: java.io.File? = null) {
    val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .apply { if (cacheDir != null) cache(okhttp3.Cache(cacheDir, 80L * 1024 * 1024)) } // what sites allow to be kept (scripts, pictures, lists)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun get(url: String, referer: String? = null, extra: Map<String, String> = emptyMap(), maxBytes: Long = 6_000_000): Page {
        val b = Request.Builder().url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
        if (!referer.isNullOrEmpty()) b.header("Referer", referer)
        extra.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r ->
            val src = r.body?.source()
            src?.request(maxBytes)
            val bytes = src?.buffer?.let { buf -> buf.readByteArray(minOf(buf.size, maxBytes)) } ?: ByteArray(0)
            return Page(r.request.url.toString(), r.code, String(bytes, Charsets.UTF_8), r.header("Content-Type").orEmpty())
        }
    }

    /** Reads only the first [bytes] bytes (for media checks). Returns body bytes, content type, full length (-1 unknown). */
    fun head(url: String, referer: String?, bytes: Int = 65536): Triple<ByteArray, String, Long> {
        val b = Request.Builder().url(url)
            .header("User-Agent", userAgent)
            .header("Range", "bytes=0-${bytes - 1}")
        if (!referer.isNullOrEmpty()) b.header("Referer", referer)
        client.newCall(b.build()).execute().use { r ->
            if (r.code >= 400) return Triple(ByteArray(0), "", -2)
            val total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                ?: if (r.code == 200) (r.body?.contentLength() ?: -1) else -1
            val src = r.body?.source()
            src?.request(bytes.toLong())
            val data = src?.buffer?.let { it.readByteArray(minOf(it.size, bytes.toLong())) } ?: ByteArray(0)
            return Triple(data, r.header("Content-Type").orEmpty(), total)
        }
    }

    companion object {
        const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
