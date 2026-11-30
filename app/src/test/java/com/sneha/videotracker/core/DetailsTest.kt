package com.sneha.videotracker.core

import org.junit.Assert.*
import org.junit.Test

class DetailsTest {
    @Test fun extractsPlayerSourcesAndMeta() {
        val html = """<html><head>
            <meta property="og:title" content="Site - Great Clip">
            <meta property="og:site_name" content="Site">
            <meta property="og:image" content="https://img.test/c.jpg">
            <meta property="og:description" content="Short text">
            </head><body>
            <video poster="https://img.test/p.jpg">
              <source src="https://cdn.test/t_480.mp4?st=a&amp;e=1" res="270" label="480x270">
              <source src="https://cdn.test/t_1280.mp4?st=b&amp;e=1" res="720" label="1280x720">
              <source src="https://cdn.test/t_1920.mp4?st=c&amp;e=1" res="1080" label="1920x1080">
            </video>
            <div class="models"><a class="model" href="/model/1/a">Alice A</a><a class="model" href="/model/2/b">Bea B</a></div>
            <div class="categories"><span>Categories</span><a href="/video/category/1/x">Comedy</a></div>
            <span class="duration">12:34</span></body></html>"""
        val d = DetailsExtractor.extract(html, "https://site.test/video/watch/1/great")
        assertEquals("Great Clip", d.title)
        assertEquals("Site", d.siteName)
        assertEquals(3, d.streams.size)
        assertEquals("https://cdn.test/t_1280.mp4?st=b&e=1", d.streams.first().url) // ~720p plays first
        assertEquals("https://cdn.test/t_1920.mp4?st=c&e=1", d.downloadUrl)
        assertEquals(listOf("Alice A", "Bea B"), d.performers)
        assertEquals(listOf("Comedy"), d.tags)
        assertEquals(754L, d.durationSeconds)
    }

    @Test fun jsonLdAndHls() {
        val html = """<html><head><script type="application/ld+json">
            {"@context":"https://schema.org","@type":"VideoObject","name":"LD title","description":"LD desc",
             "thumbnailUrl":["https://img.test/t.jpg"],"uploadDate":"2026-11-01T10:00:00Z","duration":"PT1H2M3S",
             "contentUrl":"https://cdn.test/master.m3u8","actor":[{"@type":"Person","name":"Cara"}]}</script></head><body></body></html>"""
        val d = DetailsExtractor.extract(html, "https://x.test/v/9")
        assertEquals("LD title", d.title)
        assertEquals(3723L, d.durationSeconds)
        assertTrue(d.streams.single().isHls)
        assertNull(d.downloadUrl)
        assertEquals(listOf("Cara"), d.performers)
    }

    @Test fun gammaConfig() {
        val html = """window.env = {"api":{"algolia":{"applicationID":"TSMKFA364Q","apiKey":"abc=="}}};
            "SceneGrid":{"defaultFilter":"channels.id:puretaboo AND upcoming:0"}"""
        val c = Gamma.config(html, "https://www.puretaboo.com/en/videos/sort/latest")!!
        assertEquals("TSMKFA364Q", c.appId)
        assertEquals("channels.id:puretaboo AND upcoming:0", c.filter)
        assertEquals("https://www.puretaboo.com", c.origin)
        assertEquals("291650", Gamma.clipIdFromUrl("https://www.puretaboo.com/en/video/puretaboo/The-Replacement/291650"))
    }

    @Test fun xhamsterInitialsListingAndPaging() {
        val html = """<html><body><script>window.initials = {"layoutPage":{"videoListProps":{"videoThumbProps":[
            {"id":"1","created":"1795918854","title":"Clip A","pageURL":"https://xhamster46.desi/videos/clip-a-xh1","imageURL":"https://img/a.jpg"}]}},
            "layout":{"layoutBottomMobileProps":{"paginationProps":{"currentPageNumber":1,"lastPageNumber":3,
            "pageLinkTemplate":"https:\/\/xhamster46.desi\/channels\/brazzers\/newest\/{#}"}}}};</script></body></html>"""
        val items = HtmlScanner.scrapeVideos(html, "https://xhamster46.desi/channels/brazzers/newest")
        assertEquals("xh:1", items.single().key)
        assertEquals(1795918854000L, items.single().publishedAt)
        assertEquals("https://xhamster46.desi/channels/brazzers/newest/2", HtmlScanner.nextPageUrl(html, "https://xhamster46.desi/channels/brazzers/newest"))
    }

    @Test fun pornhubListingSkipsRecommended() {
        val html = """<html><body><ul id="recommMenuSection"><li class="pcVideoListItem" data-video-vkey="rec1"><a href="/view_video.php?viewkey=rec1" title="Rec"></a></li></ul>
            <ul id="moreData"><li class="pcVideoListItem" data-video-vkey="abc"><a href="/view_video.php?viewkey=abc" title="Own video"><img src="https://pix/t.jpg" alt="Own video"></a></li></ul>
            <li class="page_next"><a href="/channels/brazzers/videos?page=2">Next</a></li></body></html>"""
        val items = HtmlScanner.scrapeVideos(html, "https://www.pornhub.org/channels/brazzers")
        assertEquals(listOf("ph:abc"), items.map { it.key })
        assertEquals("https://www.pornhub.org/view_video.php?viewkey=abc", items[0].link)
        assertEquals("https://www.pornhub.org/channels/brazzers/videos?page=2", HtmlScanner.nextPageUrl(html, "https://www.pornhub.org/channels/brazzers"))
    }
}
