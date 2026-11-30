package com.sneha.videotracker.core

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI

/**
 * Small site-specific readers for big tube sites whose listing pages aren't generic gallery cards.
 * They only read what the public page itself serves (no login, no decoding of protected player data).
 */
object Sites {
    fun host(url: String) = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty()
    fun isPornhub(url: String) = Regex("""(^|\.)pornhub\.[a-z.]+$""").containsMatchIn(host(url))
    /** xhamster.com and its mirror domains (xhamster46.desi, xhamster2.com …) */
    fun isXHamster(url: String) = host(url).contains("xhamster")
    fun isAnalvids(url: String) = host(url).removePrefix("www.") == "analvids.com"

    /** Sites whose listing doesn't name the studio, so each new video's page is read once to get it. */
    fun needsStudioLookup(url: String) = isAnalvids(url)

    /** The studio named on a video page ("Studio: X"). */
    fun studioFromPage(html: String, pageUrl: String): String? = when {
        isAnalvids(pageUrl) -> Jsoup.parse(html).select("a[href*=/studios/]").firstOrNull { it.parent()?.text()?.contains("Studio:") == true }
            ?.text()?.trim()?.ifBlank { null }
        // Nubiles-family watch pages link the sub-site the scene belongs to
        else -> Jsoup.parse(html).selectFirst("a.site-link, .content-pane-title a.site-link, .site-name a, .sitename a")?.text()?.trim()
            ?.removeSuffix(".com")?.removeSuffix(".net")?.takeIf { it.length in 2..60 }
    }

    /** Cookies a normal visitor gets after clicking the site's own "I am 18+" button. */
    fun cookiesFor(url: String): String? = when {
        isPornhub(url) -> "accessAgeDisclaimerPH=1; accessAgeDisclaimerUK=1"
        else -> null
    }

    /** A readable source name, e.g. "Brazzers · Pornhub". */
    fun sourceName(html: String, pageUrl: String): String? = when {
        isPornhub(pageUrl) -> Jsoup.parse(html).title().split(" - ").first().replace(Regex("'s Channel$"), "").trim()
            .ifBlank { null }?.let { "$it · Pornhub" }
        isXHamster(pageUrl) -> initials(html)?.optJSONObject("channelInfo")?.optString("inurl")?.ifBlank { null }
            ?.replaceFirstChar { it.uppercase() }?.let { "$it · xHamster" }
        isAnalvids(pageUrl) -> Regex("/studios/([^/?#]+)").find(pageUrl)?.groupValues?.get(1)?.let { "$it · AnalVids" }
            ?: if (pageUrl.contains("new-videos")) "AnalVids · New videos" else "AnalVids"
        else -> null
    }

    // ---------- listings ----------

    fun listing(html: String, pageUrl: String): List<FeedItem>? = when {
        isPornhub(pageUrl) -> pornhubList(html, pageUrl)
        isXHamster(pageUrl) -> xhamsterList(html)
        isAnalvids(pageUrl) -> analvidsList(html, pageUrl)
        else -> null
    }

    fun nextPage(html: String, pageUrl: String): String? = when {
        isXHamster(pageUrl) -> initials(html)?.let { xhamsterNext(it) }
        isAnalvids(pageUrl) -> Jsoup.parse(html, pageUrl).selectFirst("a.__pagination_button--more")?.absUrl("href")?.ifBlank { null }
        else -> null
    }

    /** analvids.com cards: title, link, date and duration labels; the thumbnail is either data-src or a /casting/ image. */
    private fun analvidsList(html: String, pageUrl: String): List<FeedItem> {
        val doc = Jsoup.parse(html, pageUrl)
        return doc.select("div.card-scene[data-content]").mapNotNull { card ->
            val id = card.attr("data-content").ifBlank { return@mapNotNull null }
            val a = card.selectFirst(".card-scene__text a[href*=/watch/]") ?: card.selectFirst("a[href*=/watch/]") ?: return@mapNotNull null
            val img = card.selectFirst("img")
            val casting = card.selectFirst("a[data-casting]")?.attr("data-casting")
                ?.let { Regex("""\d+""").find(it)?.value }
            val thumb = img?.absUrl("data-src")?.ifBlank { null }
                ?: casting?.let { "${URI(pageUrl).scheme}://${host(pageUrl)}/casting/$id/$it" }
            // The card shows the duration and the date it was added ("2026-11-30"; other layouts may say "2 days ago")
            val date = card.select(".card-scene__time .label, .card-scene__date, time").map { it.text().trim() }
                .firstOrNull { Regex("""^\d{4}-\d{2}-\d{2}$""").matches(it) || Dates.parseRelative(it) != null || it.contains(Regex("""\d{4}""")) && Dates.parse(it) != null }
            FeedItem(
                key = "av:$id",
                title = a.attr("title").ifBlank { a.text() }.ifBlank { img?.attr("alt").orEmpty() }.ifBlank { "Video $id" },
                link = a.absUrl("href"),
                thumbnail = thumb,
                publishedAt = date?.let { Dates.parse(it) },
                dateOnly = date != null && Dates.isDayOnly(date),
            )
        }
    }

