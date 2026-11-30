package com.sneha.videotracker.core.ytdlp

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File

/**
 * Thin wrapper over youtubedl-android (yt-dlp + Python + FFmpeg bundled). Every request is anonymous: no cookies,
 * no login, no config files, single video. Downloads always pass through [DownloadPolicy] first.
 */
object Ytdlp {
    class Probe(val info: JSONObject, val decision: DownloadPolicy.Decision, val infoFile: File) {
        val title: String get() = DownloadPolicy.entry(info).optString("title")
        val thumbnail: String? get() = DownloadPolicy.entry(info).optString("thumbnail").ifBlank { null }
    }

    @Volatile private var ready = false

    @Synchronized fun init(context: Context) {
        if (ready) return
        YoutubeDL.getInstance().init(context.applicationContext)
        FFmpeg.getInstance().init(context.applicationContext)
        ready = true
    }

    private fun anonymous(r: YoutubeDLRequest) = r
        .addOption("--ignore-config")
        .addOption("--no-cookies")
        .addOption("--no-cookies-from-browser")
        .addOption("--no-playlist")
        .addOption("--no-mtime")

    /** Reads the page's metadata (yt-dlp -J) and applies the download rule. */
    fun probe(context: Context, url: String): Probe {
        init(context)
        val req = anonymous(YoutubeDLRequest(url)).addOption("-J").addOption("--playlist-items", "1")
        val out = YoutubeDL.getInstance().execute(req).out
        val raw = JSONObject(out)
        val info = DownloadPolicy.entry(raw)
        val f = File(context.cacheDir, "ytdlp-info-${System.nanoTime()}.json").apply { writeText(info.toString()) }
        return Probe(info, DownloadPolicy.check(info), f)
    }

    fun outputDir(context: Context): File =
        File(context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES) ?: context.filesDir, "VideoTracker").apply { mkdirs() }

    /**
     * Downloads exactly the probed video ([Probe.infoFile], so it can't change between check and download) with a
     * permitted option. Returns the saved file.
     */
    fun download(context: Context, probe: Probe, option: DownloadPolicy.Option, baseName: String, processId: String,
                 progress: (Float, Long, String) -> Unit): File {
        // The rule is re-checked here so no caller can skip it
        val decision = DownloadPolicy.check(probe.info)
        require(decision.allowed) { decision.message }
        require(decision.options.any { it.selector == option.selector }) { "That format isn't one of the permitted ones." }
        init(context)
        val dir = outputDir(context)
        val req = anonymous(YoutubeDLRequest(emptyList<String>()))
            .addOption("--load-info-json", probe.infoFile.absolutePath)
            .addOption("-f", option.selector)
            .addOption("--merge-output-format", "mp4")
            .addOption("--newline")
            .addOption("-o", File(dir, "$baseName.%(ext)s").absolutePath)
        YoutubeDL.getInstance().execute(req, processId) { p, eta, line -> progress(p, eta, line) }
        return dir.listFiles { f -> f.name.startsWith("$baseName.") && !f.name.endsWith(".part") && !f.name.endsWith(".ytdl") && !Regex("""^\Q$baseName\E\.f\d+\.""").containsMatchIn(f.name) }
            ?.maxByOrNull { it.length() } ?: error("yt-dlp finished but no file was saved")
    }

    fun cancel(processId: String) = runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }

    /** Updates the bundled yt-dlp to the latest stable release. Returns a message for the user. */
    fun update(context: Context): String {
        init(context)
        val st = YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE)
        val v = YoutubeDL.getInstance().versionName(context.applicationContext) ?: YoutubeDL.getInstance().version(context.applicationContext)
        return if (st == YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE) "yt-dlp is up to date ($v)" else "yt-dlp updated to $v"
    }

    fun version(context: Context): String? = runCatching { init(context); YoutubeDL.getInstance().version(context.applicationContext) }.getOrNull()
}
