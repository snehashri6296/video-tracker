package com.sneha.videotracker.subs

import android.content.Context
import com.sneha.videotracker.core.subs.ChunkResult
import com.sneha.videotracker.core.subs.GroqClient
import com.sneha.videotracker.core.subs.Pcm
import com.sneha.videotracker.core.subs.SubtitleCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/** Speech to subtitles for one 16 kHz mono chunk. */
interface SpeechEngine {
    val name: String
    suspend fun recognize(pcm16k: ShortArray, translate: Boolean): ChunkResult
}

class GroqEngine(key: String) : SpeechEngine {
    override val name = "Groq"
    private val client = GroqClient(key)
    override suspend fun recognize(pcm16k: ShortArray, translate: Boolean) = withContext(Dispatchers.IO) {
        client.recognize(Pcm.wav(pcm16k), translate)
    }
    suspend fun detectLanguage(pcm16k: ShortArray): String? = withContext(Dispatchers.IO) {
        client.recognize(Pcm.wav(pcm16k.copyOf(minOf(pcm16k.size, Pcm.RATE * 10))), translate = false).language
    }
}

/**
 * Multilingual whisper.cpp models (5-bit quantized, the practical size for phones), downloaded on demand; none ship in the APK.
 * [live]: fast enough for live subtitles. [ramMb]: rough peak memory while running (model + whisper buffers + decode).
 * [rtfPhone]: estimated seconds of work per second of audio on a Snapdragon 865 (4 big cores), from box ratios; see README.
 */
enum class WhisperModel(val label: String, val file: String, val bytes: Long, val sha256: String, val short: String,
                        val live: Boolean, val canTranslate: Boolean, val ramMb: Int, val rtfPhone: Double, val note: String = "") {
    TINY_Q5("Tiny (fastest, roughest)", "ggml-tiny-q5_1.bin", 32_152_673, "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7", "Tiny", true, true, 200, RTF_TINY),
    BASE_Q5("Base (good balance)", "ggml-base-q5_1.bin", 59_707_625, "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898", "Base", true, true, 250, RTF_BASE),
    SMALL_Q5("Small (accurate, slower)", "ggml-small-q5_1.bin", 190_085_487, "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb", "Small", true, true, 400, RTF_SMALL),
    MEDIUM_Q5("Medium (best for translating to English)", "ggml-medium-q5_0.bin", 539_212_467, "19fea4b380c3a618ec4723c3eef2eb785ffba0d0538cf43f8f235e7b3b34220f", "Medium", false, true, 850, RTF_MEDIUM,
        "Recommended for translate-to-English. Needs ~0.9 GB free RAM; close other apps."),
    TURBO_Q5("Large-v3 Turbo (original language only / weak translation)", "ggml-large-v3-turbo-q5_0.bin", 574_041_195, "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2", "Turbo", false, false, 900, RTF_TURBO,
        "Transcribes in the spoken language; it was trained without translation, so Translate is turned off for it. Needs ~1 GB free RAM."),
    LARGE_Q5("Large-v3 (best accuracy, translates, very slow)", "ggml-large-v3-q5_0.bin", 1_081_140_203, "d75795ecff3f83b5faa89d1900604ad8c780abd5739fae406de19f23ecd98ad1", "Large-v3", false, true, 1700, RTF_LARGE,
        "Needs ~1.7 GB free RAM; on an 8 GB phone close other apps first. Expect hours for a long video.");
    val url get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$file"
    val sizeLabel get() = if (bytes >= 1_000_000_000) "%.2f GB".format(bytes / 1e9) else "%.0f MB".format(bytes / 1_000_000.0)
    /** Estimated time to process [audioMs] of audio on the phone. */
    fun estimateMs(audioMs: Long) = (audioMs * rtfPhone).toLong()
    val speedLabel get() = "~%.0f min per 10 min of video".format(rtfPhone * 10).let { if (rtfPhone < 0.1) "~1 min per 10 min of video" else it }
    val bigRam get() = ramMb >= 800
}

/** Box-measured ratios scaled to the phone (see tools/whisper-harness/README.md). */
const val RTF_TINY = 0.18
const val RTF_BASE = 0.35
const val RTF_SMALL = 1.2
const val RTF_MEDIUM = 4.2
const val RTF_TURBO = 5.0
const val RTF_LARGE = 8.0

class NeedsWifi : IOException("Waiting for Wi-Fi to download the speech model (Settings > Subtitles allows mobile data)")
class NoModel : IOException("Pick an offline speech model first")

/** whisper.cpp through JNI (arm64-v8a only). */
object WhisperJni {
    @JvmStatic external fun init(path: String): Long
    @JvmStatic external fun full(ctx: Long, samples: FloatArray, translate: Boolean, threads: Int): Array<String>?
    @JvmStatic external fun free(ctx: Long)

