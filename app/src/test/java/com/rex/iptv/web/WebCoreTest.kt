package com.rex.iptv.web

import com.rex.iptv.web.core.Extractors
import com.rex.iptv.web.core.JsUnpacker
import com.rex.iptv.web.core.Probe
import com.rex.iptv.web.core.Resolver
import com.rex.iptv.web.core.Scraper
import com.rex.iptv.web.core.Stream
import com.rex.iptv.web.core.StreamFinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebCoreTest {
    private val listing = """
        <html><body>
        <nav><a href="/categories/"><img src="/i/cat.png">Categories</a><a href="/tags/funny/"><img src="/i/t.png">Funny</a></nav>
        <div class="ad"><a href="https://ads.example.net/click?id=1"><img src="https://ads.example.net/b.jpg"></a></div>
        ${(1..8).joinToString("") { i -> """
        <div class="thumb-block">
          <a href="/video/10000$i/some-long-video-title-$i/"><img data-src="https://cdn.site.com/t/$i.jpg" src="data:image/gif;base64,R0lG" alt="Video number $i">
             <video class="preview" src="https://cdn.site.com/previews/$i.mp4"></video></a>
          <span class="duration">1$i:2$i</span>
          <p class="title"><a href="/video/10000$i/some-long-video-title-$i/">Video number $i</a></p>
        </div>""" }}
        <div class="pagination"><a href="/latest/2/">2</a><a href="/latest/3/">3</a></div>
        </body></html>
    """.trimIndent()

    @Test fun listingKeepsVideoLinksOnly() {
        val cards = Scraper.parseListing(listing, "https://www.site.com/latest/")
        assertEquals(8, cards.size)
        assertTrue(cards.all { it.page.contains("/video/") })
        assertEquals("https://cdn.site.com/t/1.jpg", cards[0].thumb)
        assertEquals(11 * 60 + 21, cards[0].durationSec)
        assertEquals("Video number 1", cards[0].title)
    }

    @Test fun nextPageByNumber() {
        assertEquals("https://www.site.com/latest/2/", Scraper.nextPage(listing, "https://www.site.com/latest/", 1))
    }

    @Test fun guessedPages() {
        assertEquals("https://a.com/new/page/3/", Scraper.guessPage("https://a.com/new/page/2/", 3))
        assertEquals("https://a.com/list?page=4", Scraper.guessPage("https://a.com/list?page=3", 4))
        assertEquals("https://a.com/page/2/", Scraper.guessPage("https://a.com/", 2))
    }

    @Test fun numericSitesGroupTogether() {
        val html = "<body>" + (1..6).joinToString("") { "<a href='/$it$it$it$it$it$it'><img src='/t/$it.jpg'><b>Clip title $it</b></a>" } +
            "<a href='/models/abc'><img src='/m.jpg'>Model</a></body>"
        val cards = Scraper.parseListing(html, "https://num123.site/")
        assertEquals(6, cards.size)
    }

    @Test fun jsonLd() {
        val html = """<script type="application/ld+json">{"@context":"https://schema.org","@type":"ItemList","itemListElement":[
            {"@type":"VideoObject","name":"First","url":"https://a.com/v/1","thumbnailUrl":["https://a.com/1.jpg"],"duration":"PT12M5S"}]}</script>"""
        val cards = Scraper.parseListing(html, "https://a.com/")
        assertEquals(1, cards.size)
        assertEquals(725, cards[0].durationSec)
    }

    @Test fun finderSkipsPreviewsAndAds() {
        val html = """
            <video src="https://cdn.site.com/previews/1.mp4"></video>
            <script>var player = {sources:[{file:"https:\/\/cdn.site.com\/hls\/abc\/master.m3u8"}]};
            var ad = "https://imasdk.googleapis.com/js/x.mp4"; var t = "https://cdn.site.com/trailer_1.mp4";
            html5player.setVideoUrlHigh('https://cdn.site.com/full/1080p.mp4');</script>
            <iframe src="https://player.host.com/e/xyz"></iframe>
        """
        val f = StreamFinder.find(html, "https://www.site.com/video/1/")
        val urls = f.streams.map { it.url }
        assertTrue(urls.contains("https://cdn.site.com/hls/abc/master.m3u8"))
        assertTrue(urls.contains("https://cdn.site.com/full/1080p.mp4"))
        assertFalse(urls.any { it.contains("preview") || it.contains("trailer") || it.contains("imasdk") })
        assertEquals(listOf("https://player.host.com/e/xyz"), f.iframes)
    }

    @Test fun pickDropsShortClipsWhenLongExists() {
        val a = Stream("https://x/a.mp4", "", "Page", durationSec = 25, checked = true)
        val b = Stream("https://x/b.m3u8", "", "Page", durationSec = 1500, height = 720, checked = true)
        val c = Stream("https://x/c.mp4", "", "Page", durationSec = 1490, height = 1080, checked = true)
        val out = Resolver.pick(listOf(a, b, c), 60)
        assertEquals(listOf("https://x/c.mp4", "https://x/b.m3u8"), out.map { it.url })
    }

    @Test fun unpacker() {
        val packed = "eval(function(p,a,c,k,e,d){return p}('0 1=\"2://3.4/5.6\";',7,7,'var|src|https|cdn|com|video|m3u8'.split('|'),0,{}))"
        val out = JsUnpacker.unpackAll(packed)
        assertTrue(out, out.contains("var src=\"https://cdn.com/video.m3u8\""))
    }

    @Test fun streamTapeExpr() {
        val e = " '//streamtape.com/get_video?id=abc&expires=1&ip=x&token=' + ('xcdtok123').substring(1).substring(2)"
        assertEquals("//streamtape.com/get_video?id=abc&expires=1&ip=x&token=tok123", Extractors.evalConcat(e))
    }

    @Test fun mp4Header() {
        // minimal mvhd v0: timescale 1000, duration 90000 -> 90 s
        val box = byteArrayOf(0, 0, 0, 108) + "mvhd".toByteArray() + byteArrayOf(0, 0, 0, 0) + ByteArray(8) +
            byteArrayOf(0, 0, 0x03, 0xE8.toByte()) + byteArrayOf(0, 1, 0x5F, 0x90.toByte()) + ByteArray(80)
        assertEquals(90, Probe.mp4Duration(box))
    }

    @Test fun shapes() {
        assertEquals(Scraper.shapeOf("https://a.com/video/123/foo-bar-baz-qux/"), Scraper.shapeOf("https://a.com/video/456/other-title-here-x/"))
        assertFalse(Scraper.shapeOf("https://a.com/video/123/foo-bar-baz-qux/") == Scraper.shapeOf("https://a.com/tags/funny/"))
    }
}

