package com.sneha.videotracker.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Document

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

    fun scrapeVideos(html: String, baseUrl: String): List<FeedItem> {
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
        return out.values.toList()
    }
}
