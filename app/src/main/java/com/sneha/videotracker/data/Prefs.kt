package com.sneha.videotracker.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class LayoutMode(val label: String) { LIST("List"), COMPACT("Compact list"), GRID("Grid") }
enum class CardSize(val label: String) { SMALL("Small"), MEDIUM("Medium"), LARGE("Large") }

enum class WatchedMode(val label: String) { ON_OPEN("When I open a video"), AFTER_80("After playing 80%"), MANUAL("Only manually") }

data class LayoutPrefs(
    val mode: LayoutMode = LayoutMode.LIST,
    val size: CardSize = CardSize.MEDIUM,
    val hideWatched: Boolean = false,
    val watchedMode: WatchedMode = WatchedMode.AFTER_80,
)

private val Context.dataStore by preferencesDataStore("settings")

class Prefs(private val context: Context) {
    private val modeKey = stringPreferencesKey("layout_mode")
    private val sizeKey = stringPreferencesKey("card_size")
    private val hideWatchedKey = booleanPreferencesKey("hide_watched")
    private val watchedModeKey = stringPreferencesKey("watched_mode")

    val layout: Flow<LayoutPrefs> = context.dataStore.data.map { p ->
        LayoutPrefs(
            mode = p[modeKey]?.let { runCatching { LayoutMode.valueOf(it) }.getOrNull() } ?: LayoutMode.LIST,
            size = p[sizeKey]?.let { runCatching { CardSize.valueOf(it) }.getOrNull() } ?: CardSize.MEDIUM,
            hideWatched = p[hideWatchedKey] ?: false,
            watchedMode = p[watchedModeKey]?.let { runCatching { WatchedMode.valueOf(it) }.getOrNull() } ?: WatchedMode.AFTER_80,
        )
    }

    suspend fun setLayout(prefs: LayoutPrefs) {
        context.dataStore.edit {
            it[modeKey] = prefs.mode.name; it[sizeKey] = prefs.size.name
            it[hideWatchedKey] = prefs.hideWatched; it[watchedModeKey] = prefs.watchedMode.name
        }
    }
}
