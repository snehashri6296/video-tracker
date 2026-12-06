package com.sneha.videotracker.core

import org.junit.Assert.*
import org.junit.Test

class PlaybackResolveTest {
    @Test fun mediaUrlsRecognisedByExtensionAndContentType() {
        assertTrue(DetailsExtractor.isMediaUrl("https://cdn.example.com/v/play.m3u8?token=1"))
        assertTrue(DetailsExtractor.isMediaUrl("https://cdn.example.com/v/play.mp4"))
        assertTrue(DetailsExtractor.isMediaUrl("https://cdn.example.com/v/id", "video/mp4"))
        assertTrue(DetailsExtractor.isMediaUrl("https://cdn.example.com/v/id", "application/vnd.apple.mpegurl"))
        assertFalse(DetailsExtractor.isMediaUrl("https://example.com/player/embed"))
        assertFalse(DetailsExtractor.isMediaUrl("https://example.com/v.mp4", "text/html"))
        assertFalse(DetailsExtractor.isMediaUrl("https://example.com/player.html"))
    }

    @Test fun iframeAndEmbedUrlsAreCollected() {
        val html = """
            <html><head><title>A video</title></head><body>
            <iframe src="https://player.example.com/embed/abc"></iframe>
            <video><source src="https://cdn.example.com/a.mp4"></video>
            </body></html>
        """.trimIndent()
        val urls = DetailsExtractor.embedUrls(html, "https://example.com/watch/1")
        assertEquals(listOf("https://player.example.com/embed/abc"), urls)
        val d = DetailsExtractor.extract(html, "https://example.com/watch/1")
        assertEquals("https://cdn.example.com/a.mp4", d.streams.single().url)
        assertEquals(listOf("https://player.example.com/embed/abc"), d.embedUrls)
    }

    @Test fun playbackHeadersUsePageAsRefererAndStoredCookies() {
        BrowserSession.clearCookies()
        BrowserSession.save("https://www.example.com/watch/1", "sid=abc", SourceFetcher.BROWSER_UA)
        val sameHost = BrowserSession.playbackHeaders("https://example.com/watch/1", "https://cdn.example.com/v.m3u8")
        assertEquals("https://example.com/watch/1", sameHost["Referer"])
        assertEquals("https://example.com", sameHost["Origin"])
        assertEquals(SourceFetcher.BROWSER_UA, sameHost["User-Agent"])
        assertTrue(sameHost["Cookie"]!!.contains("sid=abc"))
        val other = BrowserSession.playbackHeaders("https://example.com/watch/1", "https://other-cdn.net/v.mp4")
        assertEquals("https://example.com/watch/1", other["Referer"])
        assertFalse(other["Cookie"].orEmpty().contains("sid=abc"))
        BrowserSession.clearCookies()
    }

    @Test fun sniffIgnoresAssetsAndKeepsPlaylists() {
        assertTrue(DetailsExtractor.isSniffedMedia("https://cdn.example.com/v/master.m3u8?e=1"))
        assertTrue(DetailsExtractor.isSniffedMedia("https://cdn.example.com/v/clip.mp4"))
        assertFalse(DetailsExtractor.isSniffedMedia("https://cdn.example.com/v/seg17.ts"))
        assertFalse(DetailsExtractor.isSniffedMedia("https://cdn.example.com/sub.vtt"))
        assertFalse(DetailsExtractor.isSniffedMedia("https://cdn.example.com/app.js"))
    }
}
