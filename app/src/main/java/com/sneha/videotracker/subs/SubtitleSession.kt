package com.sneha.videotracker.subs

import com.sneha.videotracker.core.subs.BadApiKey
import com.sneha.videotracker.core.subs.ChunkPlanner
import com.sneha.videotracker.core.subs.GroqClient
import com.sneha.videotracker.core.subs.RateLimited
import com.sneha.videotracker.core.subs.SubtitleCache
import com.sneha.videotracker.core.subs.SubtitleCue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException

data class SubsState(val cues: List<SubtitleCue> = emptyList(), val status: String? = null, val language: String? = null, val stopped: Boolean = false,
    /** Last finished chunk, e.g. "Chunk 1 done · 3 lines" or "Chunk 1: no speech found". */ val progress: String? = null)

/**
 * Keeps subtitles a few chunks ahead of the playhead: reads ~25 s of audio, sends it to the engine, offsets the cues
 * onto the video timeline, caches them. A seek restarts from the new position; finished chunks come from the cache.
 */
class SubtitleSession(
    private val scope: CoroutineScope,
    private val engine: SpeechEngine,
    private val read: suspend (startMs: Long, endMs: Long) -> ShortArray,
    private val cache: SubtitleCache?,
    private val cacheKey: String,
    private val translate: Boolean,
    private val position: () -> Long,
    private val duration: () -> Long?,
    private val ahead: Int = MAX_AHEAD,
    private val clock: suspend (Long) -> Unit = { delay(it) },
) {
    private val _state = MutableStateFlow(SubsState())
    val state: StateFlow<SubsState> = _state
    private val done = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    private val cues = mutableListOf<SubtitleCue>()
    private var job: Job? = null
    private var detectedOnce = false

    init {
        cache?.load(cacheKey)?.let { e ->
            done += e.doneChunks; cues += e.cues
            _state.value = SubsState(cues.sortedBy { it.startMs }, null, e.language)
            detectedOnce = e.language != null
        }
    }

    fun start() {
        val old = job; old?.cancel(); _state.value = _state.value.copy(status = null, stopped = false)
        // the new run waits for the old one to finish, so two recognitions never overlap
        job = scope.launch(CoroutineExceptionHandler { _, e -> _state.value = _state.value.copy(status = "Subtitles stopped: ${e.message}", stopped = true) }) { old?.join(); loop() }
    }
    companion object { /** Chunks queued past the one under the playhead (each ~25 s). Kept small so work never piles up. */ const val MAX_AHEAD = 2 }
    fun onSeek() = start()
    fun stop() { job?.cancel(); job = null }

    /** Next chunk to work on: the one under the playhead, then up to [ahead] after it. */
    internal fun nextChunk(): Int? {
        val cur = ChunkPlanner.chunkIndexFor(position())
        return (cur..cur + ahead).firstOrNull { it !in done && ChunkPlanner.chunkRange(it, duration()) != null }
    }

    private suspend fun loop() {
        var failures = 0
        while (currentCoroutineContext().isActive) {
            val i = nextChunk()
            if (i == null) { setStatus(null); clock(1000); continue }
            val range = ChunkPlanner.chunkRange(i, duration())
            if (range == null) { clock(1000); continue }
            val current = i == ChunkPlanner.chunkIndexFor(position())
            val t0 = System.currentTimeMillis()
            try {
                if (current) setStatus("Subtitles catching up… reading audio")
                val pcm = read(range.first, range.last + 1)
                if (current) setStatus("Subtitles catching up… recognising speech (${engine.name})")
                if (pcm.size < 1600) { markDone(i, emptyList(), null); _state.value = _state.value.copy(progress = "Chunk ${i + 1}: no audio read"); continue } // < 0.1 s: silence/end
                val r = engine.recognize(pcm, translate)
                // Groq's translation answers in English, so ask once which language was spoken (cheap turbo transcription)
                val groq = engine as? GroqEngine
                if (!detectedOnce && translate && groq != null) runCatching { groq.detectLanguage(pcm) }.getOrNull()?.let { l: String ->
                    detectedOnce = true; _state.value = _state.value.copy(language = GroqClient.languageLabel(l))
                }
                val lang = r.language?.takeUnless { translate && engine is GroqEngine && it.equals("english", true) && !detectedOnce }
                val placed = ChunkPlanner.offsetCues(r.cues, range.first, range.last + 1)
                markDone(i, placed, lang)
                val lines = placed.size
                _state.value = _state.value.copy(progress = "Chunk ${i + 1} (${ChunkPlanner.fmt(range.first)}–${ChunkPlanner.fmt(range.last + 1)}) " +
                    (if (lines == 0) "done: no speech found" else "done · $lines line${if (lines == 1) "" else "s"}") +
                    " · took ${"%.1f".format(java.util.Locale.US, (System.currentTimeMillis() - t0) / 1000.0)} s")
                failures = 0
                if (_state.value.status?.startsWith("Subtitles catching up") == true || _state.value.status?.startsWith("No network") == true || _state.value.status?.startsWith("Groq is busy") == true) setStatus(null)
            } catch (e: CancellationException) { throw e
            } catch (e: RateLimited) {
                setStatus("Groq is busy (rate limit), retrying in ${(e.retryAfterMs + 999) / 1000}s"); clock(e.retryAfterMs)
            } catch (e: BadApiKey) {
                _state.value = _state.value.copy(status = "Groq rejected the API key. Check it in Settings > Subtitles.", stopped = true); return
            } catch (e: EngineFailed) {
                _state.value = _state.value.copy(status = "Subtitles stopped: ${e.message}", stopped = true); return
            } catch (e: NoModel) {
                _state.value = _state.value.copy(status = "NO_MODEL", stopped = true); return
            } catch (e: NeedsWifi) {
                setStatus(e.message); clock(15_000)
            } catch (e: java.net.UnknownHostException) {
                setStatus("No network, subtitles paused"); clock(5000)
            } catch (e: IOException) {
                failures++
                if (failures >= 3) { setStatus("Subtitles skipped a part (${e.message})"); markDone(i, emptyList(), null); failures = 0 }
                else clock(2000L * failures)
            } catch (e: Throwable) { // incl. Errors (OutOfMemory, UnsatisfiedLink): stop subtitles, never take the app down
                com.sneha.videotracker.CrashLog.note("Subtitles stopped", e)
                _state.value = _state.value.copy(status = "Subtitles stopped: ${e.message ?: e.javaClass.simpleName}", stopped = true); return
            }
        }
    }

    private fun markDone(i: Int, newCues: List<SubtitleCue>, language: String?) {
        synchronized(cues) {
            done += i
            cues.removeAll { ChunkPlanner.chunkIndexFor(it.startMs) == i }
            cues += newCues
            val sorted = cues.sortedBy { it.startMs }
            val lang = language?.let { GroqClient.languageLabel(it) } ?: _state.value.language
            if (language != null) detectedOnce = true
            _state.value = _state.value.copy(cues = sorted, language = lang)
            cache?.save(cacheKey, SubtitleCache.Entry(lang, done.toSet(), sorted))
        }
    }

    private fun setStatus(s: String?) { if (_state.value.status != s) _state.value = _state.value.copy(status = s) }
}
