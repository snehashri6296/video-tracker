package com.sneha.videotracker.subs

import com.sneha.videotracker.core.subs.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** v4.3: the queue stays at most 2 chunks ahead, stale work after a seek is dropped, and engine failures stop subtitles with a message. */
class SubtitleQueueTest {
    private fun session(scope: CoroutineScope, engine: SpeechEngine, pos: () -> Long, reads: MutableList<Long>) =
        SubtitleSession(scope, engine, { s, _ -> reads += s; ShortArray(16_000) { (s / 25_000).toInt().toShort() } }, null, "k", true, pos, { 600_000L }, clock = { delay(5) })

    private class Echo(val delayMs: Long = 0) : SpeechEngine {
        override val name = "echo"; val active = AtomicInteger(); var peak = 0
        override suspend fun recognize(pcm16k: ShortArray, translate: Boolean): ChunkResult {
            val a = active.incrementAndGet(); synchronized(this) { peak = maxOf(peak, a) }
            try { if (delayMs > 0) delay(delayMs); return ChunkResult(listOf(SubtitleCue(0, 1000, "chunk ${pcm16k[0]}")), "es") } finally { active.decrementAndGet() }
        }
    }

    @Test fun queueCappedAtTwoAhead() = runBlocking {
        assertEquals(2, SubtitleSession.MAX_AHEAD)
        val reads = CopyOnWriteArrayList<Long>(); val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val s = session(scope, Echo(), { 12_000L }, reads)
        s.start()
        withTimeout(3000) { while (s.state.value.cues.size < 3) delay(10) }
        delay(200)
        assertEquals("only the current chunk and 2 ahead", listOf(10_000L, 35_000L, 60_000L), reads.toList())
        s.stop(); scope.cancel()
    }

    @Test fun staleChunkDroppedAfterSeekAndNeverTwoAtOnce() = runBlocking {
        var pos = 0L
        val reads = CopyOnWriteArrayList<Long>(); val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val e = Echo(delayMs = 300)
        val s = session(scope, e, { pos }, reads)
        s.start(); delay(100)        // chunk 0 is being recognised
        pos = 300_000; s.onSeek()     // jump to chunk 12
        withTimeout(5000) { while (s.state.value.cues.isEmpty()) delay(10) }
        assertEquals("first cue comes from the new position, the old chunk was dropped", 285_000L, s.state.value.cues.first().startMs)
        assertTrue(s.state.value.cues.none { it.startMs < 285_000 })
        assertEquals("one recognition at a time", 1, e.peak)
        s.stop(); scope.cancel()
    }

    @Test fun engineFailureStopsWithMessage() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val failing = object : SpeechEngine { override val name = "x"; override suspend fun recognize(pcm16k: ShortArray, translate: Boolean): ChunkResult = throw EngineFailed("The Tiny model file was damaged and was removed. Download it again.") }
        val s = session(scope, failing, { 0L }, CopyOnWriteArrayList())
        s.start()
        withTimeout(2000) { while (!s.state.value.stopped) delay(10) }
        assertEquals("Subtitles stopped: The Tiny model file was damaged and was removed. Download it again.", s.state.value.status)
        scope.cancel()
    }

    @Test fun unexpectedErrorsNeverEscape() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val boom = object : SpeechEngine { override val name = "x"; override suspend fun recognize(pcm16k: ShortArray, translate: Boolean): ChunkResult = throw UnsatisfiedLinkError("dlopen failed") }
        val s = session(scope, boom, { 0L }, CopyOnWriteArrayList())
        s.start()
        withTimeout(2000) { while (!s.state.value.stopped) delay(10) }
        assertTrue(s.state.value.status!!.contains("dlopen failed"))
        assertTrue("scope still alive", scope.isActive)
        scope.cancel()
    }

    @Test fun floatPcmDecoded() {
        val bb = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(0.5f).putFloat(-1f)
        assertArrayEquals(shortArrayOf(16383, -32767), Pcm.floatBytesToShorts(bb.array()))
    }
}
