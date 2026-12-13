package com.sneha.videotracker.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Player options that aren't about the video list: background audio, resume, picture-in-picture. */
data class PlayerSettings(
    val backgroundAudio: Boolean = true,
    val pip: Boolean = true,
    val resume: Boolean = true,
)

/**
 * Stored in the same private preferences file the player used before v4.5, so choices made in earlier versions carry over.
 * The old subtitle keys left in that file are ignored.
 */
object PlayerPrefs {
    private const val FILE = "subtitles"
    private val _state = MutableStateFlow(PlayerSettings())
    val state: StateFlow<PlayerSettings> = _state
    @Volatile private var loaded = false

    fun init(c: Context) {
        if (loaded) return
        val p = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        _state.value = PlayerSettings(
            backgroundAudio = p.getBoolean("bg_audio", true),
            pip = p.getBoolean("pip", true),
            resume = p.getBoolean("resume", true),
        )
        loaded = true
    }

    fun update(c: Context, f: (PlayerSettings) -> PlayerSettings) {
        init(c)
        val s = f(_state.value); _state.value = s
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean("bg_audio", s.backgroundAudio).putBoolean("pip", s.pip).putBoolean("resume", s.resume).apply()
    }
}
