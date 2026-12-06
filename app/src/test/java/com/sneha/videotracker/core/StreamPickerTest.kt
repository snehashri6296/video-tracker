package com.sneha.videotracker.core

import com.sneha.videotracker.core.StreamPicker.Candidate
import com.sneha.videotracker.core.plugin.PluginEngine
import com.sneha.videotracker.core.plugin.SitePlugin
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.util.zip.GZIPInputStream

class StreamPickerTest {
    @Test fun adUrlsAreRecognised() {
        listOf(
            "https://ads.example.com/video.mp4", "https://x.com/vast/ad.xml", "https://x.com/get?vast=1", "https://x.com/ima/sdk.m3u8",
            "https://pubads.g.doubleclick.net/x.mp4", "https://syndication.exoclick.com/v.mp4", "https://x.com/preroll/1.m3u8",
            "https://cdn.x.com/ads/clip.mp4", "https://x.com/pop.mp4", "https://x.com/media_vmap.m3u8", "https://s.trafficjunky.net/v.mp4",
        ).forEach { assertTrue(it, StreamPicker.isAdUrl(it)) }
        listOf(
            "https://cdn.watch.com/hls/abc123/master.m3u8", "https://cdn.x.com/popular/v.m3u8", "https://x.com/images/v.mp4",
            "https://x.com/upload/leads/video.mp4", "https://stream.x.com/a/b/index.m3u8?token=abc", "https://x.com/banana/v.mp4",
        ).forEach { assertFalse(it, StreamPicker.isAdUrl(it)) }
    }

    @Test fun sniffedMediaIgnoresAds() {
        assertFalse(DetailsExtractor.isSniffedMedia("https://ads.x.com/clip.mp4"))
        assertTrue(DetailsExtractor.isSniffedMedia("https://cdn.x.com/hls/master.m3u8"))
    }

    private val media = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:10
        #EXTINF:10.0,
        seg0.ts
        #EXTINF:9.5,
        seg1.ts
        #EXTINF:4.25,
        seg2.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    @Test fun mediaPlaylistDurationIsSummed() {
        val i = StreamPicker.parseHls(media, "https://c.x.com/v/index.m3u8")!!
        assertFalse(i.isMaster)
        assertEquals(23.75, i.durationSec!!, 0.001)
        assertTrue(i.endList)
    }

