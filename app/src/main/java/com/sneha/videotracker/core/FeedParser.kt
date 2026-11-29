package com.sneha.videotracker.core

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/** Parses RSS 2.0 and Atom (incl. YouTube's Atom feeds with media: extensions). */
object FeedParser {

    fun looksLikeFeed(body: String, contentType: String?): Boolean {
        val ct = contentType?.lowercase().orEmpty()
        if ("rss" in ct || "atom" in ct) return true
        val head = body.take(1024).trimStart().lowercase()
        if (head.startsWith("<!doctype html") || head.startsWith("<html")) return false
        return Regex("""<(rss|feed|rdf:rdf)[\s>]""").containsMatchIn(body.take(4096).lowercase())
    }

    fun parse(xml: String, baseUrl: String = ""): ParsedFeed {
        val doc = Jsoup.parse(xml, baseUrl, Parser.xmlParser())
        val atomEntries = doc.getElementsByTag("entry")
        return if (doc.getElementsByTag("feed").isNotEmpty() || atomEntries.isNotEmpty()) parseAtom(doc)
        else parseRss(doc)
    }

    private fun parseAtom(doc: Document): ParsedFeed {
        val feed = doc.getElementsByTag("feed").firstOrNull()
        val title = feed?.children()?.firstOrNull { it.tagName() == "title" }?.text()
        val items = doc.getElementsByTag("entry").mapNotNull { e ->
            val link = e.getElementsByTag("link").let { links ->
                (links.firstOrNull { it.attr("rel") == "alternate" } ?: links.firstOrNull { it.attr("rel").isEmpty() } ?: links.firstOrNull())
                    ?.attr("href")
            }?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val ytId = e.child("yt:videoId") ?: YouTube.videoId(link)
            val thumb = e.getElementsByTag("media:thumbnail").firstOrNull()?.attr("url")?.ifBlank { null }
                ?: e.getElementsByTag("media:content").firstOrNull { it.attr("medium") == "image" }?.attr("url")
                ?: ytId?.let { YouTube.thumbnail(it) }
                ?: (e.child("content") ?: e.child("summary"))?.let { firstImg(it, link) }
            FeedItem(
                key = ytId ?: e.child("id") ?: link,
                title = e.child("title") ?: e.child("media:title") ?: link,
                link = link,
                thumbnail = thumb,
                publishedAt = Dates.parse(e.child("published")) ?: Dates.parse(e.child("updated")),
            )
        }
        return ParsedFeed(title, items)
    }

    private fun parseRss(doc: Document): ParsedFeed {
        val channel = doc.getElementsByTag("channel").firstOrNull()
        val title = channel?.children()?.firstOrNull { it.tagName() == "title" }?.text()
        val items = doc.getElementsByTag("item").mapNotNull { e ->
            val enclosure = e.getElementsByTag("enclosure").firstOrNull()
            val link = e.child("link")
                ?: e.getElementsByTag("guid").firstOrNull { it.attr("isPermaLink") != "false" }?.text()?.takeIf { it.startsWith("http") }
                ?: enclosure?.attr("url")?.ifBlank { null }
                ?: return@mapNotNull null
            val ytId = YouTube.videoId(link)
            val description = e.child("description") ?: e.child("content:encoded")
            val thumb = e.getElementsByTag("media:thumbnail").firstOrNull()?.attr("url")?.ifBlank { null }
                ?: e.getElementsByTag("media:content").firstOrNull {
                    it.attr("medium") == "image" || it.attr("type").startsWith("image")
                }?.attr("url")
                ?: enclosure?.takeIf { it.attr("type").startsWith("image") }?.attr("url")
                ?: e.getElementsByTag("itunes:image").firstOrNull()?.attr("href")?.ifBlank { null }
                ?: description?.let { firstImg(it, link) }
                ?: ytId?.let { YouTube.thumbnail(it) }
            FeedItem(
                key = ytId ?: e.child("guid") ?: link,
                title = e.child("title") ?: link,
                link = link,
                thumbnail = thumb,
                publishedAt = Dates.parse(e.child("pubDate")) ?: Dates.parse(e.child("dc:date")),
            )
        }
        return ParsedFeed(title, items)
    }

    private fun firstImg(html: String, base: String): String? =
        Jsoup.parse(html, base).selectFirst("img[src]")?.absUrl("src")?.ifBlank { null }

    /** Text of the first direct child with this tag, trimmed, or null when missing/blank. */
    private fun Element.child(tag: String): String? =
        children().firstOrNull { it.tagName() == tag }?.text()?.trim()?.ifBlank { null }
}
