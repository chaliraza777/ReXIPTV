/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import android.content.Context
import com.rex.iptv.web.core.Scraper
import org.json.JSONObject

/**
 * What worked on each site, so the next visit goes straight to it:
 * whether its lists need the hidden browser, its "load more" address, and whether its maps had videos.
 */
object SiteMemory {
    private fun sp(c: Context) = c.getSharedPreferences("site_memory", Context.MODE_PRIVATE)
    private fun key(u: String) = Scraper.host(u)

    private fun get(c: Context, u: String): JSONObject = try { JSONObject(sp(c).getString(key(u), "{}") ?: "{}") } catch (_: Throwable) { JSONObject() }
    private fun put(c: Context, u: String, f: (JSONObject) -> Unit) {
        val k = key(u); if (k.isEmpty()) return
        val o = get(c, u); f(o); o.put("at", System.currentTimeMillis())
        sp(c).edit().putString(k, o.toString()).apply()
    }

    /** Lists open only in the hidden browser (scripts or a browser check). */
    fun needsRender(c: Context, u: String) = get(c, u).optBoolean("render", false)
    fun setRender(c: Context, u: String, v: Boolean) { if (needsRender(c, u) != v) put(c, u) { it.put("render", v) } }

    /** The "load more" address seen on a list page (one per list path). */
    fun api(c: Context, list: String): String = get(c, list).optJSONObject("api")?.optString(pathOf(list)).orEmpty()
    fun setApi(c: Context, list: String, api: String) = put(c, list) { o ->
        val m = o.optJSONObject("api") ?: JSONObject()
        m.put(pathOf(list), api)
        // keep the newest 20 lists
        if (m.length() > 20) m.remove(m.keys().next())
        o.put("api", m)
    }

    /** -1 not tried, 0 the maps had nothing, 1 the maps had videos. */
    fun maps(c: Context, u: String): Int = get(c, u).let { o -> if (o.has("maps") && System.currentTimeMillis() - o.optLong("mapsAt") < 7L * 86400_000L) o.optInt("maps") else -1 }
    fun setMaps(c: Context, u: String, had: Boolean) = put(c, u) { it.put("maps", if (had) 1 else 0); it.put("mapsAt", System.currentTimeMillis()) }

    /** Videos of this site only show their link to the site's own player: go there first. */
    fun byPlayer(c: Context, u: String) = get(c, u).optBoolean("player", false)
    fun setByPlayer(c: Context, u: String, v: Boolean) { if (byPlayer(c, u) != v) put(c, u) { it.put("player", v) } }

    /** How a numbered site writes its pages ("-0" for /-0872…); "-0" until seen. */
    @JvmStatic fun numPrefix(c: Context, u: String): String = get(c, u).optString("num").ifEmpty { "-0" }
    fun setNumPrefix(c: Context, u: String, p: String) { if (get(c, u).optString("num") != p) put(c, u) { it.put("num", p) } }

    @JvmStatic fun clear(c: Context) = sp(c).edit().clear().apply()

    private fun pathOf(u: String) = try { java.net.URI(u).path.trimEnd('/').ifEmpty { "/" } } catch (_: Throwable) { "/" }
}