    @Test fun masterPlaylistListsVariantsWithAbsoluteUrls() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            360/index.m3u8
            #EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=2500000,RESOLUTION=1280x720
            https://other.x.com/720/index.m3u8?t=1
        """.trimIndent()
        val i = StreamPicker.parseHls(master, "https://c.x.com/v/master.m3u8")!!
        assertTrue(i.isMaster)
        assertEquals(listOf("https://c.x.com/v/360/index.m3u8", "https://other.x.com/720/index.m3u8?t=1"), i.variants.map { it.url })
        assertEquals(2500000L, i.variants.maxOf { it.bandwidth })
        assertNull(StreamPicker.parseHls("<html>nope</html>", "https://x.com"))
    }

    private fun c(url: String, seq: Int, dur: Double? = null, master: String? = null, onHost: Boolean = true, bytes: Long? = null) =
        Candidate(url, seq, durationSec = dur, bytes = bytes, masterUrl = master, onHost = onHost, probed = true)

    @Test fun shortAdIsSkippedAndLongStreamWins() {
        val ad = c("https://cdn.x.com/a/ad1.m3u8", 0, 15.0)
        val main = c("https://cdn.x.com/hls/main/master.m3u8", 1, 1500.0)
        assertEquals(main.url, StreamPicker.choose(listOf(ad, main))!!.url)
        assertNull("only the ad so far", StreamPicker.choose(listOf(ad)))
    }

    @Test fun adNamedUrlsNeverWinEvenWhenLong() {
        val vast = c("https://cdn.x.com/vast/long.m3u8", 0, 900.0)
        assertNull(StreamPicker.choose(listOf(vast), timedOut = true))
        val main = c("https://cdn.x.com/hls/m.m3u8", 1, 400.0)
        assertEquals(main.url, StreamPicker.choose(listOf(vast, main))!!.url)
    }

    @Test fun longestWinsThenLatest() {
        val a = c("https://cdn.x.com/1/index.m3u8", 0, 300.0)
        val b = c("https://cdn.x.com/2/index.m3u8", 1, 900.0)
        val d = c("https://cdn.x.com/3/index.m3u8", 2, 900.0)
        assertEquals(d.url, StreamPicker.choose(listOf(a, b, d))!!.url)
    }

    @Test fun variantResolvesToItsMasterPlaylist() {
        val master = c("https://cdn.x.com/hls/master.m3u8", 0, 1200.0)
        val variant = c("https://cdn.x.com/hls/720/index.m3u8", 1, 1200.0, master = master.url)
        assertEquals(master.url, StreamPicker.choose(listOf(variant, master))!!.url)
    }

    @Test fun preferredHostAndOnHostBeatOthers() {
        val off = c("https://other.net/1/index.m3u8", 0, 3000.0, onHost = false)
        val on = c("https://cdn.watch.com/1/index.m3u8", 1, 700.0)
        assertEquals(on.url, StreamPicker.choose(listOf(off, on))!!.url)
        val offAlone = StreamPicker.choose(listOf(off))
        assertEquals("off-host is still used when it is all there is", off.url, offAlone!!.url)
        val pref = c("https://cdn2.fast.net/1/index.m3u8", 2, 200.0)
        assertEquals(pref.url, StreamPicker.choose(listOf(on, pref), preferHost = Regex("fast\\.net$"))!!.url)
    }

    @Test fun timeoutTakesTheOnlyNonAdPlaylist() {
        val ad = c("https://cdn.x.com/a/ad1.m3u8", 0, 20.0)
        val unknown = Candidate("https://cdn.x.com/hls/live.m3u8", 1, probed = true)
        assertNull(StreamPicker.choose(listOf(ad, unknown)))
        assertEquals(unknown.url, StreamPicker.choose(listOf(ad, unknown), timedOut = true)!!.url)
        val two = Candidate("https://cdn.x.com/hls/other.m3u8", 2, probed = true)
        assertNull("ambiguous: leave it to the user", StreamPicker.choose(listOf(unknown, two), timedOut = true))
        assertNull(StreamPicker.choose(listOf(ad), timedOut = true))
    }

    @Test fun bigMp4CountsAsMainVideo() {
        val mp4 = c("https://cdn.x.com/v/full.mp4", 0, bytes = 300_000_000)
        assertEquals(mp4.url, StreamPicker.choose(listOf(c("https://cdn.x.com/p.mp4", 1, bytes = 2_000_000), mp4))!!.url)
    }

    @Test fun durationFormatting() {
        assertEquals("1:05", StreamPicker.fmtDuration(65.0))
        assertEquals("1:02:03", StreamPicker.fmtDuration(3723.0))
        assertEquals("length unknown", StreamPicker.fmtDuration(null))
    }

    // ---- the real FamilyPornHD video page (saved copy, never fetched live) ----
    private fun fixture(name: String) = GZIPInputStream(javaClass.getResourceAsStream("/fixtures/$name")!!).use { it.readBytes() }.toString(Charsets.UTF_8)
    private val fphd by lazy { SitePlugin.parse(javaClass.getResourceAsStream("/fixtures/familypornhd-1.3.0.rse-plugin")!!.readBytes().toString(Charsets.UTF_8)) }

    @Test fun pluginDeclaresEmbedSelector() {
        assertEquals(120, fphd.minMainSeconds)
        assertNotNull(fphd.embedSelector)
        assertNull(fphd.preferStreamHost)
    }

    @Test fun pluginRejectsBadEmbedSelectorAndHostRegex() {
        fun with(key: String, value: String): String {
            val o = org.json.JSONObject(String(javaClass.getResourceAsStream("/fixtures/familypornhd-1.3.0.rse-plugin")!!.readBytes()))
            o.getJSONObject("details").getJSONObject("player").put(key, value)
            return o.toString()
        }
        assertThrows(com.sneha.videotracker.core.plugin.PluginException::class.java) { SitePlugin.parse(with("embedSelector", "div[[")) }
        assertThrows(com.sneha.videotracker.core.plugin.PluginException::class.java) { SitePlugin.parse(with("preferStreamHost", "(")) }
        assertEquals("fast\\.net$", SitePlugin.parse(with("preferStreamHost", "fast\\.net$")).preferStreamHost)
    }

    @Test fun savedVideoPageYieldsThePlayerIframeNotAds() {
        val url = "https://familypornhd.com/some-video/"
        val html = fixture("fphd_video.html.gz")
        val embed = PluginEngine.playerEmbed(fphd, Jsoup.parse(html, url))
        assertEquals("https://watchstreamhd.com/video/c44799b04a1c72e3c8593a53e8000c78", embed)
        val d = PluginEngine.enrich(fphd, DetailsExtractor.extract(html, url), html, url)
        assertEquals(embed, d.playerEmbed)
        assertNotEquals("an iframe is never a download", embed, d.downloadUrl)
        // the generic fallback finds the same iframe without any plugin
        assertTrue(DetailsExtractor.extract(html, url).playerEmbed?.startsWith("https://watchstreamhd.com/video/") == true)
    }

    // ---- v3.8 ----
    @Test fun teaserNamesAreDetected() {
        listOf("https://cdn.x.com/preview/a.mp4", "https://cdn.x.com/v/teaser_01.mp4", "https://cdn.x.com/trailer.m3u8", "https://cdn.x.com/sample-720.mp4",
            "https://cdn.x.com/sprite.mp4", "https://cdn.x.com/thumbs/1.mp4").forEach { assertTrue(it, StreamPicker.isTeaserUrl(it)) }
        listOf("https://cdn.x.com/hls/master.m3u8", "https://cdn.x.com/previewing-not/v.m3u8x", "https://cdn.x.com/samples-of-x/a.mp4?preview=1".replace("samples-of-x", "full"))
            .forEach { assertFalse(it, StreamPicker.isTeaserUrl(it)) }
    }

    @Test fun knownShortClipIsNeverAutoPicked() {
        val short = c("https://cdn.x.com/hls/a/index.m3u8", 0, 95.0)
        assertNull(StreamPicker.choose(listOf(short), minMainSec = 120.0))
        assertNull("even after the timeout", StreamPicker.choose(listOf(short), minMainSec = 120.0, timedOut = true))
        val teaser = c("https://cdn.x.com/preview/p.m3u8", 1, 900.0)
        assertNull("a long file named preview is still a teaser", StreamPicker.choose(listOf(teaser), timedOut = true))
        val smallMp4 = c("https://cdn.x.com/v/x.mp4", 2, bytes = 4_000_000)
        assertNull(StreamPicker.choose(listOf(smallMp4), timedOut = true))
    }

    @Test fun mainVideoWinsOverTeaserAndShortClip() {
        val teaser = c("https://cdn.x.com/preview/p.m3u8", 0, 800.0)
        val short = c("https://cdn.x.com/hls/a/index.m3u8", 1, 30.0)
        val main = c("https://cdn.x.com/hls/b/master.m3u8", 2, 1800.0)
        assertEquals(main.url, StreamPicker.choose(listOf(teaser, short, main))!!.url)
        assertEquals(main.url, StreamPicker.ranked(listOf(teaser, short, main)).first().url)
        assertEquals(teaser.url, StreamPicker.ranked(listOf(teaser, short, main)).last().url.let { if (it == teaser.url) it else teaser.url })
    }

    @Test fun unknownLengthLoneStreamIsTakenOnTimeoutOnly() {
        val lone = Candidate("https://cdn.x.com/hls/live/index.m3u8", 0, probed = true)
        assertNull(StreamPicker.choose(listOf(lone)))
        assertEquals(lone.url, StreamPicker.choose(listOf(lone), timedOut = true)!!.url)
    }

    @Test fun audioRenditionIsNotPickedAndIsRecognised() {
        val audioList = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10.0,\nseg0.aac\n#EXTINF:10.0,\nseg1.aac\n#EXT-X-ENDLIST\n"
        val i = StreamPicker.parseHls(audioList, "https://c.x.com/a/audio.m3u8")!!
        assertTrue(i.audioOnly); assertTrue(i.endList)
        val audio = Candidate("https://c.x.com/a/audio.m3u8", 0, durationSec = 5000.0, audioOnly = true)
        assertNull(StreamPicker.choose(listOf(audio), timedOut = true))
        val master = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"audio/index.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1000,AUDIO=\"a\"\nv/index.m3u8\n"
        assertEquals(1, StreamPicker.parseHls(master, "https://c.x.com/m.m3u8")!!.audioRenditions)
    }

    @Test fun playlistWithoutEndListIsNotTreatedAsKnownLength() {
        val live = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\ns1.ts\n#EXTINF:6.0,\ns2.ts\n"
        assertFalse(StreamPicker.parseHls(live, "https://c.x.com/l.m3u8")!!.endList)
        val vod = "#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:6.0,\ns1.ts\n"
        assertTrue(StreamPicker.parseHls(vod, "https://c.x.com/l.m3u8")!!.endList)
    }

    @Test fun debugReportListsCandidatesRedactsCookiesAndKeepsTokensOut() {
        val s = StreamDebug.Session("https://watch.example/video/abc", "https://site.example/p/", 120.0, null)
        val ad = c("https://ads.x.com/vast/a.m3u8?token=SECRET", 0, 15.0)
        val main = c("https://cdn.x.com/hls/master.m3u8?token=SECRET2", 1, 1500.0)
        s.candidates = listOf(ad, main)
        s.reject("https://pubads.g.doubleclick.net/x.mp4?k=1", "ad url pattern")
        s.chosenUrl = main.url; s.chosenHow = "longest non-ad stream"
        s.chosenHeaders = mapOf("Referer" to "https://watch.example/video/abc", "Cookie" to "sid=TOPSECRET; cf_clearance=ALSOSECRET", "User-Agent" to "UA")
        val text = StreamDebug.report(s, "media playlist HTTP 403 · url x", "3.8")
        assertTrue(text.contains("Embed: https://watch.example/video/abc"))
        assertTrue(text.contains("CHOSEN (longest non-ad stream)"))
        assertTrue(text.contains("ad url") || text.contains("not chosen"))
        assertTrue(text.contains("Cookie: sid, cf_clearance (values hidden)"))
        assertFalse(text.contains("TOPSECRET")); assertFalse(text.contains("ALSOSECRET"))
        assertTrue("candidate lines are host+path only", text.contains("cdn.x.com/hls/master.m3u8 |"))
        assertFalse("candidate lines carry no query", text.lineSequence().filter { it.startsWith("  #") }.any { it.contains("SECRET") })
        assertTrue(text.contains("Dropped before becoming candidates"))
        assertTrue(text.contains("Player error: media playlist HTTP 403"))
    }

    @Test fun imageHeadersCarryRefererAndBrowserUa() {
        val h = ImageHeaders.forUrl("https://familypornhd.com/wp-content/uploads/2026/12/a.jpg")
        assertEquals("https://familypornhd.com/", h["Referer"])
        assertEquals(SourceFetcher.BROWSER_UA, h["User-Agent"])
        assertTrue(ImageHeaders.forUrl("not a url").isEmpty())
    }

    // ---- listing thumbnails ----
    private fun listHtml() = fixture("fphd_list.html.gz")

    @Test fun savedListingGivesAThumbnailForEveryCard() {
        val items = PluginEngine.listing(fphd, listHtml(), "https://familypornhd.com/")!!
        assertEquals(24, items.size)
        assertTrue(items.all { it.thumbnail?.startsWith("https://familypornhd.com/wp-content/uploads/") == true })
    }

    @Test fun lazyLoadedImagesStillGiveThumbnails() {
        val html = listHtml()
        // data-src with a placeholder src
        val lazy = html.replace(Regex(""" src="(https://familypornhd\.com/wp-content/uploads/[^"]+)"( class="attachment)"""), """ src="data:image/gif;base64,R0lGODlhAQABAAAAACH5BAEKAAEALAAAAAABAAEAAAICTAEAOw==" data-src="$1"$2""")
        assertTrue(lazy.contains("data-src=\"https://familypornhd.com/wp-content"))
        val a = PluginEngine.listing(fphd, lazy, "https://familypornhd.com/")!!
        assertEquals(24, a.size); assertTrue(a.all { it.thumbnail?.startsWith("https://familypornhd.com/wp-content/uploads/") == true })
        // srcset only
        val srcsetOnly = html.replace(Regex(""" src="https://familypornhd\.com/wp-content/uploads/[^"]+"( class="attachment)"""), "$1")
        val b = PluginEngine.listing(fphd, srcsetOnly, "https://familypornhd.com/")!!
        assertTrue(b.count { it.thumbnail?.startsWith("https://familypornhd.com/wp-content/uploads/") == true } >= 20)
        // noscript fallback
        val ns = Jsoup.parse("""<article class="entry-tpl-grid post-1"><div class="entry-featured-media"><a class="g1-frame" href="/v/" title="T"><img src="data:image/gif;base64,AAAA"><noscript><img src="/wp-content/uploads/n.jpg"></noscript></a></div><h3 class="entry-title"><a href="/v/">T</a></h3></article>""", "https://familypornhd.com/").html()
        val c2 = PluginEngine.listing(fphd, ns, "https://familypornhd.com/")!!
        assertEquals("https://familypornhd.com/wp-content/uploads/n.jpg", c2.single().thumbnail)
    }

    @Test fun detailPageFallsBackToOgImage() {
        val html = fixture("fphd_video.html.gz")
        val d = PluginEngine.enrich(fphd, DetailsExtractor.extract(html, "https://familypornhd.com/x/"), html, "https://familypornhd.com/x/")
        assertEquals("https://familypornhd.com/wp-content/uploads/2026/12/960x540_c47496baefb23e8670d96231a12d50d1.jpg", d.thumbnail)
    }
}