    private fun pornhubList(html: String, pageUrl: String): List<FeedItem> {
        val doc = Jsoup.parse(html, pageUrl)
        // The channel's own uploads; the page also has "recommended" rows we skip
        val items = doc.select("ul#moreData li[data-video-vkey], ul#showAllChanelVideos li[data-video-vkey]").ifEmpty {
            doc.select("ul.videos li.pcVideoListItem[data-video-vkey]")
        }
        return items.mapNotNull { li ->
            val vkey = li.attr("data-video-vkey").ifBlank { return@mapNotNull null }
            val a = li.selectFirst("a[href*=viewkey]")
            val img = li.selectFirst("img")
            val title = (a?.attr("title")?.ifBlank { null } ?: img?.attr("alt") ?: li.selectFirst(".title a")?.text()).orEmpty().ifBlank { vkey }
            val thumb = img?.let { i -> listOf("data-image", "data-mediumthumb", "data-thumb_url", "src").firstNotNullOfOrNull { i.absUrl(it).ifBlank { null } } }
                ?.takeIf { !it.startsWith("data:") }
            FeedItem(
                key = "ph:$vkey",
                title = title,
                link = "${URI(pageUrl).scheme}://${URI(pageUrl).host}/view_video.php?viewkey=$vkey",
                thumbnail = thumb,
                publishedAt = null, // the list only shows a broken "added" text; the details page has the real date
            )
        }
    }