class MoreTest {
    @Test fun dottedIds() {
        val html = "<body>" + (1..5).joinToString("") { "<div><a href='/video.ab${it}cd$it/some_title_$it'><img src='/t/$it.jpg' alt='Title number $it'></a><span>${it}0:00</span></div>" } +
            "<a href='/c/Amateur-65'><img src='/c.jpg'>Amateur</a><a href='/c/Funny-12'><img src='/c2.jpg'>Funny</a></body>"
        val cards = com.rex.iptv.web.core.Scraper.parseListing(html, "https://www.tube.com/")
        org.junit.Assert.assertEquals(5, cards.size)
    }
    @Test fun wordpressSlugs() {
        val html = "<body>" + (1..6).joinToString("") { "<article><a href='/my-great-video-number-$it/'><img data-lazy-src='/wp/$it.jpg'></a><h2><a href='/my-great-video-number-$it/'>Great video $it</a></h2></article>" } +
            "<a href='/category/news/'><img src='/n.jpg'>News</a></body>"
        val cards = com.rex.iptv.web.core.Scraper.parseListing(html, "https://blog.example.org/")
        org.junit.Assert.assertEquals(6, cards.size)
        org.junit.Assert.assertEquals("Great video 1", cards[0].title)
    }
}

class NumberedTest {
    private val vk = "<body><nav><a href='/videos/top'>Top</a><a href='/videos/new'>New</a><a href='/playlist/-92763839202_5'>Funny</a></nav>" +
        (1..8).joinToString("") { "<div class='pl'><a href='/playlist/-92763839202_$it'><img src='/p/$it.jpg'><span>Album $it</span><span>${it}0 videos</span></a></div>" } +
        (1..5).joinToString("") { "<div class='v'><a href='/video-92763839202_45623901$it'><img src='/v/$it.jpg' alt='Clip title number $it'></a></div>" } + "</body>"