    @Volatile var unavailableReason: String? = null
    /** The native library is built for ARMv8.2 + dot-product + fp16 (no i8mm/SVE); load it only on CPUs that have those. */
    val available: Boolean by lazy {
        val cpu = runCatching { File("/proc/cpuinfo").readText() }.getOrDefault("")
        when {
            !android.os.Build.SUPPORTED_ABIS.contains("arm64-v8a") -> { unavailableReason = "Offline subtitles need a 64-bit ARM phone"; false }
            !cpu.contains("asimddp") || !cpu.contains("asimdhp") -> { unavailableReason = "This phone's CPU lacks the dot-product/fp16 instructions offline subtitles need"; false }
            else -> runCatching { System.loadLibrary("whisperjni"); true }.getOrElse { unavailableReason = "Couldn't load the speech engine: ${it.message}"; false }
        }
    }

    fun parse(out: Array<String>): ChunkResult {
        val lang = out.firstOrNull()?.ifBlank { null }
        val cues = out.drop(1).mapNotNull { line ->
            val p = line.split('\t', limit = 3)
            if (p.size < 3) null else SubtitleCue(p[0].toLongOrNull() ?: return@mapNotNull null, p[1].toLongOrNull() ?: return@mapNotNull null, p[2].trim())
        }
        return ChunkResult(cues, lang)
    }
}

/**
 * Speech models in files/whisper: downloaded once from Hugging Face, resumable (.part + Range), SHA-256 checked,
 * Wi-Fi only unless allowed. Several can be installed; the active one is in [SubsSettings.model].
 */
object ModelManager {
    /** Download progress 0..1 per model being downloaded. */
    val downloads = MutableStateFlow<Map<WhisperModel, Float>>(emptyMap())
    /** Progress of any download (for simple indicators). */
    val progress = MutableStateFlow<Float?>(null)
    private val lock = Mutex()
    fun dir(c: Context) = File(c.filesDir, "whisper")
    fun file(c: Context, m: WhisperModel) = File(dir(c), m.file)
    fun isReady(c: Context, m: WhisperModel) = file(c, m).let { it.exists() && it.length() == m.bytes }
    /** Size + SHA-256 check before loading; the hash is computed once per file (a marker stores it). Throws and deletes a bad file. */
    fun verify(c: Context, m: WhisperModel) {
        val f = file(c, m); val mark = File(dir(c), m.file + ".sha256")
        if (!f.exists()) throw NoModel()
        if (f.length() != m.bytes) { delete(c, m); throw EngineFailed("The ${m.label.substringBefore(' ')} model file was incomplete and was removed. Download it again.") }
        if (mark.exists() && mark.readText().trim() == m.sha256 && mark.lastModified() >= f.lastModified()) return
        if (!sha256(f).equals(m.sha256, true)) { delete(c, m); throw EngineFailed("The ${m.label.substringBefore(' ')} model file was damaged and was removed. Download it again.") }
        mark.writeText(m.sha256)
    }
    fun sha256(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(1 shl 20); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
    /** Free RAM the system reports now, in MB. */
    fun freeRamMb(c: Context): Long {
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
        return mi.availMem / (1024 * 1024)
    }
    /** Null when [m] fits in free memory now, else a warning to show before starting. */
    fun ramWarning(c: Context, m: WhisperModel): String? {
        val free = freeRamMb(c)
        return if (free >= m.ramMb + 300) null
        else "${m.short} needs about %.1f GB of free memory; the phone has %.1f GB free right now. Close other apps first, or it may be stopped by Android. Medium (or Small) is safer.".format(m.ramMb / 1024.0, free / 1024.0)
    }

    fun installed(c: Context) = WhisperModel.entries.filter { isReady(c, it) }
    fun partialBytes(c: Context, m: WhisperModel) = File(dir(c), m.file + ".part").length()
    fun delete(c: Context, m: WhisperModel) { file(c, m).delete(); File(dir(c), m.file + ".part").delete(); File(dir(c), m.file + ".sha256").delete() }
    fun delete(c: Context) { dir(c).deleteRecursively() }

    fun onUnmeteredNetwork(c: Context): Boolean = runCatching {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

    suspend fun ensure(c: Context, m: WhisperModel, allowMobile: Boolean = SubsPrefs.state.value.mobileDownload, client: OkHttpClient = OkHttpClient()): File = lock.withLock {
        val f = file(c, m)
        if (isReady(c, m)) return f
        if (!allowMobile && !onUnmeteredNetwork(c)) throw NeedsWifi()
        withContext(Dispatchers.IO) {
            dir(c).mkdirs()
            download(m.url, File(dir(c), m.file + ".part"), m.bytes, m.sha256, client) { p ->
                downloads.value = downloads.value + (m to p); progress.value = p
            }.renameTo(f)
            File(dir(c), m.file + ".sha256").writeText(m.sha256) // download() just verified it
            downloads.value = downloads.value - m; progress.value = null
        }
        f
    }

    /** Resumable download with SHA-256 check; returns the finished .part file. Pure JVM, unit tested. */
    fun download(url: String, part: File, expectedBytes: Long, sha256: String, client: OkHttpClient, onProgress: (Float) -> Unit): File {
        val have = if (part.exists() && part.length() < expectedBytes) part.length() else { part.delete(); 0L }
        val req = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Model download failed: HTTP ${r.code}")
            val append = have > 0 && r.code == 206
            var done = if (append) have else 0L
            val body = r.body ?: throw IOException("Model download failed: empty")
            body.byteStream().use { input -> java.io.FileOutputStream(part, append).use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n); done += n; onProgress(done.toFloat() / expectedBytes)
                }
            } }
        }
        if (part.length() != expectedBytes) throw IOException("Model download incomplete (${part.length()} of $expectedBytes bytes); it will resume next time")
        val md = java.security.MessageDigest.getInstance("SHA-256")
        part.inputStream().use { s -> val b = ByteArray(1 shl 20); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (!got.equals(sha256, true)) { part.delete(); throw IOException("Model file failed its checksum; download it again") }
        return part
    }
}

