package com.sneha.videotracker.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sneha.videotracker.VideoTrackerApp
import com.sneha.videotracker.core.VideoDetails
import com.sneha.videotracker.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.sneha.videotracker.core.plugin.InstalledPlugin
import com.sneha.videotracker.core.plugin.PluginOffer
import com.sneha.videotracker.core.plugin.RejectedPlugin
import java.net.URI

sealed interface Section {
    /** Home: list of networks (icon + name). */
    data object Home : Section
    /** Combined feed of every source. */
    data object All : Section
    data object Favorites : Section
    data object WatchLater : Section
    data class Network(val id: Long) : Section
}

enum class SortOrder(val label: String) { NEWEST("Newest first"), OLDEST("Oldest first"), TITLE("Title A–Z") }
enum class DatePreset(val label: String, val days: Int?) {
    ANY("Any time", null), DAY("Last 24 hours", 1), WEEK("Last 7 days", 7), MONTH("Last 30 days", 30), YEAR("Last year", 365), CUSTOM("Custom range", null)
}

data class SearchFilters(
    val query: String = "",
    val networkId: Long? = null,
    val sourceId: Long? = null,
    val datePreset: DatePreset = DatePreset.ANY,
    val from: Long? = null,
    val to: Long? = null,
    val favoritesOnly: Boolean = false,
    val unwatchedOnly: Boolean = false,
    val newOnly: Boolean = false,
    val studio: String? = null,
    val sort: SortOrder = SortOrder.NEWEST,
) {
    /** Number of active filters (search text and sort not counted). */
    val count get() = listOf(networkId != null, sourceId != null, datePreset != DatePreset.ANY, favoritesOnly, unwatchedOnly, newOnly, studio != null).count { it }

    fun matches(v: VideoWithSource, now: Long): Boolean {
        val e = v.video
        if (networkId != null && v.networkId != networkId) return false
        if (sourceId != null && e.sourceId != sourceId) return false
        if (favoritesOnly && !e.isFavorite) return false
        if (unwatchedOnly && e.isWatched) return false
        if (newOnly && !e.isNew) return false
        if (studio != null && !e.studio.equals(studio, ignoreCase = true)) return false
        val t = e.publishedAt ?: e.firstSeenAt
        when (datePreset) {
            DatePreset.ANY -> {}
            DatePreset.CUSTOM -> { if (from != null && t < from) return false; if (to != null && t > to) return false }
            else -> if (t < now - datePreset.days!! * 86_400_000L) return false
        }
        val q = query.trim().lowercase()
        if (q.isNotEmpty()) {
            val hay = listOfNotNull(e.title, e.performers, e.tags, e.studio, v.sourceName, v.networkName).joinToString(" ").lowercase()
            if (!q.split(Regex("\\s+")).all { it in hay }) return false
        }
        return true
    }
}

data class DownloadInfo(
    val entity: DownloadEntity,
    val status: Int,
    val bytes: Long,
    val total: Long,
    val localUri: String?,
) {
    val done get() = status == android.app.DownloadManager.STATUS_SUCCESSFUL
    val failed get() = status == android.app.DownloadManager.STATUS_FAILED || status == -1
}

data class VideoGroup(val title: String?, val logo: String?, val videos: List<VideoWithSource>)

/** A request to open the visible browser screen; [sourceId] null = adding a new source. */
data class BrowserRequest(val url: String, val sourceId: Long?, val message: String = "", val reloadDetails: Boolean = false)

/** Full-screen image viewer: posts from the feed or from the open site search, starting at [startKey]. */
data class ViewerState(val fromSearch: Boolean, val startKey: String)

/** A search run on a site through its plugin's search block (results are kept in memory, not in the database). */
data class SiteSearchState(
    val pluginId: String,
    val pluginName: String,
    val placeholder: String,
    val tags: Boolean,
    val query: String = "",
    val url: String? = null,
    val items: List<VideoWithSource> = emptyList(),
    val next: String? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val needsBrowser: Boolean = false,
    val removed: List<String> = emptyList(),
    val image: Boolean = false,
)

data class DetailsState(val loading: Boolean = true, val details: VideoDetails? = null, val error: String? = null, val needsBrowser: Boolean = false)

