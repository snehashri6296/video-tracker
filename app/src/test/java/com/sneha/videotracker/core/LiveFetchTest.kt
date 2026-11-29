package com.sneha.videotracker.core

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Hits the real network. Run with: ./gradlew testDebugUnitTest -Dlive=true --tests '*LiveFetchTest*' */
class LiveFetchTest {
    private val fetcher = SourceFetcher()

    @Before fun onlyWhenLive() = assumeTrue(System.getProperty("live") == "true")

    private fun check(input: String) {
        val r = fetcher.resolve(input)
        val items = fetcher.fetch(r.type, r.fetchUrl)
        println("LIVE $input -> ${r.type} ${r.fetchUrl} name='${r.name}' items=${items.size}")
        items.take(2).forEach { println("   - ${it.title} | ${it.link} | thumb=${it.thumbnail} | ts=${it.publishedAt}") }
        assertTrue("no items for $input", items.isNotEmpty())
    }

    @Test fun youtubeHandle() = check("https://www.youtube.com/@GoogleDevelopers")
    @Test fun youtubeChannelId() = check("youtube.com/channel/UC_x5XG1OV2P6uZZ5FSM9Ttw")
    @Test fun rssFeed() = check("https://feeds.bbci.co.uk/news/rss.xml")
    /** -Durl=... checks any page, e.g. a gallery a user reported. */
    @Test fun customUrl() {
        val url = System.getProperty("url")
        assumeTrue(!url.isNullOrBlank())
        check(url!!)
    }

    /** -Ddetails=<video page url> prints what the details screen would get. */
    @Test fun customDetails() {
        val url = System.getProperty("details")
        assumeTrue(!url.isNullOrBlank())
        url!!.split(" ").filter { it.isNotBlank() }.forEach { u ->
            val d = fetcher.details(u, "fallback")
            println("DETAILS $u\n   title='${d.title}' site=${d.siteName} date=${d.publishedAt} dur=${d.durationSeconds}\n   people=${d.performers} tags=${d.tags.take(6)}\n   desc=${d.description?.take(120)}\n   thumb=${d.thumbnail}\n   streams=${d.streams.map { it.label + " " + it.url.take(90) }}\n   download=${d.downloadUrl?.take(100)}")
            assertTrue("no streams for $u", d.streams.isNotEmpty())
        }
    }

    @Test fun websiteDiscovery() = check("https://www.theverge.com")
}
