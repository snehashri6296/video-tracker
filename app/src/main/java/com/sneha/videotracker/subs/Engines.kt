package com.sneha.videotracker.subs

import android.content.Context
import com.sneha.videotracker.core.subs.ChunkResult
import com.sneha.videotracker.core.subs.GroqClient
import com.sneha.videotracker.core.subs.Pcm
import com.sneha.videotracker.core.subs.SubtitleCue
import kotlinx.coroutines.Dispatchers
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

/** Multilingual whisper.cpp models (5-bit quantized, the practical size for phones), downloaded on demand; none ship in the APK. */
enum class WhisperModel(val label: String, val file: String, val bytes: Long, val sha256: String) {
    TINY_Q5("Tiny (fastest, roughest)", "ggml-tiny-q5_1.bin", 32_152_673, "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"),
    BASE_Q5("Base (good balance)", "ggml-base-q5_1.bin", 59_707_625, "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"),
    SMALL_Q5("Small (most accurate, slower)", "ggml-small-q5_1.bin", 190_085_487, "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb");
    val url get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$file"
    val sizeLabel get() = "%.0f MB".format(bytes / 1_000_000.0)
}

class NeedsWifi : IOException("Waiting for Wi-Fi to download the speech model (Settings > Subtitles allows mobile data)")
class NoModel : IOException("Pick an offline speech model first")

/** whisper.cpp through JNI (arm64-v8a only). */
object WhisperJni {
    @JvmStatic external fun init(path: String): Long
    @JvmStatic external fun full(ctx: Long, samples: FloatArray, translate: Boolean, threads: Int): Array<String>?
    @JvmStatic external fun free(ctx: Long)

    /** The native library needs ARMv8.2 dot-product; load it only on CPUs that have it. */
    val available: Boolean by lazy {
        val dot = runCatching { File("/proc/cpuinfo").readText().contains("asimddp") }.getOrDefault(false)
        dot && android.os.Build.SUPPORTED_ABIS.contains("arm64-v8a") && runCatching { System.loadLibrary("whisperjni"); true }.getOrElse { false }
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
    fun installed(c: Context) = WhisperModel.entries.filter { isReady(c, it) }
    fun partialBytes(c: Context, m: WhisperModel) = File(dir(c), m.file + ".part").length()
    fun delete(c: Context, m: WhisperModel) { file(c, m).delete(); File(dir(c), m.file + ".part").delete() }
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

class LocalWhisperEngine(private val context: Context, private val model: WhisperModel) : SpeechEngine {
    override val name = "On phone"
    private val mutex = Mutex()
    private var ctx: Long
        get() = loaded[model] ?: 0L
        set(v) { loaded.keys.filter { it != model }.forEach { k -> loaded.remove(k)?.let { WhisperJni.free(it) } }; loaded[model] = v }
    companion object { private val loaded = java.util.concurrent.ConcurrentHashMap<WhisperModel, Long>() } // one model kept loaded across videos
    override suspend fun recognize(pcm16k: ShortArray, translate: Boolean): ChunkResult = mutex.withLock {
        if (!WhisperJni.available) throw IOException("Offline subtitles need a 64-bit ARMv8.2 phone")
        if (!ModelManager.isReady(context, model)) {
            if (ModelManager.installed(context).isEmpty() && ModelManager.downloads.value.isEmpty()) throw NoModel()
            ModelManager.ensure(context, model) // the picked model: resumes/finishes its download (Wi-Fi rule applies)
        }
        val f = ModelManager.file(context, model)
        withContext(Dispatchers.Default) {
            if (ctx == 0L) ctx = WhisperJni.init(f.absolutePath)
            if (ctx == 0L) throw IOException("Couldn't load the Whisper model")
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val out = WhisperJni.full(ctx, Pcm.toFloat(pcm16k), translate, threads) ?: throw IOException("Whisper failed on this chunk")
            WhisperJni.parse(out)
        }
    }
}
