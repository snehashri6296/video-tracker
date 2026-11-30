package com.sneha.videotracker.core

import com.sneha.videotracker.core.ytdlp.DownloadPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DownloadPolicyTest {
    private val ytFormats = """[
      {"format_id":"sb0","format_note":"storyboard","ext":"mhtml","vcodec":"none","acodec":"none"},
      {"format_id":"140","ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","filesize":1000},
      {"format_id":"137","ext":"mp4","vcodec":"avc1","acodec":"none","height":1080},
      {"format_id":"136","ext":"mp4","vcodec":"avc1","acodec":"none","height":720},
      {"format_id":"18","ext":"mp4","vcodec":"avc1","acodec":"mp4a","height":360}]"""
    private fun yt(licence: String?) = JSONObject("""{"extractor_key":"Youtube","title":"t","availability":"public","live_status":"not_live",
        ${licence?.let { "\"license\":${JSONObject.quote(it)}," } ?: ""} "formats":$ytFormats}""")

    @Test fun creativeCommonsAllowed() {
        val d = DownloadPolicy.check(yt("Creative Commons Attribution license (reuse allowed)"))
        assertTrue(d.reason, d.allowed)
        assertTrue(d.reason.startsWith("Creative Commons"))
        assertEquals(listOf("1080p", "720p", "360p", "Audio only"), d.options.map { it.label })
        // British spelling as YouTube shows it in India/UK, CC URLs and Vimeo short codes
        for (l in listOf("Creative Commons Attribution licence (reuse allowed)", "http://creativecommons.org/licenses/by/3.0/",
                "by-sa", "by-nc-nd", "CC BY 4.0", "cc-by-sa-4.0")) assertTrue(l, DownloadPolicy.isOpenLicence(l))
    }

    @Test fun publicDomainAllowed() {
        for (l in listOf("Public Domain", "https://creativecommons.org/publicdomain/zero/1.0/", "cc0", "http://creativecommons.org/publicdomain/mark/1.0/")) {
            val d = DownloadPolicy.check(yt(l)); assertTrue(l, d.allowed)
        }
        assertTrue(DownloadPolicy.check(yt("Public Domain")).reason.startsWith("Public domain"))
    }

    @Test fun standardYouTubeLicenceRefused() {
        val d = DownloadPolicy.check(yt("Standard YouTube License"))
        assertFalse(d.allowed); assertTrue(d.options.isEmpty())
        assertTrue(d.message.startsWith("Download not permitted. This video is stream-only."))
        for (l in listOf("All rights reserved", "Standard YouTube Licence", "Not creative commons", "Copyright 2026 Studio")) assertFalse(l, DownloadPolicy.isOpenLicence(l))
    }

    @Test fun unknownRefused() {
        assertFalse(DownloadPolicy.check(yt(null)).allowed)
        assertFalse(DownloadPolicy.check(yt("")).allowed)
        assertFalse(DownloadPolicy.check(JSONObject("{}")).allowed)
    }

    @Test fun streamOnlyAdultSitePageRefused() {
        // What yt-dlp reports for a typical tube-site page: HLS formats, no licence, no site download
        val ph = JSONObject("""{"extractor_key":"PornHub","extractor":"PornHub","title":"x","age_limit":18,
            "formats":[{"format_id":"hls-720p","ext":"mp4","protocol":"m3u8_native","height":720,"vcodec":"avc1","acodec":"mp4a"},
                       {"format_id":"720p","ext":"mp4","protocol":"https","height":720,"quality":1}]}""")
        val d = DownloadPolicy.check(ph)
        assertFalse(d.allowed); assertEquals(DownloadPolicy.REFUSED, d.message.take(DownloadPolicy.REFUSED.length))
        // A "format_id: original" on a non-Vimeo site doesn't count as a site offer
        assertFalse(DownloadPolicy.check(JSONObject(ph.toString().replace("\"720p\"", "\"original\""))).allowed)
    }

    @Test fun drmLoginAndLiveRefusedEvenWithOpenLicence() {
        assertFalse(DownloadPolicy.check(yt("Creative Commons Attribution license (reuse allowed)").put("_has_drm", true)).allowed)
        assertFalse(DownloadPolicy.check(yt("Creative Commons Attribution license (reuse allowed)").put("availability", "subscriber_only")).allowed)
        assertFalse(DownloadPolicy.check(yt("Creative Commons Attribution license (reuse allowed)").put("availability", "needs_auth")).allowed)
        assertFalse(DownloadPolicy.check(yt("Creative Commons Attribution license (reuse allowed)").put("live_status", "is_live")).allowed)
    }

    @Test fun siteOfferedDownloads() {
        val ia = JSONObject("""{"extractor_key":"ArchiveOrg","title":"x","formats":[
            {"format_id":"0","ext":"ogv","height":300},{"format_id":"1","ext":"mp4","height":360},{"format_id":"2","ext":"avi","height":720}]}""")
        val d = DownloadPolicy.check(ia)
        assertTrue(d.allowed); assertTrue(d.reason.contains("Internet Archive"))
        assertEquals(listOf("2", "1", "0"), d.options.map { it.selector })
        val vimeo = JSONObject("""{"extractor_key":"Vimeo","title":"x","formats":[
            {"format_id":"hls-1080p","ext":"mp4","height":1080},{"format_id":"Original","ext":"mov","height":2160,"quality":1}]}""")
        val v = DownloadPolicy.check(vimeo)
        assertTrue(v.allowed); assertEquals(listOf("Original"), v.options.map { it.selector })   // only the offered file
        assertFalse(DownloadPolicy.check(JSONObject(vimeo.toString().replace("\"Original\"", "\"hls-720p\""))).allowed)
    }

    @Test fun playlistUsesFirstEntry() {
        val pl = JSONObject().put("_type", "playlist").put("entries", org.json.JSONArray().put(yt("cc0")))
        assertTrue(DownloadPolicy.check(pl).allowed)
    }

    @Test fun nothingOutsideThePolicyCanTurnItOff() {
        // The rule takes only yt-dlp's metadata: no settings or plugin parameters exist on its API
        val m = DownloadPolicy::class.java.declaredMethods.filter { it.name == "check" }
        assertTrue(m.all { it.parameterTypes.toList() == listOf(JSONObject::class.java) })
        // and no plugin schema field mentions yt-dlp / download permission
        val schema = File(System.getProperty("pluginsDir")!!).parentFile!!.resolve("docs/plugin.schema.json").readText()
        assertFalse(schema.contains("ytdlp", true)); assertFalse(schema.contains("downloadPolicy", true))
    }

    /** Live metadata captured by yt-dlp on the box (see LIVE test notes); skipped unless the files exist. */
    @Test fun liveCapturedMetadata() {
        val dir = System.getProperty("ytdlpDir")?.takeIf { it.isNotBlank() }?.let(::File) ?: return
        dir.listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }.forEach { f ->
            val d = DownloadPolicy.check(JSONObject(f.readText()))
            println("LIVE ${f.name}: allowed=${d.allowed} licence=${d.licence} | ${d.message} | options=${d.options.map { it.label }}")
            assertEquals(f.name, f.name.startsWith("allow"), d.allowed)
        }
    }
}
