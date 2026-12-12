package com.sneha.videotracker.core

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import com.sneha.videotracker.core.plugin.AlgoliaEngine
import com.sneha.videotracker.core.plugin.BooruEngine
import com.sneha.videotracker.core.plugin.SiteSearch
import com.sneha.videotracker.core.plugin.PluginEngine
import com.sneha.videotracker.core.plugin.Plugins
import com.sneha.videotracker.core.plugin.SitePlugin

/** [message] is a short, user-facing reason; [details] has everything useful for diagnosing (copyable in the UI). */
open class SourceException(message: String, val details: String = message) : Exception(message)

/** All network work: turning a pasted URL into a source, and fetching its current videos. Pure JVM. */
class SourceFetcher(
    private val client: OkHttpClient = sharedClient,
) {
    private data class Page(val url: String, val body: String, val contentType: String?)

    private fun get(url: String, referer: String? = null): Page {
        // The page the user just loaded in the browser screen is parsed as if it had been fetched
        BrowserSession.pageFor(normalize(url))?.let { return Page(url, it, "text/html") }
        val plugin = Plugins.forUrl(url)
        // Some sites answer 429 to a browser User-Agent sent from a non-browser client, while YouTube pages need a
        // browser one. A plugin can say which to try first; the other one is the fallback.
        val base = when {
            YouTube.isYouTubeHost(url) || plugin?.userAgent == "browser" -> listOf(BROWSER_UA, APP_UA)
            plugin?.userAgent == "appOnly" -> listOf(APP_UA)
            else -> listOf(APP_UA, BROWSER_UA)
        }
        val agents = agentPlan(base, BrowserSession.userAgentFor(url), plugin?.userAgent)
        val retryCodes = plugin?.retryOn ?: RETRY_CODES
        var lastCode = 0
        var lastBody = ""
        return HostGate.run(hostOf(url)) {
            for ((i, attempt) in agents.withIndex()) {
                val (ua, withSession) = attempt
                if (i > 0) Thread.sleep(plugin?.backoffMs ?: 700)
                var tries429 = 0
                while (true) {
                    val b = Request.Builder().url(url)
                        .header("User-Agent", ua)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,application/rss+xml,*/*;q=0.8")
                        .header("Accept-Language", "en-US,en;q=0.9")
                    // Skip the EU cookie-consent interstitial on YouTube pages; plugins can add their own cookies.
                    // The browser's cookies only go with the browser's own User-Agent (they belong to it).
                    val sessionCookies = if (withSession) BrowserSession.mergeCookies(BrowserSession.cookieHeader(url), BrowserSession.webViewCookies(url)) else null
                    b.header("Cookie", "CONSENT=YES+1; SOCS=CAI" + (plugin?.cookies?.let { "; $it" } ?: "") + (sessionCookies?.let { "; $it" } ?: ""))
                    if (referer != null) b.header("Referer", referer)
                    plugin?.headers?.forEach { (k, v) -> b.header(k, v) }
                    val req = b.build()
                    val c = if (withSession) client else noSessionClient
                    // A reset/refused connection is retried with the next User-Agent (some filters only reset non-browser clients)
                    val resp = executeWithRetry(c, req, url, ua, plugin, isLast = i == agents.lastIndex) ?: break
                    resp.use { resp ->
                        if (resp.isSuccessful) {
                            val finalUrl = resp.request.url.toString()
                            val ct = resp.header("Content-Type")
                            // An embed URL that is already a media file: keep the URL, don't download the file
                            if (DetailsExtractor.isMediaUrl(finalUrl, ct) && ct?.contains("html") != true && !ct.orEmpty().startsWith("text/") && !ct.orEmpty().contains("json") && !ct.orEmpty().contains("xml")) {
                                return@run Page(finalUrl, "", ct)
                            }
                            val body = resp.body?.string() ?: throw SourceException("Empty response from ${hostOf(url)}")
                            if (BrowserSession.looksLikeChallenge(body)) throw BrowserNeeded(
                                "${hostOf(url)} is asking you to prove you're a person. Open it in the browser.",
                                "Challenge page\nRequested: $url\nLanded on: $finalUrl\nHTTP ${resp.code}, ${body.length} chars\nPage title: ${pageTitle(body)}\nUser-Agent: $ua")
                            (blockPageReason(body, url, finalUrl) ?: pluginBlockReason(plugin, body))?.let { reason ->
                                throw SourceException(reason, "$reason\nRequested: $url\nLanded on: $finalUrl\nHTTP ${resp.code}, ${body.length} chars\nPage title: ${pageTitle(body)}\nUser-Agent: $ua\nPlugin: ${plugin ?: "none"}")
                            }
                            return@run Page(finalUrl, body, resp.header("Content-Type"))
                        }
                        lastCode = resp.code
                        lastBody = runCatching { resp.peekBody(64_000).string() }.getOrDefault("")
                        // Rate limited: wait as long as the site asks (capped) and try the same agent once more
                        if (resp.code == 429 && tries429 == 0) {
                            val wait = retryAfterMs(resp.header("Retry-After"))
                            if (wait != null) { tries429++; Thread.sleep(wait); return@use }
                        }
                        val needsBrowser = needsBrowser(resp.code, lastBody)
                        plugin?.statusMessages?.get(resp.code.toString())?.let { msg ->
                            val d = "$msg\nHTTP ${resp.code} ${resp.message}\nRequested: $url\nUser-Agent: $ua\nPlugin: $plugin"
                            if (needsBrowser) throw BrowserNeeded(msg, d)
                            if (resp.code != 429) throw SourceException(msg, d)
                        }
                        if (resp.code !in retryCodes) {
                            val short = "HTTP ${resp.code} ${resp.message} from ${hostOf(url)}"
                            val d = "HTTP ${resp.code} ${resp.message}\nRequested: $url\nLanded on: ${resp.request.url}\nUser-Agent: $ua\nServer: ${resp.header("Server")}\nPlugin: ${plugin ?: "none"}"
                            throw if (needsBrowser) BrowserNeeded(short, d) else SourceException(short, d)
                        }
                        tries429 = -1
                    }
                    if (tries429 == -1) break
                }
            }
            val detail = "HTTP $lastCode from ${hostOf(url)}\nRequested: $url\nTried: ${agents.joinToString { (ua, s) -> (if (ua == APP_UA) "app" else "browser") + (if (s) "+session" else "") }}\nStored browser session: ${BrowserSession.hasSession(url)}\nPlugin: ${plugin ?: "none"}"
            if (lastCode == 429 && !needsBrowser(429, lastBody)) throw SourceException(
                "${hostOf(url)} is rate-limiting requests (HTTP 429). Wait a minute and refresh.", detail)
            if (needsBrowser(lastCode, lastBody)) throw BrowserNeeded(
                "${hostOf(url)} refused the app (HTTP $lastCode). Open it in the browser to continue.", detail)
            throw SourceException("HTTP $lastCode from ${hostOf(url)}", detail)
        }
    }

    private val noSessionClient: OkHttpClient by lazy { client.newBuilder().cookieJar(okhttp3.CookieJar.NO_COOKIES).build() }

    private fun pluginBlockReason(p: SitePlugin?, body: String): String? {
        val head = body.take(20000)
        return p?.blockMarkers?.firstOrNull { it.containsMatchIn(head) }?.let { (p.blockHint ?: "${p.name} blocked the request") }
    }

    /** Runs the request, retrying on a network error, and turns network failures into readable reasons. */
    private fun executeWithRetry(client: OkHttpClient, req: Request, url: String, ua: String, plugin: SitePlugin?, isLast: Boolean = true): okhttp3.Response? {
        var last: IOException? = null
        val tries = 1 + (plugin?.retries ?: 1).coerceIn(0, 4)
        repeat(tries) { attempt ->
            try {
                return client.newCall(req).execute()
            } catch (e: IOException) {
                last = e
                if (attempt < tries - 1) Thread.sleep((plugin?.backoffMs ?: 800) * (attempt + 1))
            }
        }
        val e = last!!
        val resetLike = e is java.net.SocketException || e is javax.net.ssl.SSLException || e is java.net.ConnectException
        if (!isLast && resetLike) return null
        val host = hostOf(url)
        val usedDns = SecureDns.providerFor(req.url.host)
        val dnsHint = if (usedDns == SecureDns.Provider.OFF) " Try turning Secure DNS on in ⋮ > Secure DNS."
            else " Try changing the Secure DNS provider in ⋮ > Secure DNS."
        val blockedHint = plugin?.blockHint?.let { " $it" }.orEmpty() + dnsHint
        val reason = when (e) {
            is java.net.UnknownHostException -> "Couldn't look up $host (DNS failed). Your internet provider may be blocking this site.$blockedHint"
            is javax.net.ssl.SSLException -> "Secure connection to $host failed. Your network may be blocking or intercepting it.$blockedHint"
            is java.net.SocketTimeoutException -> "$host didn't answer (timed out). The site may be blocked on your network or down.$blockedHint"
            is java.net.ConnectException -> "Connection to $host was refused. The site may be blocked on your network.$blockedHint"
            else -> if (e.message?.contains("reset", true) == true) "Connection to $host was reset. Your network may be blocking this site.$blockedHint"
            else "Couldn't reach $host: ${e.message}"
        }
        throw SourceException(reason, "$reason\n${e.javaClass.name}: ${e.message}\nRequested: $url\nUser-Agent: $ua\nPlugin: ${plugin ?: "none"}\n${SecureDns.describe(req.url.host)}")
    }

    /** Throws "needs plugin X" when a known plugin covers this site but isn't installed or is turned off. */
    private fun requirePluginIfKnown(url: String) {
        Plugins.missingFor(url)?.let { k ->
            val msg = "Needs the \"${k.name}\" plugin. Open Plugins to install or turn it on."
            throw SourceException(msg, "$msg\nSite: ${hostOf(url)}\nPlugin id: ${k.id}")
        }
    }

    fun resolve(input: String): ResolvedSource {
        val url = normalize(input)
        try {
            if (YouTube.isYouTubeHost(url)) return resolveYouTube(url)
            requirePluginIfKnown(url)
            Plugins.forUrl(url)?.takeIf { it.engine == "booru" }?.let { p ->
                // Image boards: no page load needed (the list may be behind a captcha); refresh says if the browser is needed
                val tags = BooruEngine.tagsOf(p, url).filterNot { it.startsWith("-") }
                return ResolvedSource(SourceType.SCRAPE, BooruEngine.sourceUrl(p, url), p.name + if (tags.isNotEmpty()) ": " + tags.joinToString(" ") else "")
            }
            val page = get(url)
            if (FeedParser.looksLikeFeed(page.body, page.contentType)) {
                val feed = FeedParser.parse(page.body, page.url)
                return ResolvedSource(SourceType.FEED, page.url, feed.title ?: hostOf(page.url))
            }
            val plugin = Plugins.forUrl(page.url)
            fun name() = plugin?.let { PluginEngine.sourceName(it, page.body, page.url) }
            when (plugin?.engine) {
                "html", "jsonEmbedded" -> {
                    val items = PluginEngine.listing(plugin, page.body, page.url).orEmpty()
                    if (items.isEmpty() && plugin.requireItems) throw emptyListing(page)
                    if (items.isNotEmpty()) {
                        val t = name() ?: org.jsoup.Jsoup.parse(page.body).title().split(" - ", " | ").first().trim()
                        return ResolvedSource(SourceType.SCRAPE, page.url, t.ifBlank { hostOf(page.url) })
                    }
                }
                "gamma" -> AlgoliaEngine.config(plugin, page.body, page.url)?.let { cfg ->
                    val items = AlgoliaEngine.latest(client, cfg, 5).items
                    if (items.isNotEmpty()) return ResolvedSource(SourceType.GAMMA, page.url, name() ?: HtmlScanner.siteName(page.body, page.url).let(::cleanSiteName))
                }
            }
            for (feedUrl in HtmlScanner.discoverFeeds(page.body, page.url)) {
                val feed = runCatching { get(feedUrl) }.getOrNull() ?: continue
                if (!FeedParser.looksLikeFeed(feed.body, feed.contentType)) continue
                val parsed = runCatching { FeedParser.parse(feed.body, feed.url) }.getOrNull() ?: continue
                return ResolvedSource(SourceType.FEED, feed.url, parsed.title ?: HtmlScanner.siteName(page.body, page.url))
            }
            val videos = HtmlScanner.scrapeVideos(page.body, page.url)
            if (videos.isEmpty()) throw SourceException("No feed or videos found on that page")
            return ResolvedSource(SourceType.SCRAPE, page.url, name() ?: HtmlScanner.siteName(page.body, page.url))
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
     * (a URL for scraped galleries, a page number for search-index sites). Feeds (RSS, YouTube) have no paging.
     */
    fun fetchPage(type: SourceType, fetchUrl: String, cursor: String?, knownStudio: (String) -> String? = { null }): FetchResult =
        fetchPageRaw(type, fetchUrl, cursor).let { r ->
            val p = Plugins.forUrl(fetchUrl)
            val withStudio = if (type == SourceType.SCRAPE && p?.studioLookup != null) r.copy(items = withStudios(p, r.items, knownStudio)) else r
            // Image sites: every post is a picture unless it says otherwise, and the safety filter always applies
            if (p != null && (p.isImageSite || p.tagSearch)) withStudio.copy(items = SafetyFilter.filter(withStudio.items).map {
                if (it.mediaType != null) it else it.copy(mediaType = MediaTypes.fromUrl(it.fileUrl ?: it.link).let { t -> if (t == MediaTypes.VIDEO) t else MediaTypes.IMAGE })
            }) else withStudio
        }

    /**
     * Fills in each item's studio from its video page, for sites whose listing doesn't show it.
     * Videos whose studio we already know are skipped, so only new videos cost a request.
     */
    private fun withStudios(p: SitePlugin, items: List<FeedItem>, knownStudio: (String) -> String?): List<FeedItem> {
        val todo = items.filter { it.studio == null && knownStudio(it.key) == null }
        val found = java.util.concurrent.ConcurrentHashMap<String, String>()
        if (todo.isNotEmpty()) {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
            try {
                todo.map { item ->
                    pool.submit {
                        runCatching { get(item.link) }.getOrNull()?.let { pg -> PluginEngine.studioFromPage(p, pg.body, pg.url) }?.let { found[item.key] = it }
                    }
                }.forEach { runCatching { it.get(30, java.util.concurrent.TimeUnit.SECONDS) } }
            } finally { pool.shutdownNow() }
        }
        return items.map { it.copy(studio = it.studio ?: knownStudio(it.key) ?: found[it.key]) }
    }

    private fun fetchPageRaw(type: SourceType, fetchUrl: String, cursor: String?): FetchResult = try {
        if (type != SourceType.FEED) requirePluginIfKnown(fetchUrl)
        when (type) {
            SourceType.FEED -> {
                val page = get(fetchUrl)
                FetchResult(FeedParser.parse(page.body, page.url).items, null)
            }
            SourceType.SCRAPE -> Plugins.forUrl(fetchUrl)?.takeIf { it.engine == "booru" }?.let { p ->
                BooruEngine.page(p, fetchUrl, cursor) { u -> get(u).body }
            } ?: run {
                val page = get(cursor ?: fetchUrl)
                // Some galleries' "next" on the last page points back to the first page; treat that as the end
                val next = HtmlScanner.nextPageUrl(page.body, page.url)
                    ?.takeIf { n -> listOfNotNull(fetchUrl, cursor, page.url).none { samePage(it, n) } }
                val items = HtmlScanner.scrapeVideos(page.body, page.url)
                if (items.isEmpty() && (cursor == null || Plugins.forUrl(page.url)?.requireItems == true)) throw emptyListing(page)
                FetchResult(items, next)
            }
            SourceType.GAMMA -> {
                val plugin = Plugins.forUrl(fetchUrl)?.takeIf { it.engine == "gamma" }
                    ?: throw SourceException("Needs a plugin for ${hostOf(fetchUrl)}. Open Plugins to install it.")
                val page = get(fetchUrl)
                // The search key in the page expires, so read a fresh one every time
                val cfg = AlgoliaEngine.config(plugin, page.body, page.url) ?: throw SourceException("Site layout changed: video search not found (plugin ${plugin.name} ${plugin.version})")
                AlgoliaEngine.latest(client, cfg, page = cursor?.toIntOrNull() ?: 0)
            }
        }
    } catch (e: IOException) {
        throw SourceException("Couldn't reach ${hostOf(cursor?.takeIf { it.startsWith("http") } ?: fetchUrl)}: ${e.message}")
    }

    /** Tag / word suggestions from a plugin's search.autocomplete (empty when it has none or the call fails). */
    fun autocomplete(p: SitePlugin, typed: String): List<SiteSearch.Suggestion> {
        val url = SiteSearch.autocompleteUrl(p, typed) ?: return emptyList()
        return runCatching { SiteSearch.parseSuggestions(p, get(url).body) }.getOrDefault(emptyList())
    }

    /** The full picture / clip of an image-board post found through its HTML list (which only has thumbnails). */
    fun postMedia(link: String): BooruEngine.PostMedia? {
        val p = Plugins.forUrl(link) ?: return null
        val page = get(link)
        return BooruEngine.postMedia(p, page.body, page.url)
    }

    /** Loads the details (and any public playable streams) for one video page. */
    fun details(link: String, fallbackTitle: String): VideoDetails {
        YouTube.videoId(link)?.let { id ->
            return VideoDetails(pageUrl = link, title = fallbackTitle, thumbnail = YouTube.thumbnail(id), siteName = "YouTube", youTubeId = id)
        }
        try {
            requirePluginIfKnown(link)
            val page = get(link)
            val plugin = Plugins.forUrl(page.url)
            if (plugin?.engine == "gamma") AlgoliaEngine.clipIdFromUrl(plugin, page.url)?.let { clip ->
                AlgoliaEngine.config(plugin, page.body, page.url)?.let { cfg ->
                    AlgoliaEngine.details(client, cfg, clip, link)?.let { return it }
                }
            }
            val generic = DetailsExtractor.extract(page.body, page.url)
            val d = plugin?.let { PluginEngine.enrich(it, generic, page.body, page.url) } ?: generic
            val filled = d.copy(pageUrl = link, title = d.title.ifBlank { fallbackTitle },
                studio = d.studio ?: plugin?.let { PluginEngine.studioFromPage(it, page.body, page.url) })
            return resolvePlayable(filled, page)
        } catch (e: BrowserNeeded) {
            throw BrowserNeeded("Couldn't load the video page (detail fetch). ${e.message?.removePrefix(BrowserNeeded.PREFIX) ?: ""}", "detail fetch\n${e.details}")
        } catch (e: IOException) {
            throw SourceException("Couldn't load the video page (detail fetch): ${e.message}", "detail fetch\nCouldn't reach ${hostOf(link)}: ${e.message}")
        }
    }

    /**
     * If the page only linked an iframe / embed player (or a "stream" that is really an HTML page), fetch that
     * document with the same cookies, user agent and Referer, and scan it for real media.
     */
    private fun resolvePlayable(d: VideoDetails, page: Page): VideoDetails {
        val direct = d.streams.filter { DetailsExtractor.isMediaUrl(it.url) }
        val follow = (d.streams.filterNot { DetailsExtractor.isMediaUrl(it.url) }.map { it.url } + d.embedUrls)
            .distinct().filter { it.startsWith("http") && !SourceFetcher.samePage(it, d.pageUrl) && !SourceFetcher.samePage(it, page.url) }
            .take(4)
        if (direct.isNotEmpty() && follow.isEmpty()) return d.copy(streams = direct)
        val found = direct.toMutableList()
        for (embed in follow) {
            if (found.isNotEmpty()) break
            val emb = runCatching { fetchEmbed(embed, referer = d.pageUrl) }.getOrNull() ?: continue
            if (emb.media) {
                found += Stream(emb.url, "Embed")
                continue
            }
            val inner = DetailsExtractor.extract(emb.body, emb.url)
            found += inner.streams.filter { DetailsExtractor.isMediaUrl(it.url) }
            if (found.isEmpty()) {
                for (e2 in inner.embedUrls.take(2)) {
                    val inner2 = runCatching { fetchEmbed(e2, referer = emb.url) }.getOrNull() ?: continue
                    if (inner2.media) { found += Stream(inner2.url, "Embed"); break }
                    found += DetailsExtractor.extract(inner2.body, inner2.url).streams.filter { DetailsExtractor.isMediaUrl(it.url) }
                    if (found.isNotEmpty()) break
                }
            }
        }
        val streams = found.distinctBy { it.url }
        return d.copy(
            streams = streams,
            downloadUrl = d.downloadUrl?.takeIf { DetailsExtractor.isMediaUrl(it) } ?: streams.firstOrNull { !it.isHls }?.url,
        )
    }

    private data class EmbedPage(val url: String, val body: String, val media: Boolean)

    /** Fetches an embed/iframe URL. If the response is already a media file, [EmbedPage.media] is true and the body is not read. */
    private fun fetchEmbed(url: String, referer: String): EmbedPage {
        // A challenge or 403 on an embed must not fail the whole details page; the caller swallows errors.
        val page = get(url, referer = referer)
        if (DetailsExtractor.isMediaUrl(page.url, page.contentType)) return EmbedPage(page.url, "", true)
        return EmbedPage(page.url, page.body, false)
    }

    private fun emptyListing(page: Page): SourceException {
        val title = pageTitle(page.body)
        val reason = when {
            Regex("(?i)age verification|verify your age|confirm your age").containsMatchIn(title + page.body.take(20000)) ->
                "${hostOf(page.url)} is asking for age verification in your region, which the app can't do"
            else -> "${hostOf(page.url)} loaded but showed no videos (page: \"$title\")"
        }
        val p = Plugins.forUrl(page.url)
        val details = "$reason\nLanded on: ${page.url}\n${page.body.length} chars, content-type ${page.contentType}\nPage title: $title\nPlugin: ${p ?: "none"}\nStart of page: ${page.body.take(300).replace(Regex("\\s+"), " ")}"
        val ageGate = reason.contains("age verification")
        val fromBrowser = BrowserSession.pageFor(normalize(page.url)) != null
        // An empty page from a plain fetch may just be a site that needs a real browser; one the browser itself loaded is a plugin problem
        return if (ageGate || fromBrowser) SourceException(reason, details) else BrowserNeeded(reason + ". Open it in the browser.", details)
    }

    companion object {
        /** One client for pages and the player, so both use the same connection (and IP) for IP-bound stream links. */
        /** Directory for the shared HTTP cache; set once at startup before the first request. */
        @Volatile private var httpCacheDir: java.io.File? = null
        fun installHttpCache(dir: java.io.File) { httpCacheDir = dir }

        val sharedClient: OkHttpClient by lazy { defaultClient() }

        fun pageTitle(html: String) = Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1)?.trim()?.take(120).orEmpty()

        /** Indian ISPs answer blocked sites with their own notice page; recognise the usual wording. */
        fun blockPageReason(body: String, requested: String, finalUrl: String): String? {
            val head = body.take(15000)
            val markers = Regex("(?i)blocked as per|department of telecommunications|\\bDoT\\b.*(order|instruction)|ministry of electronics|court order|has been blocked|blocked by (the )?(government|order)|URL has been blocked")
            val root = hostOf(requested).split('.').takeLast(2).joinToString(".")
            val landedElsewhere = !hostOf(finalUrl).endsWith(root)
            return if (markers.containsMatchIn(head) && (body.length < 60000 || landedElsewhere))
                "Blocked by your internet provider (government block page instead of ${hostOf(requested)})"
            else null
        }

        /** "Some Videos | Sitename" -> "Sitename" style clean-up for page titles used as names. */
        fun cleanSiteName(name: String): String = name.split(" | ", " - ").last().trim().ifBlank { name }

        const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
        const val APP_UA = "VideoTracker/1.0 (Android)"
        private val RETRY_CODES = setOf(403, 429, 503)
        private val BROWSER_CODES = setOf(403, 429, 503)

        /** 403/503 mean blocked; 429 is only "open the browser" when the body is a challenge page, otherwise it is rate limiting. */
        internal fun needsBrowser(code: Int, body: String): Boolean =
            code == 403 || code == 503 || (code == 429 && body.isNotEmpty() && BrowserSession.looksLikeChallenge(body))

        /** Retry-After in seconds (or an HTTP date), capped at 8 s; 1.5 s when the site sent none. */
        internal fun retryAfterMs(h: String?): Long? {
            if (h == null) return 1500
            h.trim().toLongOrNull()?.let { return if (it <= 8) maxOf(it, 1) * 1000 else 8000 }
            return runCatching { java.time.ZonedDateTime.parse(h.trim(), java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - System.currentTimeMillis() }
                .getOrNull()?.coerceIn(1000, 8000) ?: 1500
        }

        /**
         * Which agents to try, and whether each carries the stored browser session (its cookies belong to its agent).
         * A plugin that prefers the app agent keeps it first even when a browser session is stored (some sites answer
         * 429 to a browser agent from a non-browser client); the browser session is then the fallback, and vice versa.
         */
        internal fun agentPlan(base: List<String>, sessionUa: String?, pluginPref: String?): List<Pair<String, Boolean>> {
            if (sessionUa == null) return base.map { it to false }
            return when (pluginPref) {
                "appOnly" -> listOf(APP_UA to false)
                "app" -> listOf(APP_UA to false, sessionUa to true)
                else -> listOf(sessionUa to true, APP_UA to false)
            }
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .dns(SecureDns)
            .cookieJar(BrowserSession.jar)
            .apply {
                httpCacheDir?.let { dir ->
                    dir.mkdirs()
                    cache(okhttp3.Cache(dir, com.sneha.videotracker.data.AppStorage.HTTP_CACHE_BYTES))
                }
            }
            .build()

        /** A client for the player: same pool as [sharedClient], plus per-request playback headers for [pageUrl]. */
        fun playerClient(pageUrl: String?): OkHttpClient = sharedClient.newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                val h = BrowserSession.playbackHeaders(pageUrl, req.url.toString())
                val b = req.newBuilder()
                h["User-Agent"]?.let { b.header("User-Agent", it) }
                h["Referer"]?.let { if (req.header("Referer") == null) b.header("Referer", it) }
                h["Origin"]?.let { if (req.header("Origin") == null) b.header("Origin", it) }
                BrowserSession.mergeCookies(req.header("Cookie"), h["Cookie"])?.let { b.header("Cookie", it) }
                chain.proceed(b.build())
            }.build()

        /** Same page ignoring a trailing slash before the query, e.g. /gallery/?x vs /gallery?x. */
        fun samePage(a: String, b: String): Boolean {
            fun n(u: String) = runCatching { URI(u) }.getOrNull()?.let { "${it.host}${it.path.trimEnd('/')}?${it.query.orEmpty()}" } ?: u
            return n(a) == n(b)
        }

        fun normalize(input: String): String {
            val t = input.trim().let { s -> Regex("""https?://\S+""").find(s)?.value ?: s }
            return if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
        }

        fun hostOf(url: String) = runCatching { URI(url).host?.removePrefix("www.") }.getOrNull() ?: url
    }
}
