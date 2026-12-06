package com.sneha.videotracker.core

import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI

/**
 * Chooses the real video among the media requests a player page makes. Players load ads (VAST pre-rolls, short
 * clips from ad hosts) before or beside the video, so a request is judged by its URL, who asked for it, and the
 * total length of its HLS playlist. Pure logic plus one small playlist probe; the WebView side lives in BrowserActivity.
 */
object StreamPicker {
    /** Ads shorter than this are never the main video. */
    const val AD_MAX_SECONDS = 60.0
    const val DEFAULT_MIN_MAIN_SECONDS = 120.0
    /** An MP4 this large is taken as a full video when its length can't be read. */
    private const val BIG_FILE_BYTES = 48_000_000L

    /** Ad / VAST / pop-under URL markers. Word-like markers must stand between URL delimiters ("/ads/", ".pop.", "?vast=") so "popular" or "images" never match. */
    private val AD = Regex(
        """(?i)(?:^|[/_.?=&-])(?:vast\d*|vmap|ima3?|ima-sdk|preroll|midroll|postroll|pop(?:under|up|s|ads)?|ads?|adserv\w*|advert\w*|banner|sponsor(?:ed)?)(?:[/_.?=&-]|$)""" +
            """|doubleclick|adsystem|googlesyndication|googleadservices|exoclick|trafficjunky|juicyads|popads|popcash|propellerads|adcash|clickadu|adnxs|adservice|outbrain|taboola|tsyndicate|realsrv|magsrv|a-ads\.|ad-delivery|adsterra|hilltopads|clickaine|bidgear"""
    )

    fun isAdUrl(url: String?): Boolean = url != null && AD.containsMatchIn(url.substringBefore('#'))

    data class Candidate(
        val url: String,
        val seq: Int,
        /** Referer the page sent with this request, when known. */
        val referer: String? = null,
        /** Total length of the playlist, when it could be read. */
        val durationSec: Double? = null,
        val bytes: Long? = null,
        val isMaster: Boolean = false,
        /** The master playlist this one belongs to, when it is a variant playlist. */
        val masterUrl: String? = null,
        /** Requested by the embed's own page or its CDN (Referer unknown, or on the embed / video-page host). */
        val onHost: Boolean = true,
        val probed: Boolean = false,
    ) {
        val isHls: Boolean get() = url.substringBefore('?').lowercase().endsWith(".m3u8") || url.lowercase().contains(".m3u8")
        /** Comparable size of the video: seconds, or an estimate from a file size at ~3 Mbit/s. */
        val weight: Double get() = durationSec ?: bytes?.let { it / 400_000.0 } ?: 0.0
        val looksLong: Boolean get() = (durationSec != null && durationSec >= 0.0) || (bytes != null && bytes >= BIG_FILE_BYTES)
    }

    /**
     * The main video, or null while there isn't a confident answer.
     * Confident = a non-ad stream of at least [minMainSec] (preferring [preferHost], on-host requests, then the longest,
     * then the one requested last, which is the one after any ad). With [timedOut], the only remaining non-ad stream is taken too.
     */
    fun choose(all: List<Candidate>, preferHost: Regex? = null, minMainSec: Double = DEFAULT_MIN_MAIN_SECONDS, timedOut: Boolean = false): Candidate? {
        val live = all.filterNot { isAdUrl(it.url) }.distinctBy { it.url }
        fun masterOf(c: Candidate): Candidate = c.masterUrl?.let { m -> live.firstOrNull { it.url == m } } ?: c
        fun preferred(pool: List<Candidate>): List<Candidate> {
            val onHost = pool.filter { it.onHost }.ifEmpty { pool }
            return preferHost?.let { rx -> onHost.filter { rx.containsMatchIn(SourceFetcher.hostOf(it.url)) }.ifEmpty { null } } ?: onHost
        }
        val long = live.filter { it.weight >= minMainSec && it.looksLong }
        if (long.isNotEmpty()) {
            val best = preferred(long).maxWithOrNull(compareBy<Candidate> { it.weight }.thenBy { it.seq }) ?: return null
            return masterOf(best)
        }
        if (!timedOut) return null
        val maybe = live.filter { (it.durationSec ?: Double.MAX_VALUE) >= AD_MAX_SECONDS }.map(::masterOf).distinctBy { it.url }
        val pool = maybe.filter { it.isHls }.ifEmpty { maybe }
        if (pool.size == 1) return pool.first()
        return preferred(pool).takeIf { it.size == 1 }?.first()
    }

    // ---- HLS ----
    data class Variant(val url: String, val bandwidth: Long)
    data class HlsInfo(val isMaster: Boolean, val variants: List<Variant>, val durationSec: Double?, val endList: Boolean)

    /** Parses a playlist: master (variants) or media (sum of #EXTINF). Null when [text] isn't an HLS playlist. */
    fun parseHls(text: String, baseUrl: String): HlsInfo? {
        if (!text.trimStart().startsWith("#EXTM3U")) return null
        val lines = text.lines().map { it.trim() }
        fun abs(u: String) = runCatching { URI(baseUrl).resolve(u.replace(" ", "%20")).toString() }.getOrDefault(u)
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val vs = ArrayList<Variant>()
            var i = 0
            while (i < lines.size) {
                if (lines[i].startsWith("#EXT-X-STREAM-INF")) {
                    val bw = Regex("""(?:^|[:,])BANDWIDTH=(\d+)""").find(lines[i])?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    val next = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                    if (next != null) vs += Variant(abs(next), bw)
                }
                i++
            }
            return HlsInfo(true, vs, null, false)
        }
        val total = lines.filter { it.startsWith("#EXTINF:") }
            .sumOf { Regex("""#EXTINF:\s*([0-9]*\.?[0-9]+)""").find(it)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0 }
        val hasSegs = lines.any { it.startsWith("#EXTINF:") }
        return HlsInfo(false, emptyList(), if (hasSegs) total else null, lines.any { it.startsWith("#EXT-X-ENDLIST") })
    }

    data class Probe(val isMaster: Boolean, val durationSec: Double?, val bytes: Long?, val variants: List<String>)

    /** Reads a candidate: the playlist (and its best variant when it is a master) or an MP4's size. Null if unreachable. Blocking. */
    fun probe(client: OkHttpClient, url: String, headers: Map<String, String>): Probe? {
        fun get(u: String, range: Boolean = false): Pair<String, Long?>? = runCatching {
            val b = Request.Builder().url(u)
            headers.forEach { (k, v) -> b.header(k, v) }
            if (range) b.header("Range", "bytes=0-0")
            client.newCall(b.build()).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                val body = if (range) "" else r.body?.source()?.let { s -> s.request(2_000_000); s.buffer.clone().readUtf8() } ?: ""
                body to (total ?: r.body?.contentLength()?.takeIf { it > 0 && !range })
            }
        }.getOrNull()
        if (!url.lowercase().contains(".m3u8")) {
            val (_, total) = get(url, range = true) ?: return null
            return Probe(false, null, total, emptyList())
        }
        val (text, _) = get(url) ?: return null
        val info = parseHls(text, url) ?: return null
        if (!info.isMaster) return Probe(false, info.durationSec, null, emptyList())
        val best = info.variants.maxByOrNull { it.bandwidth } ?: return Probe(true, null, null, emptyList())
        val dur = get(best.url)?.first?.let { parseHls(it, best.url)?.durationSec }
        return Probe(true, dur, null, info.variants.map { it.url })
    }

    fun fmtDuration(sec: Double?): String {
        if (sec == null) return "length unknown"
        val s = sec.toLong()
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
