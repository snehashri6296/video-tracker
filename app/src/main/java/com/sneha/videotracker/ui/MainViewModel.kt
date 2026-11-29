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
    data class Network(val id: Long) : Section
}

data class VideoGroup(val title: String?, val logo: String?, val videos: List<VideoWithSource>)

data class DetailsState(val loading: Boolean = true, val details: VideoDetails? = null, val error: String? = null)

private data class Filters(val section: Section, val tab: Int, val source: Long?, val newOnly: Boolean)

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
    val newOnly = MutableStateFlow(false)

    private val filters = combine(section, networkTab, selectedSource, newOnly) { s, t, src, n -> Filters(s, t, src, n) }

    /** Sources that make sense as filter chips for the current section. */
    val chipSources: StateFlow<List<SourceEntity>> = combine(sources, section) { list, s ->
        when (s) {
            Section.All -> list
            Section.Favorites -> emptyList()
            is Section.Network -> list.filter { it.networkId == s.id }
        }
    }.state(emptyList())

    val groups: StateFlow<List<VideoGroup>> =
        combine(repo.videos, repo.favorites, networks, filters) { all, favs, nets, f ->
            fun List<VideoWithSource>.pick() = filter { (f.source == null || it.video.sourceId == f.source) && (!f.newOnly || it.video.isNew) }
            when (val s = f.section) {
                Section.All -> listOf(VideoGroup(null, null, all.pick()))
                Section.Favorites -> {
                    val logos = nets.associate { it.id to it.logoUrl }
                    favs.groupBy { it.networkId }.entries
                        .sortedWith(compareBy({ it.key == null }, { it.value.first().networkName?.lowercase() }))
                        .map { (nid, list) -> VideoGroup(list.first().networkName ?: "Not in a network", nid?.let { logos[it] }, list) }
                }
                is Section.Network ->
                    if (f.tab == 1) listOf(VideoGroup(null, null, favs.filter { it.networkId == s.id }))
                    else listOf(VideoGroup(null, null, all.filter { it.networkId == s.id }.pick()))
            }
        }.state(emptyList())

    val refreshing = MutableStateFlow(false)
    val adding = MutableStateFlow(false)
    val addError = MutableStateFlow<String?>(null)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    fun go(s: Section) { section.value = s; selectedSource.value = null; networkTab.value = 0 }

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
            details.value = try {
                DetailsState(loading = false, details = repo.details(v.video.link, v.video.title))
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
