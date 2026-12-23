package com.rex.iptv.web

import com.rex.iptv.web.core.Deep
import org.junit.Assert.*
import org.junit.Test

class WebDeepTest {
    @Test fun ownCategories() {
        val u = { t: String -> SiteCats.make(t, "", "https://ex.com/")?.let { it.name + "|" + it.url } }
        assertEquals("Cricket|search:cricket", u(" cricket ")); assertEquals("Food|https://ex.com/category/food", u("/category/food"))
        assertEquals("Cute cats|https://ex.com/tag/cute-cats/", u("ex.com/tag/cute-cats/")); assertEquals("My list|https://ex.com/?s=a", u("https://ex.com/?s=a"))
        assertNull(u("  ")); assertEquals("Mine", SiteCats.make("x y", "Mine", "https://ex.com/")!!.name)
    }
    @Test fun robots() {
        val r = "User-agent: *\nDisallow: /x\nSitemap: https://ex.com/sitemap_index.xml\nsitemap: /video-sitemap.xml\nSitemap: https://other.com/s.xml"
        assertEquals(listOf("https://ex.com/sitemap_index.xml", "https://ex.com/video-sitemap.xml"), Deep.sitemapsFromRobots(r, "https://ex.com/"))
    }
    @Test fun videoSitemap() {
        val x = """<?xml version="1.0"?><urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9" xmlns:video="http://www.google.com/schemas/sitemap-video/1.1">
          <url><loc>https://ex.com/video/123/cool-clip</loc><video:video><video:thumbnail_loc>https://cdn.ex.com/t/123.jpg</video:thumbnail_loc><video:title>Cool clip</video:title><video:duration>754</video:duration></video:video></url>
          <url><loc>https://ex.com/about</loc></url></urlset>"""
        val r = Deep.sitemap(x, "https://ex.com/")
        assertEquals(1, r.cards.size)
        assertEquals("Cool clip", r.cards[0].title); assertEquals(754, r.cards[0].durationSec); assertEquals("https://cdn.ex.com/t/123.jpg", r.cards[0].thumb)
        assertEquals(listOf("https://ex.com/about"), r.pages)
    }
    @Test fun index() {
        val x = """<sitemapindex><sitemap><loc>https://ex.com/tag-sitemap.xml</loc></sitemap><sitemap><loc>https://ex.com/video-sitemap1.xml</loc></sitemap><sitemap><loc>https://ex.com/post-sitemap.xml</loc></sitemap></sitemapindex>"""
        val r = Deep.sitemap(x, "https://ex.com/")
        assertEquals("https://ex.com/video-sitemap1.xml", r.children[0]); assertEquals("https://ex.com/tag-sitemap.xml", r.children.last())
    }
    @Test fun rss() {
        val x = """<rss xmlns:media="http://search.yahoo.com/mrss/"><channel><item><title>Ep 1</title><link>https://ex.com/v/ep-1</link><media:thumbnail url="https://ex.com/i/1.jpg"/><media:content url="https://ex.com/v.mp4" duration="61"/></item>
          <item><title>No pic</title><link>https://ex.com/v/2</link></item></channel></rss>"""
        val c = Deep.feed(x, "https://ex.com/")
        assertEquals(1, c.size); assertEquals("Ep 1", c[0].title); assertEquals(61, c[0].durationSec)
    }
    @Test fun json() {
        val j = """{"data":{"items":[{"id":1,"title":"First video","url":"/video/1/first","thumb":"https://ex.com/1.jpg","duration":"12:30"},{"id":2,"name":"Second","link":"https://ex.com/video/2/second","image":{"url":"/2.jpg"},"length":95}]}}"""
        val c = Deep.cardsFromAnswer(j, "https://ex.com/list")
        assertEquals(2, c.size); assertEquals("https://ex.com/video/1/first", c[0].page); assertEquals(750, c[0].durationSec); assertEquals("https://ex.com/2.jpg", c[1].thumb)
    }
    @Test fun nextApi() {
        assertEquals("https://ex.com/api/videos?page=3&x=1", Deep.nextApi("https://ex.com/api/videos?page=2&x=1", 24))
        assertEquals("https://ex.com/ajax/more?offset=48", Deep.nextApi("https://ex.com/ajax/more?offset=24", 24))
        assertEquals("https://ex.com/latest/page/5/", Deep.nextApi("https://ex.com/latest/page/4/", 0))
        assertTrue(Deep.looksApi("https://ex.com/api/videos?page=2", "https://ex.com/"))
        assertFalse(Deep.looksApi("https://ex.com/app.js?page=2", "https://ex.com/"))
        assertFalse(Deep.looksApi("https://ads.other.com/api?page=2", "https://ex.com/"))
    }
    @Test fun pageCard() {
        val h = """<html><head><meta property="og:type" content="video.other"><meta property="og:title" content="Hello"><meta property="og:image" content="/p.jpg"><meta property="video:duration" content="300"></head></html>"""
        val c = Deep.pageCard(h, "https://ex.com/v/9")!!
        assertEquals("Hello", c.title); assertEquals("https://ex.com/p.jpg", c.thumb); assertEquals(300, c.durationSec)
    }
}
