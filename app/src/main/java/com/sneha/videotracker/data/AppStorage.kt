package com.sneha.videotracker.data

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import coil.imageLoader
import java.io.File

/**
 * Where the app stores files, and how large each part is allowed to grow. Thumbnails and HTTP responses are capped;
 * the WebView's copy of pages and video segments is deleted after each browser session (cookies are kept).
 */
object AppStorage {
    const val THUMBNAIL_CACHE_BYTES = 100L * 1024 * 1024
    const val HTTP_CACHE_BYTES = 50L * 1024 * 1024
    const val DEFAULT_PRUNE_DAYS = 60
    const val DEFAULT_PRUNE_MAX = 500
    const val VACUUM_AFTER_DELETES = 50
    const val VACUUM_EVERY_MS = 7L * 86_400_000L

    const val HTTP_CACHE_DIR = "http_cache"
    const val IMAGE_CACHE_DIR = "image_cache"

    fun httpCacheDir(ctx: Context) = File(ctx.cacheDir, HTTP_CACHE_DIR)
    fun imageCacheDir(ctx: Context) = File(ctx.cacheDir, IMAGE_CACHE_DIR)

    data class Breakdown(
        val database: Long,
        val videos: Int,
        val thumbnails: Long,
        val httpCache: Long,
        val browserCache: Long,
        val other: Long,
    ) {
        val total: Long get() = database + thumbnails + httpCache + browserCache + other
    }

    fun measure(ctx: Context, videoCount: Int): Breakdown {
        val db = databaseFiles(ctx).sumOf { sizeOf(it) }
        val thumbs = sizeOf(imageCacheDir(ctx))
        val http = sizeOf(httpCacheDir(ctx))
        val browser = browserCacheFiles(ctx).sumOf { sizeOf(it) }
        val counted = HashSet<File>()
        databaseFiles(ctx).forEach { counted += it.canonicalFileSafe() }
        counted += imageCacheDir(ctx).canonicalFileSafe()
        counted += httpCacheDir(ctx).canonicalFileSafe()
        browserCacheFiles(ctx).forEach { counted += it.canonicalFileSafe() }
        var other = 0L
        listOfNotNull(ctx.filesDir, ctx.cacheDir, ctx.externalCacheDir, ctx.getExternalFilesDir(null)).forEach { root ->
            other += sizeOf(root, skip = counted)
        }
        // Cookies and plugin files live under filesDir / app_webview; they're in "other"
        return Breakdown(db, videoCount, thumbs, http, browser, other)
    }

    fun databaseFiles(ctx: Context): List<File> {
        val db = ctx.getDatabasePath("tracker.db")
        return listOf(db, File(db.path + "-wal"), File(db.path + "-shm"), File(db.path + "-journal")).filter { it.exists() }
    }

    /**
     * Chromium WebView cache folders (HTTP cache, GPU, code cache, media), not the cookie or login files.
     * Both the app cache dir and the app_webview profile are searched, because the location has moved between Android versions.
     */
    fun browserCacheFiles(ctx: Context): List<File> {
        val names = setOf("cache", "Cache", "Code Cache", "GPUCache", "GPU Cache", "HTTP Cache", "http cache",
            "Service Worker", "blob_storage", "DawnCache", "DawnGraphiteCache", "GrShaderCache", "ShaderCache")
        val out = ArrayList<File>()
        listOfNotNull(ctx.cacheDir, ctx.externalCacheDir).forEach { root ->
            for (n in listOf("WebView", "webview", "org.chromium.android_webview", "webviewCache")) {
                File(root, n).takeIf { it.exists() }?.let { out += it }
            }
        }
        webViewProfileDirs(ctx).forEach { profile ->
            profile.listFiles()?.forEach { child -> if (child.name in names || child.name.endsWith("Cache")) out += child }
            // Older profiles stored the cache at the profile root as "Cache"
        }
        return out.distinct()
    }

    /** Cookie and site-data files that must survive a cache clear. */
    fun browserKeepFiles(ctx: Context): List<File> {
        val keep = setOf("Cookies", "Cookies-journal", "Web Data", "Web Data-journal", "Web Data-wal", "Web Data-shm",
            "Default", "Local Storage", "Session Storage", "IndexedDB", "databases", "Preferences", "Network Persistent State")
        val out = ArrayList<File>()
        webViewProfileDirs(ctx).forEach { profile ->
            profile.listFiles()?.forEach { child -> if (child.name in keep || child.name.contains("Cookie", true)) out += child }
        }
        return out
    }

