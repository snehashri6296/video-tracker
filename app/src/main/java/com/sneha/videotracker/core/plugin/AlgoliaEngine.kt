package com.sneha.videotracker.core.plugin

import com.sneha.videotracker.core.Dates
import com.sneha.videotracker.core.FeedItem
import com.sneha.videotracker.core.FetchResult
import com.sneha.videotracker.core.SourceException
import com.sneha.videotracker.core.Stream
import com.sneha.videotracker.core.VideoDetails
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/**
 * Generic engine for sites that render their video grid in the browser from a public, search-only Algolia key
 * embedded in the page. Everything site-related (how to find the key, index names, link and image templates,
 * which hit fields hold what) comes from the plugin's "algolia" block. No login is involved.
 */
object AlgoliaEngine {
    data class Config(val appId: String, val apiKey: String, val filter: String, val lang: String, val origin: String, val p: JSONObject)

    private fun a(p: SitePlugin): JSONObject = p.json.optJSONObject("algolia") ?: throw SourceException("Plugin ${p.name} has no \"algolia\" settings")

    fun config(p: SitePlugin, html: String, pageUrl: String): Config? {
        val s = a(p)
        val m = Regex(s.optString("keyRegex")).find(html) ?: return null
        val filter = s.optString("filterRegex").ifBlank { null }?.let { Regex(it).find(html)?.groupValues?.get(1)?.replace("\\/", "/") }
            ?: s.optString("siteRegex").ifBlank { null }?.let { Regex(it).find(html)?.groupValues?.get(1) }?.let { s.optString("siteFilter", "{}").replace("{}", it) }
            ?: s.optString("defaultFilter", "")
        val uri = URI(pageUrl)
        val lang = Regex(s.optString("langRegex", "^/([a-z]{2})/")).find(uri.path ?: "")?.groupValues?.get(1) ?: s.optString("defaultLang", "en")
        return Config(m.groupValues[1], m.groupValues[2], filter, lang, "${uri.scheme}://${uri.host}", s)
    }

    fun clipIdFromUrl(p: SitePlugin, url: String): String? =
        a(p).optString("clipIdRegex").ifBlank { null }?.let { Regex(it).find(url)?.groupValues?.get(1) }

    private fun query(client: OkHttpClient, c: Config, index: String, filters: String, hits: Int, page: Int = 0): JSONObject {
        val params = "filters=" + URLEncoder.encode(filters, "UTF-8") + "&hitsPerPage=$hits&page=$page"
        val host = c.p.optString("host").ifBlank { throw SourceException("Plugin is missing algolia.host") }.replace("{appIdLower}", c.appId.lowercase())
        val req = Request.Builder()
            .url("https://$host/1/indexes/$index/query")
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
        val res = query(client, c, c.p.optString("latestIndex"), c.filter, count, page)
        val hits = res.optJSONArray("hits") ?: JSONArray()
        val items = (0 until hits.length()).map { toItem(c, hits.getJSONObject(it)) }
        val more = page + 1 < res.optInt("nbPages", 0) && items.isNotEmpty()
        return FetchResult(items, if (more) (page + 1).toString() else null)
    }

    private fun f(c: Config, name: String, def: String) = c.p.optJSONObject("fields")?.optString(name)?.ifBlank { null } ?: def

    fun details(client: OkHttpClient, c: Config, clipId: String, pageUrl: String): VideoDetails? {
        val idField = f(c, "id", "id")
        val hits = query(client, c, c.p.optString("detailsIndex"), "$idField=$clipId", 1).optJSONArray("hits") ?: JSONArray()
        if (hits.length() == 0) return null
        val h = hits.getJSONObject(0)
        val item = toItem(c, h)
        val streams = mutableListOf<Stream>()
        c.p.optJSONObject("streams")?.let { s ->
            h.optJSONArray(s.optString("array"))?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val url = o.optString(s.optString("url")).ifBlank { null } ?: continue
                    streams += Stream(url, s.optString("label", "{}").replace("{}", o.optString(s.optString("labelField"))))
                }
            }
            if (streams.isEmpty()) h.optJSONObject(s.optString("map"))?.let { t ->
                t.keys().forEach { k -> streams += Stream(t.getString(k), s.optString("label", "{}").replace("{}", k)) }
            }
        }
        val sorted = streams.distinctBy { it.url }.sortedByDescending { it.height }
        val play = sorted.sortedBy { kotlin.math.abs(it.height - 720) }
        val maxDl = c.p.optInt("downloadMaxHeight", 1080)
        return VideoDetails(
            pageUrl = pageUrl,
            title = item.title,
            description = h.optString(f(c, "description", "description")).ifBlank { null },
            thumbnail = item.thumbnail,
            publishedAt = item.publishedAt,
            siteName = item.studio ?: h.optString(f(c, "network", "network")).ifBlank { null },
            studio = item.studio,
            performers = item.performers,
            tags = item.tags,
            durationSeconds = h.optLong(f(c, "duration", "duration")).takeIf { it > 0 },
            streams = play,
            downloadUrl = if (c.p.optBoolean("downloads", true)) (sorted.firstOrNull { it.height in 1..maxDl }?.url ?: sorted.firstOrNull()?.url) else null,
        )
    }

    private fun names(arr: JSONArray?): List<String> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("name")?.ifBlank { null } }

    private fun toItem(c: Config, h: JSONObject): FeedItem {
        val id = h.opt(f(c, "id", "id")).toString()
        val link = Regex("""\{([A-Za-z0-9_]+)\}""").replace(c.p.optString("linkTemplate", "{origin}/video/{id}")) { m ->
            when (val k = m.groupValues[1]) { "origin" -> c.origin; "lang" -> c.lang; else -> h.optString(k).ifBlank { "video" } }
        }
        val pics = h.optJSONObject(f(c, "pictures", "pictures"))
        val pic = pics?.let { p -> c.p.optJSONArray("pictureKeys").strings().firstNotNullOfOrNull { k -> p.optString(k).ifBlank { null } } }
        return FeedItem(
            key = c.p.optString("keyPrefix", "algolia:") + id,
            title = h.optString(f(c, "title", "title")).ifBlank { "Video $id" },
            link = link,
            thumbnail = pic?.let { c.p.optString("imageBase") + it },
            publishedAt = Dates.parse(h.optString(f(c, "date", "date"))),
            performers = names(h.optJSONArray(f(c, "performers", "actors"))),
            tags = names(h.optJSONArray(f(c, "tags", "categories"))),
            studio = h.optString(f(c, "studio", "studio")).ifBlank { null },
        )
    }
}
