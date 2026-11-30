package com.sneha.videotracker

import android.app.Application
import com.sneha.videotracker.core.plugin.PluginManager
import com.sneha.videotracker.core.plugin.Plugins
import com.sneha.videotracker.data.Prefs
import com.sneha.videotracker.data.Repository
import com.sneha.videotracker.data.TrackerDb
import java.io.File

class VideoTrackerApp : Application() {
    /** Site plugins live only in filesDir/plugins; nothing site-specific ships inside the app. */
    val plugins by lazy { PluginManager(File(filesDir, "plugins"), File(filesDir, "plugin-state.json")).also { it.reload() } }
    val repository by lazy {
        Repository(TrackerDb.create(this).dao(), pluginResult = { url, err ->
            Plugins.forUrl(url)?.let { p -> if (plugins.installed(p.id)?.lastError != err) plugins.reportError(p.id, err) }
        })
    }
    val prefs by lazy { Prefs(this) }

    override fun onCreate() {
        super.onCreate()
        plugins // load and register plugins before anything fetches
    }
}
