package com.sneha.videotracker.core.subs

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** One subtitle line, in milliseconds of the video. */
data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String)

/** Recognised speech for one audio chunk: cues relative to the chunk start, plus the spoken language if known. */
data class ChunkResult(val cues: List<SubtitleCue>, val language: String?)

class RateLimited(val retryAfterMs: Long, msg: String) : IOException(msg)
class BadApiKey(msg: String) : IOException(msg)

/** Splits a video into fixed audio chunks and moves chunk-relative cues onto the video timeline. */
object ChunkPlanner {
    const val CHUNK_MS = 25_000L
    /** The first chunk is short so the first subtitle line appears sooner. */
    const val FIRST_CHUNK_MS = 10_000L
    fun fmt(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }
    fun chunkStart(i: Int): Long = if (i <= 0) 0 else FIRST_CHUNK_MS + (i - 1) * CHUNK_MS
    fun chunkIndexFor(positionMs: Long): Int {
        val p = positionMs.coerceAtLeast(0)
        return if (p < FIRST_CHUNK_MS) 0 else 1 + ((p - FIRST_CHUNK_MS) / CHUNK_MS).toInt()
    }
    /** [start, end) of chunk [i]; the last chunk stops at the duration when it is known. */
    fun chunkRange(i: Int, durationMs: Long?): LongRange? {
        val start = chunkStart(i)
        if (durationMs != null && durationMs > 0 && start >= durationMs) return null
        val end = chunkStart(i + 1).let { e -> if (durationMs != null && durationMs > 0) minOf(e, durationMs) else e }
        return start until end
    }
    /** Shifts cues by the chunk start, clamps them inside the chunk, drops empty ones. */
    fun offsetCues(cues: List<SubtitleCue>, chunkStartMs: Long, chunkEndMs: Long): List<SubtitleCue> = cues.mapNotNull { c ->
        val t = c.text.trim()
        val s = (c.startMs + chunkStartMs).coerceIn(chunkStartMs, chunkEndMs)
        val e = (c.endMs + chunkStartMs).coerceIn(chunkStartMs, chunkEndMs)
        if (t.isEmpty() || e <= s || isNoise(t)) null else SubtitleCue(s, e, t)
    }
    /** Whisper's usual hallucinations on silence or music. */
    private val NOISE = Regex("(?i)^[\\[(♪*].*[\\])♪*]$|^(thank you( for watching)?|thanks for watching|you|\\.+)[.!]?$")
    fun isNoise(t: String) = NOISE.matches(t.trim())
    /** The cue showing at [posMs], if any (cues sorted by start). */
    fun cueAt(cues: List<SubtitleCue>, posMs: Long): SubtitleCue? = cues.lastOrNull { it.startMs <= posMs && posMs < it.endMs }
}

object Vtt {
    fun time(ms: Long): String {
        val h = ms / 3_600_000; val m = ms / 60_000 % 60; val s = ms / 1000 % 60; val f = ms % 1000
        return "%02d:%02d:%02d.%03d".format(h, m, s, f)
    }
    fun build(cues: List<SubtitleCue>): String = buildString {
        append("WEBVTT\n\n")
        cues.sortedBy { it.startMs }.forEachIndexed { i, c ->
            append(i + 1).append('\n').append(time(c.startMs)).append(" --> ").append(time(c.endMs)).append('\n')
            append(c.text.replace("-->", "→")).append("\n\n")
        }
    }
    private val LINE = Regex("(\\d+):(\\d{2}):(\\d{2})\\.(\\d{3})\\s+-->\\s+(\\d+):(\\d{2}):(\\d{2})\\.(\\d{3})")
    fun parse(vtt: String): List<SubtitleCue> {
        val out = mutableListOf<SubtitleCue>()
        val lines = vtt.lines()
        var i = 0
        while (i < lines.size) {
            val m = LINE.find(lines[i])
            if (m == null) { i++; continue }
            val g = m.groupValues.drop(1).map { it.toLong() }
            val s = g[0] * 3_600_000 + g[1] * 60_000 + g[2] * 1000 + g[3]
            val e = g[4] * 3_600_000 + g[5] * 60_000 + g[6] * 1000 + g[7]
            val text = StringBuilder(); i++
            while (i < lines.size && lines[i].isNotBlank()) { if (text.isNotEmpty()) text.append('\n'); text.append(lines[i]); i++ }
            out += SubtitleCue(s, e, text.toString())
        }
        return out
    }
}