    @Test fun numericVideosBeatAlbums() {
        val cards = com.rex.iptv.web.core.Scraper.parseListing(vk, "https://vkvid.example/")
        org.junit.Assert.assertTrue(cards.map { it.page }.toString(), cards.all { it.page.contains("/video-") })
        org.junit.Assert.assertEquals(5, cards.size)
        org.junit.Assert.assertEquals("-92763839202_456239011", com.rex.iptv.web.core.Scraper.numericIdOf(cards[0].page))
    }
    @Test fun categoriesFromMenuAndAlbums() {
        val cats = com.rex.iptv.web.core.Scraper.categories(vk, "https://vkvid.example/")
        val names = cats.map { it.name }
        org.junit.Assert.assertTrue(names.toString(), names.contains("Top") && names.contains("Funny"))
        org.junit.Assert.assertFalse(names.any { it.startsWith("Clip") })
    }
    @Test fun relatedOnVideoPage() {
        val page = "<body><video src='x.mp4'></video>" + (1..4).joinToString("") { "<a href='/video-111_22$it'><img src='/r/$it.jpg' alt='Rel $it title'></a>" } +
            "<a href='/video-111_221'><img src='/r/1.jpg' alt='self'></a></body>"
        val rel = com.rex.iptv.web.core.Scraper.related(page, "https://vkvid.example/video-111_221")
        org.junit.Assert.assertEquals(3, rel.size)
    }
}

class CollectionsTest {
    @Test fun categoryPageGivesCollections() {
        val html = "<body>" + (1..10).joinToString("") { "<div><a href='/category/name-$it/'><img src='/c/$it.jpg'><span>Name $it</span><span>${it}23 videos</span></a></div>" } + "</body>"
        val (v, c) = com.rex.iptv.web.core.Scraper.analyze(html, "https://site.example/categories/")
        org.junit.Assert.assertEquals(0, v.size)
        org.junit.Assert.assertEquals(10, c.size)
        val cats = com.rex.iptv.web.core.Scraper.categories(html, "https://site.example/categories/")
        org.junit.Assert.assertTrue(cats.toString(), cats.size >= 10 && cats.any { it.name == "Name 3" })
    }
    @Test fun findsCategoriesPage() {
        val html = "<body><a href='/categories/'>Categories</a><a href='/tags/'>Tags</a><a href='/x'>X</a></body>"
        org.junit.Assert.assertEquals(2, com.rex.iptv.web.core.Scraper.categoriesPage(html, "https://site.example/").size)
    }
}

