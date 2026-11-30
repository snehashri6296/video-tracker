package com.sneha.videotracker.core

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/**
 * Gamma Entertainment / Adult Time sites (puretaboo.com and friends) render their video lists in the browser
 * from Algolia. Every page embeds the public, short-lived, search-only key the site's own player uses, so we read
 * that key from the page and run the same "latest videos" search the page does. No login is involved.
 */
object Gamma {
    data class Config(val appId: String, val apiKey: String, val filter: String, val langPath: String, val origin: String)

    private val appIdRx = Regex(""""algolia":\{"applicationID":"([A-Z0-9]+)","apiKey":"([^"]+)"""")
    private val filterRx = Regex(""""SceneGrid":\{"defaultFilter":"([^"]+)"""")
    private val siteNameRx = Regex(""""siteName":"([a-z0-9_]+)"""")

    fun config(html: String, pageUrl: String): Config? {
        val m = appIdRx.find(html) ?: return null
        val filter = filterRx.find(html)?.groupValues?.get(1)?.replace("\\/", "/")
            ?: siteNameRx.find(html)?.groupValues?.get(1)?.let { "availableOnSite:$it AND upcoming:0" }
            ?: "upcoming:0"
        val uri = URI(pageUrl)
        val lang = Regex("""^/([a-z]{2})/""").find(uri.path ?: "")?.groupValues?.get(1) ?: "en"
        return Config(m.groupValues[1], m.groupValues[2], filter, lang, "${uri.scheme}://${uri.host}")
    }

    fun clipIdFromUrl(url: String): String? = Regex("""/video/[^?#]*/(\d+)(?:[/?#]|$)""").find(url)?.groupValues?.get(1)

    private fun query(client: OkHttpClient, c: Config, index: String, filters: String, hits: Int, page: Int = 0): JSONObject {
        val params = "filters=" + URLEncoder.encode(filters, "UTF-8") + "&hitsPerPage=$hits&page=$page"
        val req = Request.Builder()
            .url("https://${c.appId.lowercase()}-dsn.algolia.net/1/indexes/$index/query")
            .header("X-Algolia-Application-Id", c.appId)
            .header("X-Algolia-API-Key", c.apiKey)
            .header("Referer", c.origin + "/")
            .header("Origin", c.origin)
            .post(JSONObject().put("params", params).toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw SourceException("Video search failed (HTTP ${resp.code})")
            return JSONObject(body)
        }
    }

    fun latest(client: OkHttpClient, c: Config, count: Int = 30, page: Int = 0): FetchResult {
        val res = query(client, c, "all_scenes_latest_desc", c.filter, count, page)
        val hits = res.optJSONArray("hits") ?: JSONArray()
        val items = (0 until hits.length()).map { toItem(c, hits.getJSONObject(it)) }
        val more = page + 1 < res.optInt("nbPages", 0) && items.isNotEmpty()
        return FetchResult(items, if (more) (page + 1).toString() else null)
    }

    fun details(client: OkHttpClient, c: Config, clipId: String, pageUrl: String): VideoDetails? {
        val hits = query(client, c, "all_scenes", "clip_id=$clipId", 1).optJSONArray("hits") ?: JSONArray()
        if (hits.length() == 0) return null
        val h = hits.getJSONObject(0)
        val item = toItem(c, h)
        val streams = mutableListOf<Stream>()
        h.optJSONArray("video_formats")?.let { arr ->
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                val url = f.optString("trailer_url").ifBlank { null } ?: continue
                streams += Stream(url, "Trailer ${f.optString("format")}")
            }
        }
        if (streams.isEmpty()) h.optJSONObject("trailers")?.let { t ->
            t.keys().forEach { k -> streams += Stream(t.getString(k), "Trailer $k") }
        }
        val sorted = streams.distinctBy { it.url }.sortedByDescending { it.height }
        // Prefer ~720p to play on a phone; offer the largest non-4K file for download.
        val play = sorted.sortedBy { kotlin.math.abs(it.height - 720) }
        return VideoDetails(
            pageUrl = pageUrl,
            title = item.title,
            description = h.optString("description").ifBlank { null },
            thumbnail = item.thumbnail,
            publishedAt = item.publishedAt,
            siteName = h.optString("sitename_pretty").ifBlank { null } ?: h.optString("network_name").ifBlank { null },
            studio = h.optString("sitename_pretty").ifBlank { null },
            performers = names(h.optJSONArray("actors")),
            tags = names(h.optJSONArray("categories")),
            durationSeconds = h.optLong("length").takeIf { it > 0 },
            streams = play,
            downloadUrl = sorted.firstOrNull { it.height in 1..1080 }?.url ?: sorted.firstOrNull()?.url,
        )
    }

    private fun names(arr: JSONArray?): List<String> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("name")?.ifBlank { null } }

    private fun toItem(c: Config, h: JSONObject): FeedItem {
        val id = h.opt("clip_id").toString()
        val site = h.optString("sitename").ifBlank { "video" }
        val link = "${c.origin}/${c.langPath}/video/$site/${h.optString("url_title").ifBlank { "video" }}/$id"
        val pics = h.optJSONObject("pictures")
        val pic = pics?.let { p ->
            listOf("638x360", "960x544", "406x296", "1920x1080").firstNotNullOfOrNull { k -> p.optString(k).ifBlank { null } }
        }
        return FeedItem(
            key = "gamma:$id",
            title = h.optString("title").ifBlank { "Video $id" },
            link = link,
            thumbnail = pic?.let { "https://images-fame.gammacdn.com/movies$it" },
            publishedAt = Dates.parse(h.optString("release_date")),
            performers = names(h.optJSONArray("actors")),
            tags = names(h.optJSONArray("categories")),
            studio = h.optString("sitename_pretty").ifBlank { null },
        )
    }
}
