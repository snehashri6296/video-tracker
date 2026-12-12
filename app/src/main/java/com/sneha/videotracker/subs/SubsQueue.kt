package com.sneha.videotracker.subs

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sneha.videotracker.VideoTrackerApp
import com.sneha.videotracker.core.SourceFetcher
import com.sneha.videotracker.core.subs.ChunkResult
import com.sneha.videotracker.core.subs.GroqClient
import com.sneha.videotracker.core.subs.Pcm
import com.sneha.videotracker.core.subs.RateLimited
import com.sneha.videotracker.core.subs.Recognizer
import com.sneha.videotracker.core.subs.SubJob
import com.sneha.videotracker.core.subs.SubJobState
import com.sneha.videotracker.core.subs.SubJobStore
import com.sneha.videotracker.core.subs.SubQueueRules
import com.sneha.videotracker.core.subs.SubtitleCue
import com.sneha.videotracker.core.subs.SubtitleGenerator
import com.sneha.videotracker.core.subs.WholeAudio
import com.sneha.videotracker.core.subs.generatedLabel
import com.sneha.videotracker.data.SubCueEntity
import com.sneha.videotracker.data.SubJobEntity
import com.sneha.videotracker.data.TrackerDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException

/** Room-backed store for [SubtitleGenerator]. */
class RoomSubJobStore(private val dao: TrackerDao) : SubJobStore {
    override suspend fun job(key: String) = dao.subJob(key)?.toJob()
    override suspend fun save(j: SubJob) {
        val e = dao.subJob(j.key) ?: return // removed meanwhile: don't resurrect it
        // A cancel/remove from the UI wins over a progress write from the worker
        if (e.state == SubJobState.CANCELLED.name && j.state != SubJobState.QUEUED) throw JobCancelled()
        dao.upsertSubJob(e.copy(state = j.state.name, stage = j.stage, chunksDone = j.chunksDone, chunksTotal = j.chunksTotal, durationMs = j.durationMs,
            language = j.language, error = j.error, etaMs = j.etaMs, translate = j.translate, updatedAt = System.currentTimeMillis()))
    }
    override suspend fun putCues(key: String, chunk: Int, cues: List<SubtitleCue>) {
        dao.deleteSubCuesFrom(key, chunk)
        dao.insertSubCues(cues.map { SubCueEntity(jobKey = key, chunk = chunk, startMs = it.startMs, endMs = it.endMs, text = it.text) })
    }
    override suspend fun cues(key: String) = dao.subCues(key).map { SubtitleCue(it.startMs, it.endMs, it.text) }
}

class JobCancelled : CancellationException("Cancelled")

fun SubJobEntity.toJob() = SubJob(key, runCatching { SubJobState.valueOf(state) }.getOrDefault(SubJobState.FAILED), engine, translate, stage,
    chunksDone, chunksTotal, durationMs, language, error, etaMs)

/** Engine id on a job -> the whisper model (null for Groq). */
fun modelOf(engine: String): WhisperModel? = engine.removePrefix("local:").takeIf { engine.startsWith("local:") }?.let { runCatching { WhisperModel.valueOf(it) }.getOrNull() }
fun engineShort(engine: String) = if (engine == "groq") "Groq" else modelOf(engine)?.short ?: engine

data class GeneratedSubs(val cues: List<SubtitleCue>, val label: String)

/** The "Generate subs" queue: add/cancel/remove/retry jobs and start the background worker. */
object SubsQueue {
    const val WORK = "subs-queue"
    @Volatile var daoOverride: TrackerDao? = null
    /** Tests turn this off (no WorkManager under plain Robolectric). */
    @Volatile var autoStart = true
    fun dao(c: Context): TrackerDao = daoOverride ?: (c.applicationContext as VideoTrackerApp).db.dao()