class ProvidersTest {
    @Test fun dailymotionApi() {
        val d = com.rex.iptv.web.core.Dailymotion
        org.junit.Assert.assertTrue(d.apiUrl("https://www.dailymotion.com/", 2).contains("/videos?") )
        org.junit.Assert.assertTrue(d.apiUrl("https://www.dailymotion.com/someuser", 1).contains("/user/someuser/videos"))
        org.junit.Assert.assertTrue(d.apiUrl("https://www.dailymotion.com/playlist/x6abc", 1).contains("/playlist/x6abc/videos"))
        org.junit.Assert.assertTrue(d.apiUrl("https://www.dailymotion.com/?rex=channel&c=news", 1).contains("channel=news"))
        val json = """{"page":1,"limit":48,"has_more":true,"list":[{"id":"x8abc","title":"Hello","duration":125,"thumbnail_480_url":"https://s1.dmcdn.net/a.jpg"},{"id":"x9p","title":"Priv","private":true}]}"""
        val p = d.parse(json)
        org.junit.Assert.assertEquals(1, p.cards.size)
        org.junit.Assert.assertEquals("https://www.dailymotion.com/video/x8abc", p.cards[0].page)
        org.junit.Assert.assertEquals("2", p.next)
        org.junit.Assert.assertEquals("x8abc", d.videoId("https://www.dailymotion.com/video/x8abc"))
    }
    @Test fun redditJson() {
        val r = com.rex.iptv.web.core.Reddit
        org.junit.Assert.assertTrue(r.apiUrl("https://www.reddit.com/r/funny/?rex=top&t=week", "").startsWith("https://www.reddit.com/r/funny/top.json?limit=100&raw_json=1&t=week"))
        org.junit.Assert.assertTrue(r.apiUrl("https://www.reddit.com/", "abc").contains("/r/videos/hot.json") )
        val json = """{"data":{"after":"t3_x","children":[
          {"data":{"title":"A","permalink":"/r/v/comments/1/a/","is_self":false,"secure_media":{"reddit_video":{"hls_url":"https://v.redd.it/1/HLSPlaylist.m3u8","duration":40}},"preview":{"images":[{"source":{"url":"https://p/1.jpg"}}]}}},
          {"data":{"title":"B","permalink":"/r/v/comments/2/b/","is_self":false,"url":"https://www.youtube.com/watch?v=abc","thumbnail":"https://p/2.jpg"}},
          {"data":{"title":"C","permalink":"/r/v/comments/3/c/","is_self":true}}]}}"""
        val p = r.parse(json)
        org.junit.Assert.assertEquals(2, p.cards.size)
        org.junit.Assert.assertEquals("https://v.redd.it/1/HLSPlaylist.m3u8", p.cards[0].stream)
        org.junit.Assert.assertEquals("https://www.youtube.com/watch?v=abc", p.cards[1].page)
        org.junit.Assert.assertEquals("t3_x", p.next)
    }
}

class ThinListingTest {
    @Test fun signedNumericSiblingAndScriptCards() {
        val html = "<body>" + (1..6).joinToString("") { i ->
            "<div><img src='/t/$i.jpg'><span>1$i:00</span><a href='/-087228719704164$i'>Video title $i</a></div>"
        } + "<script>var x=[\"/-0872287197041650\",\"/-0872287197041651\"];</script>" +
            "<div data-id='-0872287197041652' title='Data video'></div></body>"
        val cards = Scraper.parseListing(html, "https://example.com/")
        assertTrue(cards.toString(), cards.size >= 9)
        assertTrue(cards.any { it.page.endsWith("-0872287197041650") })
        assertEquals("", Scraper.guessPage("https://example.com/-0872287197041644", 2))
    }
    @Test fun slugVideosWithoutThumbs() {
        val html = "<body>" + (1..8).joinToString("") { i ->
            "<div><a href='/videos/long-video-slug-number-$i?utm_source=ext_shared'>Long video title $i</a><span>1$i:30</span></div>"
        } + (1..10).joinToString("") { i -> "<a href='/category/cat-$i'><img src='/c/$i.jpg'>Category $i 100 videos</a>" } + "</body>"
        val cards = Scraper.parseListing(html, "https://example.com/videos/isudje-dush-da-ist-ein-zhster-isisim-xhjsivmu")
        assertEquals(cards.toString(), 8, cards.size)
        assertEquals("", Scraper.guessPage("https://example.com/videos/long-video-slug-number-1", 2))
    }
    @Test fun relatedDistinctSameThumbTitle() {
        Related.referer = "https://example.com/"
        Related.siteCards = (1..6).map { com.rex.iptv.web.core.Card("https://example.com/-087228719704165$it", "Same long title here", "https://example.com/p.jpg", 600) }
        Related.build("https://example.com/-0872287197041644", "Same long title here", null)
        assertEquals(6, Related.next(20).size)
    }
    @Test fun relatedSameVideoOtherAddressOnce() {
        Related.referer = "https://example.com/"
        Related.siteCards = listOf(
            com.rex.iptv.web.core.Card("https://example.com/v/111/a-long-video-title", "A long video title here", "https://cdn.example.com/t/111.jpg", 600),
            com.rex.iptv.web.core.Card("https://example.com/watch?id=111", "A long video title here", "https://cdn.example.com/t/111.jpg", 600),
            com.rex.iptv.web.core.Card("https://example.com/v/222/another-one", "Another long title for this", "https://cdn.example.com/t/222.jpg", 600))
        Related.build("https://example.com/v/999/playing-now", "Playing now title", null)
        assertEquals(2, Related.next(20).size)
    }
}

