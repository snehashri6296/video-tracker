package com.sneha.videotracker.subs

import com.sneha.videotracker.core.subs.*
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubsCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun chunkTiming() {
        // first chunk 0–10 s, then 25 s chunks: 10–35, 35–60, …
        assertEquals(0, ChunkPlanner.chunkIndexFor(0)); assertEquals(0, ChunkPlanner.chunkIndexFor(9_999)); assertEquals(1, ChunkPlanner.chunkIndexFor(10_000))
        assertEquals(1, ChunkPlanner.chunkIndexFor(34_999)); assertEquals(2, ChunkPlanner.chunkIndexFor(35_000))
        assertEquals(0L until 10_000L, ChunkPlanner.chunkRange(0, 60_000))
        assertEquals(10_000L until 35_000L, ChunkPlanner.chunkRange(1, 60_000))
        assertEquals(35_000L until 60_000L, ChunkPlanner.chunkRange(2, 60_000))
        assertNull(ChunkPlanner.chunkRange(3, 60_000))
        assertEquals(60_000L until 85_000L, ChunkPlanner.chunkRange(3, null)) // live/unknown duration
        assertEquals(35_000L until 40_000L, ChunkPlanner.chunkRange(2, 40_000))
    }

    @Test fun offsetsAndClamping() {
        val c = ChunkPlanner.offsetCues(listOf(SubtitleCue(0, 3000, " Hello "), SubtitleCue(23_000, 27_000, "cut at chunk end"), SubtitleCue(5000, 6000, "  "),
            SubtitleCue(7000, 8000, "Thank you."), SubtitleCue(9000, 9000, "zero")), 50_000, 75_000)
        assertEquals(listOf(SubtitleCue(50_000, 53_000, "Hello"), SubtitleCue(73_000, 75_000, "cut at chunk end")), c)
        assertEquals("Hello", ChunkPlanner.cueAt(c, 52_000)?.text); assertNull(ChunkPlanner.cueAt(c, 60_000))
    }

    @Test fun vttRoundTrip() {
        val cues = listOf(SubtitleCue(1_500, 4_250, "First line"), SubtitleCue(3_723_004, 3_725_000, "Two\nlines"))
        val v = Vtt.build(cues)
        assertTrue(v.startsWith("WEBVTT\n\n1\n00:00:01.500 --> 00:00:04.250\nFirst line\n"))
        assertTrue(v.contains("01:02:03.004 --> 01:02:05.000"))
        assertEquals(cues, Vtt.parse(v))
    }

    @Test fun wavAndResample() {
        val w = Pcm.wav(ShortArray(16_000))
        assertEquals(44 + 32_000, w.size); assertEquals("RIFF", String(w, 0, 4)); assertEquals("WAVE", String(w, 8, 4))
        val bb = java.nio.ByteBuffer.wrap(w).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, bb.getShort(22).toInt()); assertEquals(16_000, bb.getInt(24)); assertEquals(16, bb.getShort(34).toInt())
        // 1 s of 44.1 kHz stereo -> 16 000 mono samples, channels averaged
        val st = ShortArray(44_100 * 2) { if (it % 2 == 0) 1000 else 3000 }
        val m = Pcm.toMono16k(st, 44_100, 2)
        assertEquals(16_000, m.size); assertTrue(m.all { it.toInt() == 2000 })
    }

    private fun fake(code: Int, body: String, headers: Map<String, String> = emptyMap(), seen: MutableList<okhttp3.Request>? = null) = OkHttpClient.Builder().addInterceptor(Interceptor { ch ->
        seen?.add(ch.request())
        Response.Builder().request(ch.request()).protocol(Protocol.HTTP_1_1).code(code).message("m").apply { headers.forEach { (k, v) -> header(k, v) } }
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }).build()

    @Test fun groqParsingAndRequest() {
        val json = """{"task":"translate","language":"japanese","duration":25.0,"text":"Hi. Where are you going?","segments":[
            {"id":0,"start":0.0,"end":2.4,"text":" Hi.","avg_logprob":-0.2,"no_speech_prob":0.01},
            {"id":1,"start":2.4,"end":5.92,"text":" Where are you going?","avg_logprob":-0.3,"no_speech_prob":0.02},
            {"id":2,"start":20.0,"end":25.0,"text":" ...","avg_logprob":-1.5,"no_speech_prob":0.95}]}"""
        val seen = mutableListOf<okhttp3.Request>()
        val r = GroqClient("gsk_test", client = fake(200, json, seen = seen)).recognize(Pcm.wav(ShortArray(1600)), translate = true)
        assertEquals("japanese", r.language)
        assertEquals(listOf(SubtitleCue(0, 2400, "Hi."), SubtitleCue(2400, 5920, "Where are you going?")), r.cues)
        val req = seen.single()
        assertEquals("https://api.groq.com/openai/v1/audio/translations", req.url.toString())
        assertEquals("Bearer gsk_test", req.header("Authorization"))
        val body = Buffer().also { req.body!!.writeTo(it) }.readUtf8()
        assertTrue(body.contains("whisper-large-v3\r\n")); assertTrue(body.contains("verbose_json")); assertTrue(body.contains("filename=\"chunk.wav\""))
        // original-language mode uses transcriptions with turbo
        seen.clear(); GroqClient("k", client = fake(200, json, seen = seen)).recognize(ByteArray(10), translate = false)
        assertTrue(seen.single().url.toString().endsWith("/audio/transcriptions"))
        assertTrue(Buffer().also { seen.single().body!!.writeTo(it) }.readUtf8().contains("whisper-large-v3-turbo"))
        assertEquals("Japanese", GroqClient.languageLabel("japanese")); assertEquals("Japanese", GroqClient.languageLabel("ja"))
    }

    @Test fun groqErrors() {
        val e1 = runCatching { GroqClient("k", client = fake(429, """{"error":{"message":"Rate limit reached. Please try again in 7.5s."}}""")).recognize(ByteArray(4), true) }.exceptionOrNull()
        assertTrue(e1 is RateLimited); assertEquals(7_500L, (e1 as RateLimited).retryAfterMs)
        val e2 = runCatching { GroqClient("k", client = fake(429, "{}", mapOf("retry-after" to "3"))).recognize(ByteArray(4), true) }.exceptionOrNull()
        assertEquals(3_000L, (e2 as RateLimited).retryAfterMs)
        assertEquals(62_000L, GroqClient.retryAfterMs(null, "try again in 1m2s"))
        assertTrue(runCatching { GroqClient("k", client = fake(401, "{}")).recognize(ByteArray(4), true) }.exceptionOrNull() is BadApiKey)
        val e3 = runCatching { GroqClient("k", client = fake(400, """{"error":{"message":"file too short"}}""")).recognize(ByteArray(4), true) }.exceptionOrNull()
        assertTrue(e3 is java.io.IOException && e3.message!!.contains("file too short"))
    }

    @Test fun keyNeverInToString() {
        val s = SubsSettings(groqKey = "gsk_secret123").toString()
        assertFalse(s.contains("gsk_secret123")); assertTrue(s.contains("key=set"))
        assertTrue(SubsSettings(mode = SubsMode.AUTO, groqKey = "x").online); assertFalse(SubsSettings(mode = SubsMode.AUTO).online)
        assertFalse(SubsSettings(mode = SubsMode.OFFLINE, groqKey = "x").online)
    }

    @Test fun cacheRoundTripAndLru() {
        val c = SubtitleCache(tmp.root, maxFiles = 2)
        val k = SubtitleCache.key("https://x.com/v/1", "groq", true)
        assertNull(c.load(k))
        c.save(k, SubtitleCache.Entry("Japanese", setOf(0, 1), listOf(SubtitleCue(0, 1000, "a"), SubtitleCue(25_000, 26_000, "b"))))
        val e = c.load(k)!!
        assertEquals("Japanese", e.language); assertEquals(setOf(0, 1), e.doneChunks); assertEquals(2, e.cues.size)
        assertNotEquals(SubtitleCache.key("https://x.com/v/1", "groq", false), k)
        Thread.sleep(20); c.save("b", SubtitleCache.Entry(null, setOf(), listOf())); Thread.sleep(20); c.save("c", SubtitleCache.Entry(null, setOf(), listOf()))
        assertNull("oldest dropped", c.load(k)); assertNotNull(c.load("c"))
    }

    @Test fun hlsPlaylists() {
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720\nhi/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=400000\nlo/index.m3u8\n"
        assertTrue(Hls.isMaster(master))
        assertEquals("https://cdn.x.com/v/lo/index.m3u8", Hls.pickForAudio(master, "https://cdn.x.com/v/master.m3u8"))
        val withAudio = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"audio/en.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8\n"
        assertEquals("https://cdn.x.com/v/audio/en.m3u8", Hls.pickForAudio(withAudio, "https://cdn.x.com/v/master.m3u8"))
        val media = "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:10.0,\ns0.m4s\n#EXTINF:10.0,\ns1.m4s\n#EXTINF:10.0,\ns2.m4s\n#EXTINF:4.5,\ns3.m4s\n#EXT-X-ENDLIST\n"
        val m = Hls.parseMedia(media, "https://cdn.x.com/v/lo/index.m3u8")
        assertEquals(4, m.segments.size); assertEquals(30_000L, m.segments[3].startMs); assertEquals("https://cdn.x.com/v/lo/init.mp4", m.initUri); assertFalse(m.encrypted)
        assertEquals(listOf("s2.m4s", "s3.m4s"), Hls.covering(m, 25_000, 50_000).map { it.uri.substringAfterLast('/') })
        assertTrue(Hls.parseMedia("#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:1,\na.ts\n", "https://a/b.m3u8").encrypted)
    }

    @Test fun whisperJniOutputParsing() {
        val r = WhisperJni.parse(arrayOf("es", "0\t3280\t He said hello", "3280\t5840\t bye", "bad"))
        assertEquals("es", r.language); assertEquals(listOf(SubtitleCue(0, 3280, "He said hello"), SubtitleCue(3280, 5840, "bye")), r.cues)
    }

    @Test fun modelDownloadResumesAndVerifiesChecksum() {
        val data = ByteArray(1_000_000) { (it * 31 % 251).toByte() }
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val ranges = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { ch ->
            val range = ch.request().header("Range"); ranges += range
            val from = range?.removePrefix("bytes=")?.substringBefore('-')?.toInt() ?: 0
            Response.Builder().request(ch.request()).protocol(Protocol.HTTP_1_1).code(if (range != null) 206 else 200).message("ok")
                .body(data.copyOfRange(from, data.size).toResponseBody("application/octet-stream".toMediaType())).build()
        }).build()
        val part = java.io.File(tmp.root, "m.bin.part")
        part.writeBytes(data.copyOf(400_000)) // an interrupted earlier download
        var last = 0f
        ModelManager.download("https://hf/m.bin", part, data.size.toLong(), sha, client) { last = it }
        assertEquals("bytes=400000-", ranges.single()); assertEquals(1f, last, 0.001f)
        assertArrayEquals(data, part.readBytes())
        // corrupt content fails the checksum and is removed
        val bad = java.io.File(tmp.root, "bad.part")
        assertTrue(runCatching { ModelManager.download("https://hf/m.bin", bad, data.size.toLong(), "00".repeat(32), client) {} }.exceptionOrNull()!!.message!!.contains("checksum"))
        assertFalse(bad.exists())
        assertEquals(listOf("Tiny", "Base", "Small", "Medium", "Turbo", "Large-v3"), WhisperModel.entries.map { it.short })
        assertEquals(listOf("Tiny", "Base", "Small"), WhisperModel.entries.filter { it.live }.map { it.short })
    }
}
