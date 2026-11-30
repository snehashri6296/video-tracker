package com.sneha.videotracker.core.ytdlp

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** Running yt-dlp downloads (app-wide, survive leaving the screen). Ids are negative to never clash with DownloadManager ids. */
object YtdlpJobs {
    data class Job(val percent: Float = 0f, val etaSec: Long = -1, val running: Boolean = true, val error: String? = null)

    val jobs = MutableStateFlow<Map<Long, Job>>(emptyMap())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun baseName(id: Long) = "yt${-id}"
    fun processId(id: Long) = "vt-dl-${-id}"

    fun fileFor(context: Context, id: Long): File? =
        Ytdlp.outputDir(context).listFiles { f -> f.name.startsWith(baseName(id) + ".") && !f.name.endsWith(".part") && !f.name.endsWith(".ytdl") &&
            !Regex("""\.f\d+\.""").containsMatchIn(f.name) }?.maxByOrNull { it.length() }

    fun start(context: Context, id: Long, probe: Ytdlp.Probe, option: DownloadPolicy.Option, onDone: (String?) -> Unit) {
        jobs.update { it + (id to Job()) }
        scope.launch {
            val err = try {
                Ytdlp.download(context, probe, option, baseName(id), processId(id)) { p, eta, _ ->
                    jobs.update { m -> m + (id to Job(p.coerceIn(0f, 100f), eta)) }
                }
                null
            } catch (e: Throwable) {
                e.message?.lineSequence()?.lastOrNull { it.contains("ERROR") }?.trim() ?: e.message ?: e.javaClass.simpleName
            } finally { runCatching { probe.infoFile.delete() } }
            jobs.update { m -> m + (id to Job(if (err == null) 100f else 0f, -1, false, err)) }
            onDone(err)
        }
    }

    fun cancelAndDelete(context: Context, id: Long) {
        Ytdlp.cancel(processId(id))
        Ytdlp.outputDir(context).listFiles { f -> f.name.startsWith(baseName(id) + ".") }?.forEach { it.delete() }
        jobs.update { it - id }
    }
}
