package com.sneha.videotracker.core

import org.junit.Assert.*
import org.junit.Test

class FeedParserTest {
    private val ytAtom = """<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns:media="http://search.yahoo.com/mrss/" xmlns="http://www.w3.org/2005/Atom">
 <link rel="self" href="http://www.youtube.com/feeds/videos.xml?channel_id=UC_x5XG1OV2P6uZZ5FSM9Ttw"/>
 <title>Google for Developers</title>
 <entry>
  <id>yt:video:abcDEF12345</id>
  <yt:videoId>abcDEF12345</yt:videoId>
  <title>First video</title>
  <link rel="alternate" href="https://www.youtube.com/watch?v=abcDEF12345"/>
  <published>2026-11-29T10:00:00+00:00</published>
  <media:group><media:thumbnail url="https://i1.ytimg.com/vi/abcDEF12345/hqdefault.jpg" width="480" height="360"/></media:group>
 </entry>
</feed>"""

    private val rss = """<?xml version="1.0"?>
<rss version="2.0" xmlns:media="http://search.yahoo.com/mrss/"><channel>
 <title>My Blog</title><link>https://example.com</link>
 <item><title>Post with image</title><link>https://example.com/p1</link><guid>p1</guid>
   <pubDate>Sun, 29 Nov 2026 08:30:00 GMT</pubDate><media:content url="https://example.com/a.jpg" medium="image"/></item>
 <item><title>Embedded YT</title><link>https://youtu.be/ZZZZZZZZZZZ</link>
   <pubDate>Sat, 28 Nov 2026 08:30:00 +0530</pubDate></item>
 <item><title>Img in description</title><link>https://example.com/p3</link>
   <description><![CDATA[<p>Hi <img src="/img/c.png"></p>]]></description></item>
</channel></rss>"""

    @Test fun parsesYouTubeAtom() {
        val f = FeedParser.parse(ytAtom)
        assertEquals("Google for Developers", f.title)
        val v = f.items.single()
        assertEquals("abcDEF12345", v.key)
        assertEquals("First video", v.title)
        assertEquals("https://www.youtube.com/watch?v=abcDEF12345", v.link)
        assertEquals("https://i1.ytimg.com/vi/abcDEF12345/hqdefault.jpg", v.thumbnail)
        assertEquals(1795946400000L, v.publishedAt)
    }

    @Test fun parsesRss() {
        val f = FeedParser.parse(rss, "https://example.com/feed")
        assertEquals("My Blog", f.title)
        assertEquals(3, f.items.size)
        assertEquals("https://example.com/a.jpg", f.items[0].thumbnail)
        assertNotNull(f.items[0].publishedAt)
        assertEquals("ZZZZZZZZZZZ", f.items[1].key)
        assertEquals(YouTube.thumbnail("ZZZZZZZZZZZ"), f.items[1].thumbnail)
        assertNull(f.items[2].publishedAt)
    }

    @Test fun detectsFeedVsHtml() {
        assertTrue(FeedParser.looksLikeFeed(rss, "text/xml"))
        assertTrue(FeedParser.looksLikeFeed(ytAtom, null))
        assertFalse(FeedParser.looksLikeFeed("<!DOCTYPE html><html><body>rss</body></html>", "text/html"))
    }

    @Test fun youtubeUrls() {
        assertEquals(YouTube.channelFeed("UC_x5XG1OV2P6uZZ5FSM9Ttw"),
            YouTube.directFeedUrl("https://www.youtube.com/channel/UC_x5XG1OV2P6uZZ5FSM9Ttw/videos"))
        assertNull(YouTube.directFeedUrl("https://www.youtube.com/@GoogleDevelopers"))
        assertEquals("dQw4w9WgXcQ", YouTube.videoId("https://www.youtube.com/watch?feature=x&v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", YouTube.videoId("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
        assertEquals("UC_x5XG1OV2P6uZZ5FSM9Ttw", YouTube.channelIdFromHtml(
            """<html><link rel="canonical" href="https://www.youtube.com/channel/UC_x5XG1OV2P6uZZ5FSM9Ttw"></html>"""))
    }

    @Test fun htmlDiscoveryAndScrape() {
        val html = """<html><head><title>Site</title>
            <link rel="alternate" type="application/rss+xml" href="/feed.xml"></head><body>
            <iframe src="https://www.youtube.com/embed/AAAAAAAAAAA" title="Embed one"></iframe>
            <a href="https://youtu.be/BBBBBBBBBBB">Linked video</a>
            <video poster="/p.jpg"><source src="/v.mp4"></video>
            <iframe src="https://player.vimeo.com/video/123"></iframe></body></html>"""
        assertEquals(listOf("https://site.test/feed.xml"), HtmlScanner.discoverFeeds(html, "https://site.test/"))
        val vids = HtmlScanner.scrapeVideos(html, "https://site.test/")
        assertEquals(listOf("AAAAAAAAAAA", "vimeo:123", "https://site.test/v.mp4", "BBBBBBBBBBB"), vids.map { it.key })
        assertEquals("Embed one", vids[0].title)
        assertEquals("https://site.test/p.jpg", vids[2].thumbnail)
    }

    @Test fun galleryCards() {
        val card = { id: Int, date: String -> """
            <figure><a href="/video/watch/$id/clip-$id?ref=1"><picture><img src="data:image/svg+xml,x"
               data-srcset="https://img.test/$id/320.jpg 320w,https://img.test/$id/640.jpg 640w,https://img.test/$id/960.jpg 960w"></picture></a>
             <figcaption><span class="title"><a href="/video/watch/$id/clip-$id?ref=1">Clip number $id</a></span>
             <span class="date">$date</span></figcaption></figure>""" }
        val html = "<html><body><a href='/video/gallery'>Videos</a><a href='/join'>Join</a>" +
            card(1, "Nov 20, 2026") + card(2, "Nov 13, 2026") + "</body></html>"
        val vids = HtmlScanner.scrapeVideos(html, "https://site.test/video/gallery?x=1")
        assertEquals(2, vids.size)
        assertEquals("Clip number 1", vids[0].title)
        assertEquals("https://site.test/video/watch/1/clip-1?ref=1", vids[0].link)
        assertEquals("https://img.test/1/640.jpg", vids[0].thumbnail)
        assertEquals(Dates.parse("Nov 20, 2026"), vids[0].publishedAt)
        assertNotNull(vids[1].publishedAt)
        assertTrue(vids[0].publishedAt!! > vids[1].publishedAt!!)
    }
}
