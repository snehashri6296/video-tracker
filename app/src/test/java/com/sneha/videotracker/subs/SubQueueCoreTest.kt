package com.sneha.videotracker.subs

import com.sneha.videotracker.core.subs.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** The "Generate subs" queue without Android: state machine, chunking, resume, progress. */
class SubQueueCoreTest {
    class MapStore : SubJobStore {
        val jobs = linkedMapOf<String, SubJob>()
        val cueMap = sortedMapOf<Int, List<SubtitleCue>>()
        var cancelled = false
        override suspend fun job(key: String) = jobs[key]
        override suspend fun save(j: SubJob) { if (cancelled) throw JobCancelled(); jobs[j.key] = j }
        override suspend fun putCues(key: String, chunk: Int, cues: List<SubtitleCue>) { cueMap.keys.removeAll { it >= chunk }; cueMap[chunk] = cues }
        override suspend fun cues(key: String) = cueMap.values.flatten()
    }
    class FakeAudio(private val dur: Long?) : WholeAudio {
        val reads = mutableListOf<LongRange>()
        override suspend fun durationMs() = dur
        override suspend fun read(startMs: Long, endMs: Long): ShortArray {
            reads += startMs until endMs
            val d = dur ?: 95_000L
            if (startMs >= d) return ShortArray(0)
            return ShortArray(((minOf(endMs, d) - startMs) * 16).toInt()) { 1000 }
        }
    }
    /** One cue per chunk, "line N", 1 s..3 s inside the chunk; optionally dies on a chunk the first time. */
    class FakeEngine(var dieAt: Int = -1) : Recognizer {
        var calls = 0
        override suspend fun recognize(pcm16k: ShortArray, translate: Boolean): ChunkResult {
            val n = calls++
            if (n == dieAt) { dieAt = -1; throw IllegalStateException("process killed") }
            return ChunkResult(listOf(SubtitleCue(1000, 3000, "line")), "es")
        }
    }

    private fun job(engine: String = "local:SMALL_Q5") = SubJob("https://v/1", SubJobState.QUEUED, engine, translate = true)

    @Test fun stateMachine() {
        assertEquals(SubTap.ENQUEUE, SubQueueRules.tap(null))
        assertEquals(SubTap.ENQUEUE, SubQueueRules.tap(SubJobState.CANCELLED))
        for (s in listOf(SubJobState.QUEUED, SubJobState.RUNNING, SubJobState.READY, SubJobState.FAILED)) assertEquals(SubTap.MENU, SubQueueRules.tap(s))
        assertTrue(SubQueueRules.canMove(SubJobState.QUEUED, SubJobState.RUNNING))
        assertTrue(SubQueueRules.canMove(SubJobState.RUNNING, SubJobState.READY))
        assertTrue(SubQueueRules.canMove(SubJobState.FAILED, SubJobState.QUEUED)) // Retry
        assertTrue(SubQueueRules.canMove(SubJobState.RUNNING, SubJobState.CANCELLED))
        assertFalse(SubQueueRules.canMove(SubJobState.QUEUED, SubJobState.READY))
        assertFalse(SubQueueRules.canMove(SubJobState.READY, SubJobState.RUNNING))
        assertThrows(IllegalArgumentException::class.java) { SubQueueRules.move(job(), SubJobState.READY) }
        assertTrue(SubJobState.QUEUED.active && SubJobState.RUNNING.active && !SubJobState.READY.active)
    }

    @Test fun chunking() {
        assertEquals(30_000L, SubQueueRules.chunkMs("local:MEDIUM_Q5"))
        assertEquals(300_000L, SubQueueRules.chunkMs("groq"))
        // 5 min of 16 kHz mono 16-bit WAV stays far under Groq's 25 MB upload limit
        assertTrue(Pcm.wav(ShortArray((SubQueueRules.GROQ_CHUNK_MS / 1000 * Pcm.RATE).toInt())).size < 25 * 1024 * 1024)
        assertEquals(4, SubQueueRules.chunkCount(95_000, 30_000))
        assertEquals(3, SubQueueRules.chunkCount(90_000, 30_000))
        assertEquals(90_000L until 95_000L, SubQueueRules.range(3, 30_000, 95_000))
        assertEquals("~2 min left", SubQueueRules.fmtEta(90_000))
        assertEquals("~1 h 30 min left", SubQueueRules.fmtEta(90 * 60_000L))
        assertEquals(null, SubQueueRules.eta(null, 3))
        assertEquals(30_000L, SubQueueRules.eta(10_000, 3))
    }