    /** Parses `window.initials = {...};` that xHamster embeds in every page. */
    fun initials(html: String): JSONObject? {
        val start = html.indexOf("window.initials").takeIf { it >= 0 } ?: return null
        val brace = html.indexOf('{', start).takeIf { it >= 0 } ?: return null
        val end = html.indexOf("</script>", brace).takeIf { it >= 0 } ?: return null
        val raw = html.substring(brace, end).trim().trimEnd(';').trim()
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    private fun xhamsterList(html: String): List<FeedItem>? {
        val init = initials(html) ?: return null
        val list = init.optJSONObject("layoutPage")?.optJSONObject("videoListProps")?.optJSONArray("videoThumbProps") ?: return null
        return (0 until list.length()).mapNotNull { i ->
            val v = list.optJSONObject(i) ?: return@mapNotNull null
            val link = v.optString("pageURL").ifBlank { return@mapNotNull null }
            FeedItem(
                key = "xh:" + v.opt("id").toString(),
                title = v.optString("title").ifBlank { link.substringAfterLast('/') },
                link = link,
                thumbnail = v.optString("imageURL").ifBlank { v.optString("thumbURL") }.ifBlank { null },
                publishedAt = v.optLong("created").takeIf { it > 0 }?.let { it * 1000 },
            )
        }
    }

    private fun xhamsterNext(init: JSONObject): String? {
        val p = init.optJSONObject("layout")?.optJSONObject("layoutBottomMobileProps")?.optJSONObject("paginationProps")
            ?: init.optJSONObject("layoutPage")?.optJSONObject("paginationProps")
            ?: return null
        val cur = p.optInt("currentPageNumber", 1)
        val last = p.optInt("lastPageNumber", cur)
        val tpl = p.optString("pageLinkTemplate").ifBlank { return null }
        return if (cur < last) tpl.replace("{#}", (cur + 1).toString()) else null
    }

    // ---------- details ----------

    /** Adds site-specific bits on top of the generic extraction. */
    fun enrich(d: VideoDetails, html: String, pageUrl: String): VideoDetails = when {
        isAnalvids(pageUrl) -> analvidsDetails(d, html, pageUrl)
        isPornhub(pageUrl) -> pornhubDetails(d, html, pageUrl)
        isXHamster(pageUrl) -> xhamsterDetails(d, html)
        else -> d
    }

    private fun pornhubDetails(d: VideoDetails, html: String, pageUrl: String): VideoDetails {
        val doc = Jsoup.parse(html, pageUrl)
        // The page's own player definitions: public HLS streams (the mp4 "get_media" files are the site's
        // download feature for signed-in users, so we don't offer downloads here).
        val streams = mutableListOf<Stream>()
        val i = html.indexOf("\"mediaDefinitions\":")
        if (i >= 0) {
            val arr = runCatching { JSONArray(balanced(html, html.indexOf('[', i))) }.getOrNull()
            if (arr != null) for (k in 0 until arr.length()) {
                val m = arr.optJSONObject(k) ?: continue
                if (m.optString("format") != "hls") continue
                val url = m.optString("videoUrl").replace("\\/", "/")
                if (url.isBlank()) continue
                streams += Stream(url, "${m.opt("quality")}p", isHls = true)
            }
        }
        val people = doc.select(".pornstarsWrapper a.pstar-list-btn, .pornstarsWrapper a[href*=/pornstar/]").map { it.ownText().trim().ifBlank { it.text().trim() } }
            .filter { it.length in 2..40 }.distinct()
        val tags = doc.select(".categoriesWrapper a, .tagsWrapper a").map { it.text().trim() }
            .filter { it.length in 2..40 && !it.contains("more", true) && !it.contains("Suggest", true) }.distinct()
        val sorted = streams.sortedBy { kotlin.math.abs(it.height - 720) }
        return d.copy(
            title = d.title.removeSuffix(" - Pornhub.com"),
            description = null, // Pornhub's JSON-LD description is boilerplate
            siteName = doc.selectFirst(".video-detailed-info .usernameWrap a, .userInfo .usernameBadgesWrapper a")?.text()?.ifBlank { null } ?: "Pornhub",
            performers = people.ifEmpty { d.performers },
            tags = tags.ifEmpty { d.tags },
            streams = sorted.ifEmpty { d.streams },
            downloadUrl = null,
        )
    }

    /** analvids watch page: public preview clips in <video><source size=…>, studio, performers, tags, date. */
    private fun analvidsDetails(d: VideoDetails, html: String, pageUrl: String): VideoDetails {
        val doc = Jsoup.parse(html, pageUrl)
        val video = doc.selectFirst("video")
        val streams = video?.select("source[src]")?.map { s ->
            val h = s.attr("size").toIntOrNull()
            Stream(s.absUrl("src"), if (h != null) "Preview ${h}p" else "Preview")
        }.orEmpty().sortedByDescending { it.height }
        val people = doc.select(".watch__title a[href*=/model/], .watch__title a[href*=/pornstar/], .watch__title ~ * a[href*=/model/]")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val tags = doc.select(".genres-list a[href*=/genre/]").map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val date = Regex("""20\d{2}-\d{2}-\d{2}""").find(doc.selectFirst(".bi-calendar3")?.text() ?: "")?.value
        val dur = video?.attr("data-duration")?.split(":")?.mapNotNull { it.toLongOrNull() }?.fold(0L) { acc, x -> acc * 60 + x }
        val pick = streams.firstOrNull { it.height in 1..720 } ?: streams.firstOrNull()
        return d.copy(
            title = doc.selectFirst("h1.watch__title")?.ownText()?.trim()?.ifBlank { null } ?: d.title,
            thumbnail = video?.absUrl("data-poster")?.ifBlank { null } ?: d.thumbnail,
            siteName = "AnalVids",
            studio = studioFromPage(html, pageUrl) ?: d.studio,
            performers = people.ifEmpty { d.performers },
            tags = tags.ifEmpty { d.tags },
            publishedAt = d.publishedAt ?: date?.let { Dates.parse(it) },
            durationSeconds = d.durationSeconds ?: dur?.takeIf { it > 0 },
            streams = streams.ifEmpty { d.streams },
            // The previews are plain public mp4 files on the site's CDN (full videos need a membership)
            downloadUrl = pick?.url ?: d.downloadUrl,
        )
    }

    private fun xhamsterDetails(d: VideoDetails, html: String): VideoDetails {
        val init = initials(html)
        val ve = init?.optJSONObject("videoEntity")
        val people = ve?.optJSONArray("pornstarModels")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name")?.ifBlank { null } } }.orEmpty()
        val tags = init?.optJSONObject("videoTagsComponent")?.optJSONArray("tags")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optBoolean("isCategory") || it.optBoolean("isTag") }
                .mapNotNull { it.optString("name").ifBlank { null } }
        }.orEmpty()
        val channel = init?.optJSONObject("videoModel")?.optJSONObject("channelModel")?.optString("channelName")?.ifBlank { null }
        // The site marks most videos as not downloadable; respect that.
        val downloadable = ve?.optBoolean("isDownloadable", false) == true
        return d.copy(
            title = ve?.optString("title")?.ifBlank { null } ?: d.title,
            description = ve?.optString("description")?.takeIf { it.isNotBlank() && it != ve.optString("title") } ?: d.description?.takeIf { false },
            durationSeconds = ve?.optLong("duration")?.takeIf { it > 0 } ?: d.durationSeconds,
            thumbnail = d.thumbnail ?: ve?.optString("thumbBig")?.ifBlank { null },
            siteName = channel ?: "xHamster",
            studio = channel ?: d.studio,
            performers = people.ifEmpty { d.performers },
            tags = tags.ifEmpty { d.tags },
            // HLS first: the plain mp4 link is tied to the exact IP that loaded the page, which mobile networks often change
            streams = d.streams.sortedBy { if (it.isHls) 0 else 1 },
            downloadUrl = if (downloadable) d.downloadUrl else null,
        )
    }

    /** Substring from an opening '[' or '{' to its matching close, ignoring brackets inside strings. */
    private fun balanced(s: String, start: Int): String {
        var depth = 0; var inStr = false; var esc = false
        for (k in start until s.length) {
            val c = s[k]
            if (inStr) { if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false; continue }
            when (c) { '"' -> inStr = true; '[', '{' -> depth++; ']', '}' -> { depth--; if (depth == 0) return s.substring(start, k + 1) } }
        }
        return s.substring(start)
    }
}
