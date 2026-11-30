package com.sneha.videotracker.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.zip.GZIPInputStream

/** Turns what the app parses from a saved page into JSON, so v3 plugins can be compared with v2.5's compiled-in rules. */
object ParityDump {
    data class Fixture(val name: String, val url: String, val kind: String)

    val fixtures = listOf(
        Fixture("ph_list", "https://www.pornhub.org/channels/brazzers", "list"),
        Fixture("ph_list_alt", "https://www.pornhub.org/channels/brazzers", "list"),
        Fixture("xh_list", "https://xhamster46.desi/channels/brazzers/newest", "list"),
        Fixture("av_list", "https://www.analvids.com/new-videos", "list"),
        Fixture("nb_list", "https://nubiles-porn.com/video/gallery", "list"),
        Fixture("dp_list", "https://doublepies.com/video/gallery?coupon=15250&c=0", "list"),
        Fixture("ph_video", "https://www.pornhub.org/view_video.php?viewkey=6af222d4e1da7", "details"),
        Fixture("xh_video", "https://xhamster46.desi/videos/frat-house-shuffle-part-2-lulu-chu-maddie-wren-brazzers-xht5caW", "details"),
        Fixture("av_video", "https://www.analvids.com/watch/5624704/calita_fire_shows_off_her_bush", "details"),
        Fixture("nb_video", "https://nubiles-porn.com/video/watch/262460/they-both-learned-a-lot-today-s8e3", "details"),
        Fixture("dp_video", "https://doublepies.com/video/watch/262256/drop-the-book-and-ill-show-you-boys-how-its-done-s2e6?coupon=15250&c=0", "details"),
        Fixture("pt_list", "https://www.puretaboo.com/en/videos/sort/latest", "gamma"),
        Fixture("df_list", "https://www.devilsfilm.com/en/videos", "gamma"),
    )

    fun html(name: String): String =
        GZIPInputStream(ParityDump::class.java.getResourceAsStream("/fixtures/$name.html.gz")!!).use { it.readBytes() }.toString(Charsets.UTF_8)

    fun dump(f: Fixture, a: Api): JSONObject {
        val html = html(f.name)
        val o = JSONObject().put("url", f.url)
        when (f.kind) {
            "list" -> {
                val items = a.list(html, f.url)
                o.put("count", items.size).put("next", a.next(html, f.url) ?: JSONObject.NULL).put("sourceName", a.sourceName(html, f.url) ?: JSONObject.NULL)
                o.put("items", JSONArray(items.map { JSONObject().put("key", it.key).put("title", it.title).put("link", it.link)
                    .put("thumbnail", it.thumbnail ?: JSONObject.NULL).put("publishedAt", it.publishedAt ?: JSONObject.NULL)
                    .put("dateOnly", it.dateOnly).put("studio", it.studio ?: JSONObject.NULL)
                    .put("performers", JSONArray(it.performers)) }))
            }
            "details" -> {
                val d = a.details(html, f.url)
                o.put("title", d.title).put("siteName", d.siteName ?: JSONObject.NULL).put("studio", d.studio ?: JSONObject.NULL)
                    .put("publishedAt", d.publishedAt ?: JSONObject.NULL).put("duration", d.durationSeconds ?: JSONObject.NULL)
                    .put("performers", JSONArray(d.performers)).put("tags", JSONArray(d.tags)).put("thumbnail", d.thumbnail ?: JSONObject.NULL)
                    .put("description", d.description ?: JSONObject.NULL)
                    .put("streams", JSONArray(d.streams.map { "${it.label}|${it.isHls}|${it.url}" })).put("download", d.downloadUrl ?: JSONObject.NULL)
                    .put("studioLookup", a.studioFromPage(html, f.url) ?: JSONObject.NULL)
            }
        }
        return o
    }

    interface Api {
        fun list(html: String, url: String): List<FeedItem>
        fun next(html: String, url: String): String?
        fun sourceName(html: String, url: String): String?
        fun details(html: String, url: String): VideoDetails
        fun studioFromPage(html: String, url: String): String?
    }
}
