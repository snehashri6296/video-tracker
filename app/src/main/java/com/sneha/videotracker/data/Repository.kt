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
    suspend fun setWatched(sourceId: Long, key: String, watched: Boolean) = dao.setWatched(sourceId, key, watched)
    suspend fun toggleWatchLater(sourceId: Long, key: String) = dao.toggleWatchLater(sourceId, key)
    suspend fun saveDetails(sourceId: Long, key: String, d: com.sneha.videotracker.core.VideoDetails) {
        savePeopleAndTags(sourceId, key, d.performers, d.tags)
        d.publishedAt?.let { dao.setPublishedIfMissing(sourceId, key, it) }
    }

    suspend fun savePeopleAndTags(sourceId: Long, key: String, people: List<String>, tags: List<String>) =
        dao.setPeopleAndTags(sourceId, key, people.takeIf { it.isNotEmpty() }?.joinToString(", "), tags.takeIf { it.isNotEmpty() }?.joinToString(", "))

    val downloads = dao.observeDownloads()
    suspend fun addDownload(d: DownloadEntity) = dao.insertDownload(d)
    suspend fun deleteDownload(id: Long) = dao.deleteDownload(id)

    /**
     * Loads the next older page for each given source that has one. Returns how many videos were added.
     * Sources whose next page isn't known yet get it from a fresh first-page fetch.
     */
    suspend fun loadMore(sourceIds: Collection<Long>): Int = withContext(Dispatchers.IO) {
        var added = 0
        for (s in dao.allSources().filter { it.id in sourceIds }) {
            val type = SourceType.valueOf(s.type)
            if (type == SourceType.FEED) continue
            val cursor = s.nextCursor
                ?: (runCatching { fetcher.fetchPage(type, s.fetchUrl, null) }.getOrNull() ?: continue).next ?: END
            if (cursor == END) { dao.setCursor(s.id, END); continue }
            val page = runCatching { fetcher.fetchPage(type, s.fetchUrl, cursor) }.getOrNull() ?: continue
            val now = System.currentTimeMillis()
            // Undated items from older pages go below everything we already have
            var fallback = (dao.oldestSortTime(s.id) ?: now) - 1
            val ids = dao.insertVideos(page.items.map { item ->
                item.toEntity(s.id, now, isNew = false).let { e -> if (item.publishedAt == null) e.copy(sortTime = fallback--) else e }
            })
            added += ids.count { it != -1L }
            dao.setCursor(s.id, page.next ?: END)
        }
        added
    }

    /** Sources (by id) that can load an older page. */
    fun canLoadMore(s: SourceEntity) = s.type != SourceType.FEED.name && s.nextCursor != END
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
        val first = runCatching { fetcher.fetchPage(resolved.type, resolved.fetchUrl, null) }.getOrNull()
        dao.insertVideos(first?.items.orEmpty().mapIndexed { i, it -> it.toEntity(id, now - i, isNew = false) })
        dao.setCursor(id, first?.next ?: if (resolved.type == SourceType.FEED) END else null)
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
                        s to runCatching { fetcher.fetchPage(SourceType.valueOf(s.type), s.fetchUrl, null) }
                    }
                }
            }.awaitAll()
        }
        dao.clearNew()
        val now = System.currentTimeMillis()
        var newCount = 0
        val failed = mutableListOf<String>()
        for ((s, result) in fetched) {
            result.onSuccess { page ->
                val items = page.items
                // First time we see this source's paging (e.g. sources added before v2.1): remember page 2
                // now - i keeps the site's order for undated items
                val ids = dao.insertVideos(items.mapIndexed { i, it -> it.toEntity(s.id, now - i, isNew = true) })
                newCount += ids.count { it != -1L }
                items.zip(ids).filter { it.second == -1L }.forEach { (item, _) ->
                    dao.updateVideoMeta(s.id, item.key, item.title, item.thumbnail)
                    if (item.performers.isNotEmpty() || item.tags.isNotEmpty()) savePeopleAndTags(s.id, item.key, item.performers, item.tags)
                }
                dao.updateSource(s.copy(lastRefreshedAt = now, lastError = null, nextCursor = if (s.nextCursor == null) page.next ?: END else s.nextCursor))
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
        performers = performers.takeIf { it.isNotEmpty() }?.joinToString(", "),
        tags = tags.takeIf { it.isNotEmpty() }?.joinToString(", "),
    )

    companion object { const val END = "END" }
}
