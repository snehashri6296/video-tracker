package com.sneha.videotracker.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import com.sneha.videotracker.core.plugin.PluginEngine
import com.sneha.videotracker.core.plugin.Plugins
import com.sneha.videotracker.core.plugin.SitePlugin

/** Finds feeds advertised by a web page, or failing that, videos embedded in or linked from it. */
object HtmlScanner {

    fun discoverFeeds(html: String, baseUrl: String): List<String> {
        val doc = Jsoup.parse(html, baseUrl)
        return doc.select("link[rel~=(?i)alternate][type~=(?i)(rss|atom)]")
            .map { it.absUrl("href") }
            .filter { it.isNotBlank() && !it.contains("/comments/feed") }
            .distinct()
    }

    fun siteName(html: String, baseUrl: String): String {
        val doc = Jsoup.parse(html, baseUrl)
        return doc.selectFirst("meta[property=og:site_name]")?.attr("content")?.ifBlank { null }
            ?: doc.title().ifBlank { null }
            ?: runCatching { java.net.URI(baseUrl).host.removePrefix("www.") }.getOrDefault(baseUrl)
    }

    fun scrapeVideos(html: String, baseUrl: String, plugin: SitePlugin? = Plugins.forUrl(baseUrl)): List<FeedItem> {
        plugin?.let { PluginEngine.listing(it, html, baseUrl) }?.let { return it }
        val studioRule = PluginEngine.cardStudioRule(plugin)
        val doc: Document = Jsoup.parse(html, baseUrl)
        val pageTitle = doc.title().ifBlank { baseUrl }
        val out = LinkedHashMap<String, FeedItem>()
        fun add(item: FeedItem) { out.putIfAbsent(item.key, item) }

        // og:video meta tags (the page itself is a video page)
        doc.select("meta[property~=^og:video(:url|:secure_url)?$]").firstOrNull()?.attr("content")?.ifBlank { null }?.let { v ->
            val ogTitle = doc.selectFirst("meta[property=og:title]")?.attr("content")?.ifBlank { null } ?: pageTitle
            val ogImage = doc.selectFirst("meta[property=og:image]")?.attr("content")?.ifBlank { null }
            val yt = YouTube.videoId(v)
            add(FeedItem(yt ?: v, ogTitle, yt?.let(YouTube::watchUrl) ?: baseUrl, ogImage ?: yt?.let(YouTube::thumbnail)))
        }

        // Embedded players
        doc.select("iframe[src], iframe[data-src]").forEach { f ->
            val src = f.absUrl("src").ifBlank { f.absUrl("data-src") }
            val title = f.attr("title").ifBlank { pageTitle }
            YouTube.videoId(src)?.let { id ->
                add(FeedItem(id, title, YouTube.watchUrl(id), YouTube.thumbnail(id)))
                return@forEach
            }
            Regex("""player\.vimeo\.com/video/(\d+)""").find(src)?.let {
                val id = it.groupValues[1]
                add(FeedItem("vimeo:$id", title, "https://vimeo.com/$id"))
            }
        }

        // HTML5 <video>
        doc.select("video").forEach { v ->
            val src = v.absUrl("src").ifBlank { v.selectFirst("source[src]")?.absUrl("src").orEmpty() }
            if (src.isBlank()) return@forEach
            add(FeedItem(src, v.attr("title").ifBlank { v.attr("aria-label") }.ifBlank { pageTitle }, src, v.absUrl("poster").ifBlank { null }))
        }

        // Links to YouTube videos
        doc.select("a[href]").forEach { a ->
            val href = a.absUrl("href")
            val id = YouTube.videoId(href) ?: return@forEach
            val title = a.attr("title").ifBlank { a.text() }.ifBlank { a.selectFirst("img[alt]")?.attr("alt").orEmpty() }.ifBlank { "YouTube video $id" }
            add(FeedItem(id, title, YouTube.watchUrl(id), YouTube.thumbnail(id)))
        }
        // Video gallery cards: same-site links to video pages that carry a thumbnail
        galleryCards(doc, baseUrl, studioRule).forEach(::add)
        return out.values.toList()
    }

    private val videoPath = Regex("""(?i)/(video|videos|watch|clip|clips|movie|movies|episode|episodes|scene|scenes|v)/[^/?#]+""")
    private val dateText = Regex("""(?i)\b(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\.? \d{1,2}, \d{4}\b|\b\d{4}-\d{2}-\d{2}\b""")
    private val galleryWords = Regex("""(?i)/(gallery|galleries|list|category|categories|tag|tags|search|page)(/|$)""")

