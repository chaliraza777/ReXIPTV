/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import android.Manifest
import android.app.Activity
import android.widget.Toast
import com.rex.iptv.Downloads
import com.rex.iptv.IconSheet
import com.rex.iptv.R
import com.rex.iptv.web.core.Scraper
import com.rex.iptv.web.core.Stream

/** Sends website videos to the download manager. */
object Saver {
    /** Notifications (progress) and, on Android 9 and older, the Download folder. */
    fun ask(a: Activity) {
        val perms = mutableListOf<String>()
        if (Downloads.needsNotificationPermission(a) && android.os.Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        if (Downloads.needsStoragePermission(a)) perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (perms.isNotEmpty()) try { a.requestPermissions(perms.toTypedArray(), 7) } catch (_: Throwable) { }
    }

    fun start(a: Activity, kind: String, url: String, key: String, title: String, pic: String, size: Long, referer: String, page: String, ua: String) {
        val u = when {
            kind == "hls" && !url.contains("#rexhls") -> "$url#rexhls"
            kind == "dash" && !url.substringBefore('?').lowercase().endsWith(".mpd") -> "$url#rexdash"
            else -> url
        }
        val dm = Downloads.get(a)
        val old = dm.byKey(key)
        if (old != null && old.status == Downloads.DONE) { Toast.makeText(a, "Already in your downloads", Toast.LENGTH_SHORT).show(); return }
        if (old != null && old.active()) { Toast.makeText(a, "Already downloading", Toast.LENGTH_SHORT).show(); return }
        dm.enqueueWeb(title, u, ua, key, if (pic.startsWith("http")) pic else "", size, referer, page)
        Toast.makeText(a, "Downloading. See it in Downloads", Toast.LENGTH_SHORT).show()
    }

    private class Q(val label: String, val sub: String, val url: String, val s: Stream, val h: Int)

    /** Reads the qualities of the streams found on [page] and asks which one to save. [end] runs when the sheet closes. */
    fun choose(a: Activity, list: List<Stream>, page: String, title: String, pic: String, end: () -> Unit) {
        Thread {
            val out = LinkedHashMap<String, Q>()
            for (s in list.take(6)) {
                val ua = s.userAgent.ifEmpty { App.net(a).userAgent }
                val vars = if (s.kind == "hls") try { Downloads.hlsVariants(s.url, s.referer, ua) } catch (_: Throwable) { emptyList() } else emptyList()
                if (vars.isEmpty()) {
                    val name = if (s.height > 0) "${s.height}p" else "Best quality"
                    out.putIfAbsent(name + s.kind, Q(name, listOf(s.kind.uppercase(), if (s.durationSec > 0) Stream.clock(s.durationSec) else "").filter { it.isNotEmpty() }.joinToString(" · "), s.url, s, s.height))
                } else for (v in vars) {
                    val h = v[1].substringBefore('p').toIntOrNull() ?: 0
                    val rate = v[1].substringAfter("•", "").trim()
                    val mbps = rate.substringBefore(' ').toDoubleOrNull() ?: 0.0
                    val size = if (mbps > 0 && s.durationSec > 0) "≈ " + Downloads.formatSizeLabel((mbps * 125_000 * s.durationSec).toLong(), false).removePrefix("≈ ") else rate
                    out.putIfAbsent((if (h > 0) "${h}p" else v[1]) + "hls", Q(if (h > 0) "${h}p" else "Stream", size, v[3], s, h))
                }
            }
            val qs = out.values.sortedByDescending { it.h }.take(12)
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                val sheet = IconSheet(a, true).head(title, Scraper.host(page), pic, com.rex.iptv.web.core.Probe.origin(page) + "/")
                for (q in qs) sheet.add(R.drawable.ic_download, q.label, q.sub) {
                    start(a, q.s.kind, q.url, "web:dl:" + Integer.toHexString((page + "|" + q.h).hashCode()), title + (if (q.h > 0) " ${q.h}p" else ""), pic, 0, q.s.referer, page,
                        q.s.userAgent.ifEmpty { App.net(a).userAgent })
                }
                sheet.onClose { end() }.show()
            }
        }.start()
    }
}
