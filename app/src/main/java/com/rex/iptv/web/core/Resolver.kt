/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web.core

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Finds the full video on a video page: page links, player iframes, known player hosts
 * (CloudStream-style extractors), then measures each link and keeps the long one.
 */
class Resolver(private val net: Net, private val loadHtml: (String, String?) -> Page? = { u, r -> try { net.get(u, r) } catch (_: Exception) { null } }) {

    /** The video page itself, as read (for the related videos under the player). */
    @Volatile var mainPage: Page? = null

    fun resolve(pageUrl: String, minSec: Int = 60): List<Stream> {
        val all = LinkedHashMap<String, Stream>()
        collect(pageUrl, null, 0, all, HashSet())
        val checked = probeAll(all.values.toList())
        return pick(checked, minSec)
    }

    private fun collect(url: String, referer: String?, depth: Int, out: MutableMap<String, Stream>, seen: MutableSet<String>) {
        if (!seen.add(url) || depth > 2 || seen.size > 10) return
        if (Extractors.handles(url)) {
            Extractors.extract(net, url, referer ?: url).forEach { out.putIfAbsent(it.url, it) }
            return
        }
        val page = loadHtml(url, referer) ?: return
        if (depth == 0) mainPage = page
        if (page.code >= 400 && page.body.length < 500) return
        val found = StreamFinder.find(page.body, page.url)
        val label = if (depth == 0) "Page" else (Scraper.host(page.url).substringBefore('.').replaceFirstChar { it.uppercase() })
        found.streams.forEach { out.putIfAbsent(it.url, it.copy(source = if (depth == 0) it.source else label)) }
        for (f in found.iframes.take(5)) {
            if (StreamFinder.isAd(f)) continue
            collect(f, page.url, depth + 1, out, seen)
        }
    }

    private fun probeAll(list: List<Stream>): List<Stream> {
        if (list.isEmpty()) return list
        val pool = Executors.newFixedThreadPool(minOf(6, list.size))
        return try {
            val futures = list.take(16).map { s -> pool.submit(Callable { Probe.check(net, s) }) }
            futures.mapNotNull { f -> try { f.get(25, TimeUnit.SECONDS) } catch (_: Exception) { null } }
        } finally {
            pool.shutdownNow()
        }
    }

    companion object {
        /**
         * Keeps the real video: when any link is long (or live), short links (previews, intros, ads)
         * are dropped. Longest first, then best quality, HLS before files.
         */
        fun pick(list: List<Stream>, minSec: Int): List<Stream> {
            val ok = list.filter { it.checked }
            val unverified = list.filter { !it.checked }
            val hasLong = ok.any { it.live || it.durationSec >= minSec }
            val kept = if (hasLong) ok.filter { it.live || it.durationSec >= minSec || it.durationSec == 0 } else ok
            val maxDur = kept.maxOfOrNull { it.durationSec } ?: 0
            val sorted = kept.sortedWith(
                compareByDescending<Stream> { if (maxDur > 0 && it.durationSec >= maxDur * 0.85) 1 else 0 }
                    .thenByDescending { it.height }
                    .thenByDescending { if (it.kind == "hls") 1 else 0 }
                    .thenByDescending { it.durationSec }
            )
            // Links that could not be checked go last; they may still play (some servers refuse checks).
            return (sorted + unverified.filter { !hasLong }).distinctBy { it.url }
        }
    }
}