/**
 * All whisper.cpp calls go through one dedicated thread with a large stack: one context per model, loaded once and
 * reused, never two inferences at once (a context isn't thread-safe), nothing on the main thread. A breadcrumb file
 * marks a native call in progress, so a native crash shows up in the crash log on the next start.
 */
object WhisperRunner {
    private val executor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(null, r, "whisper", 16L * 1024 * 1024).apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val dispatcher = executor.asCoroutineDispatcherCompat()
    private var loadedModel: WhisperModel? = null
    private var ctx = 0L
    @Volatile var breadcrumb: File? = null

    /** Big cores only: the 865 has 4 (1 prime + 3 performance); more threads just fight the little cores. */
    fun threads() = Runtime.getRuntime().availableProcessors().let { if (it >= 8) 4 else (it / 2).coerceAtLeast(1) }

    suspend fun run(context: Context, model: WhisperModel, pcm16k: ShortArray, translate: Boolean): ChunkResult = withContext(dispatcher) {
        if (!WhisperJni.available) throw EngineFailed(WhisperJni.unavailableReason ?: "Offline subtitles aren't supported on this phone")
        val f = ModelManager.file(context, model)
        if (loadedModel != model || ctx == 0L) {
            if (ctx != 0L) { WhisperJni.free(ctx); ctx = 0L; loadedModel = null }
            ModelManager.verify(context, model) // size + SHA-256 (once per file); a bad file is deleted
            crumb(context, "whisper init ${model.file} (${f.length()} bytes)")
            ctx = try { WhisperJni.init(f.absolutePath) } catch (t: Throwable) { throw EngineFailed("Couldn't load the speech model: ${t.message ?: t.javaClass.simpleName}") }
            crumb(context, null)
            if (ctx == 0L) { ModelManager.delete(context, model); throw EngineFailed("The speech model couldn't be loaded and was removed. Download it again.") }
            loadedModel = model
        }
        val samples = Pcm.toFloat(pcm16k)
        @Suppress("NAME_SHADOWING") val translate = translate && model.canTranslate
        crumb(context, "whisper_full ${model.file} samples=${samples.size} translate=$translate threads=${threads()}")
        val out = try { WhisperJni.full(ctx, samples, translate, threads()) } catch (t: Throwable) { throw EngineFailed("Speech engine error: ${t.message ?: t.javaClass.simpleName}") }
        crumb(context, null)
        WhisperJni.parse(out ?: throw EngineFailed("The speech engine failed on this part"))
    }

    /** Frees the loaded model (after a queue job with a big model, so its RAM goes back to the phone). */
    suspend fun release() = withContext(dispatcher) { if (ctx != 0L) { WhisperJni.free(ctx); ctx = 0L; loadedModel = null } }

    private fun crumb(c: Context, what: String?) {
        val f = breadcrumb ?: File(c.filesDir, "native-breadcrumb.txt").also { breadcrumb = it }
        runCatching { if (what == null) f.delete() else f.writeText("${System.currentTimeMillis()} $what") }
    }
}

/** The engine can't run here or failed: show this message and stop subtitles (don't retry, don't crash). */
class EngineFailed(msg: String) : Exception(msg)

private fun java.util.concurrent.ExecutorService.asCoroutineDispatcherCompat() = this.asCoroutineDispatcher()

class LocalWhisperEngine(private val context: Context, private val model: WhisperModel) : SpeechEngine {
    override val name = "On phone"
    override suspend fun recognize(pcm16k: ShortArray, translate: Boolean): ChunkResult {
        if (!ModelManager.isReady(context, model)) {
            if (ModelManager.installed(context).isEmpty() && ModelManager.downloads.value.isEmpty()) throw NoModel()
            ModelManager.ensure(context, model) // the picked model: resumes/finishes its download (Wi-Fi rule applies)
        }
        return WhisperRunner.run(context, model, pcm16k, translate)
    }
}
