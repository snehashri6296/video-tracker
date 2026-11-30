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
import java.net.URI

sealed interface Section {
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
    val sort: SortOrder = SortOrder.NEWEST,
) {
    /** Number of active filters (search text and sort not counted). */
    val count get() = listOf(networkId != null, sourceId != null, datePreset != DatePreset.ANY, favoritesOnly, unwatchedOnly, newOnly).count { it }

    fun matches(v: VideoWithSource, now: Long): Boolean {
        val e = v.video
        if (networkId != null && v.networkId != networkId) return false
        if (sourceId != null && e.sourceId != sourceId) return false
        if (favoritesOnly && !e.isFavorite) return false
        if (unwatchedOnly && e.isWatched) return false
        if (newOnly && !e.isNew) return false
        val t = e.publishedAt ?: e.firstSeenAt
        when (datePreset) {
            DatePreset.ANY -> {}
            DatePreset.CUSTOM -> { if (from != null && t < from) return false; if (to != null && t > to) return false }
            else -> if (t < now - datePreset.days!! * 86_400_000L) return false
        }
        val q = query.trim().lowercase()
        if (q.isNotEmpty()) {
            val hay = listOfNotNull(e.title, e.performers, e.tags, v.sourceName, v.networkName).joinToString(" ").lowercase()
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

data class DetailsState(val loading: Boolean = true, val details: VideoDetails? = null, val error: String? = null)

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

    val section = MutableStateFlow<Section>(Section.All)
    /** In a network: 0 = videos, 1 = favourites */
    val networkTab = MutableStateFlow(0)
    val selectedSource = MutableStateFlow<Long?>(null)
    val search = MutableStateFlow(SearchFilters())

    private val filters = combine(section, networkTab, selectedSource, search, layout) { s, t, src, q, l -> Filters(s, t, src, q, l.hideWatched) }

    /** Sources that make sense as filter chips for the current section. */
    val chipSources: StateFlow<List<SourceEntity>> = combine(sources, section) { list, s ->
        when (s) {
            Section.All -> list
            Section.Favorites, Section.WatchLater -> emptyList()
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
                Section.All -> listOf(VideoGroup(null, null, all.pick()))
                Section.WatchLater -> listOf(VideoGroup(null, null, all.filter { it.video.watchLater }.pick()))
                Section.Favorites -> {
                    val logos = nets.associate { it.id to it.logoUrl }
                    all.filter { it.video.isFavorite }.pick().groupBy { it.networkId }.entries
                        .sortedWith(compareBy({ it.key == null }, { it.value.first().networkName?.lowercase() }))
                        .map { (nid, list) -> VideoGroup(list.first().networkName ?: "Not in a network", nid?.let { logos[it] }, list) }
                }
                is Section.Network ->
                    if (f.tab == 1) listOf(VideoGroup(null, null, all.filter { it.networkId == s.id && it.video.isFavorite }.pick()))
                    else listOf(VideoGroup(null, null, all.filter { it.networkId == s.id }.pick()))
            }
        }.flowOn(Dispatchers.Default).state(emptyList())

    val watchLaterCount = repo.videos.map { l -> l.count { it.video.watchLater } }.state(0)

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

    fun loadMore() {
        if (loadingMore.value) return
        viewModelScope.launch {
            loadingMore.value = true
            try {
                val n = repo.loadMore(loadMoreScope.first().map { it.id })
                messages.tryEmit(if (n == 0) "No older videos found" else "Loaded $n older video${if (n == 1) "" else "s"}")
            } catch (e: Exception) {
                messages.tryEmit("Couldn't load more: ${e.message}")
            } finally {
                loadingMore.value = false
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
        val app = getApplication<Application>()
        val safe = title.replace(Regex("""[^\w\- ]+"""), "").trim().take(80).ifBlank { "video" }
        val ext = Regex("""\.(mp4|m4v|webm|mov)(\?|$)""", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1) ?: "mp4"
        val req = android.app.DownloadManager.Request(Uri.parse(url))
            .setTitle(title)
            .setDescription("Video Tracker download")
            .addRequestHeader("User-Agent", com.sneha.videotracker.core.SourceFetcher.APP_UA)
            .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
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
        withContext(Dispatchers.IO) { runCatching { dm.remove(d.entity.id) } }
        repo.deleteDownload(d.entity.id)
    }

    val playingDownload = MutableStateFlow<DownloadInfo?>(null)

    val refreshing = MutableStateFlow(false)
    val adding = MutableStateFlow(false)
    val addError = MutableStateFlow<String?>(null)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    fun go(s: Section) { section.value = s; selectedSource.value = null; networkTab.value = 0 }

    /** Video currently shown in details, used by the player to mark it watched. */
    fun markOpenWatched() { openVideo.value?.let { if (!it.video.isWatched) setWatched(it.video, true) } }

    fun refresh() {
        if (refreshing.value) return
        viewModelScope.launch {
            refreshing.value = true
            try {
                val r = repo.refreshAll()
                val msg = buildString {
                    append(if (r.newVideos == 0) "No new videos" else "${r.newVideos} new video${if (r.newVideos == 1) "" else "s"}")
                    if (r.failedSources.isNotEmpty()) append(" · couldn't load: ${r.failedSources.joinToString()}")
                }
                messages.tryEmit(msg)
            } finally {
                refreshing.value = false
            }
        }
    }

    fun addSource(url: String, networkId: Long?, onDone: () -> Unit) {
        if (url.isBlank() || adding.value) return
        viewModelScope.launch {
            adding.value = true
            addError.value = null
            try {
                val name = repo.addSource(url, networkId)
                messages.tryEmit("Now tracking $name")
                onDone()
            } catch (e: Exception) {
                addError.value = e.message ?: "Couldn't add that link"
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

    // ---- Details ----
    val openVideoKey = MutableStateFlow<Pair<Long, String>?>(null)
    val openVideo: StateFlow<VideoWithSource?> =
        openVideoKey.flatMapLatest { k -> if (k == null) flowOf(null) else repo.video(k.first, k.second) }.state(null)
    val details = MutableStateFlow(DetailsState())
    private var detailsJob: Job? = null

    fun open(v: VideoWithSource) {
        openVideoKey.value = v.video.sourceId to v.video.videoKey
        detailsJob?.cancel()
        details.value = DetailsState(loading = true)
        detailsJob = viewModelScope.launch {
            if (layout.value.watchedMode == com.sneha.videotracker.data.WatchedMode.ON_OPEN && !v.video.isWatched) setWatched(v.video, true)
            details.value = try {
                val d = repo.details(v.video.link, v.video.title)
                runCatching { repo.saveDetails(v.video.sourceId, v.video.videoKey, d) }
                DetailsState(loading = false, details = d)
            } catch (e: Exception) {
                DetailsState(loading = false, error = e.message ?: "Couldn't load details")
            }
        }
    }

    fun closeVideo() { detailsJob?.cancel(); openVideoKey.value = null }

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
        if ((section.value as? Section.Network)?.id == id) go(Section.All)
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
