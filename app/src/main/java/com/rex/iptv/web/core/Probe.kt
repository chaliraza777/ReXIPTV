/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web.core

import java.net.URI

/**
 * Checks a stream before it is shown: does it answer, and how long is it?
 * This is what keeps 30-second previews and ad clips out: they are measured, not guessed from names.
 */
object Probe {

    fun check(net: Net, s: Stream): Stream {
        try {
            when (s.kind) {
                "hls" -> hls(net, s)
                "dash" -> dash(net, s)
                else -> file(net, s)
            }
        } catch (_: Exception) {
            s.checked = false
            return s
        }
        if (s.height == 0) s.height = StreamFinder.heightOf(s.url)
        return s
    }

    private fun hls(net: Net, s: Stream) {
        val p = net.get(s.url, s.referer, hdr(s), 2_000_000)
        if (p.code >= 400 || !p.body.contains("#EXTM3U")) return
        var body = p.body
        var base = p.url
        if (body.contains("#EXT-X-STREAM-INF")) {
            // Master playlist: take the best variant's height, read one variant for the length.
            var bestBw = -1L; var bestUrl = ""; var bestH = 0
            val lines = body.lines()
            for (i in lines.indices) {
                val l = lines[i]
                if (!l.startsWith("#EXT-X-STREAM-INF")) continue
                val bw = Regex("""BANDWIDTH=(\d+)""").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0
                val h = Regex("""RESOLUTION=\d+x(\d+)""").find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() ?: continue
                if (bw > bestBw) { bestBw = bw; bestUrl = resolve(base, next); bestH = h }
            }
            s.height = bestH
            if (bestUrl.isEmpty()) return
            val v = net.get(bestUrl, s.referer, hdr(s), 4_000_000)
            if (v.code >= 400) return
            body = v.body; base = v.url
        }
        var total = 0.0
        Regex("""#EXTINF:\s*([\d.]+)""").findAll(body).forEach { total += it.groupValues[1].toDoubleOrNull() ?: 0.0 }
        s.live = !body.contains("#EXT-X-ENDLIST") && !body.contains("#EXT-X-PLAYLIST-TYPE:VOD")
        s.durationSec = total.toInt()
        s.checked = true
    }

    private fun dash(net: Net, s: Stream) {
        val p = net.get(s.url, s.referer, mapOf("Accept" to "*/*"), 2_000_000)
        if (p.code >= 400 || !p.body.contains("<MPD")) return
        Regex("""mediaPresentationDuration="([^"]+)"""").find(p.body)?.let { s.durationSec = Scraper.isoDuration(it.groupValues[1]) }
        s.live = p.body.contains("type=\"dynamic\"")
        s.height = Regex("""height="(\d+)"""").findAll(p.body).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 0
        s.checked = true
    }

    private fun file(net: Net, s: Stream) {
        val (data, type, total) = net.head(s.url, s.referer)
        if (total == -2L || data.isEmpty()) return
        val t = type.lowercase()
        if (t.startsWith("text/html") || t.startsWith("image/")) return
        if (data.size > 8 && String(data, 0, minOf(data.size, 64), Charsets.ISO_8859_1).contains("#EXTM3U")) {
            val c = s.copy(); hls(net, c); s.durationSec = c.durationSec; s.height = c.height; s.live = c.live; s.checked = c.checked
            return
        }
        val d = mp4Duration(data)
        if (d > 0) s.durationSec = d
        else if (total > 0) {
            // No header in the first bytes: estimate from size at a low ~1 Mbit/s, so small files read as short.
            s.durationSec = (total * 8 / 1_000_000).toInt().coerceAtLeast(1)
        }
        s.checked = true
    }

    /** Reads the mvhd box (if the file starts with its index) for the real length. */
    fun mp4Duration(b: ByteArray): Int {
        val idx = indexOf(b, "mvhd".toByteArray())
        if (idx < 4) return 0
        val v = b[idx + 4].toInt() and 0xff
        return try {
            if (v == 1) {
                val ts = u32(b, idx + 4 + 4 + 16)
                val du = u64(b, idx + 4 + 4 + 16 + 4)
                if (ts > 0) (du / ts).toInt() else 0
            } else {
                val ts = u32(b, idx + 4 + 4 + 8)
                val du = u32(b, idx + 4 + 4 + 8 + 4)
                if (ts > 0) (du / ts).toInt() else 0
            }
        } catch (_: Exception) { 0 }
    }

    private fun u32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xff) shl 24) or ((b[o + 1].toLong() and 0xff) shl 16) or ((b[o + 2].toLong() and 0xff) shl 8) or (b[o + 3].toLong() and 0xff)

    private fun u64(b: ByteArray, o: Int): Long = (u32(b, o) shl 32) or u32(b, o + 4)

    private fun indexOf(b: ByteArray, p: ByteArray): Int {
        outer@ for (i in 0..b.size - p.size) {
            for (j in p.indices) if (b[i + j] != p[j]) continue@outer
            return i
        }
        return -1
    }

    private fun hdr(s: Stream): Map<String, String> {
        val o = origin(s.referer)
        return if (o.isEmpty()) mapOf("Accept" to "*/*") else mapOf("Accept" to "*/*", "Origin" to o)
    }

    fun resolve(base: String, rel: String): String = try { URI(base).resolve(rel.trim()).toString() } catch (_: Exception) { rel }

    fun origin(url: String): String = try { URI(url).let { "${it.scheme}://${it.host}" } } catch (_: Exception) { "" }
}