class NumberToolTest {
    private val T = com.rex.iptv.web.core.NumberTool

    private val home = (1..5).joinToString("") { """<a href="/-087228719704164$it"><img src="https://thumbs.abcd.com/t/87228719704164$it/1.jpg" alt="Clip number $it"><span class="duration">1$it:00</span></a>""" }
    @Test fun oneKeyPerNumber() {
        val k = T.videoKey("https://abcd.com/-0872287197041641")
        assertEquals(k, T.videoKey("https://www.abcd.com/-0872287197041641?from=home")); assertEquals(k, T.videoKey("https://abcd.com/-872287197041641/some-title"))
        assertFalse(k == T.videoKey("https://abcd.com/-0872287197041642")); assertEquals("", T.videoKey("https://abcd.com/watch/5"))
        assertFalse(T.videoKey("https://v.com/video-12345678901_55") == T.videoKey("https://v.com/video-12345678901_56"))
    }
    @Test fun anyNumberedSite() {
        assertTrue(T.looksNumbered(home, "https://longname.net/")); assertFalse(T.looksNumbered("<a href='/-0872287197041641'>x</a>", "https://longname.net/"))
        assertEquals("-0872287197041641", T.seedId("https://longname.net/-0872287197041641/some-title"))
        assertEquals("-0872287197041641", com.rex.iptv.web.core.Scraper.numericIdOf("https://longname.net/-0872287197041641/some-title"))
    }
    @Test fun listAnswersOfNumberedSites() {
        val known = com.rex.iptv.web.core.Scraper.parseListing("<html><body>$home</body></html>", "https://abcd.com/")
        assertEquals(5, known.size); assertEquals("-0", T.prefixOf(known))
        fun item(id: Long, n: String) = """{"file":{"id":$id,"fl_duration":725,"stuff":{"sf_name":"$n"}},"fact":[{"id":55,"owner_id":998877665544}],"tags":[{"name":"T"}]}"""
        val j = org.json.JSONTokener("[" + item(872287197041641, "One") + "," + item(872287197041642, "Two") + "," + item(872287197049999, "New one") + "]").nextValue()
        val s = T.learn(j, known)!!
        assertEquals("id", s.key)
        val c = T.cardsFromJson(j, s)
        assertEquals(3, c.size); assertEquals("https://abcd.com/-0872287197049999", c[2].page); assertEquals("New one", c[2].title); assertEquals(725, c[2].durationSec)
        assertEquals("https://thumbs.abcd.com/t/872287197049999/1.jpg", c[2].thumb)
        assertNull(T.learn(org.json.JSONTokener("""{"a":[{"id":1},{"id":872287197041641}]}""").nextValue(), known))
    }
    @Test fun streamToPage() {
        assertEquals("https://abcd.com/-0872287197041644", T.pageForStream("https://video.abcd.com/key=FsCpKmJlJyOTfS+eAgIB2A,end=1797936133,limit=10/data=9e3e77c207/media=hls4A/1080p/872287197041644.mp4.m3u8"))
        assertEquals("", T.pageForStream("https://video.abcd.com/movie.mp4"))
        val f = com.rex.iptv.web.core.StreamFinder.find("""<script>var p={"src":"https:\/\/video.abcd.com\/key=FsCp+e,end=17,limit=10\/media=hls4A\/1080p\/872287197041644.mp4.m3u8"}</script>""", "https://abcd.com/-0872287197041644").streams
        assertEquals(1, f.size); assertEquals("hls", f[0].kind); assertEquals(1080, f[0].height)
    }
    @Test fun otherApiHosts() {
        val D = com.rex.iptv.web.core.Deep
        assertTrue(D.looksOtherApi("https://api.example.org/facts/tag?slug=index&limit=48&offset=48", "https://abcd.com/"))
        assertFalse(D.looksOtherApi("https://x.com/app.js?offset=1", "https://abcd.com/")); assertFalse(D.looksOtherApi("https://x.com/list", "https://abcd.com/"))
    }
    @org.junit.Test fun fourLetterSites() {
        org.junit.Assert.assertTrue(T.isFourLetterSite("https://abcd.com/-0872287197041644"))
        org.junit.Assert.assertTrue(T.isFourLetterSite("https://www.bccd.onl/-0872287197041644"))
        org.junit.Assert.assertTrue(T.isFourLetterSite("https://m.accd.com/"))
        org.junit.Assert.assertFalse(T.isFourLetterSite("https://example.com/-0872287197041644"))
        org.junit.Assert.assertFalse(T.isFourLetterSite("https://abcd.org/-0872287197041644"))
        org.junit.Assert.assertEquals("-0872287197041644", T.seedId("https://abcd.com/-0872287197041644"))
        org.junit.Assert.assertTrue(T.isNumberSite("https://abcd.onl/-0872287197041644"))
    }
    @org.junit.Test fun changingNumbersBecomeFrontCards() {
        val html = """
        <body>
        <a href="/-0872287197041644">one</a>
        <script>var v=[{"id":"-0872287197041650","title":"Second video","thumbnail":"https://cdn.abcd.com/t/2.jpg","duration":754},
        {"video_id":-0872287197041651,"title":"Third video","duration":"12:05"},
        {"id":"-12345","title":"too short"}];
        var u="\/-0872287197041652"; var d="https://abcd.com/-0872287197041650";</script>
        <div data-id="-0872287197041653"></div>
        </body>"""
        val cards = T.cards(html, "https://abcd.com/-0872287197041644")
        org.junit.Assert.assertEquals(cards.toString(), 5, cards.size)
        org.junit.Assert.assertTrue(cards.all { it.page.startsWith("https://abcd.com/-087") })
        val second = cards.first { it.page.endsWith("650") }
        org.junit.Assert.assertEquals("Second video", second.title)
        org.junit.Assert.assertEquals("https://cdn.abcd.com/t/2.jpg", second.thumb)
        org.junit.Assert.assertEquals(754, second.durationSec)
        org.junit.Assert.assertEquals(725, cards.first { it.page.endsWith("651") }.durationSec)
        org.junit.Assert.assertFalse(cards.any { it.page.endsWith("-12345") })
    }
    @org.junit.Test fun sameSiteOnlyAndPairShape() {
        val html = """<script>var a="https://other.com/-0872287197041699";
        var b={"oid":-92763839202,"id":456239017}; var c="/video-92763839202_456239018";</script>"""
        val cards = T.cards(html, "https://bccd.onl/-0872287197041644")
        org.junit.Assert.assertFalse(cards.any { it.page.contains("other.com") })
        org.junit.Assert.assertTrue(cards.toString(), cards.any { it.page == "https://bccd.onl/video-92763839202_456239017" })
        org.junit.Assert.assertTrue(cards.any { it.page == "https://bccd.onl/video-92763839202_456239018" })
    }
}

