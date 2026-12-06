package com.sneha.videotracker.core

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI

/** Pulls title, description, people, tags, duration and playable streams out of a video page's HTML. */
object DetailsExtractor {

    fun extract(html: String, pageUrl: String): VideoDetails {
        val doc = Jsoup.parse(html, pageUrl)
        val ld = jsonLdVideo(doc)
        fun meta(vararg names: String) = names.firstNotNullOfOrNull { n ->
            doc.selectFirst("meta[property=$n], meta[name=$n]")?.attr("content")?.trim()?.ifBlank { null }
        }

        val streams = LinkedHashMap<String, Stream>()
        fun addStream(raw: String?, label: String) {
            val u = raw?.trim()?.replace("&amp;", "&")?.replace("\\/", "/")?.takeIf { it.startsWith("http") || it.startsWith("//") || it.startsWith("/") }
                ?: return
            val abs = runCatching { URI(pageUrl).resolve(u.replace(" ", "%20")).toString() }.getOrNull() ?: return
            if (!Regex("""(?i)\.(mp4|m4v|webm|mov|m3u8)(\?|$)""").containsMatchIn(abs) && !label.startsWith("og:")) return
            streams.putIfAbsent(abs, Stream(abs, label))
        }

        // 1. The page's own player(s)
        doc.select("video").forEach { v ->
            addStream(v.attr("src").ifBlank { null }, v.attr("title").ifBlank { "Video" })
            v.select("source[src]").forEach { s ->
                val label = s.attr("label").ifBlank { s.attr("res").let { r -> if (r.isNotBlank()) "${r}p" else "" } }
                    .ifBlank { s.attr("size") }.ifBlank { "Video" }
                addStream(s.attr("src"), label)
            }
        }
        // <noscript> fallback players (Jsoup keeps noscript content as text) and preloaded HLS playlists
        doc.select("noscript").forEach { ns ->
            Jsoup.parse(ns.html().replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\""), pageUrl).select("video[src], video source[src]").forEach { v ->
                val src = v.attr("src")
                addStream(src, Regex("""(\d{3,4})p""").find(src)?.let { "${it.groupValues[1]}p" } ?: "Video")
            }
        }
        doc.select("link[rel=preload][href*=.m3u8]").forEach { addStream(it.attr("href"), "HLS (auto)") }
        // 2. Structured data
        addStream(ld?.optString("contentUrl")?.ifBlank { null }, "Video")
        addStream(meta("og:video:secure_url", "og:video:url", "og:video"), "og:video")
        // 3. Data attributes and inline JSON / JS (only if the page has no player sources)
        if (streams.isEmpty()) {
            doc.select("[data-trailer], [data-video], [data-video-src], [data-src], [data-mp4]").forEach { e ->
                listOf("data-trailer", "data-video", "data-video-src", "data-src", "data-mp4").forEach { a -> addStream(e.attr(a).ifBlank { null }, "Video") }
            }
            Regex("""https?:\\?/\\?/[^"'\s<>]+?\.(?:m3u8|mp4)(?:\?[^"'\s<>]*)?""").findAll(html).map { it.value }
                .filterNot { it.contains("loop", true) || it.contains("preview", true) }
                .take(6).forEach { addStream(it, if (it.contains(".m3u8")) "HLS" else "Video") }
        }
        // og:video often points at an HTML player page; keep only real media
        val list = streams.values.filter { Regex("""(?i)\.(mp4|m4v|webm|mov|m3u8)(\?|$)""").containsMatchIn(it.url) }
            .map { if (it.label == "og:video") it.copy(label = "Video") else it }
        val bestFirst = list.sortedByDescending { it.height }
        val play = if (bestFirst.any { it.height > 0 }) bestFirst.sortedBy { kotlin.math.abs(it.height - 720) } else list

        val youTubeId = YouTube.videoId(pageUrl)
            ?: doc.select("iframe[src]").firstNotNullOfOrNull { YouTube.videoId(it.absUrl("src")) }
        val embeds = embedUrls(html, pageUrl)

