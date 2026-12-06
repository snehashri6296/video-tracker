package com.sneha.videotracker.core

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class BrowserSessionTest {
    @Test fun recognisesChallengePages() {
        assertTrue(BrowserSession.looksLikeChallenge("<html><head><title>Just a moment...</title></head><body></body></html>"))
        assertTrue(BrowserSession.looksLikeChallenge("<html><body><form id=\"challenge-form\"></form><script>window._cf_chl_opt={}</script></body></html>"))
        // Cloudflare's beacon script is on ordinary pages and must not count
        assertFalse(BrowserSession.looksLikeChallenge("<html><head><title>Videos</title></head><body><script src=\"/cdn-cgi/challenge-platform/scripts/jsd/main.js\"></script></body></html>"))
    }

    @Test fun cookiesAndAgentAreReusedPerSite() {
        BrowserSession.clearCookies()
        assertNull(BrowserSession.cookieHeader("https://www.example.com/a"))
        BrowserSession.save("https://www.example.com/a", "cf_clearance=abc; s=1", SourceFetcher.BROWSER_UA)
        assertEquals("cf_clearance=abc; s=1", BrowserSession.cookieHeader("https://example.com/b"))
        assertEquals(SourceFetcher.BROWSER_UA, BrowserSession.userAgentFor("https://cdn.example.com/x"))
        assertEquals(listOf("cf_clearance", "s"), BrowserSession.jar.loadForRequest("https://example.com/".toHttpUrl()).map { it.name })
        BrowserSession.putPage(listOf("https://example.com/p"), "<html>x</html>")
        assertEquals("<html>x</html>", BrowserSession.pageFor("https://example.com/p"))
        BrowserSession.clearCookies()
        assertNull(BrowserSession.cookieHeader("https://example.com/"))
        assertNull(BrowserSession.pageFor("https://example.com/p"))
    }

    @Test fun browserNeededIsMarked() {
        val e = BrowserNeeded("x refused the app (HTTP 403)")
        assertTrue(BrowserNeeded.isMarked(Repository_errorFirstLine(e)))
        assertFalse(BrowserNeeded.isMarked("HTTP 404 from x"))
    }

    private fun Repository_errorFirstLine(e: Throwable) = com.sneha.videotracker.data.Repository.errorText(e).lineSequence().first()
}
