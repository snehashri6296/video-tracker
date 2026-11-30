package com.sneha.videotracker.core

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Hits the real network. Run with: ./gradlew testDebugUnitTest -Dlive=true --tests '*LiveFetchTest*' */
class LiveFetchTest {
    private val fetcher = SourceFetcher()

    @Before fun onlyWhenLive() { assumeTrue(System.getProperty("live") == "true"); TestPlugins.load() }

    private fun check(input: String) {
        val r = fetcher.resolve(input)
        val items = fetcher.fetch(r.type, r.fetchUrl)
        println("LIVE $input -> ${r.type} ${r.fetchUrl} name='${r.name}' items=${items.size}")
        items.take(2).forEach { println("   - ${it.title} | ${it.link} | thumb=${it.thumbnail} | ts=${it.publishedAt} | studio=${it.studio}") }
        val studios = items.mapNotNull { it.studio }
        if (studios.isNotEmpty()) println("   studios on page 1 (${studios.size}/${items.size} videos): ${studios.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.joinToString { "${it.key} (${it.value})" }}")
        assertTrue("no items for $input", items.isNotEmpty())
    }

    @Test fun youtubeHandle() = check("https://www.youtube.com/@GoogleDevelopers")
    @Test fun youtubeChannelId() = check("youtube.com/channel/UC_x5XG1OV2P6uZZ5FSM9Ttw")
    @Test fun rssFeed() = check("https://feeds.bbci.co.uk/news/rss.xml")
    /** -Durl="<url> <url>" checks listing pages a user reported: first page, then one "load more" page. */
    @Test fun customUrl() {
        val urls = System.getProperty("url")
        assumeTrue(!urls.isNullOrBlank())
        urls!!.split(" ").filter { it.isNotBlank() }.forEach { url ->
            check(url)
            val r = fetcher.resolve(url)
            val p1 = fetcher.fetchPage(r.type, r.fetchUrl, null)
            println("PAGE1 $url name=${r.name} type=${r.type} items=${p1.items.size} next=${p1.next} studios=${p1.items.mapNotNull { it.studio }.distinct().size} first=${p1.items.firstOrNull()?.link}")
            if (p1.next != null) {
                val p2 = fetcher.fetchPage(r.type, r.fetchUrl, p1.next)
                val overlap = p2.items.count { a -> p1.items.any { it.key == a.key } }
                p2.items.mapNotNull { it.studio }.takeIf { it.isNotEmpty() }?.let { st -> println("   studios on page 2: ${st.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.joinToString { "${it.key} (${it.value})" }}") }
                println("PAGE2 items=${p2.items.size} overlapWithPage1=$overlap next=${p2.next} first='${p2.items.firstOrNull()?.title}' ts=${p2.items.firstOrNull()?.publishedAt}")
                assertTrue("page 2 empty for $url", p2.items.isNotEmpty())
            }
        }
    }

    /** -Ddetails=<video page url> prints what the details screen would get. */
    @Test fun customDetails() {
        val url = System.getProperty("details")
        assumeTrue(!url.isNullOrBlank())
        url!!.split(" ").filter { it.isNotBlank() }.forEach { u ->
            val d = fetcher.details(u, "fallback")
            println("DETAILS $u\n   title='${d.title}' site=${d.siteName} studio=${d.studio} date=${d.publishedAt} dur=${d.durationSeconds}\n   people=${d.performers} tags=${d.tags.take(6)}\n   desc=${d.description?.take(120)}\n   thumb=${d.thumbnail}\n   streams=${d.streams.map { it.label + " " + it.url.take(90) }}\n   download=${d.downloadUrl?.take(100)}")
            assertTrue("no streams for $u", d.streams.isNotEmpty())
        }
    }

    @Test fun secureDnsResolvesAndFetches() {
        for (pr in listOf(SecureDns.Provider.CLOUDFLARE, SecureDns.Provider.GOOGLE)) {
            SecureDns.provider = pr
            val ips = SecureDns.lookup("www.pornhub.org")
            println("$pr -> $ips ${SecureDns.describe()}")
            org.junit.Assert.assertTrue(ips.isNotEmpty()); org.junit.Assert.assertNull(SecureDns.lastFallback)
        }
        // plugin forces DoH even with the setting off
        SecureDns.provider = SecureDns.Provider.OFF
        org.junit.Assert.assertEquals(SecureDns.Provider.CLOUDFLARE, SecureDns.providerFor("ei.phncdn.com"))
        check("https://www.pornhub.org/channels/brazzers")
        println(SecureDns.describe("www.pornhub.org"))
        SecureDns.provider = SecureDns.Provider.CLOUDFLARE
    }

    @Test fun websiteDiscovery() = check("https://www.theverge.com")
}