    @Test fun wholeFileRunPersistsEveryChunkAndReportsProgress() = runBlocking<Unit> {
        val store = MapStore(); store.jobs["https://v/1"] = job()
        var t = 0L
        val progress = mutableListOf<SubJob>()
        val done = SubtitleGenerator(store) { t += 5_000; t }.run("https://v/1", FakeAudio(95_000), FakeEngine()) { progress += it }
        assertEquals(SubJobState.READY, done.state)
        assertEquals(4, done.chunksDone); assertEquals(4, done.chunksTotal)
        assertEquals("Spanish", done.language)
        assertEquals(1f, done.progress)
        // cues placed on the video timeline, one per chunk
        assertEquals(listOf(1000L, 31_000L, 61_000L, 91_000L), store.cues("x").map { it.startMs })
        // stages and monotonic progress were reported
        assertTrue(progress.any { it.stage == "Recognising chunk 2 of 4" })
        assertTrue(progress.any { it.stage == "Downloading audio (chunk 1 of 4)" })
        val dones = progress.map { it.chunksDone }; assertEquals(dones.sorted(), dones)
        assertTrue("ETA known after the first chunk", progress.any { it.chunksDone in 1..3 && it.etaMs > 0 })
        assertEquals("Done", done.stage)
    }

    @Test fun resumesAfterProcessDeathWithoutRedoingOrDoublingChunks() = runBlocking<Unit> {
        val store = MapStore(); store.jobs["https://v/1"] = job()
        val engine = FakeEngine(dieAt = 2)
        val audio = FakeAudio(95_000)
        assertThrows(IllegalStateException::class.java) { runBlocking { SubtitleGenerator(store).run("https://v/1", audio, engine) } }
        val mid = store.jobs.getValue("https://v/1")
        assertEquals(SubJobState.RUNNING, mid.state) // left RUNNING: picked up first on the next start
        assertEquals(2, mid.chunksDone)
        assertEquals(2, store.cues("x").size)
        // "new process": a fresh generator over the same store
        audio.reads.clear()
        val done = SubtitleGenerator(store).run("https://v/1", audio, engine)
        assertEquals(SubJobState.READY, done.state)
        assertEquals(60_000L, audio.reads.first().first) // started at chunk 2, not 0
        assertEquals(4, store.cues("x").size)
        assertEquals(listOf(1000L, 31_000L, 61_000L, 91_000L), store.cues("x").map { it.startMs })
    }

    @Test fun unknownLengthRunsUntilAudioEnds() = runBlocking<Unit> {
        val store = MapStore(); store.jobs["k"] = job().copy(key = "k")
        val done = SubtitleGenerator(store).run("k", FakeAudio(null), FakeEngine())
        assertEquals(SubJobState.READY, done.state)
        assertEquals(4, done.chunksDone)
    }

    @Test fun cancelStopsAtNextSave() = runBlocking<Unit> {
        val store = MapStore(); store.jobs["https://v/1"] = job()
        val engine = object : Recognizer {
            override suspend fun recognize(pcm16k: ShortArray, translate: Boolean): ChunkResult { store.cancelled = true; return ChunkResult(emptyList(), null) }
        }
        assertThrows(JobCancelled::class.java) { runBlocking { SubtitleGenerator(store).run("https://v/1", FakeAudio(95_000), engine) } }
        Unit
    }

    @Test fun labelsAndModels() {
        assertEquals("Generated (Small, Spanish → English)", generatedLabel("Small", "Spanish", true))
        assertEquals("Generated (Turbo, Spanish)", generatedLabel("Turbo", "Spanish", false))
        assertFalse(WhisperModel.TURBO_Q5.canTranslate)
        assertTrue(WhisperModel.LARGE_Q5.canTranslate && WhisperModel.MEDIUM_Q5.canTranslate)
        assertEquals(1_081_140_203L, WhisperModel.LARGE_Q5.bytes)
        assertTrue(WhisperModel.entries.filter { it.live }.none { it.bigRam })
        assertTrue(WhisperModel.LARGE_Q5.bigRam && WhisperModel.MEDIUM_Q5.bigRam)
        assertEquals("1.08 GB", WhisperModel.LARGE_Q5.sizeLabel)
        // speeds are ordered by model size, Large slowest
        val r = WhisperModel.entries.map { it.rtfPhone }
        assertEquals(WhisperModel.LARGE_Q5, WhisperModel.entries.maxBy { it.rtfPhone })
        assertTrue(r[0] < r[1] && r[1] < r[2] && r[2] < r[3])
        // Turbo jobs are transcripts even when translate is on; Groq still translates
        val s = SubsSettings(queueModel = WhisperModel.TURBO_Q5, queueTranslate = true)
        assertFalse(s.queueTranslateEffective)
        assertTrue(SubsSettings(queueModel = WhisperModel.MEDIUM_Q5).queueTranslateEffective)
        assertEquals("groq", SubsSettings(queueGroq = true, groqKey = "k").queueEngine)
        assertEquals("local:SMALL_Q5", SubsSettings(queueGroq = true, groqKey = "").queueEngine)
        assertEquals(WhisperModel.MEDIUM_Q5, modelOf("local:MEDIUM_Q5")); assertNull(modelOf("groq"))
        assertFalse(SubsSettings(groqKey = "secret-key").toString().contains("secret"))
    }
}
