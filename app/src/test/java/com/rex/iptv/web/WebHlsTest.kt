package com.rex.iptv.web

import com.rex.iptv.web.core.Hls
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class WebHlsTest {
    private fun ff(vararg a: String): Int = ProcessBuilder(listOf("ffmpeg", "-hide_banner", "-loglevel", "error", "-y") + a).redirectErrorStream(true).start().let { p -> p.inputStream.readBytes(); p.waitFor() }
    private fun hasFf() = try { ProcessBuilder("ffmpeg", "-version").start().waitFor() == 0 } catch (_: Exception) { false }
    private fun probeDur(f: File): Double = ProcessBuilder("ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", f.path).start().let { p -> val s = p.inputStream.readBytes().toString(Charsets.UTF_8).trim(); p.waitFor(); s.toDoubleOrNull() ?: 0.0 }
    private fun streams(f: File): String = ProcessBuilder("ffprobe", "-v", "error", "-show_entries", "stream=codec_type", "-of", "csv=p=0", f.path).start().let { p -> val s = p.inputStream.readBytes().toString(Charsets.UTF_8); p.waitFor(); s }
    private fun decodesClean(f: File): Boolean = ProcessBuilder("ffmpeg", "-v", "error", "-i", f.path, "-f", "null", "-").redirectErrorStream(true).start().let { p -> val out = p.inputStream.readBytes(); p.waitFor() == 0 && out.isEmpty() }
    private fun enc(data: ByteArray, key: ByteArray, iv: ByteArray) = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }.doFinal(data)

    /** A tiny "server": files under [root] by path, with an optional rule that refuses some paths. */
    private class Server(val root: File, val base: String) : Hls.Fetcher {
        val hits = HashMap<String, Int>()
        var failOnce = HashSet<String>()
        var forbid = HashSet<String>()
        override fun fetch(url: String, range: String?, to: File): Int {
            val path = url.removePrefix(base).substringBefore('?')
            hits[path] = (hits[path] ?: 0) + 1
            if (path in forbid) return 403
            if (failOnce.remove(path)) return 500
            val f = File(root, path); if (!f.exists()) return 404
            var b = f.readBytes()
            if (range != null) { val (s, e) = range.removePrefix("bytes=").split('-').map { it.toLong() }; b = b.copyOfRange(s.toInt(), e.toInt() + 1) }
            to.writeBytes(b); return if (range != null) 206 else 200
        }
    }

    @Test fun keysAndIvs() {
        val raw = ByteArray(16) { it.toByte() }
        assertArrayEquals(raw, Hls.normalizeKey(raw))
        assertArrayEquals(raw, Hls.normalizeKey("000102030405060708090a0b0c0d0e0f".toByteArray()))
        assertArrayEquals(raw, Hls.normalizeKey(java.util.Base64.getEncoder().encode(raw)))
        assertNull(Hls.normalizeKey("nope".toByteArray()))
        assertArrayEquals(ByteArray(15) + byteArrayOf(5), Hls.ivFor(null, 5))
        assertArrayEquals(raw, Hls.ivFor("0x000102030405060708090A0B0C0D0E0F", 99))
    }

    @Test fun drmIsOnlyRecognised() {
        val m = Hls.media("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\",KEYFORMAT=\"com.apple.streamingkeydelivery\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST", "https://h/p/")
        assertTrue(m.drm)
        val w = Hls.media("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES-CTR,URI=\"data:x\",KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"\n#EXTINF:4,\na.ts", "https://h/p/")
        assertTrue(w.drm)
        val ok = Hls.media("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"\n#EXTINF:4,\na.ts", "https://h/p/")
        assertFalse(ok.drm); assertEquals("https://h/p/k.bin", ok.segs[0].keyUrl)
    }

    @Test fun masterWithSeparateAudio() {
        val t = """#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="en",DEFAULT=YES,URI="audio/en.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,AUDIO="aud"
v360/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,AUDIO="aud"
v720/index.m3u8"""
        val (v, a) = Hls.pick(Hls.master(t, "https://cdn.x/hls/master.m3u8"))!!
        assertEquals("https://cdn.x/hls/v720/index.m3u8", v.url); assertEquals("https://cdn.x/hls/audio/en.m3u8", a)
        assertEquals(360, Hls.pick(Hls.master(t, "https://cdn.x/hls/master.m3u8"), 480)!!.first.height)
    }

    /** Real pieces (ffmpeg), encrypted with two keys that change midway, explicit + default IVs, a hex key, a retry. */
    @Test fun encryptedWithKeyRotationJoinsAndPlays() {
        assumeTrue(hasFf())
        val root = createTempDir("hlsfix"); val work = createTempDir("hlswork")
        try {
            val plain = File(root, "plain"); plain.mkdirs()
            assertEquals(0, ff("-f", "lavfi", "-i", "testsrc=duration=12:size=320x240:rate=25", "-f", "lavfi", "-i", "sine=f=440:duration=12",
                "-c:v", "libx264", "-g", "50", "-c:a", "aac", "-shortest", "-f", "hls", "-hls_time", "2", "-hls_list_size", "0",
                "-hls_segment_filename", File(plain, "s%03d.ts").path, File(plain, "p.m3u8").path))
            val segs = plain.listFiles()!!.filter { it.name.endsWith(".ts") }.sortedBy { it.name }
            assertTrue(segs.size >= 5)
            val k1 = ByteArray(16) { (it * 7 + 1).toByte() }; val k2 = ByteArray(16) { (it * 11 + 3).toByte() }
            val iv1 = ByteArray(16) { (0xA0 + it).toByte() }
            File(root, "keys").mkdirs()
            File(root, "keys/k1.bin").writeBytes(k1)
            File(root, "keys/k2.txt").writeText(k2.joinToString("") { "%02x".format(it) }) // key sent as hex text
            val enc = File(root, "enc"); enc.mkdirs()
            val pl = StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:3\n#EXT-X-MEDIA-SEQUENCE:7\n")
            val half = segs.size / 2
            for ((i, s) in segs.withIndex()) {
                val seq = 7L + i
                if (i == 0) pl.append("#EXT-X-KEY:METHOD=AES-128,URI=\"../keys/k1.bin\",IV=0x" + iv1.joinToString("") { "%02x".format(it) } + "\n")
                if (i == half) pl.append("#EXT-X-KEY:METHOD=AES-128,URI=\"/keys/k2.txt\"\n") // new key, default IV = sequence number
                val key = if (i < half) k1 else k2
                val iv = if (i < half) iv1 else Hls.ivFor(null, seq)
                File(enc, "e$i.ts").writeBytes(enc(s.readBytes(), key, iv))
                pl.append("#EXTINF:2.0,\ne$i.ts\n")
            }
            pl.append("#EXT-X-ENDLIST\n")
            val server = Server(root, "https://cdn.test/")
            server.failOnce.add("enc/e1.ts") // one piece fails once: it is tried again
            val m = Hls.media(pl.toString(), "https://cdn.test/enc/list.m3u8")
            assertEquals(segs.size, m.segs.size)
            val dir = File(work, "v"); val done = AtomicInteger()
            Hls.Saver(server, parallel = 4, pauseMs = 1).save(m, dir, done)
            assertEquals(segs.size, done.get())
            assertEquals(2, server.hits["enc/e1.ts"])
            assertEquals(1, server.hits["keys/k1.bin"]); assertEquals(1, server.hits["keys/k2.txt"]) // each key read once
            for ((i, s) in segs.withIndex()) assertArrayEquals("piece $i", s.readBytes(), File(dir, "%06d".format(i)).readBytes())
            val out = File(work, "out.mp4")
            assertEquals(0, ff(*Hls.joinArgs(Hls.joinInput(dir, m, work, "v"), null, out, false).toTypedArray()))
            assertTrue(probeDur(out) in 11.0..13.5); assertTrue(streams(out).contains("video")); assertTrue(streams(out).contains("audio"))
            assertTrue(decodesClean(out))
            // resume: everything is already there, nothing is fetched again
            val before = server.hits.values.sum()
            Hls.Saver(server, pauseMs = 1).save(m, dir, AtomicInteger())
            assertEquals(before, server.hits.values.sum())
        } finally { root.deleteRecursively(); work.deleteRecursively() }
    }

    /** Byte ranges in one file, fMP4 with an init piece, separate sound list, and an expired link. */
    @Test fun byteRangesFmp4SeparateAudioAndExpiry() {
        assumeTrue(hasFf())
        val root = createTempDir("hlsfix2"); val work = createTempDir("hlswork2")
        try {
            // one TS file, pieces by byte range
            File(root, "br").mkdirs()
            assertEquals(0, ff("-f", "lavfi", "-i", "testsrc=duration=6:size=160x120:rate=25", "-c:v", "libx264", "-g", "25", "-f", "hls", "-hls_time", "2",
                "-hls_list_size", "0", "-hls_flags", "single_file", File(root, "br/v.m3u8").path))
            val brList = File(root, "br/v.m3u8").readText()
            assertTrue(brList.contains("#EXT-X-BYTERANGE"))
            val server = Server(root, "https://c.test/")
            val m = Hls.media(brList, "https://c.test/br/v.m3u8")
            val d1 = File(work, "br"); Hls.Saver(server, pauseMs = 1).save(m, d1, AtomicInteger())
            val o1 = File(work, "br.mp4")
            assertEquals(0, ff(*Hls.joinArgs(Hls.joinInput(d1, m, work, "br"), null, o1, false).toTypedArray()))
            assertTrue(probeDur(o1) in 5.0..7.0); assertTrue(decodesClean(o1))

            // fMP4 video + separate AAC sound list
            File(root, "fm").mkdirs(); File(root, "au").mkdirs()
            assertEquals(0, ff("-f", "lavfi", "-i", "testsrc=duration=6:size=160x120:rate=25", "-c:v", "libx264", "-g", "25", "-f", "hls", "-hls_time", "2",
                "-hls_list_size", "0", "-hls_segment_type", "fmp4", "-hls_fmp4_init_filename", "init.mp4", File(root, "fm/v.m3u8").path))
            assertEquals(0, ff("-f", "lavfi", "-i", "sine=f=300:duration=6", "-c:a", "aac", "-f", "hls", "-hls_time", "2", "-hls_list_size", "0", File(root, "au/a.m3u8").path))
            val master = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",DEFAULT=YES,URI=\"au/a.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=160x120,AUDIO=\"a\"\nfm/v.m3u8\n"
            val (v, a) = Hls.pick(Hls.master(master, "https://c.test/master.m3u8"))!!
            val vm = Hls.media(File(root, "fm/v.m3u8").readText(), v.url); val am = Hls.media(File(root, "au/a.m3u8").readText(), a!!)
            assertNotNull(vm.mapUrl)
            val dv = File(work, "fv"); val da = File(work, "fa")
            Hls.Saver(server, pauseMs = 1).save(vm, dv, AtomicInteger()); Hls.Saver(server, pauseMs = 1).save(am, da, AtomicInteger())
            val o2 = File(work, "av.mp4")
            val args = Hls.joinArgs(Hls.joinInput(dv, vm, work, "fv"), Hls.joinInput(da, am, work, "fa"), o2, false)
            assertEquals(0, ff(*args.toTypedArray()))
            val st = streams(o2); assertTrue(st.contains("video")); assertTrue(st.contains("audio")); assertTrue(decodesClean(o2))

            // the site stopped serving a piece: reported as an expired link, not retried forever
            server.forbid.add("fm/v1.m4s".let { n -> vm.segs[1].url.removePrefix("https://c.test/") })
            val dx = File(work, "x")
            try { Hls.Saver(server, pauseMs = 1).save(vm, dx, AtomicInteger()); fail("expected expiry") } catch (e: Hls.ExpiredException) { assertEquals(403, e.code) }
        } finally { root.deleteRecursively(); work.deleteRecursively() }
    }

    /** The start piece changes midway (two sizes), the first one locked with the key, the second left open. */
    @Test fun startPieceChangesMidwayAndLockedStartPiece() {
        assumeTrue(hasFf())
        val root = createTempDir("hlsfix3"); val work = createTempDir("hlswork3")
        try {
            for ((n, size) in listOf("a" to "160x120", "b" to "320x240")) {
                File(root, n).mkdirs()
                assertEquals(0, ff("-f", "lavfi", "-i", "testsrc=duration=4:size=$size:rate=25", "-c:v", "libx264", "-g", "25", "-f", "hls", "-hls_time", "2",
                    "-hls_list_size", "0", "-hls_segment_type", "fmp4", "-hls_fmp4_init_filename", "init.mp4", "-hls_segment_filename", File(root, "$n/s%d.m4s").path, File(root, "$n/v.m3u8").path))
            }
            val key = ByteArray(16) { (it * 5 + 9).toByte() }; val iv = ByteArray(16) { (it + 1).toByte() }
            File(root, "k.bin").writeBytes(key)
            val ini = File(root, "a/init.mp4"); val plainInit = ini.readBytes(); ini.writeBytes(enc(plainInit, key, iv))
            for (f in listOf("a/s0.m4s", "a/s1.m4s", "b/s0.m4s", "b/s1.m4s")) File(root, f).let { it.writeBytes(enc(it.readBytes(), key, iv)) }
            val hexIv = iv.joinToString("") { "%02x".format(it) }
            val pl = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\",IV=0x$hexIv\n#EXT-X-MAP:URI=\"a/init.mp4\"\n#EXTINF:2,\na/s0.m4s\n#EXTINF:2,\na/s1.m4s\n" +
                "#EXT-X-DISCONTINUITY\n#EXT-X-MAP:URI=\"b/init.mp4\"\n#EXTINF:2,\nb/s0.m4s\n#EXTINF:2,\nb/s1.m4s\n#EXT-X-ENDLIST"
            val m = Hls.media(pl, "https://c.test/v.m3u8")
            assertEquals(2, m.inits.size); assertEquals(listOf(0, 0, 1, 1), m.segs.map { it.init })
            val d = File(work, "v"); Hls.Saver(Server(root, "https://c.test/"), pauseMs = 1).save(m, d, AtomicInteger())
            assertArrayEquals(plainInit, File(d, "init").readBytes())
            assertArrayEquals(File(root, "b/init.mp4").readBytes(), File(d, "init1").readBytes())
            val out = File(work, "o.mp4")
            assertEquals(0, ff(*Hls.joinArgs(Hls.joinInput(d, m, work, "v"), null, out, false).toTypedArray()))
            assertTrue("length " + probeDur(out), probeDur(out) in 7.5..8.5)
        } finally { root.deleteRecursively(); work.deleteRecursively() }
    }

    /** A server that ignores the asked range and sends the whole file. */
    @Test fun wholeFileInsteadOfRange() {
        val work = createTempDir("hlswork4")
        try {
            val all = ByteArray(100) { it.toByte() }
            val m = Hls.media("#EXTM3U\n#EXTINF:2,\n#EXT-X-BYTERANGE:10@0\nx.ts\n#EXTINF:2,\n#EXT-X-BYTERANGE:15\nx.ts\n#EXT-X-ENDLIST", "https://h/v.m3u8")
            Hls.Saver({ _, _, to -> to.writeBytes(all); 200 }, pauseMs = 1).save(m, work, AtomicInteger())
            assertArrayEquals(all.copyOfRange(0, 10), File(work, "000000").readBytes())
            assertArrayEquals(all.copyOfRange(10, 25), File(work, "000001").readBytes())
        } finally { work.deleteRecursively() }
    }

    @Test fun chosenQualityKeepsItsSoundAndErrorPagesAreNotLists() {
        val t = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",DEFAULT=YES,URI=\"a.m3u8\"\n#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=1,BANDWIDTH=900,RESOLUTION=640x360,AUDIO=\"a\"\nlo.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=2000,RESOLUTION=1280x720,AUDIO=\"a\"\nmid.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=3000,RESOLUTION=1280x720,AUDIO=\"a\"\nhi.m3u8"
        val m = Hls.master(t, "https://h/m.m3u8")
        val (v, a) = Hls.pick(m, 720, 2000)!!
        assertEquals("https://h/mid.m3u8", v.url); assertEquals("https://h/a.m3u8", a)
        assertEquals("https://h/lo.m3u8", Hls.pick(m, 360, 900)!!.first.url)
        assertEquals("https://h/hi.m3u8", Hls.pick(m, 720, 1)!!.first.url) // the rate changed on a fresh link: the best of that height
        assertTrue(Hls.isList(t)); assertFalse(Hls.isList("<html><body>Link expired</body></html>"))
    }

    private fun many(n: Int) = Hls.media("#EXTM3U\n" + (0 until n).joinToString("\n") { "#EXTINF:4,\n$it.ts" } + "\n#EXT-X-ENDLIST\n", "https://c.test/v/x.m3u8")
    private fun tmp() = java.nio.file.Files.createTempDirectory("parts").toFile()

    /** The server takes 2 connections and answers 403 to the others: all pieces still come. */
    @Test fun fewerConnectionsWhenTheServerRefusesSome() {
        val now = AtomicInteger(); val done = AtomicInteger(); val d = tmp()
        Hls.Saver({ _, _, to -> try { if (now.incrementAndGet() > 2) 403 else { Thread.sleep(3); to.writeBytes(ByteArray(300)); 200 } } finally { now.decrementAndGet() } }, 8, 5, pauseMs = 1).save(many(120), d, done)
        assertEquals(120, done.get()); d.deleteRecursively()
    }

    /** One piece the site does not have is left out; many of them mean the link is gone. */
    @Test fun missingPieces() {
        val done = AtomicInteger(); val d = tmp()
        val one = Hls.Saver({ u, _, to -> if (u.endsWith("/7.ts")) 404 else { to.writeBytes(ByteArray(300)); 200 } }, 8, 5, pauseMs = 1)
        one.save(many(60), d, done); assertEquals(59, done.get()); assertEquals(1, one.missing.get()); d.deleteRecursively()
        val e = tmp()
        try { Hls.Saver({ _, _, _ -> 404 }, 8, 5, pauseMs = 1).save(many(60), e, AtomicInteger()); fail("expected expiry") } catch (x: Hls.ExpiredException) { assertEquals(404, x.code) }
        e.deleteRecursively()
    }

    /** The link runs out midway (an error page comes in place of the pieces); the saved pieces stay for the next link. */
    @Test fun runsOutAndGoesOn() {
        val d = tmp(); var left = 25; val lock = Any()
        val f = Hls.Fetcher { _, _, to -> synchronized(lock) { if (left-- > 0) to.writeBytes(ByteArray(300)) else to.writeText("<html>expired</html>"); 200 } }
        var links = 0; val done = AtomicInteger()
        while (true) { done.set(0); try { Hls.Saver(f, 8, 5, pauseMs = 1).save(many(100), d, done); break } catch (x: Hls.ExpiredException) { links++; left = 25; assertTrue(links < 9) } }
        assertEquals(100, done.get()); assertTrue(links in 3..5); d.deleteRecursively()
    }

    @Test fun listStillGrowing() {
        val a = Hls.media("#EXTM3U\n#EXTINF:4,\n0.ts?t=1\n#EXTINF:4,\n1.ts?t=1\n", "https://c.test/v/x.m3u8"); val b = Hls.media("#EXTM3U\n#EXTINF:4,\n0.ts?t=2\n#EXTINF:4,\n1.ts?t=2\n#EXTINF:4,\n2.ts?t=2\n", "https://c.test/v/x.m3u8")
        assertTrue(Hls.grown(a, b)); assertEquals(Hls.signature(a, null, 0), Hls.signature(b, null, 0))
        val live = Hls.media("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:5\n#EXTINF:4,\n5.ts\n#EXTINF:4,\n6.ts\n#EXTINF:4,\n7.ts\n", "https://c.test/v/x.m3u8")
        assertTrue(!Hls.grown(a, live) && !Hls.sameStart(a, live))
    }

    /** The last pieces are not on the site (303 pieces, 8 answer 404): after a new link the rest is finished. */
    @Test fun theEndIsMissing() {
        val d = tmp(); val done = AtomicInteger()
        val sv = Hls.Saver({ u, _, to -> if (u.substringAfterLast('/').substringBefore('.').toInt() >= 295) 404 else { to.writeBytes(ByteArray(300)); 200 } }, 8, 5, pauseMs = 1)
        try { sv.save(many(303), d, done); fail("expected expiry") } catch (x: Hls.ExpiredException) { assertEquals(295, done.get()) }
        sv.lenient = true; done.set(0); sv.save(many(303), d, done)
        assertEquals(295, done.get()); assertEquals(8, sv.missing.get()); d.deleteRecursively()
    }

    /** The list the player gets for an unfinished download: own names, no keys or ranges, breaks and end mark kept. */
    @Test fun listForThePlayer() {
        val t = Hls.localList("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na/0.ts?t=1\n#EXT-X-DISCONTINUITY\n#EXTINF:3.5,\n#EXT-X-BYTERANGE:10@5\nhttps://o.test/x.jpg\n#EXT-X-ENDLIST\n", "https://c.test/v/x.m3u8", "v")
        assertEquals("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nv-000000.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:3.5,\nv-000001.ts\n#EXT-X-ENDLIST\n", t)
        val m = Hls.localList("#EXTM3U\n#EXT-X-MAP:URI=\"i.mp4\"\n#EXTINF:4,\n0.m4s\n#EXTINF:4,\n1.m4s\n#EXT-X-ENDLIST\n", "https://c.test/v/x.m3u8", "a")
        assertEquals("#EXTM3U\n#EXT-X-MAP:URI=\"a-i0.mp4\"\n#EXTINF:4,\na-000000.m4s\n#EXTINF:4,\na-000001.m4s\n#EXT-X-ENDLIST\n", m)
    }
}
