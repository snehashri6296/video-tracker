package com.sneha.videotracker

import android.app.Application
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.sneha.videotracker.core.plugin.PluginManager
import com.sneha.videotracker.core.plugin.Plugins
import com.sneha.videotracker.data.AppStorage
import com.sneha.videotracker.data.Prefs
import com.sneha.videotracker.data.Repository
import com.sneha.videotracker.data.TrackerDb
import java.io.File

class VideoTrackerApp : Application(), coil.ImageLoaderFactory {
    /** Site plugins live only in filesDir/plugins; nothing site-specific ships inside the app. */
    val plugins by lazy { PluginManager(File(filesDir, "plugins"), File(filesDir, "plugin-state.json")).also { it.reload() } }
    val db by lazy { TrackerDb.create(this) }
    val repository by lazy {
        Repository(db.dao(), pluginResult = { url, err ->
            Plugins.forUrl(url)?.let { p -> if (plugins.installed(p.id)?.lastError != err) plugins.reportError(p.id, err) }
        }, vacuum = {
            db.openHelper.writableDatabase.execSQL("VACUUM")
        }, lastVacuumAt = {
            settings.getLong(KEY_LAST_VACUUM, 0L)
        }, onVacuum = {
            settings.edit().putLong(KEY_LAST_VACUUM, System.currentTimeMillis()).apply()
        })
    }
    val prefs by lazy { Prefs(this) }
    val settings: android.content.SharedPreferences by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    companion object {
        const val KEY_DNS = "secure_dns"; const val KEY_DOWNLOADS = "downloads_mode"; const val KEY_THEME = "theme"
        const val KEY_LAST_VACUUM = "last_vacuum"
    }

    /** Coil loads thumbnails through the app's own client: browser UA, the site as Referer, saved cookies, Secure DNS. Disk cache is capped. */
    override fun newImageLoader(): coil.ImageLoader = coil.ImageLoader.Builder(this)
        .okHttpClient { com.sneha.videotracker.core.ImageHeaders.client() }
        // Animated GIFs (image boards): ImageDecoder on Android 9+, the bundled GIF decoder before that
        .components { if (android.os.Build.VERSION.SDK_INT >= 28) add(coil.decode.ImageDecoderDecoder.Factory()) else add(coil.decode.GifDecoder.Factory()) }
        .diskCache {
            DiskCache.Builder()
                .directory(AppStorage.imageCacheDir(this))
                .maxSizeBytes(AppStorage.THUMBNAIL_CACHE_BYTES)
                .build()
        }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.15).build() }
        .crossfade(true)
        .build()

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        // Bound HTTP cache must be installed before the first request (plugins and page loads share that client)
        com.sneha.videotracker.core.SourceFetcher.installHttpCache(AppStorage.httpCacheDir(this))
        // Secure DNS (DoH) setting: Cloudflare unless changed
        com.sneha.videotracker.core.SecureDns.provider = runCatching {
            com.sneha.videotracker.core.SecureDns.Provider.valueOf(settings.getString(KEY_DNS, null) ?: "CLOUDFLARE")
        }.getOrDefault(com.sneha.videotracker.core.SecureDns.Provider.CLOUDFLARE)
        com.sneha.videotracker.core.BrowserSession.init(getSharedPreferences("browser_session", MODE_PRIVATE))
        plugins // load and register plugins before anything fetches
    }
}
