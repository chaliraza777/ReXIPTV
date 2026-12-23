/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import android.content.Context
import com.rex.iptv.web.core.Scraper
import org.json.JSONArray
import org.json.JSONObject

/** The categories you add to a website yourself: a list page of the site, or a word it searches for. */
object SiteCats {
    const val WORD = "search:"

    private fun sp(c: Context) = c.getSharedPreferences("site_cats", Context.MODE_PRIVATE)

    fun all(c: Context, site: String): List<Scraper.Category> = try {
        val a = JSONArray(sp(c).getString(Scraper.host(site), "[]") ?: "[]")
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Scraper.Category(it.optString("n"), it.optString("u")) }.filter { it.url.isNotEmpty() }
    } catch (_: Throwable) { emptyList() }

    fun save(c: Context, site: String, l: List<Scraper.Category>) {
        val a = JSONArray(); l.forEach { a.put(JSONObject().put("n", it.name).put("u", it.url)) }
        sp(c).edit().putString(Scraper.host(site), a.toString()).apply()
    }

    /** What was typed as a category: "https://site/tag/x", "site.com/tag/x", "/tag/x" or just a word. null = nothing typed. */
    fun make(typed: String, name: String, site: String): Scraper.Category? {
        val t = typed.trim(); if (t.isEmpty()) return null
        val u = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            t.startsWith("/") -> Scraper.abs(site, t)
            !t.contains(' ') && t.contains('.') && t.contains('/') -> "https://$t"
            else -> WORD + t
        }
        if (u.isEmpty()) return null
        val n = name.trim().ifEmpty {
            if (u.startsWith(WORD)) t.replaceFirstChar { it.uppercase() }
            else try { java.net.URI(u).path.trimEnd('/').substringAfterLast('/').replace(Regex("[-_+]+"), " ").trim().replaceFirstChar { it.uppercase() } } catch (_: Throwable) { "" }
        }
        return Scraper.Category(n.ifEmpty { "My list" }.take(40), u)
    }
}
