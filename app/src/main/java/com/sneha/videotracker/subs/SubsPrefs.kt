package com.sneha.videotracker.subs

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class SubsMode(val label: String) { AUTO("Auto (online if a key is set, else offline)"), ONLINE("Online via Groq"), OFFLINE("Offline on phone") }
enum class SubsSize(val label: String, val sp: Int) { SMALL("Small", 14), MEDIUM("Medium", 18), LARGE("Large", 24), HUGE("Extra large", 30) }

data class SubsSettings(
    val enabled: Boolean = false,
    val mode: SubsMode = SubsMode.AUTO,
    val groqKey: String = "",
    val translate: Boolean = true,
    val size: SubsSize = SubsSize.MEDIUM,
    val model: WhisperModel = WhisperModel.BASE_Q5,
    val backgroundAudio: Boolean = true,
    val pip: Boolean = true,
    val mobileDownload: Boolean = false,
    val resume: Boolean = true,
    /** "Generate subs" queue: its own model (big ones allowed), engine and translate choice. */
    val queueModel: WhisperModel = WhisperModel.SMALL_Q5,
    val queueGroq: Boolean = false,
    val queueTranslate: Boolean = true,
) {
    /** The queue's engine id stored on each job. */
    val queueEngine: String get() = if (queueGroq && groqKey.isNotBlank()) "groq" else "local:${queueModel.name}"
    /** Turbo can't translate, so its jobs are transcripts. */
    val queueTranslateEffective: Boolean get() = queueTranslate && (queueEngine == "groq" || queueModel.canTranslate)
    /** Which engine Auto resolves to. */
    val online: Boolean get() = when (mode) { SubsMode.ONLINE -> true; SubsMode.OFFLINE -> false; SubsMode.AUTO -> groqKey.isNotBlank() }
    override fun toString() = "SubsSettings(enabled=$enabled, mode=$mode, key=${if (groqKey.isBlank()) "none" else "set"}, translate=$translate)" // never print the key
}

/** Subtitle and player settings, in the app's private "subtitles" preferences (not in backups; the key is never logged). */
object SubsPrefs {
    private const val FILE = "subtitles"
    private val _state = MutableStateFlow(SubsSettings())
    val state: StateFlow<SubsSettings> = _state
    @Volatile private var loaded = false

    /** For tests. */
    fun set(s: SubsSettings) { _state.value = s; loaded = true }

    fun init(c: Context) {
        if (loaded) return
        val p = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        _state.value = SubsSettings(
            enabled = p.getBoolean("enabled", false),
            mode = runCatching { SubsMode.valueOf(p.getString("mode", null)!!) }.getOrDefault(SubsMode.AUTO),
            groqKey = p.getString("groq_key", "").orEmpty(),
            translate = p.getBoolean("translate", true),
            size = runCatching { SubsSize.valueOf(p.getString("size", null)!!) }.getOrDefault(SubsSize.MEDIUM),
            model = runCatching { WhisperModel.valueOf(p.getString("model", null)!!) }.getOrDefault(WhisperModel.BASE_Q5),
            backgroundAudio = p.getBoolean("bg_audio", true),
            pip = p.getBoolean("pip", true),
            mobileDownload = p.getBoolean("mobile_dl", false),
            resume = p.getBoolean("resume", true),
            queueModel = runCatching { WhisperModel.valueOf(p.getString("queue_model", null)!!) }.getOrDefault(WhisperModel.SMALL_Q5),
            queueGroq = p.getBoolean("queue_groq", false),
            queueTranslate = p.getBoolean("queue_translate", true),
        )
        loaded = true
    }

    fun update(c: Context, f: (SubsSettings) -> SubsSettings) {
        init(c)
        val s = f(_state.value); _state.value = s
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", s.enabled).putString("mode", s.mode.name).putString("groq_key", s.groqKey.trim())
            .putBoolean("translate", s.translate).putString("size", s.size.name).putString("model", s.model.name)
            .putBoolean("bg_audio", s.backgroundAudio).putBoolean("pip", s.pip).putBoolean("mobile_dl", s.mobileDownload).putBoolean("resume", s.resume)
            .putString("queue_model", s.queueModel.name).putBoolean("queue_groq", s.queueGroq).putBoolean("queue_translate", s.queueTranslate).apply()
    }
}
