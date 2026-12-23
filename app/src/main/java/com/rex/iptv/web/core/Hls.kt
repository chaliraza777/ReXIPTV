/*
 * ReX IPTV - Copyright (C) 2026 Ali (chaliraza777)
 * Licensed under GPL-3.0 with the additional terms in NOTICE.
 * Ideas from ReX IPTV's HlsSave (browser-downloader branch) by Ali (chaliraza777).
 */
package com.rex.iptv.web.core

import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * HLS for the downloader: reading the lists (quality, separate sound, pieces, byte ranges, fMP4 init),
 * ordinary AES-128 keys (explicit or default IV, keys that change midway, relative key addresses, keys
 * given as raw bytes, hex or base64), and saving every piece with retries and resume.
 *
 * Protected streams (DRM: SAMPLE-AES, Widevine, PlayReady, FairPlay) are only recognised, never opened.
 */
object Hls {
    /** The fMP4 start piece; a list can change it midway (another quality or an insert). */
    class Init(val url: String, val range: String?, val keyUrl: String?, val iv: ByteArray?)
    /** [init] is the place of this piece's start piece in [Media.inits] (-1 = none, plain TS). */
    class Seg(val url: String, val range: String?, val keyUrl: String?, val iv: ByteArray?, val dur: Double, val init: Int = -1)
    class Media(val segs: List<Seg>, val inits: List<Init>, val drm: Boolean, val ended: Boolean, val durationSec: Double) {
        val mapUrl: String? get() = inits.firstOrNull()?.url
    }
    class Variant(val url: String, val height: Int, val bandwidth: Long, val audioGroup: String?)
    class Master(val variants: List<Variant>, val audio: Map<String, List<Pair<String, Boolean>>>, val drm: Boolean)

    /** The video is DRM-protected: nothing is decrypted or worked around. */
    class ProtectedException : Exception("This video is protected (DRM). ReX IPTV can't save or open it: watch it on the site.")
    /** The site no longer serves the link (token expired). */
    class ExpiredException(val code: Int) : Exception(if (code > 0) "The video link expired (HTTP $code)" else "The site did not send the video list")

    fun abs(base: String, ref: String): String = try { URL(URL(base), ref.trim()).toString() } catch (_: Throwable) { ref.trim() }

    fun attr(line: String, key: String): String? {
        val m = Regex("""(?:^|[,:])$key=("([^"]*)"|[^,]*)""").find(line) ?: return null
        return m.groups[2]?.value ?: m.groupValues[1]
    }

    fun isMaster(text: String) = text.contains("#EXT-X-STREAM-INF")
    /** A real HLS list, not an error page sent in its place. */
    fun isList(text: String) = text.take(4096).contains("#EXTM3U") || text.contains("#EXTINF") || isMaster(text)

    private fun drmKey(line: String): Boolean {
        val method = attr(line, "METHOD") ?: return false
        if (method == "NONE") return false
        val kf = attr(line, "KEYFORMAT")
        return !(method == "AES-128" && (kf == null || kf.equals("identity", true)))
    }

    fun master(text: String, base: String): Master {
        val lines = text.lines().map { it.trim() }
        val vs = ArrayList<Variant>()
        val audio = LinkedHashMap<String, MutableList<Pair<String, Boolean>>>()
        var drm = false
        for (i in lines.indices) {
            val l = lines[i]
            if (l.startsWith("#EXT-X-SESSION-KEY") && drmKey(l)) drm = true
            if (l.startsWith("#EXT-X-MEDIA") && attr(l, "TYPE") == "AUDIO") {
                val u = attr(l, "URI") ?: continue
                audio.getOrPut(attr(l, "GROUP-ID") ?: "") { ArrayList() }.add(abs(base, u) to (attr(l, "DEFAULT") == "YES"))
            }
            if (!l.startsWith("#EXT-X-STREAM-INF")) continue
            val next = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
            val h = attr(l, "RESOLUTION")?.substringAfter('x', "")?.toIntOrNull() ?: 0
            val bw = attr(l, "BANDWIDTH")?.toLongOrNull() ?: 0
            vs.add(Variant(abs(base, next), h, bw, attr(l, "AUDIO")))
        }
        return Master(vs, audio, drm)
    }

