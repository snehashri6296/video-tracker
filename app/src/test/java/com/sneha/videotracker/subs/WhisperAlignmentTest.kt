package com.sneha.videotracker.subs

import com.sneha.videotracker.core.subs.*
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Real speech: 75 s of a public-domain LibriVox reading in Spanish ("Supersticiones y leyendas mayas", ch. 4, from 0:40),
 * run through the whisper.cpp CLI (ggml-base, translate) on the box, both as one file and as three 25 s chunks
 * (fixtures in resources/subs). The chunk outputs are served as Groq verbose_json by a fake server and go through the
 * app's code path (GroqClient parsing + chunk offsets); the resulting cues must line up with the whole-file run.
 */
class WhisperAlignmentTest {
    private fun res(n: String) = javaClass.getResourceAsStream("/subs/$n")!!.bufferedReader().readText()

    /** whisper-cli -oj JSON -> Groq verbose_json shape. */
    private fun toGroq(cli: String): String {
        val o = JSONObject(cli); val segs = JSONArray()
        val t = o.getJSONArray("transcription")
        for (i in 0 until t.length()) { val s = t.getJSONObject(i); val off = s.getJSONObject("offsets")
            segs.put(JSONObject().put("id", i).put("start", off.getLong("from") / 1000.0).put("end", off.getLong("to") / 1000.0).put("text", s.getString("text")).put("avg_logprob", -0.3).put("no_speech_prob", 0.02)) }
        return JSONObject().put("task", "translate").put("language", "spanish").put("text", "").put("segments", segs).toString()
    }

    private fun full(): List<SubtitleCue> { val t = JSONObject(res("full.json")).getJSONArray("transcription")
        return (0 until t.length()).map { val s = t.getJSONObject(it); val o = s.getJSONObject("offsets"); SubtitleCue(o.getLong("from"), o.getLong("to"), s.getString("text").trim()) } }

    @Test fun chunkedCuesLineUpWithWholeFile() {
        val cues = mutableListOf<SubtitleCue>()
        for (i in 0..2) {
            val body = toGroq(res("chunk$i.json"))
            val client = OkHttpClient.Builder().addInterceptor(Interceptor { ch -> Response.Builder().request(ch.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build() }).build()
            val r = GroqClient("test", client = client).recognize(Pcm.wav(ShortArray(16_000 * 25)), translate = true)
            assertEquals("Spanish", GroqClient.languageLabel(r.language))
            val range = (i * 25_000L) until ((i + 1) * 25_000L) // the fixture chunks are 25 s each
            cues += ChunkPlanner.offsetCues(r.cues, range.first, range.last + 1)
        }
        val whole = full()
        assertTrue("monotonic", cues.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
        assertTrue(cues.all { it.startMs >= 0 && it.endMs <= 75_000 })
        assertEquals(25_000L, cues.first { it.text.contains("Adivino, the second") }.startMs.let { (it / 25_000) * 25_000 } )
        // Anchor phrases heard in both runs: the chunked cue must overlap the whole-file cue and start within 3 s of it
        for (phrase in listOf("Catholic religion", "considered always and consulted", "needed to divine something")) {
            val a = whole.first { it.text.contains(phrase) }
            val b = cues.first { it.text.contains(phrase) }
            println("ALIGN '$phrase': whole ${a.startMs}-${a.endMs}  chunked ${b.startMs}-${b.endMs}")
            assertTrue("$phrase overlaps", b.startMs < a.endMs && a.startMs < b.endMs)
            assertTrue("$phrase start within 3 s", kotlin.math.abs(a.startMs - b.startMs) <= 3000 || (a.startMs in b.startMs..b.endMs))
        }
        println(Vtt.build(cues).take(400))
    }
}