private data class Filters(val section: Section, val tab: Int, val source: Long?, val search: SearchFilters, val hideWatched: Boolean)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = (app as VideoTrackerApp).repository
    private val prefs = (app as VideoTrackerApp).prefs

    private fun <T> Flow<T>.state(initial: T) = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initial)

    val sources = repo.sources.state(emptyList())
    val networks = repo.networks.state(emptyList())
    val favorites = repo.favorites.state(emptyList())
    val layout = prefs.layout.state(LayoutPrefs())
    val storagePrefs = prefs.storage.state(StoragePrefs())
    val storage = MutableStateFlow<AppStorage.Breakdown?>(null)

    val section = MutableStateFlow<Section>(Section.Home)
    /** In a network: 0 = videos, 1 = favourites */
    val networkTab = MutableStateFlow(0)
    val selectedSource = MutableStateFlow<Long?>(null)
    val search = MutableStateFlow(SearchFilters())

    private val filters = combine(section, networkTab, selectedSource, search, layout) { s, t, src, q, l -> Filters(s, t, src, q, l.hideWatched) }

    /** Sources that make sense as filter chips for the current section. */
    val chipSources: StateFlow<List<SourceEntity>> = combine(sources, section) { list, s ->
        when (s) {
            Section.All -> list
            Section.Home, Section.Favorites, Section.WatchLater -> emptyList()
            is Section.Network -> list.filter { it.networkId == s.id }
        }
    }.state(emptyList())

    val groups: StateFlow<List<VideoGroup>> =
        combine(repo.videos, networks, filters) { all, nets, f ->
            val now = System.currentTimeMillis()
            fun List<VideoWithSource>.pick(): List<VideoWithSource> {
                val l = filter {
                    (f.source == null || it.video.sourceId == f.source) &&
                        (!f.hideWatched || !it.video.isWatched || f.section == Section.WatchLater) &&
                        f.search.matches(it, now)
                }
                return when (f.search.sort) {
                    SortOrder.NEWEST -> l
                    SortOrder.OLDEST -> l.reversed()
                    SortOrder.TITLE -> l.sortedBy { it.video.title.lowercase() }
                }
            }
            when (val s = f.section) {
                // A source's studio filter applies to its feed; Favourites and Watch later keep what you saved
                Section.Home -> emptyList()
                Section.All -> listOf(VideoGroup(null, null, all.filter { it.passesStudioFilter }.pick()))
                Section.WatchLater -> listOf(VideoGroup(null, null, all.filter { it.video.watchLater }.pick()))
                Section.Favorites -> {
                    val logos = nets.associate { it.id to it.logoUrl }
                    all.filter { it.video.isFavorite }.pick().groupBy { it.networkId }.entries
                        .sortedWith(compareBy({ it.key == null }, { it.value.first().networkName?.lowercase() }))
                        .map { (nid, list) -> VideoGroup(list.first().networkName ?: "Not in a network", nid?.let { logos[it] }, list) }
                }
                is Section.Network ->
                    if (f.tab == 1) listOf(VideoGroup(null, null, all.filter { it.networkId == s.id && it.video.isFavorite }.pick()))
                    else listOf(VideoGroup(null, null, all.filter { it.networkId == s.id && it.passesStudioFilter }.pick()))
            }
        }.flowOn(Dispatchers.Default).state(emptyList())

    /** Every studio seen in the app (for the search filter), most videos first. */
    val allStudios: StateFlow<List<String>> = repo.videos.map { l ->
        l.mapNotNull { it.video.studio }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
    }.flowOn(Dispatchers.Default).state(emptyList())

    fun studiosFor(sourceId: Long) = repo.studios(sourceId)
    fun setStudioFilter(sourceId: Long, filter: String?) = viewModelScope.launch { repo.setStudioFilter(sourceId, filter) }

    val watchLaterCount = repo.videos.map { l -> l.count { it.video.watchLater } }.state(0)

    // ---- Generate subs queue ----
    val subJobs: StateFlow<Map<String, com.sneha.videotracker.data.SubJobEntity>> =
        com.sneha.videotracker.subs.SubsQueue.dao(app).observeSubJobs().map { l -> l.associateBy { it.key } }.state(emptyMap())
    fun subsRetry(key: String) = viewModelScope.launch { com.sneha.videotracker.subs.SubsQueue.retry(getApplication(), key) }
    fun subsCancel(key: String) = viewModelScope.launch { com.sneha.videotracker.subs.SubsQueue.cancel(getApplication(), key) }
    fun subsRemove(key: String) = viewModelScope.launch { com.sneha.videotracker.subs.SubsQueue.remove(getApplication(), key) }
    /** Opens a video from the Subtitles tab (its library row when it still exists). */
    fun openSubJob(j: com.sneha.videotracker.data.SubJobEntity) = viewModelScope.launch {
        val v = repo.videos.first().firstOrNull { it.video.link == j.key }
            ?: VideoWithSource(VideoEntity(sourceId = j.sourceId, videoKey = j.videoKey, title = j.title, link = j.key, thumbnail = j.thumbnail, publishedAt = null, firstSeenAt = j.createdAt, sortTime = j.createdAt, isNew = false), "", null, null)
        open(v)
    }

    /** Sources an end-of-feed "Load more" would page through right now. */
    private val loadMoreScope = combine(sources, section, selectedSource, networkTab) { list, s, sel, tab ->
        when {
            sel != null -> list.filter { it.id == sel }
            s == Section.All -> list
            s is Section.Network && tab == 0 -> list.filter { it.networkId == s.id }
            else -> emptyList()
        }.filter(repo::canLoadMore)
    }
    val canLoadMore = loadMoreScope.map { it.isNotEmpty() }.state(false)
    val loadingMore = MutableStateFlow(false)
    val loadMoreNote = MutableStateFlow<String?>(null)

    fun loadMore(quiet: Boolean = false) {
        if (loadingMore.value) return
        viewModelScope.launch {
            loadingMore.value = true
            try {
                val scope = loadMoreScope.first()
                val n = repo.loadMore(scope.map { it.id }) { loadMoreNote.value = it }
                // No pruning here: older pages you scrolled to stay until the next refresh
                val filtered = scope.any { it.studioTerms.isNotEmpty() }
                if (!(quiet && n > 0)) messages.tryEmit(when {
                    n > 0 -> "Loaded $n older video${if (n == 1) "" else "s"}"
                    filtered -> "No matching studios in the next ${Repository.MAX_PAGES_PER_TAP} pages, tap again to keep looking"
                    else -> "No older videos found"
                })
            } catch (e: Exception) {
                messages.tryEmit("Couldn't load more: ${e.message}")
            } finally {
                loadingMore.value = false
                loadMoreNote.value = null
            }
        }
    }

    fun toggleWatchLater(v: VideoEntity) = viewModelScope.launch { repo.toggleWatchLater(v.sourceId, v.videoKey) }
    fun setWatched(v: VideoEntity, watched: Boolean) = viewModelScope.launch { repo.setWatched(v.sourceId, v.videoKey, watched) }

    // ---- Downloads ----
    private val dm get() = getApplication<Application>().getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
    private val ticker = flow { while (true) { emit(Unit); kotlinx.coroutines.delay(1000) } }

    val downloads: StateFlow<List<DownloadInfo>> = combine(repo.downloads, ticker) { list, _ -> list }
        .map { list -> list.map { queryDownload(it) } }.flowOn(Dispatchers.IO).state(emptyList())

    private fun queryDownload(d: DownloadEntity): DownloadInfo = runCatching {
        dm.query(android.app.DownloadManager.Query().setFilterById(d.id)).use { c ->
            if (!c.moveToFirst()) return@runCatching DownloadInfo(d, -1, 0, 0, null)
            fun long(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
            val status = c.getInt(c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_STATUS))
            DownloadInfo(
                d, status,
                long(android.app.DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR),
                long(android.app.DownloadManager.COLUMN_TOTAL_SIZE_BYTES),
                if (status == android.app.DownloadManager.STATUS_SUCCESSFUL) dm.getUriForDownloadedFile(d.id)?.toString() else null,
            )
        }
    }.getOrElse { DownloadInfo(d, -1, 0, 0, null) }

    fun startDownload(url: String, title: String, video: VideoWithSource?, thumbnail: String?) {
        if (!downloadsEnabled.value) { messages.tryEmit("Downloads are turned off in ⋮ > Downloads"); return }
        val app = getApplication<Application>()
        val safe = title.replace(Regex("""[^\w\- ]+"""), "").trim().take(80).ifBlank { "video" }
        val ext = Regex("""\.(mp4|m4v|webm|mov)(\?|$)""", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1) ?: "mp4"
        val page = video?.video?.link
        val req = android.app.DownloadManager.Request(Uri.parse(url))
            .setTitle(title)
            .setDescription("Video Tracker download")
            .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        val headers = com.sneha.videotracker.core.BrowserSession.playbackHeaders(page, url)
        (if (headers.containsKey("User-Agent")) headers else headers + ("User-Agent" to com.sneha.videotracker.core.SourceFetcher.APP_UA))
            .forEach { (k, v) -> req.addRequestHeader(k, v) }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            req.setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_MOVIES, "VideoTracker/$safe.$ext")
        } else {
            // Android 8-9: the app's own Movies folder (no storage permission needed)
            req.setDestinationInExternalFilesDir(app, android.os.Environment.DIRECTORY_MOVIES, "$safe.$ext")
        }
        viewModelScope.launch {
            try {
                val id = withContext(Dispatchers.IO) { dm.enqueue(req) }
                repo.addDownload(DownloadEntity(id, video?.video?.sourceId, video?.video?.videoKey, title, thumbnail ?: video?.video?.thumbnail, url, System.currentTimeMillis()))
                messages.tryEmit("Downloading to Movies/VideoTracker — see Downloads in the menu")
            } catch (e: Exception) {
                messages.tryEmit("Download failed: ${e.message}")
            }
        }
    }

    /** Removes the download and its file. */
    fun deleteDownload(d: DownloadInfo) = viewModelScope.launch {
        withContext(Dispatchers.IO) {
            runCatching { dm.remove(d.entity.id) }
        }
        repo.deleteDownload(d.entity.id)
    }

    val playingDownload = MutableStateFlow<DownloadInfo?>(null)

    /** Downloads setting: On (default) or Off (hides the direct Download button). Save video (YTDLnis) is not affected. */
    val downloadsEnabled = MutableStateFlow(
        (getApplication<Application>() as VideoTrackerApp).settings.getString(VideoTrackerApp.KEY_DOWNLOADS, "checked") != "off")
    fun setDownloadsEnabled(on: Boolean) {
        downloadsEnabled.value = on
        (getApplication<Application>() as VideoTrackerApp).settings.edit().putString(VideoTrackerApp.KEY_DOWNLOADS, if (on) "checked" else "off").apply()
        messages.tryEmit(if (on) "Downloads: on" else "Downloads: off")
    }

    val refreshing = MutableStateFlow(false)
    val adding = MutableStateFlow(false)
    val addError = MutableStateFlow<String?>(null)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    fun go(s: Section) { section.value = s; selectedSource.value = null; networkTab.value = 0; search.value = search.value.copy(studio = null) }

    /** Opens a network showing only one of its sub-sites (studio/site/channel named on its videos). */
    fun goSubSite(networkId: Long, site: String) { go(Section.Network(networkId)); search.value = search.value.copy(studio = site) }

    /** Per network: its sub-sites (from the videos' site/studio) with video counts, most videos first. */
    val networkSubSites: StateFlow<Map<Long, List<Pair<String, Int>>>> = repo.videos.map { l ->
        l.filter { it.networkId != null && it.video.studio != null && it.passesStudioFilter }
            .groupBy { it.networkId!! }
            .mapValues { (_, v) -> v.groupingBy { it.video.studio!! }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value } }
    }.flowOn(Dispatchers.Default).state(emptyMap())

    /** Video currently shown in details, used by the player to mark it watched. */
    private val positionDao by lazy { getApplication<com.sneha.videotracker.VideoTrackerApp>().db.dao() }
    /** Resume point for a video: (positionMs, durationMs), or null. */
    suspend fun loadPosition(key: String): Pair<Long, Long>? = runCatching { positionDao.position(key) }.getOrNull()?.let { it.positionMs to it.durationMs }
    fun savePosition(key: String, positionMs: Long, durationMs: Long) {
        if (key.isEmpty() || positionMs < 0) return
        kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                // Finished (last 10 s): start from the beginning next time
                if (durationMs > 0 && positionMs > durationMs - 10_000) positionDao.clearPosition(key)
                else positionDao.savePosition(com.sneha.videotracker.data.PositionEntity(key, positionMs, durationMs, System.currentTimeMillis()))
                positionDao.trimPositions()
            }
        }
    }
    fun markOpenWatched() { openVideo.value?.let { if (!it.video.isWatched) setWatched(it.video, true) } }

    // ---- Browser fallback ----
    /** Snackbar offer after a refresh left sources that need the browser. */
    val browserPrompt = MutableSharedFlow<BrowserRequest>(extraBufferCapacity = 2)
    /** Tells the UI to open the browser screen for this URL. */
    val browserLaunch = MutableSharedFlow<String>(extraBufferCapacity = 2)
    private var pendingBrowser: BrowserRequest? = null

    fun openBrowser(url: String, sourceId: Long?) {
        pendingBrowser = BrowserRequest(url, sourceId)
        browserLaunch.tryEmit(url)
    }

    /** Open the visible browser for a video page, then reload details from the captured HTML. */
    fun openBrowserForDetails(url: String) {
        pendingBrowser = BrowserRequest(url, openVideoKey.value?.first, reloadDetails = true)
        browserLaunch.tryEmit(url)
    }

    /** Called when the browser screen closes: [url] is non-null when the user tapped Done (page and cookies were saved). */
    fun onBrowserResult(url: String?) {
        val req = pendingBrowser; pendingBrowser = null
        if (url == null || req == null) return
        if (req.reloadDetails) { openVideo.value?.let { open(it) }; return }
        if (req.sourceId == null && siteSearch.value?.url == req.url) { runSiteSearch(); return }
        if (req.sourceId == null) { messages.tryEmit("Page loaded. Tap Add again to use it."); return }
        viewModelScope.launch {
            refreshing.value = true
            try {
                val r = repo.refreshSource(req.sourceId)
                pruneAfterLoad()
                messages.tryEmit(when {
                    r.failedSources.isNotEmpty() -> "Still couldn't load: ${r.failedSources.joinToString()}"
                    r.newVideos == 0 -> "Loaded. No new videos"
                    else -> "Loaded ${r.newVideos} new video${if (r.newVideos == 1) "" else "s"}"
                })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.tryEmit("Couldn't load the page from the browser: ${e.message ?: e.javaClass.simpleName}")
            } finally { refreshing.value = false }
        }
    }

    fun clearSiteCookies() {
        com.sneha.videotracker.core.BrowserSession.clearCookies()
        BrowserActivity.clearWebViewCookies()
        messages.tryEmit("Site cookies cleared")
    }

    // ---- Theme ----
    private val appSettings get() = (getApplication<Application>() as VideoTrackerApp).settings
    val theme = MutableStateFlow(appSettings.getString(VideoTrackerApp.KEY_THEME, "system") ?: "system")
    fun setTheme(t: String) { theme.value = t; appSettings.edit().putString(VideoTrackerApp.KEY_THEME, t).apply() }

    fun refresh(all: Boolean = false) {
        if (refreshing.value) return
        viewModelScope.launch {
            refreshing.value = true
            try {
                val networkId = if (all) null else (section.value as? Section.Network)?.id
                val r = if (networkId != null) repo.refreshNetwork(networkId) else repo.refreshAll()
                val cleaned = pruneAfterLoad()
                val msg = buildString {
                    append(if (r.newVideos == 0) "No new videos" else "${r.newVideos} new video${if (r.newVideos == 1) "" else "s"}")
                    if (cleaned > 0) append(" · cleaned $cleaned old")
                    if (r.failedSources.isNotEmpty()) append(" · couldn't load: ${r.failedSources.joinToString()}")
                }
                val first = r.browser.firstOrNull()
                if (first != null) browserPrompt.tryEmit(BrowserRequest(first.second, first.first,
                    "$msg\n${r.browser.size} source${if (r.browser.size == 1) "" else "s"} need${if (r.browser.size == 1) "s" else ""} the browser"))
                else messages.tryEmit(msg)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.tryEmit("Refresh failed: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                refreshing.value = false
            }
        }
    }

    fun addSource(url: String, networkId: Long?, onDone: () -> Unit, studioFilter: String? = null) {
        if (url.isBlank() || adding.value) return
        viewModelScope.launch {
            adding.value = true
            addError.value = null
            try {
                val name = repo.addSource(url, networkId, studioFilter)
                messages.tryEmit("Now tracking $name")
                onDone()
            } catch (e: Exception) {
                addError.value = Repository.errorText(e)
            } finally {
                adding.value = false
            }
        }
    }

    fun removeSource(id: Long) {
        if (selectedSource.value == id) selectedSource.value = null
        viewModelScope.launch { repo.removeSource(id) }
    }

    fun setSourceNetwork(sourceId: Long, networkId: Long?) = viewModelScope.launch { repo.setSourceNetwork(sourceId, networkId) }

    fun toggleFavorite(v: VideoEntity) = viewModelScope.launch { repo.toggleFavorite(v.sourceId, v.videoKey) }

    fun setLayout(p: LayoutPrefs) = viewModelScope.launch { prefs.setLayout(p) }
    fun setStoragePrefs(p: StoragePrefs) = viewModelScope.launch { prefs.setStorage(p) }

    fun refreshStorage() = viewModelScope.launch(Dispatchers.IO) {
        val app = getApplication<Application>()
        storage.value = AppStorage.measure(app, repo.videoCount())
    }

    fun clearThumbnails() = viewModelScope.launch(Dispatchers.IO) {
        AppStorage.clearThumbnails(getApplication())
        refreshStorage().join()
        messages.tryEmit("Thumbnail cache cleared")
    }

    fun clearBrowserCache() = viewModelScope.launch(Dispatchers.Main) {
        // WebView.clearCache must run on the main thread
        AppStorage.clearBrowserCache(getApplication())
        withContext(Dispatchers.IO) { refreshStorage().join() }
        messages.tryEmit("Browser cache cleared (site cookies kept)")
    }

    fun cleanOldVideos() = viewModelScope.launch {
        val p = storagePrefs.value
        val r = withContext(Dispatchers.IO) {
            repo.pruneVideos(VideoPruner.Policy(p.pruneDays, p.maxPerSource), forceVacuum = true)
        }
        refreshStorage()
        messages.tryEmit(when (r.deleted) {
            0 -> "Nothing to clean — favourites, watch later and downloads are kept"
            1 -> "Removed 1 old video"
            else -> "Removed ${r.deleted} old videos"
        })
    }

    private suspend fun pruneAfterLoad(): Int {
        val p = storagePrefs.value
        // Cleanup is best effort: a failure here must not turn a refresh into an error
        return runCatching { repo.pruneVideos(VideoPruner.Policy(p.pruneDays, p.maxPerSource)).deleted }.getOrDefault(0)
    }

    // ---- Details ----
    val openVideoKey = MutableStateFlow<Pair<Long, String>?>(null)
    /** A search result opened in the player (search results aren't in the database). */
    private val transientVideo = MutableStateFlow<VideoWithSource?>(null)
    val openVideo: StateFlow<VideoWithSource?> =
        openVideoKey.flatMapLatest { k -> if (k == null) flowOf(null) else if (k.first < 0) transientVideo else repo.video(k.first, k.second) }.state(null)
    val details = MutableStateFlow(DetailsState())
    private var detailsJob: Job? = null

    fun open(v: VideoWithSource) {
        if (v.video.sourceId < 0) transientVideo.value = v
        openVideoKey.value = v.video.sourceId to v.video.videoKey
        detailsJob?.cancel()
        // Image-board clips (mp4 / webm) whose file the listing gave: play it directly, no page load
        val direct = v.video.fileUrl?.takeIf { v.video.mediaType == com.sneha.videotracker.core.MediaTypes.VIDEO }
        if (direct != null) {
            if (layout.value.watchedMode == com.sneha.videotracker.data.WatchedMode.ON_OPEN && !v.video.isWatched) setWatched(v.video, true)
            details.value = DetailsState(loading = false, details = VideoDetails(
                pageUrl = v.video.link, title = v.video.title, thumbnail = v.video.thumbnail,
                tags = v.video.tags?.split(", ").orEmpty(), siteName = v.sourceName,
                streams = listOf(com.sneha.videotracker.core.Stream(direct, "Original", referer = v.video.link)), downloadUrl = direct,
            ))
            return
        }
        details.value = DetailsState(loading = true)
        detailsJob = viewModelScope.launch {
            if (layout.value.watchedMode == com.sneha.videotracker.data.WatchedMode.ON_OPEN && !v.video.isWatched) setWatched(v.video, true)
            details.value = try {
                val d = repo.details(v.video.link, v.video.title)
                runCatching { repo.saveDetails(v.video.sourceId, v.video.videoKey, d) }
                DetailsState(loading = false, details = d)
            } catch (e: com.sneha.videotracker.core.BrowserNeeded) {
                DetailsState(loading = false, error = e.message ?: "Couldn't load the video page (detail fetch)", needsBrowser = true)
            } catch (e: Exception) {
                DetailsState(loading = false, error = "Couldn't load the video page (detail fetch): ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun closeVideo() { detailsJob?.cancel(); openVideoKey.value = null }

    // ---- Image viewer ----
    val viewer = MutableStateFlow<ViewerState?>(null)
    fun openViewer(v: VideoWithSource, fromSearch: Boolean) {
        viewer.value = ViewerState(fromSearch, "${v.video.sourceId}|${v.video.videoKey}")
        if (layout.value.watchedMode == com.sneha.videotracker.data.WatchedMode.ON_OPEN && !v.video.isWatched && v.video.sourceId >= 0) setWatched(v.video, true)
    }
    fun closeViewer() { viewer.value = null }

    /** Full pictures found on post pages, for posts listed with only a thumbnail (HTML list fallback). */
    val postMedia = MutableStateFlow<Map<String, com.sneha.videotracker.core.plugin.BooruEngine.PostMedia?>>(emptyMap())
    private val fetcher = com.sneha.videotracker.core.SourceFetcher()
    fun resolvePostMedia(v: VideoWithSource) {
        val link = v.video.link
        if (v.video.mediaUrl != null || postMedia.value.containsKey(link)) return
        postMedia.value = postMedia.value + (link to null)
        viewModelScope.launch {
            val m = withContext(Dispatchers.IO) { runCatching { fetcher.postMedia(link) }.getOrNull() }
            postMedia.value = postMedia.value + (link to m)
        }
    }

    /** Saves a picture to Pictures/VideoTracker with DownloadManager (same cookies / Referer as the app). */
    fun saveImage(url: String, title: String, page: String?) {
        val app = getApplication<Application>()
        val safe = title.replace(Regex("""[^\w\- ]+"""), "").trim().take(80).ifBlank { "image" }
        val ext = Regex("""\.(jpe?g|png|gif|webp|mp4|webm)(\?|$)""", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)?.lowercase() ?: "jpg"
        val req = android.app.DownloadManager.Request(Uri.parse(url)).setTitle("$safe.$ext").setDescription("Video Tracker")
            .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        val headers = com.sneha.videotracker.core.BrowserSession.playbackHeaders(page, url)
        (if (headers.containsKey("User-Agent")) headers else headers + ("User-Agent" to com.sneha.videotracker.core.SourceFetcher.APP_UA))
            .forEach { (k, v) -> req.addRequestHeader(k, v) }
        if (page != null && !headers.containsKey("Referer")) req.addRequestHeader("Referer", page)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) req.setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_PICTURES, "VideoTracker/$safe.$ext")
        else req.setDestinationInExternalFilesDir(app, android.os.Environment.DIRECTORY_PICTURES, "$safe.$ext")
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { dm.enqueue(req) }; messages.tryEmit("Saving to Pictures/VideoTracker") }
            catch (e: Exception) { messages.tryEmit("Save failed: ${e.message}") }
        }
    }

    // ---- Site search (plugin search block) ----
    /** The searchable plugin for what's on screen (selected source, the network's sources, or all sources). */
    val searchPlugin: StateFlow<com.sneha.videotracker.core.plugin.SitePlugin?> by lazy { combine(sources, section, selectedSource, installedPlugins) { list, s, sel, _ ->
        val scope = when {
            sel != null -> list.filter { it.id == sel }
            s is Section.Network -> list.filter { it.networkId == s.id }
            s == Section.All -> list
            else -> emptyList()
        }
        scope.firstNotNullOfOrNull { src -> com.sneha.videotracker.core.plugin.Plugins.forUrl(src.fetchUrl)?.takeIf { it.search != null } }
    }.state(null) }

    val siteSearch = MutableStateFlow<SiteSearchState?>(null)
    val suggestions = MutableStateFlow<List<com.sneha.videotracker.core.plugin.SiteSearch.Suggestion>>(emptyList())
    private var suggestJob: Job? = null
    private var searchJob: Job? = null

    fun openSiteSearch(p: com.sneha.videotracker.core.plugin.SitePlugin, query: String = "") {
        val tags = com.sneha.videotracker.core.plugin.SiteSearch.isTags(p)
        siteSearch.value = SiteSearchState(p.id, p.name,
            p.search?.optString("placeholder")?.ifBlank { null } ?: if (tags) "Tags (space-separated, -tag to exclude)" else "Search ${p.name}",
            tags, query = query, image = p.isImageSite)
        suggestions.value = emptyList()
        if (query.isNotBlank()) runSiteSearch()
    }
    fun closeSiteSearch() { searchJob?.cancel(); suggestJob?.cancel(); siteSearch.value = null; suggestions.value = emptyList(); if (viewer.value?.fromSearch == true) viewer.value = null }

    private fun searchPluginFor(st: SiteSearchState) = com.sneha.videotracker.core.plugin.Plugins.all().firstOrNull { it.id == st.pluginId }

    fun setSiteQuery(q: String) {
        val st = siteSearch.value ?: return
        siteSearch.value = st.copy(query = q)
        suggestJob?.cancel()
        val p = searchPluginFor(st) ?: return
        suggestJob = viewModelScope.launch {
            kotlinx.coroutines.delay(250)
            suggestions.value = withContext(Dispatchers.IO) { fetcher.autocomplete(p, q) }
        }
    }

    fun pickSuggestion(value: String) {
        val st = siteSearch.value ?: return
        val p = searchPluginFor(st) ?: return
        suggestJob?.cancel(); suggestions.value = emptyList()
        siteSearch.value = st.copy(query = com.sneha.videotracker.core.plugin.SiteSearch.applySuggestion(p, st.query, value))
    }

    private fun com.sneha.videotracker.core.FeedItem.asTransient(name: String) = VideoWithSource(
        VideoEntity(sourceId = -1, videoKey = key, title = title, link = link, thumbnail = thumbnail, publishedAt = publishedAt,
            firstSeenAt = 0, sortTime = 0, isNew = false, performers = performers.takeIf { it.isNotEmpty() }?.joinToString(", "),
            tags = tags.takeIf { it.isNotEmpty() }?.joinToString(", "), studio = studio,
            mediaType = mediaType, mediaUrl = mediaUrl, fileUrl = fileUrl, info = info, aspect = aspect),
        sourceName = name, networkId = null, networkName = null,
    )

    fun runSiteSearch() {
        val st = siteSearch.value ?: return
        val p = searchPluginFor(st) ?: run { siteSearch.value = st.copy(error = "The ${st.pluginName} plugin is off or removed"); return }
        val url = com.sneha.videotracker.core.plugin.SiteSearch.buildUrl(p, st.query) ?: return
        val removed = if (st.tags && p.tagSearch) com.sneha.videotracker.core.SafetyFilter.removedTerms(com.sneha.videotracker.core.plugin.SiteSearch.terms(st.query)) else emptyList()
        suggestJob?.cancel(); suggestions.value = emptyList(); searchJob?.cancel()
        siteSearch.value = st.copy(url = url, items = emptyList(), next = null, loading = true, error = null, needsBrowser = false, removed = removed)
        searchJob = viewModelScope.launch { loadSearchPage(p, url, null) }
    }

    fun siteSearchMore() {
        val st = siteSearch.value ?: return
        if (st.loading || st.next == null || st.url == null) return
        val p = searchPluginFor(st) ?: return
        siteSearch.value = st.copy(loading = true)
        searchJob = viewModelScope.launch { loadSearchPage(p, st.url, st.next) }
    }

    private suspend fun loadSearchPage(p: com.sneha.videotracker.core.plugin.SitePlugin, url: String, cursor: String?) {
        try {
            val r = withContext(Dispatchers.IO) { fetcher.fetchPage(com.sneha.videotracker.core.SourceType.SCRAPE, url, cursor) }
            val cur = siteSearch.value ?: return
            if (cur.url != url) return
            val merged = (cur.items + r.items.map { it.asTransient(p.name) }).distinctBy { it.video.videoKey }
            siteSearch.value = cur.copy(items = merged, next = r.next, loading = false,
                image = p.isImageSite || merged.count { it.video.isPicture } * 2 > merged.size)
        } catch (e: com.sneha.videotracker.core.BrowserNeeded) {
            siteSearch.value = siteSearch.value?.copy(loading = false, needsBrowser = true, error = e.message)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            siteSearch.value = siteSearch.value?.copy(loading = false, error = Repository.errorText(e))
        }
    }

    /** Adds the current search as a tracked source (new posts for these tags show up on refresh). */
    fun trackSiteSearch() {
        val st = siteSearch.value ?: return
        val url = st.url ?: return
        addSource(url, (section.value as? Section.Network)?.id, onDone = {})
    }

    // ---- Plugin settings ----
    fun pluginSettings(id: String): Map<String, String> = pm.settingsOf(id)
    fun savePluginSettings(id: String, values: Map<String, String>) = viewModelScope.launch(Dispatchers.IO) {
        pm.setSettings(id, values)
        messages.tryEmit("Plugin settings saved")
    }

    // ---- Networks ----
    fun saveNetwork(existing: NetworkEntity?, name: String, logo: String?, sourceIds: Set<Long>) = viewModelScope.launch {
        val id = if (existing == null) repo.createNetwork(name, logo)
        else { repo.updateNetwork(existing.copy(name = name.trim(), logoUrl = logo)); existing.id }
        sources.value.forEach { s ->
            if (s.id in sourceIds && s.networkId != id) repo.setSourceNetwork(s.id, id)
            if (s.id !in sourceIds && s.networkId == id) repo.setSourceNetwork(s.id, null)
        }
    }

    fun deleteNetwork(id: Long) = viewModelScope.launch {
        if ((section.value as? Section.Network)?.id == id) go(Section.Home)
        repo.deleteNetwork(id)
    }

    /** Thumbnails of the given sources' videos plus each site's favicon, for picking a network logo. */
    suspend fun logoCandidates(networkId: Long?, sourceIds: Set<Long>): List<String> {
        val chosen = sources.value.filter { it.id in sourceIds }
        val favicons = chosen.mapNotNull { s -> runCatching { URI(s.fetchUrl).host }.getOrNull() }.distinct()
            .map { "https://www.google.com/s2/favicons?domain=$it&sz=128" }
        val thumbs = (repo.videos.first().filter { it.video.sourceId in sourceIds }.mapNotNull { it.video.thumbnail } +
            (networkId?.let { repo.networkThumbnails(it) } ?: emptyList())).distinct().take(24)
        return favicons + thumbs
    }

    /** Copies a picked gallery image into app storage and returns its file:// URI. */
    // ---- Backup (.rse) ----
    private val backup by lazy {
        val app = getApplication<Application>()
        Backup(repo.dao, plugins = pm, logos = object : LogoStore {
            override fun read(url: String): ByteArray? = runCatching {
                app.contentResolver.openInputStream(Uri.parse(url))?.use { it.readBytes() }
            }.getOrNull()
            override fun write(bytes: ByteArray, ext: String): String? = runCatching {
                val dir = File(app.filesDir, "logos").apply { mkdirs() }
                val out = File(dir, "logo_${System.nanoTime()}.${ext.filter { it.isLetterOrDigit() }.ifBlank { "jpg" }}")
                out.writeBytes(bytes)
                Uri.fromFile(out).toString()
            }.getOrNull()
        })
    }
    val backupBusy = MutableStateFlow(false)
    /** A checked backup waiting for the user to pick Merge or Replace. */
    val pendingImport = MutableStateFlow<Backup.Parsed?>(null)
    val importSummary = MutableStateFlow<String?>(null)

    fun backupFileName() = Backup.fileName()

    fun exportBackup(uri: Uri) = viewModelScope.launch {
        backupBusy.value = true
        try {
            val bytes = withContext(Dispatchers.IO) { backup.export(layout.value, com.sneha.videotracker.BuildConfig.VERSION_NAME) }
            withContext(Dispatchers.IO) {
                getApplication<Application>().contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
            }
            val s = repo.dao.allSources().size
            messages.tryEmit("Backup saved: $s source${if (s == 1) "" else "s"}, ${repo.dao.allVideos().size} videos (${bytes.size / 1024} KB)")
        } catch (e: Exception) {
            messages.tryEmit("Couldn't save the backup: ${e.message}")
        } finally { backupBusy.value = false }
    }

    fun readBackup(uri: Uri) = viewModelScope.launch {
        backupBusy.value = true
        try {
            val bytes = withContext(Dispatchers.IO) {
                getApplication<Application>().contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            }
            pendingImport.value = withContext(Dispatchers.Default) { backup.parse(bytes) }
        } catch (e: BackupException) {
            messages.tryEmit(e.message ?: "Not a backup file")
        } catch (e: Exception) {
            messages.tryEmit("Couldn't open the file: ${e.message}")
        } finally { backupBusy.value = false }
    }

    fun runImport(mode: ImportMode) {
        val p = pendingImport.value ?: return
        pendingImport.value = null
        viewModelScope.launch {
            backupBusy.value = true
            try {
                val s = withContext(Dispatchers.IO) { backup.import(p, mode) }
                // Settings come back with a full restore; a merge keeps the phone's current layout
                if (mode == ImportMode.REPLACE) p.settings?.let { prefs.setLayout(it) }
                selectedSource.value = null
                syncPlugins()
                importSummary.value = s.copy(settingsRestored = mode == ImportMode.REPLACE && p.settings != null).text()
            } catch (e: Exception) {
                messages.tryEmit("Import failed: ${e.message}")
            } finally { backupBusy.value = false }
        }
    }

    // ---- Plugins ----
    private val pm = (app as VideoTrackerApp).plugins
    val installedPlugins = MutableStateFlow(pm.installed)
    val rejectedPlugins = MutableStateFlow(pm.rejected)
    val pluginBusy = MutableStateFlow<String?>(null)
    val indexOffers = MutableStateFlow<List<PluginOffer>>(emptyList())
    val indexUrls = MutableStateFlow(pm.indexUrls)
    val storeOffers = MutableStateFlow<List<PluginOffer>>(emptyList())
    val storeLoading = MutableStateFlow(false)
    val storeError = MutableStateFlow<String?>(null)
    val storeFolder = MutableStateFlow(pm.storeFolder)
    val driveApiKey = MutableStateFlow(pm.driveApiKey)
    /** First run with no plugins: offer "Install recommended plugins". */
    val offerRecommended = MutableStateFlow(!pm.firstRunOffered && pm.installed.isEmpty())

    init {
        viewModelScope.launch { runCatching { com.sneha.videotracker.subs.SubsQueue.resumeIfNeeded(getApplication()) } }
        // Keep the plugin catalog fresh so sources can say which plugin they need (nothing is installed by this)
        viewModelScope.launch(Dispatchers.IO) { runCatching { indexOffers.value = pm.fetchIndexes().first } }
    }

    private fun syncPlugins() {
        installedPlugins.value = pm.installed; rejectedPlugins.value = pm.rejected
        indexUrls.value = pm.indexUrls; storeFolder.value = pm.storeFolder; driveApiKey.value = pm.driveApiKey
    }
    fun reloadPlugins() { pm.reload(); syncPlugins() }

    private fun pluginJob(label: String, block: suspend () -> String?) = viewModelScope.launch {
        pluginBusy.value = label
        try { withContext(Dispatchers.IO) { block() }?.let { messages.tryEmit(it) } }
        catch (e: Exception) { messages.tryEmit(e.message ?: e.javaClass.simpleName) }
        finally { syncPlugins(); pluginBusy.value = null }
    }

    /** A pasted .rse-plugin link, index.json link, or Drive file/folder link. */
    fun installPluginUrl(url: String, onDone: () -> Unit = {}) = pluginJob("Installing…") {
        val (p, offers) = pm.installFromUrl(url)
        withContext(Dispatchers.Main) { onDone() }
        if (p != null) { refreshAfterInstall(); "Installed ${p.name} ${p.version}" }
        else { indexOffers.value = (indexOffers.value + offers).distinctBy { it.id + it.version + it.origin }; "Index added: ${offers.size} plugins available below" }
    }

    fun installOffer(o: PluginOffer) = pluginJob("Installing ${o.name}…") {
        val p = pm.install(o); refreshAfterInstall(); "Installed ${p.name} ${p.version}"
    }

    fun installRecommended() = pluginJob("Installing recommended plugins…") {
        pm.firstRunOffered = true; offerRecommended.value = false
        val (offers, errors) = pm.fetchIndexes()
        indexOffers.value = offers
        val done = offers.filter { pm.status(it) != com.sneha.videotracker.core.plugin.PluginManager.STATUS_INSTALLED }
            .mapNotNull { o -> runCatching { pm.install(o) }.getOrNull() }
        refreshAfterInstall()
        if (offers.isEmpty()) "Couldn't load the plugin list: ${errors.firstOrNull() ?: "empty"}" else "Installed ${done.size} plugins"
    }

    fun dismissRecommended() { pm.firstRunOffered = true; offerRecommended.value = false }

    fun setPluginEnabled(id: String, on: Boolean) { pm.setEnabled(id, on); syncPlugins() }
    fun removePlugin(id: String) { pm.remove(id); syncPlugins() }

    fun checkPluginUpdates() = pluginJob("Checking for updates…") {
        val (offers, errors) = pm.fetchIndexes()
        val store = runCatching { pm.fetchStore() }.getOrDefault(emptyList())
        indexOffers.value = offers
        val ups = pm.updatesFrom(offers + store)
        ups.forEach { pm.install(it) }
        if (ups.isNotEmpty()) refreshAfterInstall()
        when {
            ups.isNotEmpty() -> "Updated: " + ups.joinToString { "${it.name} ${it.version}" }
            errors.isNotEmpty() -> "No updates. ${errors.size} index(es) failed: ${errors.first()}"
            else -> "All plugins are up to date"
        }
    }

    fun removeIndex(url: String) { pm.indexUrls = pm.indexUrls - url; syncPlugins() }

    fun loadStore() = viewModelScope.launch {
        storeLoading.value = true; storeError.value = null
        try { storeOffers.value = withContext(Dispatchers.IO) { pm.fetchStore() } }
        catch (e: Exception) { storeError.value = e.message ?: e.javaClass.simpleName }
        finally { storeLoading.value = false; syncPlugins() }
    }

    fun storeStatus(o: PluginOffer) = pm.status(o)

    fun saveStoreSettings(folder: String, apiKey: String) {
        pm.storeFolder = folder.ifBlank { com.sneha.videotracker.core.plugin.PluginManager.DEFAULT_STORE_FOLDER }
        pm.driveApiKey = apiKey
        syncPlugins(); loadStore()
    }

    /** Sources that were waiting for a plugin pick up right away. */
    private fun refreshAfterInstall() { viewModelScope.launch(Dispatchers.Main) { refresh(all = true) } }

    // ---- Secure DNS ----
    val secureDns = MutableStateFlow(com.sneha.videotracker.core.SecureDns.provider)
    fun setSecureDns(p: com.sneha.videotracker.core.SecureDns.Provider) {
        com.sneha.videotracker.core.SecureDns.provider = p
        secureDns.value = p
        (getApplication<Application>() as VideoTrackerApp).settings.edit().putString(VideoTrackerApp.KEY_DNS, p.name).apply()
        // Drop open connections so the next request resolves again with the new setting
        com.sneha.videotracker.core.SourceFetcher.sharedClient.connectionPool.evictAll()
        messages.tryEmit("Secure DNS: ${p.label}")
    }

    suspend fun importLogo(uri: Uri): String? = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        runCatching {
            val dir = File(app.filesDir, "logos").apply { mkdirs() }
            val out = File(dir, "logo_${System.currentTimeMillis()}.jpg")
            app.contentResolver.openInputStream(uri)!!.use { input -> out.outputStream().use { input.copyTo(it) } }
            Uri.fromFile(out).toString()
        }.getOrNull()
    }
}