        val title = ld?.optString("name")?.ifBlank { null }
            ?: meta("og:title", "twitter:title")
            ?: doc.title().ifBlank { pageUrl }
        val siteName = meta("og:site_name")
        return VideoDetails(
            pageUrl = pageUrl,
            title = siteName?.let { title.removePrefix("$it - ").removeSuffix(" - $it").removeSuffix(" | $it") } ?: title,
            description = ld?.optString("description")?.ifBlank { null }
                ?: doc.selectFirst("[class*=description] p, [class*=description], [itemprop=description]")?.text()?.ifBlank { null }?.take(4000)
                ?: meta("og:description", "description"),
            thumbnail = meta("og:image", "twitter:image") ?: thumbFromLd(ld) ?: doc.selectFirst("video[poster]")?.absUrl("poster"),
            publishedAt = Dates.parse(ld?.optString("uploadDate")) ?: Dates.parse(meta("video:release_date", "article:published_time"))
                ?: doc.selectFirst("[class*=date]")?.text()?.let { Dates.parse(it.trim()) },
            siteName = siteName,
            performers = people(doc, ld),
            tags = textsOf(doc, "[class*=categor] a, [class*=tags] a, a[rel=tag], a[href*=/category/], a[href*=/tag/]"),
            durationSeconds = isoDuration(ld?.optString("duration")) ?: meta("video:duration")?.toLongOrNull()
                ?: doc.selectFirst("[class*=duration], [class*=length]")?.text()?.let(::clockDuration),
            streams = play,
            downloadUrl = bestFirst.firstOrNull { !it.isHls && it.height in 1..1080 }?.url ?: bestFirst.firstOrNull { !it.isHls }?.url,
            youTubeId = youTubeId,
            embedUrls = embeds,
            playerEmbed = mainIframe(doc),
        )
    }

    /** The first iframe that isn't an ad, a YouTube embed or a media file: the page's player. */
    fun mainIframe(doc: Document): String? = doc.select("iframe[src]").map { it.absUrl("src") }
        .firstOrNull { it.startsWith("http") && !StreamPicker.isAdUrl(it) && YouTube.videoId(it) == null && !isMediaUrl(it) }

    /** True when [url] (or an HTTP Content-Type) is a playable media file, not an HTML player page. */
    fun isMediaUrl(url: String, contentType: String? = null): Boolean {
        val ct = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (ct.startsWith("text/html") || ct == "application/xhtml+xml" || ct == "application/json") return false
        if (ct.startsWith("video/") || ct == "application/vnd.apple.mpegurl" || ct == "application/x-mpegurl" || ct == "application/dash+xml") return true
        return MEDIA_EXT.containsMatchIn(url)
    }

    private val MEDIA_EXT = Regex("""(?i)\.(mp4|m4v|webm|mov|m3u8|mpd)(\?|$)""")

    /** Playable media a WebView request might reveal, excluding captions, images, scripts and HLS segments. */
    fun isSniffedMedia(url: String): Boolean {
        val u = url.substringBefore('#').lowercase()
        if (listOf(".vtt", ".srt", ".jpg", ".jpeg", ".png", ".gif", ".webp", ".js", ".css", ".woff").any { it in u }) return false
        if (u.contains(".ts") && !u.contains(".m3u8")) return false
        if (StreamPicker.isAdUrl(url)) return false
        return isMediaUrl(url)
    }


    /** Iframe / embed / object URLs that are HTML player pages, not already-recognised media files. */
    fun embedUrls(html: String, pageUrl: String): List<String> {
        val doc = Jsoup.parse(html, pageUrl)
        val out = LinkedHashSet<String>()
        fun add(raw: String?) {
            val u = raw?.trim()?.ifBlank { null } ?: return
            val abs = runCatching { URI(pageUrl).resolve(u.replace(" ", "%20")).toString() }.getOrNull() ?: return
            if (!abs.startsWith("http")) return
            if (YouTube.videoId(abs) != null) return
            if (isMediaUrl(abs)) return
            out += abs
        }
        doc.select("iframe[src], embed[src], object[data]").forEach { add(it.attr("abs:src").ifBlank { it.attr("abs:data") }.ifBlank { it.attr("src").ifBlank { it.attr("data") } }) }
        // JW Player / video.js style file: "https://...mp4" already goes through the media regex; this catches file: "https://.../embed"
        Regex("""(?i)(?:file|src|source|embedUrl|embed_url|iframe_url)\s*[:=]\s*["'](https?://[^"']+)["']""").findAll(html).forEach { add(it.groupValues[1]) }
        return out.toList().take(8)
    }

    private fun people(doc: Document, ld: JSONObject?): List<String> {
        val fromLd = ld?.opt("actor")?.let { a ->
            when (a) {
                is JSONArray -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name")?.ifBlank { null } }
                is JSONObject -> listOfNotNull(a.optString("name").ifBlank { null })
                else -> emptyList()
            }
        }.orEmpty()
        return (fromLd + textsOf(doc, "a.model, .models a, [class*=performer] a, [class*=actor] a, [itemprop=actor] [itemprop=name], a[href*=/model/], a[href*=/pornstar/]"))
            .distinct().take(20)
    }

    private fun textsOf(doc: Document, css: String): List<String> =
        doc.select(css).map { it.text().trim() }
            .filter { it.length in 2..40 && it.lowercase() !in LABELS && !it.contains("more", true) }
            .distinct().take(25)

    private val LABELS = setOf("categories", "category", "tags", "tag", "models", "model", "performers", "starring", "pornstars", "actors", "cast", "with")

    private fun jsonLdVideo(doc: Document): JSONObject? {
        for (s in doc.select("script[type=application/ld+json]")) {
            val parsed = runCatching { s.data().trim().let { if (it.startsWith("[")) JSONArray(it) else JSONObject(it) } }.getOrNull() ?: continue
            val candidates = mutableListOf<JSONObject>()
            fun walk(o: Any?) {
                when (o) {
                    is JSONObject -> { candidates += o; o.optJSONArray("@graph")?.let(::walk) }
                    is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i))
                }
            }
            walk(parsed)
            candidates.firstOrNull { it.optString("@type").contains("VideoObject") }?.let { return it }
        }
        return null
    }

    private fun thumbFromLd(ld: JSONObject?): String? = when (val t = ld?.opt("thumbnailUrl")) {
        is String -> t.ifBlank { null }
        is JSONArray -> t.optString(0).ifBlank { null }
        else -> null
    }

    /** "PT1H2M3S" -> 3723 */
    fun isoDuration(s: String?): Long? {
        val m = Regex("""^P(?:\d+D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?$""").find(s?.trim() ?: return null) ?: return null
        val (h, mi, se) = m.destructured
        val total = (h.toLongOrNull() ?: 0) * 3600 + (mi.toLongOrNull() ?: 0) * 60 + (se.toLongOrNull() ?: 0)
        return total.takeIf { it > 0 }
    }

    /** "39:15" or "1:02:03" anywhere in the text -> seconds */
    fun clockDuration(s: String): Long? {
        val m = Regex("""\b(?:(\d{1,2}):)?(\d{1,2}):(\d{2})\b""").find(s) ?: return null
        val (h, mi, se) = m.destructured
        return (h.toLongOrNull() ?: 0) * 3600 + mi.toLong() * 60 + se.toLong()
    }
}
