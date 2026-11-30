package com.sneha.videotracker.core

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

class SourceException(message: String) : Exception(message)

/** All network work: turning a pasted URL into a source, and fetching its current videos. Pure JVM. */
class SourceFetcher(
    private val client: OkHttpClient = defaultClient(),
) {
    private data class Page(val url: String, val body: String, val contentType: String?)

    private fun get(url: String): Page {
        // Some sites (e.g. ones behind bot filters) answer 429 to a browser User-Agent sent from a
        // non-browser client, while YouTube pages need a browser one. Try the likely one first, then the other.
        val agents = if (YouTube.isYouTubeHost(url)) listOf(BROWSER_UA, APP_UA) else listOf(APP_UA, BROWSER_UA)
        var lastCode = 0
        for ((i, ua) in agents.withIndex()) {
            if (i > 0) Thread.sleep(700)
            val req = Request.Builder().url(url)
                .header("User-Agent", ua)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,application/rss+xml,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                // Skip the EU cookie-consent interstitial on YouTube pages
                .header("Cookie", "CONSENT=YES+1; SOCS=CAI" + (Sites.cookiesFor(url)?.let { "; $it" } ?: ""))
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string() ?: throw SourceException("Empty response")
                    return Page(resp.request.url.toString(), body, resp.header("Content-Type"))
                }
                lastCode = resp.code
                if (resp.code !in RETRY_CODES) throw SourceException("HTTP ${resp.code} from ${hostOf(url)}")
            }
        }
        throw SourceException(
            if (lastCode == 429) "${hostOf(url)} is rate-limiting or blocking the app (HTTP 429). Try again in a few minutes."
            else "HTTP $lastCode from ${hostOf(url)}"
        )
    }

    fun resolve(input: String): ResolvedSource {
        val url = normalize(input)
        try {
            if (YouTube.isYouTubeHost(url)) return resolveYouTube(url)
            val page = get(url)
            if (FeedParser.looksLikeFeed(page.body, page.contentType)) {
                val feed = FeedParser.parse(page.body, page.url)
                return ResolvedSource(SourceType.FEED, page.url, feed.title ?: hostOf(page.url))
            }
            Sites.listing(page.body, page.url)?.takeIf { it.isNotEmpty() }?.let {
                val t = Sites.sourceName(page.body, page.url) ?: org.jsoup.Jsoup.parse(page.body).title().split(" - ", " | ").first().trim()
                return ResolvedSource(SourceType.SCRAPE, page.url, t.ifBlank { hostOf(page.url) })
            }
            Gamma.config(page.body, page.url)?.let { cfg ->
                val items = Gamma.latest(client, cfg, 5).items
                if (items.isNotEmpty()) return ResolvedSource(SourceType.GAMMA, page.url, HtmlScanner.siteName(page.body, page.url).let(::cleanSiteName))
            }
            for (feedUrl in HtmlScanner.discoverFeeds(page.body, page.url)) {
                val feed = runCatching { get(feedUrl) }.getOrNull() ?: continue
                if (!FeedParser.looksLikeFeed(feed.body, feed.contentType)) continue
                val parsed = runCatching { FeedParser.parse(feed.body, feed.url) }.getOrNull() ?: continue
                return ResolvedSource(SourceType.FEED, feed.url, parsed.title ?: HtmlScanner.siteName(page.body, page.url))
            }
            val videos = HtmlScanner.scrapeVideos(page.body, page.url)
            if (videos.isEmpty()) throw SourceException("No feed or videos found on that page")
            return ResolvedSource(SourceType.SCRAPE, page.url, HtmlScanner.siteName(page.body, page.url))
        } catch (e: IOException) {
            throw SourceException("Couldn't reach ${hostOf(url)}: ${e.message}")
        }
    }

    private fun resolveYouTube(url: String): ResolvedSource {
        val feedUrl = YouTube.directFeedUrl(url) ?: run {
            // /@handle, /c/name or a video URL: load the page and read the channel ID from it
            val page = get(url)
            val id = YouTube.channelIdFromHtml(page.body)
                ?: throw SourceException("Couldn't find the YouTube channel ID on that page")
            YouTube.channelFeed(id)
        }
        val feed = FeedParser.parse(get(feedUrl).body, feedUrl)
        return ResolvedSource(SourceType.FEED, feedUrl, feed.title ?: "YouTube channel")
    }

    fun fetch(type: SourceType, fetchUrl: String): List<FeedItem> = fetchPage(type, fetchUrl, null).items

    /**
     * Fetches one page. [cursor] null = the newest page; otherwise the value returned as [FetchResult.next]
     * (a URL for scraped galleries, a page number for Gamma sites). Feeds (RSS, YouTube) have no paging.
     */
    fun fetchPage(type: SourceType, fetchUrl: String, cursor: String?): FetchResult = try {
        when (type) {
            SourceType.FEED -> {
                val page = get(fetchUrl)
                FetchResult(FeedParser.parse(page.body, page.url).items, null)
            }
            SourceType.SCRAPE -> {
                val page = get(cursor ?: fetchUrl)
                // Some galleries' "next" on the last page points back to the first page; treat that as the end
                val next = HtmlScanner.nextPageUrl(page.body, page.url)
                    ?.takeIf { n -> listOfNotNull(fetchUrl, cursor, page.url).none { samePage(it, n) } }
                FetchResult(HtmlScanner.scrapeVideos(page.body, page.url), next)
            }
            SourceType.GAMMA -> {
                val page = get(fetchUrl)
                // The search key in the page expires, so read a fresh one every time
                val cfg = Gamma.config(page.body, page.url) ?: throw SourceException("Site layout changed: video search not found")
                Gamma.latest(client, cfg, page = cursor?.toIntOrNull() ?: 0)
            }
        }
    } catch (e: IOException) {
        throw SourceException("Couldn't reach ${hostOf(cursor?.takeIf { it.startsWith("http") } ?: fetchUrl)}: ${e.message}")
    }

    /** Loads the details (and any public playable streams) for one video page. */
    fun details(link: String, fallbackTitle: String): VideoDetails {
        YouTube.videoId(link)?.let { id ->
            return VideoDetails(pageUrl = link, title = fallbackTitle, thumbnail = YouTube.thumbnail(id), siteName = "YouTube", youTubeId = id)
        }
        try {
            val page = get(link)
            Gamma.clipIdFromUrl(page.url)?.let { clip ->
                Gamma.config(page.body, page.url)?.let { cfg ->
                    Gamma.details(client, cfg, clip, link)?.let { return it }
                }
            }
            val d = Sites.enrich(DetailsExtractor.extract(page.body, page.url), page.body, page.url)
            return d.copy(pageUrl = link, title = d.title.ifBlank { fallbackTitle })
        } catch (e: IOException) {
            throw SourceException("Couldn't reach ${hostOf(link)}: ${e.message}")
        }
    }

    companion object {
        /** "Taboo Porn Videos | Puretaboo" -> "Puretaboo" style clean-up for page titles used as names. */
        fun cleanSiteName(name: String): String = name.split(" | ", " - ").last().trim().ifBlank { name }

        const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
        const val APP_UA = "VideoTracker/1.0 (Android)"
        private val RETRY_CODES = setOf(403, 429, 503)

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        /** Same page ignoring a trailing slash before the query, e.g. /gallery/?x vs /gallery?x. */
        fun samePage(a: String, b: String): Boolean {
            fun n(u: String) = runCatching { URI(u) }.getOrNull()?.let { "${it.host}${it.path.trimEnd('/')}?${it.query.orEmpty()}" } ?: u
            return n(a) == n(b)
        }

        fun normalize(input: String): String {
            val t = input.trim().let { s -> Regex("""https?://\S+""").find(s)?.value ?: s }
            return if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
        }

        internal fun hostOf(url: String) = runCatching { URI(url).host?.removePrefix("www.") }.getOrNull() ?: url
    }
}
