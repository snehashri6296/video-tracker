package com.sneha.videotracker.subs

import com.sneha.videotracker.core.subs.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

class SubtitleSessionTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeEngine(val fail429Once: Boolean = false) : SpeechEngine {
        override val name = "fake"; var calls = 0; var limited = false
        override suspend fun recognize(pcm16k: ShortArray, translate: Boolean): ChunkResult {
            calls++
            if (fail429Once && !limited) { limited = true; throw RateLimited(50, "busy") }
            return ChunkResult(listOf(SubtitleCue(1000, 3000, "line ${pcm16k[0]}")), "japanese")
        }
    }

    private fun session(scope: CoroutineScope, engine: SpeechEngine, pos: () -> Long, reads: MutableList<Long>, cache: SubtitleCache? = null) =
        SubtitleSession(scope, engine, { s, _ -> reads += s; ShortArray(16_000) { (s / 25_000).toInt().toShort() } }, cache, "k", true, pos, { 300_000L }, ahead = 2, clock = { delay(5) })

    @Test fun staysAheadThenRestartsOnSeek() = runBlocking {
        var pos = 0L
        val reads = CopyOnWriteArrayList<Long>()
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val s = session(scope, FakeEngine(), { pos }, reads)
        s.start()
        withTimeout(3000) { while (s.state.value.cues.size < 3) delay(10) }
        delay(100)
        assertEquals(listOf(0L, 25_000L, 50_000L), reads.toList()) // current + 2 ahead, then waits
        assertEquals(listOf(1000L, 26_000L, 51_000L), s.state.value.cues.map { it.startMs })
        assertEquals("Japanese", s.state.value.language)
        pos = 200_000; s.onSeek()
        withTimeout(3000) { while (s.state.value.cues.size < 6) delay(10) }
        assertEquals(listOf(200_000L, 225_000L, 250_000L), reads.drop(3).take(3))
        s.stop(); scope.cancel()
    }

    @Test fun rateLimitBacksOffAndCacheIsReused() = runBlocking {
        val reads = CopyOnWriteArrayList<Long>()
        val cache = SubtitleCache(tmp.root)
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val e = FakeEngine(fail429Once = true)
        val s = session(scope, e, { 0L }, reads, cache)
        val statuses = CopyOnWriteArrayList<String?>()
        val watcher = scope.launch { s.state.collect { statuses += it.status } }
        s.start()
        withTimeout(3000) { while (s.state.value.cues.size < 3) delay(10) }
        assertTrue(statuses.any { it?.startsWith("Groq is busy") == true })
        s.stop(); watcher.cancel()
        // A new session for the same video starts from the cache: nothing to read
        val reads2 = CopyOnWriteArrayList<Long>()
        val s2 = session(scope, FakeEngine(), { 0L }, reads2, cache)
        assertEquals(3, s2.state.value.cues.size)
        s2.start(); delay(100); s2.stop()
        assertTrue(reads2.isEmpty())
        scope.cancel()
    }

    @Test fun badKeyStops() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val engine = object : SpeechEngine { override val name = "x"; override suspend fun recognize(pcm16k: ShortArray, translate: Boolean): ChunkResult = throw BadApiKey("no") }
        val s = session(scope, engine, { 0L }, CopyOnWriteArrayList())
        s.start()
        withTimeout(2000) { while (!s.state.value.stopped) delay(10) }
        assertTrue(s.state.value.status!!.contains("API key"))
        scope.cancel()
    }
}
