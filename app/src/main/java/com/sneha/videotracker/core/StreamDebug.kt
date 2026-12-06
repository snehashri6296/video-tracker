package com.sneha.videotracker.core

import com.sneha.videotracker.core.StreamPicker.Candidate
import java.net.URI

/**
 * What the "find the video" step saw, kept in memory so a screen can copy it for a bug report: the embed, every media
 * request with its flags, what was chosen, the headers replayed (cookie values redacted) and the player error.
 */
object StreamDebug {
    class Session(val embedUrl: String, val pageUrl: String?, val minMainSec: Double, val preferHost: String?) {
        @Volatile var candidates: List<Candidate> = emptyList()
        /** Requests thrown away before they became candidates: url to reason. Capped. */
        val rejected = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>())
        @Volatile var chosenUrl: String? = null
        @Volatile var chosenHow: String? = null
        @Volatile var chosenHeaders: Map<String, String> = emptyMap()
        @Volatile var audioUrl: String? = null
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        fun reject(url: String, why: String) { if (rejected.size < 40) rejected += url to why }
    }

    @Volatile var last: Session? = null

    /** host + path, cut short: query strings (tokens) are never copied. */
    fun short(url: String?, max: Int = 90): String {
        if (url == null) return "-"
        val u = runCatching { URI(url) }.getOrNull()
        val s = if (u?.host != null) u.host + u.path.orEmpty() else url.substringBefore('?')
        return if (s.length <= max) s else s.take(max / 2) + "…" + s.takeLast(max / 2 - 1)
    }

    /** Header values, with Cookie reduced to the cookie names. */
    fun redact(h: Map<String, String>): List<String> = h.entries.sortedBy { it.key.lowercase() }.map { (k, v) ->
        if (k.equals("cookie", true)) "$k: " + v.split(';').mapNotNull { it.substringBefore('=').trim().ifBlank { null } }.joinToString(", ").ifBlank { "(none)" } + " (values hidden)"
        else "$k: ${v.take(160)}"
    }

    fun report(s: Session?, playerError: String?, appVersion: String = ""): String = buildString {
        appendLine("Video Tracker $appVersion stream debug")
        if (s == null) {
            appendLine("(no find-the-video session in this run)")
        } else {
            appendLine("Embed: ${s.embedUrl}")
            appendLine("Video page: ${s.pageUrl ?: "-"}")
            appendLine("Minimum main length: ${s.minMainSec.toInt()}s, preferred host: ${s.preferHost ?: "none"}")
            appendLine()
            val cands = s.candidates
            appendLine("Candidates (${cands.size}):")
            val chosen = s.chosenUrl
            cands.forEach { c ->
                val len = c.durationSec?.let { StreamPicker.fmtDuration(it) } ?: c.bytes?.let { "%.1f MB".format(it / 1_000_000.0) } ?: "length unknown"
                val f = StreamPicker.flags(c, s.minMainSec)
                val isChosen = chosen != null && (c.url == chosen)
                val why = when {
                    isChosen -> "CHOSEN (${s.chosenHow ?: "picked"})"
                    f.isNotEmpty() -> "not chosen: " + f.joinToString(", ")
                    c.masterUrl != null -> "variant of a master playlist"
                    chosen != null -> "not chosen: another stream ranked higher"
                    else -> "pending"
                }
                appendLine("  #${c.seq} ${short(c.url)} | $len | ${if (c.isHls) "hls" else "file"} | $why")
            }
            if (s.rejected.isNotEmpty()) {
                appendLine("Dropped before becoming candidates:")
                synchronized(s.rejected) { s.rejected.forEach { (u, why) -> appendLine("  ${short(u)} | $why") } }
            }
            appendLine()
            appendLine("Chosen URL: ${s.chosenUrl ?: "none yet"}")
            s.audioUrl?.let { appendLine("Separate audio playlist: ${short(it)}") }
            if (s.chosenHeaders.isNotEmpty()) {
                appendLine("Headers sent to the stream:")
                redact(s.chosenHeaders).forEach { appendLine("  $it") }
            }
            synchronized(s.notes) { if (s.notes.isNotEmpty()) { appendLine("Notes:"); s.notes.forEach { appendLine("  $it") } } }
        }
        appendLine()
        appendLine("Player error: ${playerError?.lineSequence()?.joinToString(" ")?.ifBlank { null } ?: "none"}")
    }
}
