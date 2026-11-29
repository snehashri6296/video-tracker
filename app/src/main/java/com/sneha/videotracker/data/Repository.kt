package com.sneha.videotracker.data

import com.sneha.videotracker.core.FeedItem
import com.sneha.videotracker.core.SourceException
import com.sneha.videotracker.core.SourceFetcher
import com.sneha.videotracker.core.SourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

data class RefreshResult(val newVideos: Int, val failedSources: List<String>)

class Repository(private val dao: TrackerDao, private val fetcher: SourceFetcher = SourceFetcher()) {

    val sources = dao.observeSources()
    val videos = dao.observeVideos()
    val favorites = dao.observeFavorites()
    val networks = dao.observeNetworks()

    fun video(sourceId: Long, key: String) = dao.observeVideo(sourceId, key)
    suspend fun toggleFavorite(sourceId: Long, key: String) = dao.toggleFavorite(sourceId, key)
    suspend fun details(link: String, title: String) = withContext(Dispatchers.IO) { fetcher.details(link, title) }

    suspend fun createNetwork(name: String, logo: String?) = dao.insertNetwork(NetworkEntity(name = name.trim(), logoUrl = logo))
    suspend fun updateNetwork(n: NetworkEntity) = dao.updateNetwork(n)
    suspend fun deleteNetwork(id: Long) { dao.ungroupNetwork(id); dao.deleteNetworkRow(id) }
    suspend fun setSourceNetwork(sourceId: Long, networkId: Long?) = dao.setSourceNetwork(sourceId, networkId)
    suspend fun networkThumbnails(id: Long) = dao.networkThumbnails(id)

    /** Resolves and saves a pasted URL, then loads its current videos (not marked NEW). Returns its name. */
    suspend fun addSource(input: String, networkId: Long? = null): String = withContext(Dispatchers.IO) {
        val resolved = fetcher.resolve(input)
        dao.sourceByFetchUrl(resolved.fetchUrl)?.let { throw SourceException("Already tracking \"${it.name}\"") }
        val now = System.currentTimeMillis()
        val id = dao.insertSource(
            SourceEntity(inputUrl = input.trim(), fetchUrl = resolved.fetchUrl, type = resolved.type.name,
                name = resolved.name, addedAt = now, lastRefreshedAt = now, networkId = networkId)
        )
        val items = runCatching { fetcher.fetch(resolved.type, resolved.fetchUrl) }.getOrDefault(emptyList())
        dao.insertVideos(items.map { it.toEntity(id, now, isNew = false) })
        resolved.name
    }

    suspend fun removeSource(id: Long) = withContext(Dispatchers.IO) { dao.deleteSource(id) }

    /** Fetches every source; videos not seen before are marked NEW and older NEW badges are cleared. */
    suspend fun refreshAll(): RefreshResult = withContext(Dispatchers.IO) {
        val sources = dao.allSources()
        val gate = Semaphore(4)
        val fetched = coroutineScope {
            sources.map { s ->
                async {
                    gate.withPermit {
                        s to runCatching { fetcher.fetch(SourceType.valueOf(s.type), s.fetchUrl) }
                    }
                }
            }.awaitAll()
        }
        dao.clearNew()
        val now = System.currentTimeMillis()
        var newCount = 0
        val failed = mutableListOf<String>()
        for ((s, result) in fetched) {
            result.onSuccess { items ->
                val ids = dao.insertVideos(items.map { it.toEntity(s.id, now, isNew = true) })
                newCount += ids.count { it != -1L }
                items.zip(ids).filter { it.second == -1L }.forEach { (item, _) ->
                    dao.updateVideoMeta(s.id, item.key, item.title, item.thumbnail)
                }
                dao.updateSource(s.copy(lastRefreshedAt = now, lastError = null))
            }.onFailure { e ->
                failed += s.name
                dao.updateSource(s.copy(lastError = e.message ?: e.javaClass.simpleName))
            }
        }
        RefreshResult(newCount, failed)
    }

    private fun FeedItem.toEntity(sourceId: Long, now: Long, isNew: Boolean) = VideoEntity(
        sourceId = sourceId, videoKey = key, title = title, link = link, thumbnail = thumbnail,
        publishedAt = publishedAt, firstSeenAt = now, sortTime = publishedAt ?: now, isNew = isNew,
    )
}
