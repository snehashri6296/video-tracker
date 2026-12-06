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

    /** Teaser / preview / thumbnail-strip markers. Such a stream is never picked automatically and ranks last in the list. */
    private val TEASER = Regex("""(?i)(?:^|[/_.?=&-])(?:previews?|teasers?|trailers?|samples?|thumbs?|thumbnails?|sprites?|snippets?|shorts?|clips?|gif)(?:[/_.?=&-]|\d|$)""")
    fun isTeaserUrl(url: String?): Boolean = url != null && TEASER.containsMatchIn(url.substringBefore('#').substringBefore('?'))

    /** An MP4 smaller than this, with no length known, is a teaser or short clip. */
    const val SMALL_FILE_BYTES = 10_000_000L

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
        /** Exact headers the WebView sent with this request (replayed by the app's player). */
        val headers: Map<String, String> = emptyMap(),
        /** An audio-only rendition (separate playlist), merged with the video when the video playlist has no audio. */
        val audioOnly: Boolean = false,
    ) {
        val isTeaser: Boolean get() = isTeaserUrl(url)
        val isHls: Boolean get() = url.substringBefore('?').lowercase().endsWith(".m3u8") || url.lowercase().contains(".m3u8")
        /** Comparable size of the video: seconds, or an estimate from a file size at ~3 Mbit/s. */
        val weight: Double get() = durationSec ?: bytes?.let { it / 400_000.0 } ?: 0.0
        val looksLong: Boolean get() = (durationSec != null && durationSec >= 0.0) || (bytes != null && bytes >= BIG_FILE_BYTES)
    }

    /**
     * The main video, or null while there isn't a confident answer.
     * Confident = a non-ad, non-teaser stream of at least [minMainSec] (preferring [preferHost], on-host requests, then the
     * longest, then the one requested last, which is the one after any ad). With [timedOut], the only remaining stream
     * whose length is unknown (or at least [minMainSec]) is taken too. A stream with a known length under [minMainSec],
     * a teaser-named one, and a small file are never auto-picked.
     */
    fun choose(all: List<Candidate>, preferHost: Regex? = null, minMainSec: Double = DEFAULT_MIN_MAIN_SECONDS, timedOut: Boolean = false): Candidate? {
        val live = all.filterNot { isAdUrl(it.url) || it.audioOnly || it.isTeaser }.distinctBy { it.url }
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
        val maybe = live.map(::masterOf).distinctBy { it.url }.filterNot { isKnownShort(it, minMainSec) }
        val pool = maybe.filter { it.isHls }.ifEmpty { maybe }
        if (pool.size == 1) return pool.first()
        return preferred(pool).takeIf { it.size == 1 }?.first()
    }

    /** True when the stream's own length (or, for a file of unknown length, its size) says it is a clip, not the main video. */
    fun isKnownShort(c: Candidate, minMainSec: Double = DEFAULT_MIN_MAIN_SECONDS): Boolean =
        (c.durationSec != null && c.durationSec < minMainSec) || (c.durationSec == null && c.bytes != null && c.bytes < SMALL_FILE_BYTES)

    /** Why a candidate is flagged or rejected, for the list and the debug copy. Empty = nothing against it. */
    fun flags(c: Candidate, minMainSec: Double = DEFAULT_MIN_MAIN_SECONDS): List<String> = buildList {
        if (isAdUrl(c.url)) add("ad url")
        if (isAdUrl(c.referer)) add("ad referer")
        if (c.isTeaser) add("teaser/preview name")
        if (c.audioOnly) add("audio only")
        if (c.durationSec != null && c.durationSec < AD_MAX_SECONDS) add("under ${AD_MAX_SECONDS.toInt()}s (ad?)")
        else if (isKnownShort(c, minMainSec)) add(if (c.durationSec != null) "shorter than ${minMainSec.toInt()}s" else "small file")
        if (!c.onHost) add("other host")
    }

    /** Candidates in the order the Choose list shows them: likely video first, teasers, ads and short clips last. */
    fun ranked(all: List<Candidate>, minMainSec: Double = DEFAULT_MIN_MAIN_SECONDS): List<Candidate> =
        all.sortedWith(compareBy<Candidate>(
            { if (isAdUrl(it.url) || isAdUrl(it.referer)) 3 else if (it.isTeaser) 2 else if (it.audioOnly) 2 else if (isKnownShort(it, minMainSec)) 1 else 0 },
        ).thenByDescending { it.weight }.thenByDescending { it.seq })

    // ---- HLS ----
    data class Variant(val url: String, val bandwidth: Long)
    data class HlsInfo(val isMaster: Boolean, val variants: List<Variant>, val durationSec: Double?, val endList: Boolean, val audioOnly: Boolean = false, val audioRenditions: Int = 0)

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
            val audio = lines.count { it.startsWith("#EXT-X-MEDIA") && it.contains("TYPE=AUDIO") && it.contains("URI=") }
            return HlsInfo(true, vs, null, false, audioRenditions = audio)
        }
        val total = lines.filter { it.startsWith("#EXTINF:") }
            .sumOf { Regex("""#EXTINF:\s*([0-9]*\.?[0-9]+)""").find(it)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0 }
        val hasSegs = lines.any { it.startsWith("#EXTINF:") }
        val firstSeg = lines.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }?.substringBefore('?')?.lowercase().orEmpty()
        val audioOnly = Regex("""\.(aac|m4a|mp3|ac3|eac3|opus)$""").containsMatchIn(firstSeg)
        val vod = lines.any { it.startsWith("#EXT-X-ENDLIST") || it.startsWith("#EXT-X-PLAYLIST-TYPE:VOD") }
        return HlsInfo(false, emptyList(), if (hasSegs) total else null, vod, audioOnly)
    }

    /**
     * Size of a media FILE (not a playlist) from a HEAD request, or a one-byte Range request when HEAD isn't allowed.
     * Playlists are deliberately never fetched here: their links may be single-use, so their length is read from the
     * response the WebView itself received. Null when unsure. Blocking.
     */
    fun probeFileSize(client: OkHttpClient, url: String, headers: Map<String, String>): Long? {
        fun call(head: Boolean): Long? = runCatching {
            val b = Request.Builder().url(url)
            headers.forEach { (k, v) -> b.header(k, v) }
            if (head) b.head() else b.header("Range", "bytes=0-0")
            client.newCall(b.build()).execute().use { r ->
                if (!r.isSuccessful) return@use null
                r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: r.header("Content-Length")?.toLongOrNull()?.takeIf { head && it > 0 }
            }
        }.getOrNull()
        return call(head = true) ?: call(head = false)
    }

    fun fmtDuration(sec: Double?): String {
        if (sec == null) return "length unknown"
        val s = sec.toLong()
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