    suspend fun enqueue(c: Context, key: String, sourceId: Long, videoKey: String, title: String, thumbnail: String?, settings: SubsSettings = SubsPrefs.state.value) {
        val now = System.currentTimeMillis()
        val dao = dao(c)
        dao.deleteSubCues(key)
        dao.upsertSubJob(SubJobEntity(key, sourceId, videoKey, title, thumbnail, SubJobState.QUEUED.name, settings.queueEngine, settings.queueTranslateEffective,
            stage = "Waiting", createdAt = now, updatedAt = now))
        kick(c)
    }

    suspend fun cancel(c: Context, key: String) {
        val dao = dao(c); val e = dao.subJob(key) ?: return
        dao.upsertSubJob(e.copy(state = SubJobState.CANCELLED.name, stage = "Cancelled", etaMs = 0, updatedAt = System.currentTimeMillis()))
    }

    suspend fun remove(c: Context, key: String) { val dao = dao(c); cancel(c, key); dao.deleteSubCues(key); dao.deleteSubJob(key) }

    /** Back to the queue; finished chunks are kept, so it continues where it stopped. */
    suspend fun retry(c: Context, key: String) {
        val dao = dao(c); val e = dao.subJob(key) ?: return
        dao.upsertSubJob(e.copy(state = SubJobState.QUEUED.name, error = null, stage = "Waiting", updatedAt = System.currentTimeMillis()))
        kick(c)
    }

    suspend fun generated(c: Context, key: String): GeneratedSubs? {
        val dao = dao(c); val e = dao.subJob(key)?.takeIf { it.state == SubJobState.READY.name } ?: return null
        val cues = dao.subCues(key).map { SubtitleCue(it.startMs, it.endMs, it.text) }
        return GeneratedSubs(cues, generatedLabel(engineShort(e.engine), e.language, e.translate))
    }

    fun kick(c: Context) {
        if (!autoStart) return
        val req = OneTimeWorkRequestBuilder<SubsWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
            .build()
        runCatching { WorkManager.getInstance(c).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, req) }
    }

    /** At app start: make sure unfinished jobs have a worker (WorkManager also restores it after a reboot). */
    suspend fun resumeIfNeeded(c: Context) { if (dao(c).nextSubJob() != null) kick(c) }
}

/**
 * Works through the queue one video at a time in a foreground service (progress notification). WorkManager holds a
 * wake lock only while this runs and pauses it on low battery (constraint). Killed or rebooted: it starts again and the
 * generator resumes from the first unfinished chunk.
 */
class SubsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val dao get() = SubsQueue.dao(applicationContext)
    private var lastNotify = 0L

    override suspend fun doWork(): Result {
        SubsPrefs.init(applicationContext)
        runCatching { setForeground(info("Preparing subtitles", null, null)) }
        try {
            while (true) {
                val e = dao.nextSubJob() ?: break
                processOne(e)
            }
        } finally { runCatching { WhisperRunner.release() } }
        return Result.success()
    }

    private suspend fun processOne(e: SubJobEntity) {
        val store = RoomSubJobStore(dao)
        try {
            val model = modelOf(e.engine)
            if (model != null) {
                if (!WhisperJni.available) throw IOException(WhisperJni.unavailableReason ?: "Offline subtitles aren't supported on this phone")
                if (model.bigRam && ModelManager.freeRamMb(applicationContext) < model.ramMb)
                    throw IOException(ModelManager.ramWarning(applicationContext, model) ?: "Not enough free memory for ${model.short}")
                if (!ModelManager.isReady(applicationContext, model)) {
                    store.save(e.toJob().copy(state = SubJobState.RUNNING, stage = "Downloading ${model.short} model (${model.sizeLabel})"))
                    notify(e.title, "Downloading ${model.short} model", null)
                    ModelManager.ensure(applicationContext, model)
                }
            }
            store.save(e.toJob().copy(state = SubJobState.RUNNING, stage = "Finding the video stream", error = null))
            val audio = withContext(Dispatchers.IO) { resolveAudio(e.key, e.title) }
            val settings = SubsPrefs.state.value
            val rec: Recognizer = if (model != null) Recognizer { pcm, tr -> WhisperRunner.run(applicationContext, model, pcm, tr) }
                else groqRecognizer(settings.groqKey.ifBlank { throw IOException("Add a Groq API key in Settings > Subtitles, or pick an on-phone model") })
            SubtitleGenerator(store).run(e.key, audio, rec) { j -> notify(e.title, j.stage + (if (j.etaMs > 0) " · " + SubQueueRules.fmtEta(j.etaMs) else ""), j.progress) }
            notifyDone(e.title)
        } catch (c: JobCancelled) {
            // the user cancelled: leave it as CANCELLED
        } catch (c: CancellationException) {
            throw c // stopped by the system: the job stays RUNNING and resumes next run
        } catch (t: Throwable) {
            val msg = when (t) {
                is com.sneha.videotracker.core.BrowserNeeded -> "The site needs a browser check. Open the video in the app once, then Retry."
                is NeedsWifi, is NoModel, is EngineFailed -> t.message
                else -> t.message ?: t.javaClass.simpleName
            }
            dao.subJob(e.key)?.let { cur -> if (cur.state != SubJobState.CANCELLED.name)
                dao.upsertSubJob(cur.copy(state = SubJobState.FAILED.name, error = msg, etaMs = 0, updatedAt = System.currentTimeMillis())) }
        }
    }

    /** The same stream the player would use, with the player's headers and the plugin's UA / rate-limit rules. */
    private suspend fun resolveAudio(pageUrl: String, title: String): WholeAudio {
        val d = SourceFetcher().details(pageUrl, title)
        val s = d.streams.firstOrNull() ?: throw IOException("No playable stream on this page (members-only, DRM or an embed the app can't read)")
        val (headers, ua) = com.sneha.videotracker.ui.playerRequestHeaders(pageUrl, s)
        val src = AudioChunkSource(s.audioUrl ?: s.url, SourceFetcher.playerClient(pageUrl), headers + ("User-Agent" to ua), applicationContext.cacheDir)
        val known = d.durationSeconds?.let { it * 1000 }
        return object : WholeAudio {
            override suspend fun durationMs() = runCatching { src.durationMs() }.getOrNull() ?: known
            override suspend fun read(startMs: Long, endMs: Long) = src.read(startMs, endMs)
        }
    }

    /** Groq, with its 429 back-off; for translation it asks once which language was spoken. */
    private fun groqRecognizer(key: String): Recognizer {
        val client = GroqClient(key)
        var spoken: String? = null
        return Recognizer { pcm, tr ->
            var attempt = 0
            while (true) {
                try {
                    return@Recognizer withContext(Dispatchers.IO) {
                        if (tr && spoken == null) spoken = runCatching { client.recognize(Pcm.wav(pcm.copyOf(minOf(pcm.size, Pcm.RATE * 20))), translate = false).language }.getOrNull() ?: ""
                        val r = client.recognize(Pcm.wav(pcm), tr)
                        if (tr) ChunkResult(r.cues, spoken?.ifBlank { null }) else r
                    }
                } catch (rl: RateLimited) {
                    if (++attempt > 6) throw IOException("Groq keeps rate-limiting; try again later")
                    delay(rl.retryAfterMs.coerceIn(5_000, 120_000))
                }
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }
    }

    private suspend fun notify(title: String, text: String, progress: Float?) {
        val now = System.currentTimeMillis()
        if (now - lastNotify < 1000) return
        lastNotify = now
        runCatching { setForeground(info(title, text, progress)) }
    }

    private fun channel(): String {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Generating subtitles", NotificationManager.IMPORTANCE_LOW))
        return CHANNEL
    }

    private fun info(title: String, text: String?, progress: Float?): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, channel())
            .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Subtitles: $title").setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setProgress(100, ((progress ?: 0f) * 100).toInt(), progress == null)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(NOTIF_ID, n)
    }

    private fun notifyDone(title: String) {
        runCatching {
            val n = NotificationCompat.Builder(applicationContext, channel()).setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Subtitles ready").setContentText(title).setAutoCancel(true).build()
            applicationContext.getSystemService(NotificationManager::class.java).notify(title.hashCode(), n)
        }
    }

    companion object { const val CHANNEL = "subs-queue"; const val NOTIF_ID = 4401 }
}
