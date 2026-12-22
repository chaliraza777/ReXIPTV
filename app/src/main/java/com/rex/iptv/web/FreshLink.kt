/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import android.content.Context
import com.rex.iptv.web.core.Resolver

/** A new link for a video whose old link expired (token links): read again from the video's own page. */
object FreshLink {
    private val MEDIA = Regex("""(?i)\.(m3u8|mpd|mp4|webm|ts|m4s)(\?|$)""")

    /** True when [u] is a web page (not a media file), so it can be read again for a fresh link. */
    @JvmStatic fun isPage(u: String?): Boolean = u != null && u.startsWith("http") && !MEDIA.containsMatchIn(u)

    @JvmStatic
    fun find(c: Context, page: String, wantHls: Boolean): String? {
        if (!isPage(page)) return null
        val net = App.net(c)
        val found = try { Resolver(net).resolve(page) } catch (_: Exception) { emptyList() }
        (found.firstOrNull { (it.kind == "hls") == wantHls } ?: found.firstOrNull())?.let { return it.url }
        val y = try { YtDlp.streams(c, page, page) } catch (_: Throwable) { emptyList() }
        return (y.firstOrNull { (it.kind == "hls") == wantHls } ?: y.firstOrNull())?.url
    }
}