    private fun webViewProfileDirs(ctx: Context): List<File> = buildList {
        File(ctx.applicationInfo.dataDir, "app_webview").takeIf { it.exists() }?.let { root ->
            add(root)
            File(root, "Default").takeIf { it.exists() }?.let { add(it) }
        }
    }

    /** Deletes the WebView's cached pages and media, keeping cookies. Safe to call without a live WebView. */
    fun clearBrowserCache(ctx: Context, web: WebView? = null) {
        web?.clearCache(true)
        if (web == null) {
            // A short-lived WebView is the supported way to flush Chromium's cache when we don't have one open
            runCatching {
                val w = WebView(ctx)
                w.clearCache(true)
                w.destroy()
            }
        }
        runCatching { CookieManager.getInstance().flush() }
        browserCacheFiles(ctx).forEach { deleteRecursivelySafe(it) }
        com.sneha.videotracker.core.BrowserSession.clearPages()
    }

    fun clearThumbnails(ctx: Context) {
        val loader = ctx.imageLoader
        runCatching { loader.memoryCache?.clear() }
        runCatching { loader.diskCache?.clear() }
        // In case Coil's clear left files behind, or the loader wasn't created yet
        if (imageCacheDir(ctx).exists()) deleteRecursivelySafe(imageCacheDir(ctx))
    }

    fun clearHttpCache(ctx: Context) {
        runCatching { com.sneha.videotracker.core.SourceFetcher.sharedClient.cache?.evictAll() }
        if (httpCacheDir(ctx).exists()) {
            httpCacheDir(ctx).listFiles()?.forEach { it.delete() }
        }
    }

    fun formatSize(bytes: Long): String = when {
        bytes < 0 -> "—"
        bytes < 1000 -> "$bytes B"
        bytes < 1000L * 1000 -> "%.1f KB".format(bytes / 1000.0)
        bytes < 1000L * 1000 * 1000 -> "%.1f MB".format(bytes / (1000.0 * 1000))
        else -> "%.1f GB".format(bytes / (1000.0 * 1000 * 1000))
    }

    internal fun sizeOf(file: File, skip: Set<File> = emptySet()): Long {
        val canon = file.canonicalFileSafe()
        if (!file.exists()) return 0
        if (canon in skip) return 0
        if (file.isFile) return file.length()
        var sum = 0L
        val children = file.listFiles() ?: return 0
        for (c in children) {
            val cc = c.canonicalFileSafe()
            if (cc in skip) continue
            // Don't descend into a skipped directory's children either; skip contains the dir itself
            if (skip.any { cc.path.startsWith(it.path + File.separator) }) continue
            sum += sizeOf(c, skip)
        }
        return sum
    }

    internal fun deleteRecursivelySafe(file: File) {
        if (!file.exists()) return
        if (file.isDirectory) file.listFiles()?.forEach { deleteRecursivelySafe(it) }
        file.delete()
    }

    private fun File.canonicalFileSafe(): File = runCatching { canonicalFile }.getOrDefault(absoluteFile)
}

/** Which videos may be deleted: not favourites, watch later, or ones with a download; then by age and per-source cap. */
object VideoPruner {
    data class Policy(val days: Int, val maxPerSource: Int, val now: Long = System.currentTimeMillis())

    fun isKept(v: VideoEntity, saved: Set<Pair<Long, String>>): Boolean =
        v.isFavorite || v.watchLater || (v.sourceId to v.videoKey) in saved

    /**
     * Keys to delete. [days] <= 0 skips the age rule; [maxPerSource] <= 0 skips the cap.
     * Protected rows are never returned, even when a source is over the cap.
     */
    fun victims(videos: List<VideoEntity>, saved: Set<Pair<Long, String>>, policy: Policy): List<Pair<Long, String>> {
        val cutoff = if (policy.days > 0) policy.now - policy.days * 86_400_000L else Long.MIN_VALUE
        val ageOn = policy.days > 0
        val capOn = policy.maxPerSource > 0
        val out = ArrayList<Pair<Long, String>>()
        for ((_, rows) in videos.groupBy { it.sourceId }) {
            val protectedRows = rows.filter { isKept(it, saved) }
            val droppable = rows.filterNot { isKept(it, saved) }
            val tooOld = if (ageOn) droppable.filter { (it.publishedAt ?: it.firstSeenAt) < cutoff } else emptyList()
            val rest = droppable.filter { it !in tooOld.toSet() }
            val over = if (capOn) {
                val budget = (policy.maxPerSource - protectedRows.size).coerceAtLeast(0)
                rest.sortedByDescending { it.sortTime }.drop(budget)
            } else emptyList()
            (tooOld + over).forEach { out += it.sourceId to it.videoKey }
        }
        return out
    }
}
