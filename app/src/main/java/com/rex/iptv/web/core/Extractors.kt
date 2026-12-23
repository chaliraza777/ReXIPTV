/*
 * Player-host extractors.
 *
 * StreamTape, DoodStream and MixDrop are ported from CloudStream
 * (https://github.com/recloudstream/cloudstream, library/.../extractors/, GPL-3.0).
 * Changes for ReX IPTV by Ali (chaliraza777): rewritten on OkHttp without CloudStream's
 * framework, StreamTape's JS line is read with a small parser instead of a JS engine,
 * and each one returns ReX IPTV streams that are then measured like any other link.
 */
package com.rex.iptv.web.core

object Extractors {

    private val TAPE = listOf("streamtape.", "strtape.", "stape.", "shavetape.", "watchadsontape.", "streamta.", "strcloud.", "tapecontent.", "streamadblocker.")
    private val DOOD = listOf("dood.", "doodstream.", "dooood.", "d0000d.", "d000d.", "ds2play.", "ds2video.", "dsvplay.", "doods.", "vide0.", "myvidplay.", "playmogo.", "d0o0d.", "do0od.", "doodcdn.")
    private val MIXDROP = listOf("mixdrop.", "mixdrp.", "mxdrop.", "mdy48tn97.", "mdbekjwqa.", "mdfx9dc8n.")

    fun handles(url: String): Boolean = name(url) != null

    fun name(url: String): String? {
        val h = Scraper.host(url)
        return when {
            TAPE.any { h.startsWith(it) || h.contains(".$it") } -> "StreamTape"
            DOOD.any { h.startsWith(it) || h.contains(".$it") } -> "DoodStream"
            MIXDROP.any { h.startsWith(it) || h.contains(".$it") } -> "MixDrop"
            else -> null
        }
    }

    fun extract(net: Net, url: String, referer: String): List<Stream> = try {
        when (name(url)) {
            "StreamTape" -> streamTape(net, url, referer)
            "DoodStream" -> dood(net, url, referer)
            "MixDrop" -> mixDrop(net, url, referer)
            else -> emptyList()
        }
    } catch (_: Throwable) { emptyList() }

    private fun streamTape(net: Net, url: String, referer: String): List<Stream> {
        val page = net.get(url.replace("/v/", "/e/"), referer)
        val line = page.body.lines().firstOrNull { it.contains("botlink').innerHTML") || it.contains("robotlink').innerHTML") } ?: return emptyList()
        val expr = line.substringAfter(".innerHTML").substringAfter('=').substringBefore(';')
        val link = evalConcat(expr) ?: return emptyList()
        val full = (if (link.startsWith("//")) "https:$link" else link) + "&stream=1"
        return listOf(Stream(full, page.url, "StreamTape"))
    }

    /** Evaluates "'a' + ('xyz').substring(1).substring(2)" style JS string expressions. */
    fun evalConcat(expr: String): String? {
        val sb = StringBuilder()
        val part = Regex("""\(?\s*(['"])(.*?)\1\s*\)?((?:\s*\.substring\(\s*\d+\s*(?:,\s*\d+\s*)?\))*)""")
        var any = false
        for (m in part.findAll(expr)) {
            var s = m.groupValues[2]
            Regex("""\.substring\(\s*(\d+)\s*(?:,\s*(\d+)\s*)?\)""").findAll(m.groupValues[3]).forEach { sub ->
                val a = sub.groupValues[1].toInt().coerceAtMost(s.length)
                val b = sub.groupValues[2].toIntOrNull()?.coerceAtMost(s.length)
                s = if (b != null && b >= a) s.substring(a, b) else s.substring(a)
            }
            sb.append(s); any = true
        }
        return if (any) sb.toString() else null
    }

    private fun dood(net: Net, url: String, referer: String): List<Stream> {
        val embed = url.replace("/d/", "/e/")
        val page = net.get(embed, referer)
        val host = Probe.origin(page.url)
        val pass = Regex("""/pass_md5/[^'"]*""").find(page.body)?.value ?: return emptyList()
        val md5 = host + pass
        val base = net.get(md5, page.url).body.trim()
        if (!base.startsWith("http")) return emptyList()
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val rand = (1..10).map { alphabet.random() }.joinToString("")
        val trueUrl = base + rand + "?token=" + md5.substringAfterLast('/') + "&expiry=" + System.currentTimeMillis()
        return listOf(Stream(trueUrl, "$host/", "DoodStream"))
    }

    private fun mixDrop(net: Net, url: String, referer: String): List<Stream> {
        val page = net.get(url.replaceFirst("/f/", "/e/"), referer)
        val text = JsUnpacker.unpackAll(page.body).ifEmpty { page.body }
        val link = Regex("""wurl.*?=.*?"(.*?)";""").find(text)?.groupValues?.get(1) ?: return emptyList()
        val full = if (link.startsWith("//")) "https:$link" else link
        return listOf(Stream(full, page.url, "MixDrop"))
    }
}
