/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 */
package com.rex.iptv.web

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

object Ui {
    private var reg: Typeface? = null
    private var bold: Typeface? = null

    private fun load(c: Context) {
        if (reg != null) return
        reg = try { Typeface.createFromAsset(c.assets, "fonts/regular.ttf") } catch (_: Exception) { Typeface.create("sans-serif", Typeface.NORMAL) }
        bold = try { Typeface.createFromAsset(c.assets, "fonts/bold.ttf") } catch (_: Exception) { Typeface.create("sans-serif", Typeface.BOLD) }
    }

    /** The ReX IPTV font (Plus Jakarta Sans) on every text in [v]. */
    fun font(v: View) {
        load(v.context)
        when (v) {
            is TextView -> {
                val b = v.typeface?.isBold == true
                v.typeface = if (b) bold else reg
            }
            is ViewGroup -> for (i in 0 until v.childCount) font(v.getChildAt(i))
        }
    }

    /**
     * Android 15 draws apps under the status and navigation bars: keep [root]'s content inside them
     * (and above the keyboard).
     */
    fun edges(a: Activity, root: View) {
        WindowCompat.setDecorFitsSystemWindows(a.window, false)
        val l = root.paddingLeft; val t = root.paddingTop; val r = root.paddingRight; val b = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val i = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(l + i.left, t + i.top, r + i.right, b + i.bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(root)
    }

    fun setup(a: Activity, root: View) { edges(a, root); font(root) }

    fun regularFace(c: Context): Typeface { load(c); return reg!! }
    fun boldFace(c: Context): Typeface { load(c); return bold!! }

    fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density).toInt()
}
