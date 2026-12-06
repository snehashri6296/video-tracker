package com.sneha.videotracker

import android.app.Application
import com.sneha.videotracker.core.plugin.PluginManager
import com.sneha.videotracker.core.plugin.Plugins
import com.sneha.videotracker.data.Prefs
import com.sneha.videotracker.data.Repository
import com.sneha.videotracker.data.TrackerDb
import java.io.File

class VideoTrackerApp : Application(), coil.ImageLoaderFactory {
    /** Site plugins live only in filesDir/plugins; nothing site-specific ships inside the app. */
    val plugins by lazy { PluginManager(File(filesDir, "plugins"), File(filesDir, "plugin-state.json")).also { it.reload() } }
    val repository by lazy {
        Repository(TrackerDb.create(this).dao(), pluginResult = { url, err ->
            Plugins.forUrl(url)?.let { p -> if (plugins.installed(p.id)?.lastError != err) plugins.reportError(p.id, err) }
        })
    }
    val prefs by lazy { Prefs(this) }
    val settings: android.content.SharedPreferences by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    companion object { const val KEY_DNS = "secure_dns"; const val KEY_DOWNLOADS = "downloads_mode"; const val KEY_THEME = "theme" }

    /** Coil loads thumbnails through the app's own client: browser UA, the site as Referer, saved cookies, Secure DNS. */
    override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(this)
        .okHttpClient { com.sneha.videotracker.core.ImageHeaders.client() }
        .crossfade(true)
        .build()

    override fun onCreate() {
        super.onCreate()
        // Secure DNS (DoH) setting: Cloudflare unless changed
        com.sneha.videotracker.core.SecureDns.provider = runCatching {
            com.sneha.videotracker.core.SecureDns.Provider.valueOf(settings.getString(KEY_DNS, null) ?: "CLOUDFLARE")
        }.getOrDefault(com.sneha.videotracker.core.SecureDns.Provider.CLOUDFLARE)
        com.sneha.videotracker.core.BrowserSession.init(getSharedPreferences("browser_session", MODE_PRIVATE))
        plugins // load and register plugins before anything fetches
    }
}