class FrameworkDataTest {
    @org.junit.Test fun nextDataCardsBecomeFrontCards() {
        val html = """<html><body><div id="__next"></div>
        <script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"videos":[
          {"id":1,"title":"First hidden video","url":"/watch/first-hidden-video","thumbnail":"/t/1.jpg","duration":754},
          {"id":2,"title":"Second hidden video","href":"https://site.example/videos/second-hidden","poster":"https://cdn.example/2.jpg","duration":"12:05","playbackUrl":"/hls/second/master.m3u8"},
          {"id":3,"title":"Funny category","url":"/category/funny","thumbnail":"/t/c.jpg","duration":0},
          {"id":4,"title":"A plain article","url":"/blog/some-article","image":"/t/a.jpg"}
        ],"menu":[{"title":"Home page","url":"/home","image":"/t/h.jpg"}]}}}</script>
        </body></html>"""
        val cards = Scraper.parseListing(html, "https://site.example/")
        org.junit.Assert.assertEquals(cards.toString(), 2, cards.size)
        org.junit.Assert.assertEquals(754, cards[0].durationSec)
        org.junit.Assert.assertEquals("https://site.example/t/1.jpg", cards[0].thumb)
        org.junit.Assert.assertEquals(725, cards[1].durationSec)
        org.junit.Assert.assertEquals("https://site.example/hls/second/master.m3u8", cards[1].stream)
    }