    /** The chosen quality (closest at or below [wantH], best when 0) and its own sound list, if separate. */
    fun pick(m: Master, wantH: Int = 0, wantBw: Long = 0): Pair<Variant, String?>? {
        if (m.variants.isEmpty()) return null
        val exact = if (wantBw > 0) m.variants.firstOrNull { it.bandwidth == wantBw && it.height == wantH } else null
        val v = exact ?: if (wantH > 0) m.variants.minWith(compareBy<Variant>({ if (it.height <= wantH) wantH - it.height else 10000 + it.height - wantH }, { -it.bandwidth }))
        else m.variants.maxWith(compareBy<Variant>({ it.height }, { it.bandwidth }))
        val group = v.audioGroup
        val a = if (group != null) m.audio[group]?.let { l -> (l.firstOrNull { it.second } ?: l.firstOrNull())?.first } else null
        return v to a
    }

    fun media(text: String, base: String): Media {
        val segs = ArrayList<Seg>()
        var keyUrl: String? = null; var ivAttr: String? = null
        var pendingRange: String? = null; var nextOff = 0L; var seq = 0L
        val inits = ArrayList<Init>(); var init = -1
        var drm = false; var dur = 0.0; var segDur = 0.0
        for (raw in text.lines()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> seq = l.substringAfter(':').trim().toLongOrNull() ?: 0
                l.startsWith("#EXT-X-KEY:") -> {
                    val method = attr(l, "METHOD")
                    if (method == null || method == "NONE") { keyUrl = null; ivAttr = null }
                    else if (drmKey(l)) drm = true
                    else { keyUrl = attr(l, "URI")?.let { abs(base, it) }; ivAttr = attr(l, "IV") }
                }
                l.startsWith("#EXT-X-MAP:") -> {
                    val u = attr(l, "URI")?.let { abs(base, it) }
                    if (u != null) {
                        val r = attr(l, "BYTERANGE")?.let { range(it, 0).first }
                        init = inits.indexOfFirst { it.url == u && it.range == r }
                        if (init < 0) { inits.add(Init(u, r, keyUrl, if (keyUrl != null) ivFor(ivAttr, seq) else null)); init = inits.size - 1 }
                    }
                }
                l.startsWith("#EXTINF:") -> { segDur = l.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0; dur += segDur }
                l.startsWith("#EXT-X-BYTERANGE:") -> pendingRange = l.substringAfter(':').trim()
                l.isNotEmpty() && !l.startsWith("#") -> {
                    var r: String? = null
                    pendingRange?.let { val (s, end) = range(it, nextOff); r = s; nextOff = end; pendingRange = null }
                    segs.add(Seg(abs(base, l), r, keyUrl, if (keyUrl != null) ivFor(ivAttr, seq) else null, segDur, init))
                    seq++; segDur = 0.0
                }
            }
        }
        return Media(segs, inits, drm, text.contains("#EXT-X-ENDLIST"), dur)
    }

    /** The same list for the player, with every piece read from the app itself: "v-000012.ts" (already unlocked and cut). */
    fun localList(text: String, base: String, name: String): String {
        val segs = media(text, base).segs
        val out = StringBuilder("#EXTM3U\n"); val hold = ArrayList<String>(); var n = 0; var init = -1
        for (raw in text.lines()) {
            val l = raw.trim()
            if (l.isEmpty() || l == "#EXTM3U" || l.startsWith("#EXT-X-KEY") || l.startsWith("#EXT-X-MAP") || l.startsWith("#EXT-X-BYTERANGE")) continue
            if (l.startsWith("#")) { hold.add(l); continue }
            val s = segs[n]
            if (s.init != init && s.init >= 0) { init = s.init; out.append("#EXT-X-MAP:URI=\"$name-i$init.mp4\"\n") }
            hold.forEach { out.append(it).append('\n') }; hold.clear()
            val x = s.url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)
            val ext = if (x in setOf("ts", "aac", "m4s", "mp4", "m4a", "ac3", "mp3")) x else if (s.init >= 0) "m4s" else "ts"
            out.append(String.format(Locale.US, "%s-%06d.%s\n", name, n++, ext))
        }
        hold.forEach { out.append(it).append('\n') }
        return out.toString()
    }

    /** "len@off" → ("bytes=off-end", next offset). */
    private fun range(v: String, nextOff: Long): Pair<String, Long> {
        val p = v.split('@'); val len = p[0].trim().toLong(); val off = if (p.size > 1) p[1].trim().toLong() else nextOff
        return "bytes=$off-${off + len - 1}" to off + len
    }

    /** IV from the list, or the piece's sequence number (the HLS default). */
    fun ivFor(ivAttr: String?, seq: Long): ByteArray {
        var h = ivAttr?.removePrefix("0x")?.removePrefix("0X") ?: String.format(Locale.US, "%032x", seq)
        h = if (h.length > 32) h.takeLast(32) else h.padStart(32, '0')
        return ByteArray(16) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    /** A key as sites send it: 16 raw bytes, or 32 hex characters, or base64 of 16 bytes. */
    fun normalizeKey(b: ByteArray): ByteArray? {
        if (b.size == 16) return b
        val s = String(b, Charsets.ISO_8859_1).trim()
        if (Regex("^(0x)?[0-9a-fA-F]{32}$").matches(s)) { val h = s.removePrefix("0x"); return ByteArray(16) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() } }
        try { val d = Base64.getDecoder().decode(s); if (d.size == 16) return d } catch (_: Throwable) { }
        return null
    }

    fun decrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray = try {
        Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }.doFinal(data)
    } catch (_: javax.crypto.BadPaddingException) {
        // some servers pad their own way: open it without removing padding
        Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }.doFinal(data)
    }

    /** True for a plain MP4 piece (some sites lock the video pieces but leave the start piece open). */
    fun looksMp4(b: ByteArray): Boolean = b.size > 8 && String(b, 4, 4, Charsets.ISO_8859_1) in setOf("ftyp", "styp", "moov", "moof", "sidx", "free")

    /** A web page or a short message sent in place of a video piece (the site no longer serves the link). */
    fun looksPage(f: File): Boolean {
        if (f.length() == 0L) return false
        val b = ByteArray(16); val n = f.inputStream().use { it.read(b) }
        val t = String(b, 0, maxOf(0, n), Charsets.ISO_8859_1).trimStart().lowercase(Locale.ROOT)
        return t.startsWith("<!doctype") || t.startsWith("<html") || t.startsWith("<head") || t.startsWith("<?xml") || (t.startsWith("{\"") && f.length() < 65536)
    }
    /** The server answered, but not with the piece. */
    class RefusedException(val code: Int) : Exception("HTTP $code on a piece")

    /** Read again: the same list with more pieces at its end (the site is still making the video). */
    fun grown(old: Media, now: Media): Boolean = now.segs.size > old.segs.size && sameStart(old, now)
    fun sameStart(old: Media, now: Media): Boolean = old.segs.isNotEmpty() && now.segs.isNotEmpty() && old.segs[0].url.substringBefore('?') == now.segs[0].url.substringBefore('?') && old.segs[0].range == now.segs[0].range

    fun initName(i: Int) = if (i <= 0) "init" else "init$i"

    /** The same video again (a fresh link)? Then its saved pieces can be kept. */
    fun signature(v: Media, a: Media?, height: Int): String = if (!v.ended) listOf("growing", height, v.inits.size, if (a == null) 0 else 1).joinToString(":") else
        listOf(height, v.segs.size, v.durationSec.toInt(), v.inits.size, a?.segs?.size ?: 0, a?.durationSec?.toInt() ?: 0).joinToString(":")

    /** One HTTP read: the answer code, and the body written to [to] (when 2xx). */
    fun interface Fetcher { @Throws(Exception::class) fun fetch(url: String, range: String?, to: File): Int }

    /**
     * Saves the pieces of one list into [dir] ("init", "000000", "000001"…). Pieces already there are
     * kept (resume). Each piece is tried up to [tries] times. A server that refuses some of the connections
     * gets fewer; only when the last one is refused too the link has expired. A few pieces the site itself
     * does not have (404) are left out instead of stopping the whole video ([missing]).
     */
    class Saver(
        private val fetcher: Fetcher,
        private val parallel: Int = 6,
        private val tries: Int = 5,
        private val cancelled: () -> Boolean = { false },
        private val onPiece: (bytes: Long) -> Unit = {},
        private val pauseMs: Long = 700,
    ) {
        private val keys = ConcurrentHashMap<String, ByteArray>()

        private val locks = ConcurrentHashMap<String, Any>()
        val missing = AtomicInteger()
        /** A new link brought nothing more: up to a tenth of the pieces may be left out, whatever the server answers. */
        @JvmField var lenient = false
        private val retried: MutableSet<Int> = ConcurrentHashMap.newKeySet()

        /** Each key is read once, even when many pieces ask for it at the same moment. */
        fun key(url: String, tmpDir: File): ByteArray = keys[url] ?: synchronized(locks.getOrPut(url) { Any() }) { keyLocked(url, tmpDir) }

        private fun keyLocked(url: String, tmpDir: File): ByteArray = keys.getOrPut(url) {
            var last: Exception? = null
            for (t in 0 until tries) {
                val f = File.createTempFile("key", ".bin", tmpDir)
                try {
                    val code = fetcher.fetch(url, null, f)
                    if (code == 401 || code == 403 || code == 410) throw ExpiredException(code)
                    if (code !in 200..299) throw Exception("The video key could not be read (HTTP $code)")
                    val k = normalizeKey(f.readBytes()) ?: throw Exception("The video key is not a normal AES-128 key")
                    return@getOrPut k
                } catch (e: ExpiredException) { throw e } catch (e: Exception) { last = e; Thread.sleep(pauseMs * (t + 1)) }
                finally { f.delete() }
            }
            throw last ?: Exception("The video key could not be read")
        }

        fun piece(url: String, range: String?, to: File, keyUrl: String?, iv: ByteArray?, maybePlain: Boolean = false, tries: Int = this.tries) {
            if (to.exists() && to.length() > 0) return
            val tmp = File(to.path + ".part")
            var last: Exception? = null
            for (t in 0 until tries) {
                if (cancelled()) return
                try {
                    tmp.delete()
                    val code = fetcher.fetch(url, range, tmp)
                    if (code == 401 || code == 403 || code == 410) throw ExpiredException(code)
                    if (code !in 200..299) throw RefusedException(code)
                    if (tmp.length() == 0L) throw RefusedException(404)
                    if (looksPage(tmp)) throw ExpiredException(0)
                    // the server sent the whole file instead of the asked part: keep only that part
                    if (range != null && code == 200) cut(tmp, range)
                    if (keyUrl != null && iv != null && !(maybePlain && looksMp4(tmp.readBytes()))) {
                        val plain = decrypt(tmp.readBytes(), key(keyUrl, to.parentFile!!), iv)
                        FileOutputStream(tmp).use { it.write(plain) }
                    }
                    onPiece(tmp.length())
                    if (!tmp.renameTo(to)) throw Exception("Could not save a piece")
                    return
                } catch (e: ExpiredException) { throw e } catch (e: Exception) {
                    last = e; tmp.delete()
                    if (e is RefusedException && (lenient || e.code == 404) && t >= 1) throw e // asked twice: it is not there
                    val busy = e is RefusedException && (e.code == 429 || e.code >= 500)
                    try { Thread.sleep(pauseMs * (t + 1) * (if (busy) 3 else 1)) } catch (_: InterruptedException) { return }
                }
            }
            throw last ?: Exception("A piece failed")
        }

        private fun cut(f: File, range: String) {
            val (from, to) = range.removePrefix("bytes=").split('-').map { it.toLong() }
            val len = to - from + 1
            if (f.length() == len) return
            if (f.length() <= to) throw Exception("A piece came short")
            val part = File(f.path + "2")
            java.io.RandomAccessFile(f, "r").use { r -> r.seek(from); FileOutputStream(part).use { o ->
                val b = ByteArray(65536); var left = len
                while (left > 0) { val n = r.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (n <= 0) break; o.write(b, 0, n); left -= n }
            } }
            f.delete(); if (!part.renameTo(f)) throw Exception("Could not save a piece")
        }

        /** All pieces of [m] into [dir]; [done] counts finished pieces (including ones kept from before). */
        fun save(m: Media, dir: File, done: AtomicInteger) {
            dir.mkdirs(); missing.set(0); retried.clear()
            for ((i, x) in m.inits.withIndex()) piece(x.url, x.range, File(dir, initName(i)), x.keyUrl, x.iv, maybePlain = true)
            val queue = java.util.ArrayDeque<Int>()
            for (i in m.segs.indices) {
                val f = File(dir, String.format(Locale.US, "%06d", i))
                if (f.exists() && f.length() > 0) done.incrementAndGet() else queue.add(i)
            }
            val failure = AtomicReference<Throwable?>(null)
            val lock = Any(); var alive = minOf(maxOf(1, parallel), maxOf(1, queue.size))
            val allowed = if (lenient) maxOf(1, m.segs.size / 10) else maxOf(1, m.segs.size / 50) // pieces the site does not have
            val pool = Executors.newFixedThreadPool(alive)
            fun work() {
                while (true) {
                    val i = synchronized(lock) { if (cancelled() || failure.get() != null || queue.isEmpty()) { alive--; null } else queue.poll() } ?: return
                    val x = m.segs[i]; val f = File(dir, String.format(Locale.US, "%06d", i))
                    val last = synchronized(lock) { alive <= 1 }
                    try { piece(x.url, x.range, f, x.keyUrl, x.iv, tries = if (last) tries else minOf(tries, 3)); if (f.exists()) done.incrementAndGet() }
                    catch (t: Throwable) {
                        if (t is RefusedException && t.code == 404 || lenient && (t is RefusedException || t is ExpiredException)) {
                            if (missing.incrementAndGet() > allowed) failure.compareAndSet(null, ExpiredException(404))
                            continue
                        }
                        // others still get their pieces: this connection was one too many
                        val left = synchronized(lock) { if ((t is ExpiredException || t is RefusedException) && alive > 1) { alive--; queue.addFirst(i); true } else false }
                        if (left) return
                        if (!last && failure.get() == null && !cancelled()) { synchronized(lock) { queue.addFirst(i) }; if (retried.add(i)) continue }
                        failure.compareAndSet(null, if (t is RefusedException) ExpiredException(t.code) else t)
                    }
                }
            }
            try {
                val fs = (0 until alive).map { pool.submit { work() } }
                for (f in fs) { try { f.get() } catch (t: Throwable) { failure.compareAndSet(null, t.cause ?: t) } }
            } finally { pool.shutdownNow() }
            failure.get()?.let { throw it }
        }
    }

    /** Neighbouring pieces that share a start piece: (init, first piece, last piece). */
    private fun runs(m: Media): List<Triple<Int, Int, Int>> {
        val out = ArrayList<Triple<Int, Int, Int>>(); var from = 0
        for (i in 1..m.segs.size) if (i == m.segs.size || m.segs[i].init != m.segs[from].init) { out.add(Triple(m.segs[from].init, from, i - 1)); from = i }
        return out
    }

    private fun writeRun(dir: File, run: Triple<Int, Int, Int>, o: FileOutputStream) {
        if (run.first >= 0) File(dir, initName(run.first)).inputStream().use { it.copyTo(o) }
        for (i in run.second..run.third) File(dir, String.format(Locale.US, "%06d", i)).takeIf { it.exists() }?.inputStream()?.use { it.copyTo(o) }
    }

    private fun quoted(f: File) = "file '" + f.absolutePath.replace("'", "'\\''") + "'"

    /**
     * fMP4 pieces: start piece + pieces in one file (one file per start piece when it changes midway, joined
     * by a list). TS pieces: an ffconcat list (each piece keeps its own clock).
     */
    fun joinInput(dir: File, m: Media, workDir: File, tag: String): File {
        if (m.inits.isNotEmpty()) {
            val runs = runs(m)
            val files = runs.mapIndexed { n, r -> File(workDir, if (runs.size == 1) "$tag.mp4" else "$tag-$n.mp4").also { f -> FileOutputStream(f).use { writeRun(dir, r, it) } } }
            if (files.size == 1) return files[0]
            return File(workDir, "$tag.txt").also { l -> l.writeText("ffconcat version 1.0\n" + files.joinToString("\n") { quoted(it) } + "\n") }
        }
        val list = File(workDir, "$tag.txt")
        list.printWriter().use { w ->
            w.println("ffconcat version 1.0")
            for (i in m.segs.indices) {
                val f = File(dir, String.format(Locale.US, "%06d", i))
                if (f.length() > 0) w.println("file '" + f.absolutePath.replace("'", "'\\''") + "'")
            }
        }
        return list
    }

    /** ffmpeg arguments that join video (and separate sound) into one MP4 without re-encoding. */
    fun joinArgs(video: File, audio: File?, out: File, aac: Boolean): List<String> {
        val a = ArrayList<String>()
        fun input(f: File) { if (f.name.endsWith(".txt")) a.addAll(listOf("-f", "concat", "-safe", "0")); a.addAll(listOf("-i", f.absolutePath)) }
        input(video); if (audio != null) input(audio)
        a.addAll(listOf("-map", "0:v?", "-map", if (audio != null) "1:a?" else "0:a?"))
        a.addAll(listOf("-c:v", "copy"))
        a.addAll(if (aac) listOf("-c:a", "aac", "-b:a", "160k") else listOf("-c:a", "copy"))
        a.addAll(listOf("-avoid_negative_ts", "make_zero", "-movflags", "+faststart", "-f", "mp4", out.absolutePath))
        return a
    }

    /** Plain join when ffmpeg is missing: TS pieces (or start piece + fMP4 pieces) back to back. */
    fun concat(dir: File, m: Media, out: File) {
        FileOutputStream(out).use { o -> for (r in runs(m)) writeRun(dir, r, o) }
    }
}
