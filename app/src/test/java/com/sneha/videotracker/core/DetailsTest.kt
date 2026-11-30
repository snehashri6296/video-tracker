package com.sneha.videotracker.core

import org.junit.Assert.*
import org.junit.Test

class DetailsTest {
    @org.junit.Before fun plugins() = TestPlugins.load()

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
        val pt = TestPlugins.get("puretaboo")
        val c = com.sneha.videotracker.core.plugin.AlgoliaEngine.config(pt, html, "https://www.puretaboo.com/en/videos/sort/latest")!!
        assertEquals("TSMKFA364Q", c.appId)
        assertEquals("channels.id:puretaboo AND upcoming:0", c.filter)
        assertEquals("https://www.puretaboo.com", c.origin)
        assertEquals("291650", com.sneha.videotracker.core.plugin.AlgoliaEngine.clipIdFromUrl(pt, "https://www.puretaboo.com/en/video/puretaboo/The-Replacement/291650"))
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

    @Test fun analvidsListing() {
        val html = """<div class="card-scene __casting" data-content="5631856"><div class="card-scene__view"><div class="card-scene__time"><div class="label label--time">16 min</div><div class="label label--time">2026-11-30</div></div>
            <a href="https://www.analvids.com/watch/5631856/hard_spanking" data-casting="[1273155051,1273155193]"><img alt="Hard spanking" src="data:image/png;base64,AAAA" /></a></div>
            <div class="card-scene__text"><a href="https://www.analvids.com/watch/5631856/hard_spanking" title="Hard spanking">Hard spanking</a></div></div>
            <div class="card-scene" data-content="5584899"><div class="card-scene__view"><a href="https://www.analvids.com/watch/5584899/step"><img data-src="https://cdn.test/003.jpg" alt="Step" src="data:image/png;base64,AA"/></a></div><div class="card-scene__text"><a href="https://www.analvids.com/watch/5584899/step" title="Step">Step</a></div></div>
            <a href="https://www.analvids.com/new-videos/2" class="btn __pagination_button __pagination_button--more">Load more</a>"""
        val items = HtmlScanner.scrapeVideos(html, "https://www.analvids.com/new-videos")
        assertEquals(2, items.size)
        assertEquals("av:5631856", items[0].key)
        assertEquals("https://www.analvids.com/casting/5631856/1273155051", items[0].thumbnail)
        assertNotNull(items[0].publishedAt)
        assertEquals("https://cdn.test/003.jpg", items[1].thumbnail)
        assertEquals("https://www.analvids.com/new-videos/2", HtmlScanner.nextPageUrl(html, "https://www.analvids.com/new-videos"))
        val watch = """<h1 class="watch__title h2">Hard spanking<span>featuring&nbsp;<a href="https://www.analvids.com/model/1/actorfab">Actorfab</a></span></h1>
            <div class="genres-list"><span class="fw-bold">Studio:&nbsp;</span><a href="https://www.analvids.com/studios/ActorFabxxx">ActorFabxxx</a></div>"""
        assertEquals("ActorFabxxx", com.sneha.videotracker.core.plugin.PluginEngine.studioFromPage(TestPlugins.get("analvids"), watch, "https://www.analvids.com/watch/5631856/x"))
    }

    @Test fun dayOnlyOrdering() {
        val now = Dates.parse("2026-11-30T12:00:00+05:30")!!
        val day = Dates.parse("2026-11-30")!!
        val items = (0 until 3).map { FeedItem("k$it", "t$it", "l$it", publishedAt = day, dateOnly = true) }
        val top = com.sneha.videotracker.data.Repository.topSortTimes(items, now)
        assertTrue(top[0] > top[1] && top[1] > top[2] && top[0] <= now)
        val older = com.sneha.videotracker.data.Repository.olderSortTimes(items.map { it.copy(key = it.key + "b") }, top.min())
        assertTrue(older[0] < top.min() && older[0] > older[1] && older[1] > older[2])
        // an older day on the next page goes below
        val prev = Dates.parse("2026-11-29")!!
        val o2 = com.sneha.videotracker.data.Repository.olderSortTimes(listOf(FeedItem("x", "x", "x", publishedAt = prev, dateOnly = true)), older.min())
        assertTrue(o2[0] < day)
    }

    @Test fun relativeDates() {
        val now = Dates.parse("2026-11-30T12:00:00+05:30")!!
        assertEquals(now - 2 * 3_600_000L, Dates.parseRelative("2 hours ago", now))
        assertNotNull(Dates.parseRelative("3 days ago", now))
        assertTrue(Dates.parseRelative("yesterday", now)!! < now - 12 * 3_600_000L)
        assertNull(Dates.parseRelative("35 min", now))
        assertTrue(Dates.isDayOnly("2026-11-30"))
        assertFalse(Dates.isDayOnly("2026-11-30T10:00:00Z"))
    }

    @Test fun nubilesCardsNameTheirSubSite() {
        val html = """<div class="content-grid-item"><figure><div class="img-wrapper"><a href="/video/watch/262460/they-both"><picture><img data-srcset="https://img.test/cover640.jpg 640w" alt="They Both"></picture></a></div>
            <figcaption><span class="title"><a href="/video/watch/262460/they-both">They Both Learned A Lot Today</a></span>
            <div class="models"><a class="model" href="/model/profile/1/jodie">Jodie Johnson</a></div>
            <a href="https://cumswappingsis.com" class="site-link">CumSwappingSis</a> – <span class="date">Nov 27, 2026</span></figcaption></figure></div>
            <div class="content-grid-item"><figure><div class="img-wrapper"><a href="/video/watch/262406/before"><picture><img data-srcset="https://img.test/c2.jpg 640w" alt="Before"></picture></a></div>
            <figcaption><span class="title"><a href="/video/watch/262406/before">Before I Leave</a></span>
            <a href="https://momsteachsex.com" class="site-link">MomsTeachSex</a> – <span class="date">Nov 25, 2026</span></figcaption></figure></div>"""
        val items = HtmlScanner.scrapeVideos(html, "https://nubiles-porn.com/video/gallery")
        assertEquals(listOf("CumSwappingSis", "MomsTeachSex"), items.map { it.studio })
        assertTrue(com.sneha.videotracker.data.Repository.isLocalMidnight(items[0].publishedAt!!))
    }
}