    @org.junit.Test fun nuxtDevalueCardsAndStreams() {
        // Nuxt 3 devalue payload: flat array, objects hold indexes into it.
        val html = """<html><body><div id="__nuxt"></div>
        <script id="__NUXT_DATA__" type="application/json">[
          {"data":1}, {"videos":2}, [3,4],
          {"title":5,"url":6,"thumbnail":7,"duration":8},
          {"title":9,"url":10,"thumbnail":11,"duration":12},
          "Nuxt first video","/watch/nuxt-first","/t/n1.jpg",601,
          "Nuxt second video","/watch/nuxt-second","/t/n2.jpg",602
        ]</script></body></html>"""
        val cards = Scraper.parseListing(html, "https://nuxt.example/")
        org.junit.Assert.assertEquals(cards.toString(), 2, cards.size)
        org.junit.Assert.assertEquals("Nuxt first video", cards[0].title)
        org.junit.Assert.assertEquals(602, cards[1].durationSec)
    }

    @org.junit.Test fun windowNuxtStateCards() {
        val html = """<html><body><script>window.__NUXT__={"state":{"videos":[
          {"title":"State video one","permalink":"/video/state-one","thumbnailUrl":"/t/s1.jpg","durationSec":700},
          {"title":"State video two","permalink":"/video/state-two","thumbnailUrl":"/t/s2.jpg","durationSec":701}
        ]}};</script></body></html>"""
        val cards = Scraper.parseListing(html, "https://state.example/")
        org.junit.Assert.assertEquals(cards.toString(), 2, cards.size)
        org.junit.Assert.assertEquals(700, cards[0].durationSec)
    }

    @org.junit.Test fun nextDataRelativeStreamsWithHeights() {
        val html = """<html><body>
        <script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"video":{
          "title":"Watch me","duration":900,
          "sources":[{"height":720,"url":"/hls/watch/720p.m3u8"},{"height":1080,"url":"/hls/watch/1080p.m3u8"}],
          "previewUrl":"/previews/watch.mp4"
        }}}}</script></body></html>"""
        val f = StreamFinder.find(html, "https://site.example/watch/watch-me")
        val byUrl = f.streams.associateBy { it.url }
        org.junit.Assert.assertEquals(f.streams.toString(), 1080, byUrl["https://site.example/hls/watch/1080p.m3u8"]?.height)
        org.junit.Assert.assertEquals(720, byUrl["https://site.example/hls/watch/720p.m3u8"]?.height)
        org.junit.Assert.assertEquals(900, byUrl["https://site.example/hls/watch/1080p.m3u8"]?.durationSec)
        org.junit.Assert.assertFalse(f.streams.any { it.url.contains("preview") })
    }

    @org.junit.Test fun junkFrameworkDataGivesNothing() {
        val html = """<html><body>
        <script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"user":{"name":"Some User","url":"/user/some","image":"/t/u.jpg"}}}}</script>
        <script id="__NUXT_DATA__" type="application/json">not json at all</script>
        </body></html>"""
        org.junit.Assert.assertEquals(0, Scraper.parseListing(html, "https://site.example/").size)
        org.junit.Assert.assertTrue(StreamFinder.find(html, "https://site.example/watch/x").streams.isEmpty())
    }
}
