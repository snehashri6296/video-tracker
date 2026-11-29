package com.sneha.videotracker.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sneha.videotracker.VideoTrackerApp
import com.sneha.videotracker.data.SourceEntity
import com.sneha.videotracker.data.VideoWithSource
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = (app as VideoTrackerApp).repository

    val sources: StateFlow<List<SourceEntity>> =
        repo.sources.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** null = all sources */
    val selectedSource = MutableStateFlow<Long?>(null)
    val newOnly = MutableStateFlow(false)

    val videos: StateFlow<List<VideoWithSource>> =
        combine(repo.videos, selectedSource, newOnly) { list, sel, onlyNew ->
            list.filter { (sel == null || it.video.sourceId == sel) && (!onlyNew || it.video.isNew) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val refreshing = MutableStateFlow(false)
    val adding = MutableStateFlow(false)
    val addError = MutableStateFlow<String?>(null)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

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

    /** Calls [onDone] when the source was added successfully. */
    fun addSource(url: String, onDone: () -> Unit) {
        if (url.isBlank() || adding.value) return
        viewModelScope.launch {
            adding.value = true
            addError.value = null
            try {
                val name = repo.addSource(url)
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
}