/** 16 kHz mono 16-bit PCM helpers. */
object Pcm {
    const val RATE = 16_000
    fun wav(samples: ShortArray, rate: Int = RATE): ByteArray {
        val data = samples.size * 2
        val b = java.nio.ByteBuffer.allocate(44 + data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(data)
        samples.forEach { b.putShort(it) }
        return b.array()
    }
    /** Interleaved 16-bit PCM at any rate/channels to mono 16 kHz (channel average + linear interpolation). */
    fun toMono16k(pcm: ShortArray, rate: Int, channels: Int): ShortArray {
        val ch = channels.coerceAtLeast(1)
        val frames = pcm.size / ch
        val mono = FloatArray(frames) { f -> var s = 0f; for (c in 0 until ch) s += pcm[f * ch + c]; s / ch }
        if (rate == RATE) return ShortArray(frames) { mono[it].toInt().toShort() }
        val outN = (frames.toLong() * RATE / rate).toInt()
        val step = rate.toDouble() / RATE
        return ShortArray(outN) { i ->
            val x = i * step; val i0 = x.toInt().coerceAtMost(frames - 1); val i1 = (i0 + 1).coerceAtMost(frames - 1); val t = (x - i0).toFloat()
            (mono[i0] * (1 - t) + mono[i1] * t).toInt().coerceIn(-32768, 32767).toShort()
        }
    }
    fun s16BytesToShorts(b: ByteArray) = ShortArray(b.size / 2) { ((b[it * 2 + 1].toInt() shl 8) or (b[it * 2].toInt() and 0xff)).toShort() }
    /** Decoders asked for (or defaulting to) float PCM: little-endian float32 in -1..1. */
    fun floatBytesToShorts(b: ByteArray): ShortArray {
        val fb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return ShortArray(fb.remaining()) { (fb.get(it).coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
    }
    fun toFloat(s: ShortArray) = FloatArray(s.size) { s[it] / 32768f }
}

/**
 * Groq's OpenAI-compatible speech endpoints (docs checked 2026-12-12): /audio/translations only supports
 * whisper-large-v3 (turbo has no translation); /audio/transcriptions is used for the original-language mode
 * with whisper-large-v3-turbo. verbose_json gives segment timestamps and the language.
 */
class GroqClient(private val apiKey: String, private val base: String = "https://api.groq.com/openai/v1",
                 private val client: OkHttpClient = defaultClient) {
    fun recognize(wav: ByteArray, translate: Boolean, model: String? = null): ChunkResult {
        val endpoint = if (translate) "audio/translations" else "audio/transcriptions"
        val m = model ?: if (translate) TRANSLATE_MODEL else TRANSCRIBE_MODEL
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", m)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")
            .addFormDataPart("file", "chunk.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .build()
        val req = Request.Builder().url("$base/$endpoint").header("Authorization", "Bearer $apiKey").post(body).build()
        client.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            when {
                r.isSuccessful -> return parse(text)
                r.code == 429 -> throw RateLimited(retryAfterMs(r.header("retry-after"), text), "Groq rate limit")
                r.code == 401 || r.code == 403 -> throw BadApiKey("Groq rejected the API key (HTTP ${r.code})")
                else -> throw IOException("Groq HTTP ${r.code}: ${errorMessage(text)}")
            }
        }
    }

    companion object {
        const val TRANSLATE_MODEL = "whisper-large-v3"
        const val TRANSCRIBE_MODEL = "whisper-large-v3-turbo"
        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
        }
        fun parse(json: String): ChunkResult {
            val o = JSONObject(json)
            val segs = o.optJSONArray("segments") ?: JSONArray()
            val cues = (0 until segs.length()).mapNotNull { i ->
                val s = segs.optJSONObject(i) ?: return@mapNotNull null
                if (s.optDouble("no_speech_prob", 0.0) > 0.8 && s.optDouble("avg_logprob", 0.0) < -1.0) return@mapNotNull null
                SubtitleCue((s.optDouble("start") * 1000).toLong(), (s.optDouble("end") * 1000).toLong(), s.optString("text").trim())
            }.ifEmpty {
                // json without segments: one cue for the whole chunk
                o.optString("text").trim().takeIf { it.isNotEmpty() }?.let { listOf(SubtitleCue(0, ChunkPlanner.CHUNK_MS, it)) }.orEmpty()
            }
            return ChunkResult(cues, o.optString("language").takeIf { it.isNotBlank() })
        }
        /** retry-after header (s), else "try again in 7.5s" / "in 1m2s" in the error body, else 20 s. */
        fun retryAfterMs(header: String?, body: String): Long {
            header?.trim()?.toDoubleOrNull()?.let { return (it * 1000).toLong().coerceIn(1000, 120_000) }
            Regex("try again in (?:(\\d+)m)?([\\d.]+)s").find(body)?.let { m ->
                val min = m.groupValues[1].toLongOrNull() ?: 0; val sec = m.groupValues[2].toDoubleOrNull() ?: 0.0
                return (min * 60_000 + (sec * 1000).toLong()).coerceIn(1000, 120_000)
            }
            return 20_000
        }
        private fun errorMessage(body: String) = runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrDefault(body.take(200))
        /** "japanese" / "ja" → "Japanese". */
        fun languageLabel(l: String?): String? {
            if (l.isNullOrBlank()) return null
            val names = mapOf("ja" to "Japanese", "en" to "English", "es" to "Spanish", "ko" to "Korean", "zh" to "Chinese", "de" to "German", "fr" to "French",
                "ru" to "Russian", "pt" to "Portuguese", "it" to "Italian", "hi" to "Hindi", "ta" to "Tamil", "th" to "Thai", "vi" to "Vietnamese", "id" to "Indonesian", "ar" to "Arabic", "tr" to "Turkish", "nl" to "Dutch", "pl" to "Polish")
            return names[l.lowercase()] ?: l.replaceFirstChar { it.uppercase() }
        }
    }
}

/** Finished subtitles per video, so a replay doesn't upload again. One JSON file per video+mode; oldest removed past [maxFiles]. */
class SubtitleCache(private val dir: File, private val maxFiles: Int = 300) {
    data class Entry(val language: String?, val doneChunks: Set<Int>, val cues: List<SubtitleCue>)
    private fun file(key: String) = File(dir, sha1(key) + ".json")
    fun load(key: String): Entry? = runCatching {
        val f = file(key); if (!f.exists()) return null
        f.setLastModified(System.currentTimeMillis())
        val o = JSONObject(f.readText())
        val done = o.getJSONArray("done").let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }
        val cues = o.getJSONArray("cues").let { a -> (0 until a.length()).map { val c = a.getJSONArray(it); SubtitleCue(c.getLong(0), c.getLong(1), c.getString(2)) } }
        Entry(o.optString("lang").ifBlank { null }, done, cues)
    }.getOrNull()
    fun save(key: String, e: Entry) {
        dir.mkdirs()
        val o = JSONObject().put("lang", e.language ?: "").put("done", JSONArray(e.doneChunks.sorted()))
            .put("cues", JSONArray(e.cues.sortedBy { it.startMs }.map { JSONArray().put(it.startMs).put(it.endMs).put(it.text) }))
        val tmp = File(dir, sha1(key) + ".tmp"); tmp.writeText(o.toString()); tmp.renameTo(file(key))
        trim()
    }
    fun clear() { dir.listFiles()?.forEach { it.delete() } }
    fun sizeBytes() = dir.listFiles()?.sumOf { it.length() } ?: 0L
    private fun trim() {
        val files = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedByDescending { it.lastModified() } ?: return
        files.drop(maxFiles).forEach { it.delete() }
    }
    companion object {
        fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        fun key(video: String, mode: String, translate: Boolean) = "$video|$mode|${if (translate) "en" else "orig"}|chunks-v2"
    }
}
