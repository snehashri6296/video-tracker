package com.sneha.videotracker.core.subs

import java.net.URI

/** Just enough HLS playlist parsing to pull the audio of a time range. */
object Hls {
    data class Segment(val uri: String, val startMs: Long, val durationMs: Long)
    data class Media(val segments: List<Segment>, val initUri: String?, val encrypted: Boolean)

    fun isMaster(text: String) = text.contains("#EXT-X-STREAM-INF")

    /** From a master playlist: an audio-only rendition if there is one, else the lowest-bandwidth variant (smallest download). */
    fun pickForAudio(master: String, base: String): String? {
        val lines = master.lines()
        lines.firstOrNull { it.startsWith("#EXT-X-MEDIA") && it.contains("TYPE=AUDIO") && it.contains("URI=") }?.let { l ->
            Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1)?.let { return resolve(base, it) }
        }
        var best: Pair<Long, String>? = null
        lines.forEachIndexed { i, l ->
            if (l.startsWith("#EXT-X-STREAM-INF")) {
                val bw = Regex("BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: Long.MAX_VALUE
                val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: return@forEachIndexed
                if (best == null || bw < best!!.first) best = bw to resolve(base, uri.trim())
            }
        }
        return best?.second
    }

    fun parseMedia(text: String, base: String): Media {
        val segs = mutableListOf<Segment>()
        var t = 0L; var dur: Long? = null; var init: String? = null; var enc = false
        for (raw in text.lines()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXTINF:") -> dur = (l.removePrefix("#EXTINF:").substringBefore(',').toDoubleOrNull()?.times(1000))?.toLong()
                l.startsWith("#EXT-X-MAP:") -> init = Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1)?.let { resolve(base, it) }
                l.startsWith("#EXT-X-KEY:") -> enc = !l.contains("METHOD=NONE")
                l.isNotEmpty() && !l.startsWith("#") && dur != null -> { segs += Segment(resolve(base, l), t, dur!!); t += dur!!; dur = null }
            }
        }
        return Media(segs, init, enc)
    }

    /** Segments overlapping [startMs, endMs). */
    fun covering(m: Media, startMs: Long, endMs: Long) = m.segments.filter { it.startMs < endMs && it.startMs + it.durationMs > startMs }

    fun resolve(base: String, ref: String): String = runCatching { URI(base).resolve(ref.trim()).toString() }.getOrDefault(ref)
}
