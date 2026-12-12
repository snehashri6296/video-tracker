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

/** [browser] = sources (id, url) that need the visible browser screen. */
data class RefreshResult(val newVideos: Int, val failedSources: List<String>, val browser: List<Pair<Long, String>> = emptyList())

data class PruneResult(val deleted: Int, val vacuumed: Boolean)

class Repository(
    internal val dao: TrackerDao,
    private val fetcher: SourceFetcher = SourceFetcher(),
    /** Told about each refresh of a plugin-backed source (error null = worked), for the Plugins screen's "last error". */
    private val pluginResult: (url: String, error: String?) -> Unit = { _, _ -> },
    /** Runs SQLite VACUUM (must be outside a transaction). No-op in tests. */
    private val vacuum: () -> Unit = {},
    /** Last time VACUUM ran, for the "once a week" rule; [onVacuum] is called when it does. */
    private val lastVacuumAt: () -> Long = { 0L },
    private val onVacuum: () -> Unit = {},
) {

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
        // The listing's name wins (it groups the sub-sites); the details page only fills in a missing one
        d.studio?.let { dao.setStudioIfMissing(sourceId, key, it) }
    }

    suspend fun savePeopleAndTags(sourceId: Long, key: String, people: List<String>, tags: List<String>) =
        dao.setPeopleAndTags(sourceId, key, people.takeIf { it.isNotEmpty() }?.joinToString(", "), tags.takeIf { it.isNotEmpty() }?.joinToString(", "))

    val downloads = dao.observeDownloads()
    suspend fun addDownload(d: DownloadEntity) = dao.insertDownload(d)
    suspend fun deleteDownload(id: Long) = dao.deleteDownload(id)

    fun studios(sourceId: Long) = dao.observeStudios(sourceId)
    suspend fun setStudioFilter(sourceId: Long, filter: String?) = dao.setStudioFilter(sourceId, filter?.trim()?.ifBlank { null })

    private suspend fun knownStudios(sourceId: Long): (String) -> String? {
        val m = dao.knownStudios(sourceId).associate { it.videoKey to it.studio }
        return { m[it] }
    }

    /**
     * Loads older pages for each given source that has one. Returns how many videos were added that pass the
     * source's studio filter. A filter can leave a page with nothing to show, so up to [MAX_PAGES_PER_TAP] pages
     * are fetched per source until something shows up or the site has no more pages. [progress] gets a short note.
     */
    suspend fun loadMore(sourceIds: Collection<Long>, progress: (String) -> Unit = {}): Int = withContext(Dispatchers.IO) {
        var added = 0
        for (s in dao.allSources().filter { it.id in sourceIds }) {
            // One source failing (bad type, database error) must not stop the others or crash the app
            added += runCatching { loadMoreFor(s, progress) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it else 0 }
        }
        added
    }

    private suspend fun loadMoreFor(s: SourceEntity, progress: (String) -> Unit): Int {
        var added = 0
        run {
            val type = runCatching { SourceType.valueOf(s.type) }.getOrDefault(SourceType.SCRAPE)
            if (type != SourceType.FEED) {
            val terms = s.studioTerms
            var cursor = s.nextCursor
                ?: (runCatching { fetcher.fetchPage(type, s.fetchUrl, null) }.getOrNull()?.next ?: END)
            var shown = 0
            var pages = 0
            while (cursor != END && shown == 0 && pages < MAX_PAGES_PER_TAP) {
                pages++
                progress("${s.name}: loading older page $pages of up to $MAX_PAGES_PER_TAP…")
                val known = knownStudios(s.id)
                val page = runCatching { fetcher.fetchPage(type, s.fetchUrl, cursor, known) }.getOrNull() ?: break
                val now = System.currentTimeMillis()
                // Undated items from older pages go below everything we already have
                val times = olderSortTimes(page.items, dao.oldestSortTime(s.id) ?: now)
                val ids = dao.insertVideos(page.items.mapIndexed { i, item -> item.toEntity(s.id, now, isNew = false, sortTime = times[i]) })
                page.items.zip(ids).filter { it.second == -1L }.forEach { (item, _) -> item.studio?.let { dao.setStudio(s.id, item.key, it) } }
                shown += page.items.zip(ids).count { (item, id) -> id != -1L && studioMatches(item.studio, terms) }
                cursor = page.next ?: END
                dao.setCursor(s.id, cursor)
            }
            added += shown
            }
        }
        return added
    }

    suspend fun videoCount() = dao.videoCount()

    /**
     * Drops videos that aren't favourites, watch later, or saved as a download, and that are older than [policy]
     * or past the per-source cap. Returns how many rows were removed. Runs VACUUM when a lot were deleted, or when
     * some were deleted and it has been a week.
     */
    suspend fun pruneVideos(policy: VideoPruner.Policy, forceVacuum: Boolean = false): PruneResult = withContext(Dispatchers.IO) {
        val saved = dao.downloadKeys().map { it.sourceId to it.videoKey }.toSet()
        val keys = VideoPruner.victims(dao.allVideos(), saved, policy)
        val bySource = keys.groupBy({ it.first }, { it.second })
        for ((sid, list) in bySource) {
            list.chunked(400).forEach { dao.deleteVideos(sid, it) }
        }
        val deleted = keys.size
        val shouldVacuum = forceVacuum || deleted >= AppStorage.VACUUM_AFTER_DELETES ||
            (deleted > 0 && policy.now - lastVacuumAt() >= AppStorage.VACUUM_EVERY_MS)
        val did = if (shouldVacuum && (deleted > 0 || forceVacuum)) {
            runCatching { vacuum(); true }.getOrDefault(false).also { if (it) onVacuum() }
        } else false
        PruneResult(deleted, did)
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
    suspend fun addSource(input: String, networkId: Long? = null, studioFilter: String? = null): String = withContext(Dispatchers.IO) {
        val resolved = fetcher.resolve(input)
        dao.sourceByFetchUrl(resolved.fetchUrl)?.let { throw SourceException("Already tracking \"${it.name}\"") }
        val now = System.currentTimeMillis()
        val id = dao.insertSource(
            SourceEntity(inputUrl = input.trim(), fetchUrl = resolved.fetchUrl, type = resolved.type.name,
                name = resolved.name, addedAt = now, lastRefreshedAt = now, networkId = networkId)
        )
        if (studioFilter != null) dao.setStudioFilter(id, studioFilter.trim().ifBlank { null })
        val first = runCatching { fetcher.fetchPage(resolved.type, resolved.fetchUrl, null) }.getOrNull()
        // A network-wide page (several sub-sites): put it in a network of its own,
        // so the left menu lists its sub-sites under it
        if (networkId == null && first != null && first.items.mapNotNull { it.studio }.distinct().size >= 2) {
            val nid = dao.allNetworks().firstOrNull { it.name.equals(resolved.name, true) }?.id
                ?: dao.insertNetwork(NetworkEntity(name = resolved.name, logoUrl = first.items.firstNotNullOfOrNull { it.thumbnail }))
            dao.setSourceNetwork(id, nid)
        }
        val items = first?.items.orEmpty()
        val times = topSortTimes(items, now)
        dao.insertVideos(items.mapIndexed { i, it -> it.toEntity(id, now, isNew = false, sortTime = times[i]) })
        dao.setCursor(id, first?.next ?: if (resolved.type == SourceType.FEED) END else null)
        resolved.name
    }

    suspend fun removeSource(id: Long) = withContext(Dispatchers.IO) { dao.deleteSource(id) }

    /** Fetches every source; videos not seen before are marked NEW and older NEW badges are cleared. */
    suspend fun refreshAll(): RefreshResult = refreshSources(networkId = null)

    /** Fetches only the sources in [networkId]; NEW badges on other networks are left alone. */
    suspend fun refreshNetwork(networkId: Long): RefreshResult = refreshSources(networkId)

    /** Fetches a single source (used right after the user passed a check in the browser screen). */
    suspend fun refreshSource(sourceId: Long): RefreshResult = refreshSources(networkId = null, onlySource = sourceId)

    private suspend fun refreshSources(networkId: Long?, onlySource: Long? = null): RefreshResult = withContext(Dispatchers.IO) {
        val sources = dao.allSources().let { all ->
            when {
                onlySource != null -> all.filter { it.id == onlySource }
                networkId == null -> all
                else -> all.filter { it.networkId == networkId }
            }
        }
        if (sources.isEmpty()) return@withContext RefreshResult(0, emptyList())
        val gate = Semaphore(4)
        val fetched = coroutineScope {
            sources.map { s ->
                async {
                    gate.withPermit {
                        s to runCatching { fetcher.fetchPage(SourceType.valueOf(s.type), s.fetchUrl, null, knownStudios(s.id)) }
                    }
                }
            }.awaitAll()
        }
        if (networkId == null && onlySource == null) dao.clearNew() else dao.clearNewForSources(sources.map { it.id })
        val now = System.currentTimeMillis()
        var newCount = 0
        val failed = mutableListOf<String>()
        val browser = mutableListOf<Pair<Long, String>>()
        for ((s, result) in fetched) {
            // A failure while saving one source's videos (database, bad item) is reported for that source, not thrown
            val saved = result.mapCatching { page ->
                val items = page.items
                // First time we see this source's paging (e.g. sources added before v2.1): remember page 2
                // now - i keeps the site's order for undated items
                val times = topSortTimes(items, now)
                val ids = dao.insertVideos(items.mapIndexed { i, it -> it.toEntity(s.id, now, isNew = true, sortTime = times[i]) })
                val terms = s.studioTerms
                newCount += items.zip(ids).count { (item, id) -> id != -1L && studioMatches(item.studio, terms) }
                items.zip(ids).filter { it.second == -1L }.forEach { (item, _) ->
                    dao.updateVideoMeta(s.id, item.key, item.title, item.thumbnail)
                    item.studio?.let { dao.setStudio(s.id, item.key, it) }
                    item.publishedAt?.let { dao.setPublishedIfMissing(s.id, item.key, it) }
                    if (item.performers.isNotEmpty() || item.tags.isNotEmpty()) savePeopleAndTags(s.id, item.key, item.performers, item.tags)
                }
                pluginResult(s.fetchUrl, null)
                dao.updateSource(s.copy(lastRefreshedAt = now, lastError = null, nextCursor = if (s.nextCursor == null) page.next ?: END else s.nextCursor))
            }
            saved.onFailure { e ->
                if (e is com.sneha.videotracker.core.BrowserNeeded) browser += s.id to s.fetchUrl
                failed += "${s.name} (${e.message ?: e.javaClass.simpleName})"
                dao.updateSource(s.copy(lastError = errorText(e)))
                pluginResult(s.fetchUrl, e.message ?: e.javaClass.simpleName)
            }
        }
        RefreshResult(newCount, failed, browser)
    }

    private fun FeedItem.toEntity(sourceId: Long, now: Long, isNew: Boolean, sortTime: Long = publishedAt ?: now) = VideoEntity(
        sourceId = sourceId, videoKey = key, title = title, link = link, thumbnail = thumbnail,
        publishedAt = publishedAt, firstSeenAt = now, sortTime = sortTime, isNew = isNew,
        performers = performers.takeIf { it.isNotEmpty() }?.joinToString(", "),
        tags = tags.takeIf { it.isNotEmpty() }?.joinToString(", "),
        studio = studio,
        mediaType = mediaType, mediaUrl = mediaUrl, fileUrl = fileUrl, info = info, aspect = aspect,
    )

    companion object {
        private const val DAY = 86_400_000L

        /** Dates parsed from a bare day ("Nov 27, 2026") land on local midnight. */
        fun isLocalMidnight(t: Long): Boolean {
            val c = java.util.Calendar.getInstance().apply { timeInMillis = t }
            return c.get(java.util.Calendar.HOUR_OF_DAY) == 0 && c.get(java.util.Calendar.MINUTE) == 0 &&
                c.get(java.util.Calendar.SECOND) == 0 && c.get(java.util.Calendar.MILLISECOND) == 0
        }

        /**
         * Sort keys for the newest page (newest first). Exact dates are used as is. Sites that only give a day
         * (e.g. "2026-11-30") list many videos per day, so those keep the site's own order within the day:
         * end of that day (or now, for today) minus their position. Undated items: now minus position.
         */
        fun topSortTimes(items: List<FeedItem>, now: Long): List<Long> = items.mapIndexed { i, it ->
            val p = it.publishedAt
            when {
                p == null -> now - i
                it.dateOnly || isLocalMidnight(p) -> minOf(p + DAY - 1, now) - i
                else -> p
            }
        }

        /** Sort keys for an older page: always below what we already have for the same day, in the site's order. */
        fun olderSortTimes(items: List<FeedItem>, oldestSoFar: Long): List<Long> {
            var running = oldestSoFar
            return items.map {
                val p = it.publishedAt
                val t = when {
                    p == null -> running - 1
                    it.dateOnly || isLocalMidnight(p) -> minOf(p + DAY - 1, running - 1)
                    else -> p
                }
                if (p == null || it.dateOnly || isLocalMidnight(p)) running = t
                t
            }
        }

        const val END = "END"
        const val MAX_PAGES_PER_TAP = 5
        /** First line: short reason shown in the UI. The rest: details for "Copy error details". */
        fun errorText(e: Throwable): String {
            val short = e.message ?: e.javaClass.simpleName
            val details = (e as? SourceException)?.details ?: e.toString()
            return if (details == short) short else "$short\n$details"
        }
    }
}
