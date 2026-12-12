package com.sneha.videotracker.core

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.zip.GZIPInputStream

/**
 * v4.1.1: momlover.com with a stored browser session answered 429 because the app sent the browser's agent and
 * cookies; the nubiles plugin prefers the app agent. Reproduces: stored session + 429 for the browser agent + 200 for the app agent.
 */
class StoredSession429Test {
    private fun fixture(n: String) = GZIPInputStream(javaClass.getResourceAsStream("/fixtures/$n")!!).bufferedReader().readText()
    private val listUrl = "https://momlover.com/video/recent/"
    private data class Seen(val ua: String, val cookie: String)
    private val seen = Collections.synchronizedList(mutableListOf<Seen>())

    @Before fun setUp() {
        TestPlugins.load()
        BrowserSession.clearCookies()
        BrowserSession.save(listUrl, "sess=browser123; cf=1", SourceFetcher.BROWSER_UA)
    }
    @After fun tearDown() { BrowserSession.clearCookies() }

    private fun client(handler: (ua: String, n: Int) -> Pair<Int, String>, retryAfter: String? = null) = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val r = chain.request()
        val ua = r.header("User-Agent").orEmpty()
        seen += Seen(ua, r.header("Cookie").orEmpty())
        val (code, body) = handler(ua, seen.size)
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message(if (code == 200) "OK" else "Too Many Requests")
            .apply { if (code == 429 && retryAfter != null) header("Retry-After", retryAfter) }
            .body(body.toResponseBody("text/html".toMediaType())).build()
    }).build()

    @Test fun appAgentWinsOverStoredBrowserSession() {
        val html = fixture("ml_list.html.gz")
        val f = SourceFetcher(client({ ua, _ -> if (ua == SourceFetcher.APP_UA) 200 to html else 429 to "<html><title>429</title></html>" }))
        val r = f.resolve(listUrl)
        assertNotNull(r)
        assertEquals("first request uses the plugin's app agent", SourceFetcher.APP_UA, seen.first().ua)
        assertFalse("browser cookies never go with the app agent", seen.first().cookie.contains("sess=browser123"))
        assertTrue(seen.none { it.ua == SourceFetcher.BROWSER_UA })
    }

    @Test fun browserSessionIsFallbackWhenAppAgentIsRefused() {
        val html = fixture("ml_list.html.gz")
        val f = SourceFetcher(client({ ua, _ -> if (ua == SourceFetcher.BROWSER_UA) 200 to html else 403 to "<html>no</html>" }))
        f.resolve(listUrl)
        val b = seen.first { it.ua == SourceFetcher.BROWSER_UA }
        assertTrue("browser agent carries its cookies", b.cookie.contains("sess=browser123"))
    }

    @Test fun plain429IsRateLimitNotNeedsBrowser() {
        val f = SourceFetcher(client({ _, _ -> 429 to "<html><title>Too many requests</title></html>" }, retryAfter = "1"))
        val e = runCatching { f.resolve(listUrl) }.exceptionOrNull()
        assertNotNull(e)
        assertFalse("429 without a challenge must not say Needs browser: ${e!!.message}", e is BrowserNeeded)
        assertTrue(e.message!!.contains("rate-limiting"))
        // app agent: first try + one retry after Retry-After, then the browser session: same
        assertEquals(4, seen.size)
    }

    @Test fun retryAfterIsHonouredThenSucceeds() {
        val html = fixture("ml_list.html.gz")
        val f = SourceFetcher(client({ _, n -> if (n == 1) 429 to "" else 200 to html }, retryAfter = "1"))
        val t0 = System.currentTimeMillis()
        f.resolve(listUrl)
        assertTrue(System.currentTimeMillis() - t0 >= 1000)
        assertEquals(2, seen.size)
        assertTrue(seen.all { it.ua == SourceFetcher.APP_UA })
    }

    @Test fun challenge429StillNeedsBrowser() {
        val f = SourceFetcher(client({ _, _ -> 429 to "<html><head><title>Just a moment...</title></head></html>" }, retryAfter = "1"))
        val e = runCatching { f.resolve(listUrl) }.exceptionOrNull()
        assertTrue(e is BrowserNeeded)
    }

    @Test fun retryAfterParsing() {
        assertEquals(3000L, SourceFetcher.retryAfterMs("3"))
        assertEquals(8000L, SourceFetcher.retryAfterMs("120"))
        assertEquals(1500L, SourceFetcher.retryAfterMs(null))
    }

    @Test fun hostGateLimitsConcurrency() {
        val active = java.util.concurrent.atomic.AtomicInteger(); var peak = 0
        val threads = (1..6).map { Thread { HostGate.run("sub$it.momlover.com") { val a = active.incrementAndGet(); synchronized(this) { peak = maxOf(peak, a) }; Thread.sleep(150); active.decrementAndGet() } } }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertTrue("peak $peak", peak <= HostGate.PER_HOST)
    }
}
