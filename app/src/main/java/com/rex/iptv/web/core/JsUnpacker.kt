/*
 * P.A.C.K.E.R. unpacker.
 *
 * Ported from CloudStream (https://github.com/recloudstream/cloudstream),
 * library/.../utils/JsUnpacker.kt, GPL-3.0, which credits
 * https://github.com/cylonu87/JsUnpacker. Changes for ReX IPTV by Ali (chaliraza777):
 * turned into a stateless object, unpacks every packed block in a page, and
 * leaves out code that does not belong to unpacking.
 */
package com.rex.iptv.web.core

import kotlin.math.pow

object JsUnpacker {
    private val PACKED = Regex("""eval\(function\(p,a,c,k,e,[rd]""")
    private val BODY = Regex("""(?s)\}\s*\('(.*?)',\s*(.*?),\s*(\d+),\s*'(.*?)'\.split\('\|'\)""")

    fun detect(js: String): Boolean = PACKED.containsMatchIn(js.replace(" ", ""))

    /** Unpacks every packed block in [html] and returns them joined (empty if none). */
    fun unpackAll(html: String): String {
        if (!detect(html)) return ""
        val sb = StringBuilder()
        var idx = 0
        val compact = html
        while (true) {
            val start = Regex("""eval\s*\(\s*function\s*\(\s*p\s*,\s*a\s*,\s*c\s*,\s*k\s*,\s*e\s*,\s*[rd]""").find(compact, idx) ?: break
            val chunk = compact.substring(start.range.first, minOf(compact.length, start.range.first + 400_000))
            unpack(chunk)?.let { sb.append(it).append('\n') }
            idx = start.range.last + 1
        }
        return sb.toString()
    }

    fun unpack(js: String): String? {
        return try {
            val m = BODY.find(js) ?: return null
            val payload = m.groupValues[1].replace("\\'", "'")
            val radix = m.groupValues[2].trim().toIntOrNull() ?: 36
            val count = m.groupValues[3].toIntOrNull() ?: 0
            val symtab = m.groupValues[4].split("|")
            if (symtab.size != count) return null
            val unbase = Unbase(radix)
            val out = StringBuilder(payload)
            var shift = 0
            Regex("""\b[a-zA-Z0-9_]+\b""").findAll(payload).forEach { w ->
                val x = unbase.unbase(w.value)
                val v = if (x in symtab.indices) symtab[x] else null
                if (!v.isNullOrEmpty()) {
                    out.setRange(w.range.first + shift, w.range.last + 1 + shift, v)
                    shift += v.length - w.value.length
                }
            }
            out.toString()
        } catch (_: Throwable) {
            null
        }
    }

    private class Unbase(private val radix: Int) {
        private val a62 = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        private val a95 = " !\"#$%&\\'()*+,-./0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[\\\\]^_`abcdefghijklmnopqrstuvwxyz{|}~"
        private val alphabet: String? = when {
            radix <= 36 -> null
            radix < 62 -> a62.substring(0, radix)
            radix == 62 -> a62
            radix in 63..94 -> a95.substring(0, radix)
            else -> a95
        }
        private val dict: Map<Char, Int>? = alphabet?.withIndex()?.associate { it.value to it.index }

        fun unbase(s: String): Int {
            return try {
                if (dict == null) s.toInt(radix)
                else {
                    var r = 0
                    s.reversed().forEachIndexed { i, ch -> r += (radix.toDouble().pow(i) * (dict[ch] ?: return -1)).toInt() }
                    r
                }
            } catch (_: Throwable) { -1 }
        }
    }
}