    private fun galleryCards(doc: Document, baseUrl: String, studioRule: Any?): List<FeedItem> {
        val baseHost = hostOf(baseUrl) ?: return emptyList()
        val basePath = runCatching { URI(baseUrl).path }.getOrNull()
        val groups = LinkedHashMap<String, MutableList<Element>>()
        for (a in doc.select("a[href]")) {
            val href = a.absUrl("href")
            val uri = runCatching { URI(href) }.getOrNull() ?: continue
            if (hostOf(href) != baseHost || uri.path == basePath) continue
            if (!videoPath.containsMatchIn(uri.path ?: "") || galleryWords.containsMatchIn(uri.path ?: "")) continue
            groups.getOrPut(uri.path) { mutableListOf() }.add(a)
        }
        return groups.mapNotNull { (path, anchors) ->
            val thumb = anchors.firstNotNullOfOrNull { a -> a.select("img").firstNotNullOfOrNull(::imageUrl) }
                ?: return@mapNotNull null
            val title = anchors.map { it.attr("title").ifBlank { it.text() }.trim() }.maxByOrNull { it.length }
                ?.takeIf { it.length >= 3 }
                ?: anchors.firstNotNullOfOrNull { it.selectFirst("img[alt]")?.attr("alt")?.ifBlank { null } }
                ?: path.substringAfterLast('/').replace('-', ' ')
            val card = anchors.firstNotNullOfOrNull { cardContainer(it, path) }
            FeedItem(
                key = baseHost + path,
                title = title,
                link = anchors.first().absUrl("href"),
                thumbnail = thumb,
                publishedAt = card?.let { cardDate(it) },
                performers = cardPeople(card),
                studio = card?.let { PluginEngine.cardStudio(studioRule, it, baseUrl) },
            )
        }
    }

    /** Best image URL for an <img>: largest srcset entry, then lazy-load attributes, skipping data: placeholders. */
    private fun imageUrl(img: Element): String? {
        for (attr in listOf("data-srcset", "srcset")) {
            val best = img.attr(attr).split(",").map { it.trim() }.filter { it.isNotEmpty() }
                .mapNotNull { entry ->
                    val parts = entry.split(Regex("""\s+"""))
                    val w = parts.getOrNull(1)?.trimEnd('w', 'x')?.toDoubleOrNull() ?: 1.0
                    parts[0].takeIf { !it.startsWith("data:") }?.let { it to w }
                }
                // ~640px is plenty for a list thumbnail
                .sortedBy { kotlin.math.abs(it.second - 640) }.firstOrNull()?.first
            if (best != null) return resolve(img, best)
        }
        for (attr in listOf("data-src", "data-original", "data-lazy-src", "src")) {
            val v = img.attr(attr)
            if (v.isNotBlank() && !v.startsWith("data:")) return resolve(img, v)
        }
        return null
    }

    private fun resolve(el: Element, url: String) =
        runCatching { URI(el.baseUri()).resolve(url.replace(" ", "%20")).toString() }.getOrDefault(url)

    /** The largest ancestor (up to 8 levels) that still belongs to only this video, e.g. the card's <figure>. */
    private fun cardContainer(anchor: Element, path: String): Element? {
        var el: Element? = anchor.parent()
        var best: Element? = null
        repeat(8) {
            val e = el ?: return best
            val otherVideo = e.select("a[href]").any { a ->
                val p = runCatching { URI(a.absUrl("href")).path }.getOrNull()
                p != null && p != path && videoPath.containsMatchIn(p) && !galleryWords.containsMatchIn(p)
            }
            if (otherVideo) return best
            best = e
            el = e.parent()
        }
        return best
    }

    private fun cardDate(card: Element?): Long? {
        val e = card ?: return null
        e.selectFirst("time[datetime]")?.attr("datetime")?.let { Dates.parse(it) }?.let { return it }
        return (e.selectFirst(".date, [class*=date], time")?.text() ?: dateText.find(e.text())?.value)
            ?.let { Dates.parse(dateText.find(it)?.value ?: it) }
    }

    private fun cardPeople(card: Element?): List<String> =
        card?.select("a.model, .models a, [class*=performer] a, [class*=actor] a, a[href*=/model/], a[href*=/pornstar/]")
            ?.map { it.text().trim() }?.filter { it.length in 2..40 }?.distinct().orEmpty()

    /** Link to the next (older) page of a paginated listing, if the page has one. */
    fun nextPageUrl(html: String, baseUrl: String, plugin: SitePlugin? = Plugins.forUrl(baseUrl)): String? {
        if (plugin != null && !PluginEngine.usesGenericNext(plugin)) return PluginEngine.nextPage(plugin, html, baseUrl)
        val doc = Jsoup.parse(html, baseUrl)
        val candidates = doc.select("link[rel=next], a[rel=next], a.next, a.page-link.next, li.page_next a, a[class*=next], a[aria-label~=(?i)next]") +
            doc.select(".pagination a, nav a, [class*=pager] a").filter { a ->
                a.text().trim().lowercase() in setOf("next", "next page", "›", "»", ">", "older", "load more")
            }
        val baseHost = hostOf(baseUrl)
        return candidates.asSequence().map { it.absUrl("href") }
            .firstOrNull { it.isNotBlank() && it != baseUrl && hostOf(it) == baseHost }
    }

    private fun hostOf(url: String) = runCatching { URI(url).host?.lowercase()?.removePrefix("www.") }.getOrNull()
}
