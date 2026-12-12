package com.sneha.videotracker.core

import com.sneha.videotracker.core.plugin.PluginEngine
import com.sneha.videotracker.core.plugin.Plugins
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.zip.GZIPInputStream

/** momlover.com is a Nubiles-network site: same layout, served through the nubiles plugin. Pages saved 2026-12-12. */
class MomLoverTest {
    private fun fixture(n: String) = GZIPInputStream(javaClass.getResourceAsStream("/fixtures/$n")!!).bufferedReader().readText()
    private val listUrl = "https://momlover.com/video/recent/"
    private val videoUrl = "https://momlover.com/video/watch/260795/training-my-stepson-to-be-a-good-boy-s15e1"

    @Before fun setUp() { TestPlugins.load() }

    private fun client(status: Int = 200, body: (String) -> String) = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val url = chain.request().url.toString()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("x")
            .body(body(url).toResponseBody("text/html".toMediaType())).build()
    }).build()

    @Test fun pluginCoversMomlover() {
        val p = Plugins.forUrl(listUrl)
        assertNotNull(p); assertEquals("nubiles", p!!.id)
    }

    @Test fun listingAndPaging() {
        val html = fixture("ml_list.html.gz")
        val p = Plugins.forUrl(listUrl)!!
        val items = PluginEngine.listing(p, html, listUrl)!!
        items.take(2).forEach { println("ML ${it.key} | ${it.title} | ${it.thumbnail} | ${it.studio} | ${it.publishedAt} | ${it.performers}") }
        assertEquals(12, items.size)
        assertTrue(items.all { it.link.startsWith("https://momlover.com/video/watch/") })
        assertTrue(items.all { it.thumbnail?.startsWith("https://images.momlover.com/") == true })
        assertTrue(items.all { it.studio != null })
        assertTrue(items.all { it.key.startsWith("nubiles:") })
        assertEquals("https://momlover.com/video/recent/12", PluginEngine.nextPage(p, html, listUrl))
        // Without the plugin the generic scanner must not crash either
        Plugins.set(emptyList())
        HtmlScanner.scrapeVideos(html, listUrl)
        HtmlScanner.nextPageUrl(html, listUrl)
    }

    @Test fun genericScannerWithoutPlugin() {
        Plugins.set(emptyList())
        val html = fixture("ml_list.html.gz")
        val items = HtmlScanner.scrapeVideos(html, listUrl)
        println("GENERIC items=${items.size} next=${HtmlScanner.nextPageUrl(html, listUrl)}")
        println("GENERIC dupKeys=${items.groupBy { it.key }.filter { it.value.size > 1 }.keys}")
        items.take(14).forEach { println("  ${it.key} | ${it.title} | ${it.link} | thumb=${it.thumbnail}") }
        val f = SourceFetcher(client { fixture("ml_list.html.gz") })
        val r = runCatching { f.resolve(listUrl) }
        println("GENERIC resolve=${r.getOrNull()} err=${r.exceptionOrNull()}")
        TestPlugins.load()
    }

    @Test fun networkSitesAreCovered() {
        for (h in listOf("momlover.com", "brattymilf.com", "cheatingmommy.com", "momswapped.com", "milfinmybed.com", "nubiles.net", "www.momlover.com"))
            assertEquals(h, "nubiles", Plugins.forUrl("https://$h/video/recent/")?.id)
        assertEquals("1.2.0", TestPlugins.get("nubiles").version)
        val rx = Regex(TestPlugins.get("nubiles").preferStreamHost!!, RegexOption.IGNORE_CASE)
        for (c in listOf("images.momlover.com", "images.nubiles-porn.com", "images.nubiles.net")) assertTrue(c, rx.containsMatchIn(c))
        assertFalse(rx.containsMatchIn("images.example.com"))
    }

    @Test fun detailsAndTrailer() {
        val d = DetailsExtractor.extract(fixture("ml_video.html.gz"), videoUrl)
        val e = PluginEngine.enrich(Plugins.forUrl(videoUrl)!!, d, fixture("ml_video.html.gz"), videoUrl)
        assertTrue(e.title.isNotBlank())
        assertTrue(e.streams.isNotEmpty())
        assertTrue(e.streams.all { it.url.contains("images.momlover.com") })
    }

    @Test fun fetcherResolveAndPages() {
        val f = SourceFetcher(client { u -> if (u.contains("/watch/")) fixture("ml_video.html.gz") else fixture("ml_list.html.gz") })
        val r = f.resolve(listUrl)
        assertEquals(SourceType.SCRAPE, r.type)
        val p1 = f.fetchPage(r.type, r.fetchUrl, null)
        assertEquals(12, p1.items.size)
        assertEquals("https://momlover.com/video/recent/12", p1.next)
        val d = f.details(videoUrl, "x")
        assertTrue(d.streams.isNotEmpty())
    }

    @Test fun rateLimitedGivesErrorNotCrash() {
        val f = SourceFetcher(client(429) { "Too many requests" })
        val e = runCatching { f.resolve(listUrl) }.exceptionOrNull()
        assertTrue(e is SourceException)
    }
}
