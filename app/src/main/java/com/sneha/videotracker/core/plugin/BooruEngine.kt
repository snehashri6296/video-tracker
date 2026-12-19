package com.sneha.videotracker.core.plugin

import com.sneha.videotracker.core.FeedItem
import com.sneha.videotracker.core.FetchResult
import com.sneha.videotracker.core.MediaTypes
import com.sneha.videotracker.core.SafetyFilter
import com.sneha.videotracker.core.SourceException
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Image boards (Gelbooru 0.2 style, e.g. rule34.xxx). A source URL is the site's post list, optionally with
 * `tags=`; the engine reads the tags from it and loads posts from the JSON API ("api", when its required
 * settings such as an API key are filled in) or the HTML list ("html", which may need the in-app browser for a
 * captcha). Every page goes through [SafetyFilter] (query exclusions + client-side tag check); nothing else
 * is filtered.
 *
 * Cursor: "api:N" / "html:N" (0-based page). Network access is passed in as [fetch] (url -> body).
 */
object BooruEngine {

    data class PostMedia(val mediaUrl: String?, val fileUrl: String?, val mediaType: String)

    /** The tags in a post-list URL (`tags=` query value, decoded, split on spaces). */
    fun tagsOf(p: SitePlugin, url: String): List<String> {
        val param = p.booru?.optString("tagsParam", "tags") ?: "tags"
        val q = runCatching { URI(url).rawQuery }.getOrNull() ?: return emptyList()
        val raw = q.split('&').firstOrNull { it.substringBefore('=') == param }?.substringAfter('=', "") ?: return emptyList()
        return URLDecoder.decode(raw, "UTF-8").split(Regex("\\s+")).filter { it.isNotBlank() && it != "all" }
    }

    fun encodeTerms(terms: List<String>): String = URLEncoder.encode(terms.joinToString(" "), "UTF-8")

    /** Whether the JSON API can be used: every setting it needs is filled in. */
    fun apiReady(p: SitePlugin): Boolean {
        val api = p.booru?.optJSONObject("api") ?: return false
        val auth = api.optJSONObject("auth") ?: return true
        val required = api.optBoolean("authRequired", true)
        val missing = auth.keys().asSequence().any { param -> Plugins.setting(p.id, auth.optString(param)) == null }
        return !(required && missing)
    }

    fun apiUrl(p: SitePlugin, tags: List<String>, page: Int): String {
        val api = p.booru!!.optJSONObject("api")!!
        val sb = StringBuilder(api.optString("url"))
        fun add(k: String, v: String) { sb.append(if (sb.contains('?')) '&' else '?').append(k).append('=').append(v) }
        add(api.optString("limitParam", "limit"), api.optInt("limit", 100).toString())
        add(api.optString("pageParam", "pid"), page.toString())
        add(api.optString("tagsParam", "tags"), encodeTerms(SafetyFilter.safeTerms(tags)))
        api.optJSONObject("auth")?.let { a ->
            a.keys().forEach { param -> Plugins.setting(p.id, a.optString(param))?.let { add(param, URLEncoder.encode(it, "UTF-8")) } }
        }
        return sb.toString()
    }

    /** HTML list page: page 0 is the source URL itself (so a page captured in the browser is reused). */
    fun htmlUrl(p: SitePlugin, fetchUrl: String, tags: List<String>, page: Int): String {
        val h = p.booru!!.optJSONObject("html")!!
        val tagsParam = p.booru.optString("tagsParam", "tags")
        val pageParam = h.optString("pageParam", "pid")
        val offset = page * h.optInt("perPage", 42)
        var u = setParam(fetchUrl, tagsParam, encodeTerms(SafetyFilter.safeTerms(tags)))
        if (page > 0) u = setParam(u, pageParam, offset.toString())
        return u
    }

    /** The URL stored for a new source: the list URL with the safety exclusions already in its tags. */
    fun sourceUrl(p: SitePlugin, url: String): String =
        setParam(url, p.booru?.optString("tagsParam", "tags") ?: "tags", encodeTerms(SafetyFilter.safeTerms(tagsOf(p, url))))

    private fun setParam(url: String, k: String, v: String): String {
        val base = url.substringBefore('#')
        val path = base.substringBefore('?'); val q = base.substringAfter('?', "")
        val parts = q.split('&').filter { it.isNotEmpty() && it.substringBefore('=') != k } + "$k=$v"
        return path + "?" + parts.joinToString("&")
    }

    fun page(p: SitePlugin, fetchUrl: String, cursor: String?, fetch: (String) -> String): FetchResult {
        val b = p.booru ?: throw SourceException("Plugin ${p.name} has no booru settings")
        val tags = tagsOf(p, fetchUrl)
        val useApi = b.optJSONObject("api") != null && apiReady(p)
        val mode = if (useApi) "api" else "html"
        if (!useApi && b.optJSONObject("html") == null) {
            throw SourceException("${p.name} needs an API key. Add it under Plugins > ${p.name} > Settings.")
        }
        val pageNo = cursor?.let { c -> if (c.substringBefore(':') == mode) c.substringAfter(':').toIntOrNull() else 1 } ?: 0
        val raw = if (useApi) parseApi(p, fetch(apiUrl(p, tags, pageNo))) else {
            val url = htmlUrl(p, fetchUrl, tags, pageNo)
            parseHtml(p, fetch(url), url)
        }
        val items = SafetyFilter.filter(raw).distinctBy { it.key }
        val full = if (useApi) b.optJSONObject("api")!!.optInt("limit", 100) else b.optJSONObject("html")!!.optInt("perPage", 42)
        val next = if (raw.isEmpty() || raw.size < full / 2) null else "$mode:${pageNo + 1}"
        return FetchResult(items, next)
    }

