/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import android.content.Context
import com.rex.iptv.web.core.Card
import org.json.JSONArray
import org.json.JSONObject

/** Favorites (the heart in the player) and recently watched videos. */
object Library {
    private fun load(c: Context, k: String): MutableList<Card> {
        val a = try { JSONArray(c.getSharedPreferences("rex_web", Context.MODE_PRIVATE).getString(k, "[]")) } catch (_: Throwable) { JSONArray() }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { Card(it.optString("p"), it.optString("t"), it.optString("i"), it.optInt("d"), it.optString("s")) }.toMutableList()
    }

    private fun save(c: Context, k: String, l: List<Card>) {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("p", it.page).put("t", it.title).put("i", it.thumb).put("d", it.durationSec).put("s", it.stream)) }
        c.getSharedPreferences("rex_web", Context.MODE_PRIVATE).edit().putString(k, a.toString()).apply()
    }

    @JvmStatic fun favourites(c: Context) = load(c, "favs")
    @JvmStatic fun recent(c: Context) = load(c, "recent")

    @JvmStatic fun isFav(c: Context, page: String?): Boolean = page != null && favourites(c).any { it.page == page }

    @JvmStatic @JvmOverloads fun setFav(c: Context, page: String?, title: String?, thumb: String?, on: Boolean, dur: Int = 0, stream: String = "") {
        if (page.isNullOrEmpty()) return
        val l = favourites(c).filter { it.page != page }.toMutableList()
        if (on) l.add(0, Card(page, title.orEmpty(), thumb.orEmpty(), dur, stream))
        save(c, "favs", l)
    }

    @JvmStatic fun addRecent(c: Context, card: Card) {
        if (card.page.isEmpty()) return
        val l = recent(c).filter { it.page != card.page }.toMutableList()
        l.add(0, card)
        save(c, "recent", l.take(200))
    }

    @JvmStatic fun remove(c: Context, which: String, page: String) { save(c, which, load(c, which).filter { it.page != page }) }
    @JvmStatic fun clear(c: Context, which: String) { save(c, which, emptyList()) }
}
