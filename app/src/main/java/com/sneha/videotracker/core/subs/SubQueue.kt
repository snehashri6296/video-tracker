package com.sneha.videotracker.core.subs

import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Lifecycle of one "Generate subs" job. */
enum class SubJobState { QUEUED, RUNNING, READY, FAILED, CANCELLED;
    val active get() = this == QUEUED || this == RUNNING
}

/** What a tap on the card's subtitles icon does. */
enum class SubTap { ENQUEUE, MENU }

/** One job as the generator sees it (the Room row maps 1:1). */
data class SubJob(
    val key: String,
    val state: SubJobState,
    val engine: String,
    val translate: Boolean,
    val stage: String = "",
    val chunksDone: Int = 0,
    val chunksTotal: Int = 0,
    val durationMs: Long = 0,
    val language: String? = null,
    val error: String? = null,
    val etaMs: Long = 0,
) {
    /** 0..1, or null while the length isn't known yet. */
    val progress: Float? get() = when {
        state == SubJobState.READY -> 1f
        chunksTotal > 0 -> (chunksDone.toFloat() / chunksTotal).coerceIn(0f, 1f)
        else -> null
    }
}

/** The queue's rules, kept apart from Android so they can be unit tested. */
object SubQueueRules {
    /** Whole-file chunks: whisper's own 30 s window for the phone; ~5 min (9.6 MB WAV, far under Groq's 25 MB) for Groq. */
    const val LOCAL_CHUNK_MS = 30_000L
    const val GROQ_CHUNK_MS = 300_000L
    fun chunkMs(engine: String) = if (engine == "groq") GROQ_CHUNK_MS else LOCAL_CHUNK_MS
    fun chunkCount(durationMs: Long, chunkMs: Long) = if (durationMs <= 0) 0 else ((durationMs + chunkMs - 1) / chunkMs).toInt()
    fun range(i: Int, chunkMs: Long, durationMs: Long): LongRange {
        val s = i * chunkMs
        val e = if (durationMs > 0) minOf(s + chunkMs, durationMs) else s + chunkMs
        return s until e
    }

    fun tap(state: SubJobState?): SubTap = if (state == null || state == SubJobState.CANCELLED) SubTap.ENQUEUE else SubTap.MENU

    private val allowed = mapOf(
        SubJobState.QUEUED to setOf(SubJobState.RUNNING, SubJobState.CANCELLED),
        SubJobState.RUNNING to setOf(SubJobState.READY, SubJobState.FAILED, SubJobState.CANCELLED, SubJobState.QUEUED),
        SubJobState.FAILED to setOf(SubJobState.QUEUED, SubJobState.CANCELLED),
        SubJobState.READY to setOf(SubJobState.QUEUED, SubJobState.CANCELLED),
        SubJobState.CANCELLED to setOf(SubJobState.QUEUED),
    )
    fun canMove(from: SubJobState, to: SubJobState) = to in allowed.getValue(from)
    fun move(j: SubJob, to: SubJobState): SubJob {
        require(canMove(j.state, to)) { "Can't go from ${j.state} to $to" }
        return j.copy(state = to)
    }

    /** ETA from the average time per finished chunk in this run (ms), null until one chunk has finished. */
    fun eta(msPerChunk: Long?, remainingChunks: Int): Long? = msPerChunk?.let { it * remainingChunks.coerceAtLeast(0) }
    fun fmtEta(ms: Long): String {
        val m = (ms + 59_999) / 60_000
        return if (m < 60) "~$m min left" else "~${m / 60} h ${m % 60} min left"
    }
    fun stageRecognising(i: Int, total: Int) = if (total > 0) "Recognising chunk ${i + 1} of $total" else "Recognising chunk ${i + 1}"
    fun stageReading(i: Int, total: Int) = if (total > 0) "Downloading audio (chunk ${i + 1} of $total)" else "Downloading audio (chunk ${i + 1})"
}

/** Persistence the generator needs; Room in the app, a map in tests. */
interface SubJobStore {
    suspend fun job(key: String): SubJob?
    suspend fun save(j: SubJob)
    /** Replaces chunk [chunk]'s cues (so a chunk redone after a kill never doubles up). */
    suspend fun putCues(key: String, chunk: Int, cues: List<SubtitleCue>)
    suspend fun cues(key: String): List<SubtitleCue>
}

interface WholeAudio {
    suspend fun durationMs(): Long?
    suspend fun read(startMs: Long, endMs: Long): ShortArray
}

fun interface Recognizer { suspend fun recognize(pcm16k: ShortArray, translate: Boolean): ChunkResult }

/**
 * Runs one job over the whole file, chunk by chunk, writing cues and progress after every chunk so a killed
 * process resumes at the first unfinished chunk. Throws on failure (the caller marks the job FAILED).
 */
class SubtitleGenerator(private val store: SubJobStore, private val clock: () -> Long = System::currentTimeMillis) {
    suspend fun run(key: String, audio: WholeAudio, engine: Recognizer, onProgress: suspend (SubJob) -> Unit = {}): SubJob {
        var j = store.job(key) ?: error("No such job")
        if (j.state == SubJobState.QUEUED) j = SubQueueRules.move(j, SubJobState.RUNNING)
        val chunkMs = SubQueueRules.chunkMs(j.engine)
        if (j.durationMs <= 0) {
            j = j.copy(stage = "Reading video length", error = null); store.save(j); onProgress(j)
            val d = audio.durationMs() ?: 0L
            j = j.copy(durationMs = d, chunksTotal = SubQueueRules.chunkCount(d, chunkMs))
        }
        store.save(j.copy(error = null)); onProgress(j)
        val started = clock(); var finishedThisRun = 0
        var i = j.chunksDone
        while (j.chunksTotal == 0 || i < j.chunksTotal) {
            coroutineContext.ensureActive()
            val r = SubQueueRules.range(i, chunkMs, j.durationMs)
            j = j.copy(stage = SubQueueRules.stageReading(i, j.chunksTotal)); store.save(j); onProgress(j)
            val pcm = audio.read(r.first, r.last + 1)
            if (pcm.isEmpty() && j.chunksTotal == 0) break // unknown length: the stream ran out
            coroutineContext.ensureActive()
            j = j.copy(stage = SubQueueRules.stageRecognising(i, j.chunksTotal)); store.save(j); onProgress(j)
            val res = if (pcm.size < Pcm.RATE / 4) ChunkResult(emptyList(), null) else engine.recognize(pcm, j.translate)
            coroutineContext.ensureActive()
            store.putCues(key, i, ChunkPlanner.offsetCues(res.cues, r.first, r.last + 1))
            finishedThisRun++; i++
            val per = (clock() - started) / finishedThisRun
            j = j.copy(chunksDone = i, language = j.language ?: res.language?.let { GroqClient.languageLabel(it) ?: it },
                etaMs = SubQueueRules.eta(per, j.chunksTotal - i) ?: 0)
            store.save(j); onProgress(j)
        }
        j = SubQueueRules.move(j, SubJobState.READY).copy(stage = "Done", etaMs = 0, chunksTotal = maxOf(j.chunksTotal, i), chunksDone = i)
        store.save(j); onProgress(j)
        return j
    }
}

/** The generated track's label in the CC menu. */
fun generatedLabel(modelShort: String, language: String?, translate: Boolean): String {
    val lang = when {
        translate && language != null && !language.equals("english", true) -> "$language → English"
        translate -> "English"
        else -> language ?: "original language"
    }
    return "Generated ($modelShort, $lang)"
}