    // ---------------- JSON API ----------------

    fun parseApi(p: SitePlugin, body: String): List<FeedItem> {
        val text = body.trim()
        if (text.isEmpty() || text == "[]") return emptyList()
        val v = runCatching { JSONTokener(text).nextValue() }.getOrNull()
        val arr: JSONArray = when (v) {
            is JSONArray -> v
            is JSONObject -> v.optJSONArray("post") ?: v.optJSONArray("posts") ?: JSONArray()
            else -> null
        } ?: throw SourceException("${p.name} API: ${text.take(160).trim('"')}", "API answer was not JSON:\n${text.take(600)}")
        val postUrl = p.booru?.optString("postUrl").orEmpty()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { o -> apiItem(o, postUrl) }
    }

    private fun JSONObject.str(k: String) = optString(k).takeIf { has(k) && it.isNotBlank() && it != "null" }

    private fun apiItem(o: JSONObject, postUrl: String): FeedItem? {
        val id = o.str("id") ?: return null
        val file = o.str("file_url")
        val sample = o.str("sample_url")?.takeIf { o.optBoolean("sample", true) || o.optInt("sample") == 1 }
        val preview = o.str("preview_url") ?: sample ?: file
        val type = MediaTypes.fromUrl(file ?: o.str("image"))
        val tags = o.optString("tags").split(Regex("\\s+")).filter { it.isNotBlank() }
        val w = o.optInt("width"); val h = o.optInt("height")
        val rating = o.str("rating")?.let { r -> when (r) { "e" -> "explicit"; "q" -> "questionable"; "s" -> "safe"; "g" -> "general"; else -> r } }
        val info = listOfNotNull(o.str("score")?.let { "Score $it" }, rating, if (w > 0 && h > 0) "${w}×$h" else null).joinToString(" · ").ifBlank { null }
        val created = o.str("created_at")?.let { c ->
            runCatching { java.text.SimpleDateFormat("EEE MMM dd HH:mm:ss Z yyyy", java.util.Locale.US).parse(c)?.time }.getOrNull()
        }
        return FeedItem(
            key = id,
            title = "Post $id",
            link = if (postUrl.isNotBlank()) postUrl.replace("{id}", id) else file ?: return null,
            thumbnail = preview,
            publishedAt = created,
            tags = tags,
            mediaType = type,
            mediaUrl = if (type == MediaTypes.IMAGE) sample ?: file else file,
            fileUrl = file,
            info = info,
            aspect = if (w > 0 && h > 0) w.toFloat() / h else null,
        )
    }

    // ---------------- HTML list ----------------

    fun parseHtml(p: SitePlugin, body: String, url: String): List<FeedItem> {
        val h = p.booru?.optJSONObject("html") ?: return emptyList()
        val doc = Jsoup.parse(body, url)
        val postUrl = p.booru.optString("postUrl")
        val idRx = Regex(h.optString("idRegex", "[?&]id=(\\d+)"))
        return doc.select(h.optString("items", ".thumb")).mapNotNull { el ->
            val a = el.selectFirst(h.optString("link", "a[href]")) ?: return@mapNotNull null
            val href = a.absUrl("href").ifBlank { return@mapNotNull null }
            val id = idRx.find(href)?.groupValues?.get(1) ?: href
            val img = el.selectFirst(h.optString("image", "img"))
            val thumb = img?.let { i -> i.absUrl("data-src").ifBlank { i.absUrl("src") } }?.ifBlank { null }
            val words = (img?.attr(h.optString("tagsAttr", "title"))?.ifBlank { null } ?: img?.attr("alt").orEmpty())
                .split(Regex("\\s+")).filter { it.isNotBlank() }
            val meta = words.filter { it.startsWith("score:") || it.startsWith("rating:") }
            val tags = words - meta.toSet()
            val type = when {
                tags.any { it in setOf("video", "webm", "mp4", "sound", "animated_video") } -> MediaTypes.VIDEO
                tags.any { it in setOf("animated_gif", "gif") } -> MediaTypes.GIF
                else -> MediaTypes.IMAGE
            }
            FeedItem(
                key = id, title = "Post $id",
                link = if (postUrl.isNotBlank() && id.all { it.isDigit() }) postUrl.replace("{id}", id) else href,
                thumbnail = thumb, tags = tags, mediaType = type,
                info = meta.joinToString(" · ") { it.replace("score:", "Score ").replace("rating:", "") }.ifBlank { null },
            )
        }
    }

    // ---------------- post page ----------------

    private val defaultPost = listOf("#image@src", "video#gelcomVideoPlayer source@src", "video source@src", "meta[property=og:image]@content")
    private val defaultOriginal = listOf("li a:matchesOwn(^Original image$)@href", "a:matchesOwn(Original image)@href")

    /** The picture or clip shown on a post page (for posts found through the HTML list, which only has thumbnails). */
    fun postMedia(p: SitePlugin, html: String, url: String): PostMedia? {
        val doc = Jsoup.parse(html, url)
        val post = p.booru?.optJSONObject("post")
        fun first(list: List<String>): String? = list.firstNotNullOfOrNull { spec ->
            val sel = spec.substringBeforeLast('@'); val attr = spec.substringAfterLast('@', "src")
            runCatching { doc.selectFirst(sel)?.absUrl(attr)?.ifBlank { null } }.getOrNull()
        }
        val media = first(post?.optJSONArray("media").strings().ifEmpty { defaultPost }) ?: return null
        val original = first(post?.optJSONArray("original").strings().ifEmpty { defaultOriginal }) ?: media
        return PostMedia(media, original, MediaTypes.fromUrl(original))
    }
}
