package com.sneha.videotracker.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PruneRepositoryTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private fun dao() = Room.inMemoryDatabaseBuilder(ctx, TrackerDb::class.java).allowMainThreadQueries().build().dao()

    private val now = 1_700_000_000_000L
    private val day = 86_400_000L
    private fun video(sid: Long, key: String, age: Int, fav: Boolean = false, later: Boolean = false) = VideoEntity(
        sid, key, key, "https://s.test/$key", null, now - age * day, now - age * day, now - age * day, isNew = false,
        isFavorite = fav, watchLater = later,
    )

    @Test fun pruneDeletesOnlyUnprotectedAndVacuumsWhenAsked() = runBlocking {
        val dao = dao()
        val sid = dao.insertSource(SourceEntity(inputUrl = "https://a.test", fetchUrl = "https://a.test", type = "FEED", name = "A", addedAt = 1))
        dao.insertVideos(listOf(
            video(sid, "old", 100),
            video(sid, "new", 5),
            video(sid, "fav", 100, fav = true),
            video(sid, "later", 100, later = true),
            video(sid, "dl", 100),
        ))
        dao.insertDownload(DownloadEntity(id = 9, sourceId = sid, videoKey = "dl", title = "dl", thumbnail = null, url = "https://s.test/dl.mp4", createdAt = 1))
        var vacuumed = 0
        val repo = Repository(dao, vacuum = { vacuumed++ }, lastVacuumAt = { 0L }, onVacuum = {})
        val r = repo.pruneVideos(VideoPruner.Policy(days = 60, maxPerSource = 500, now = now), forceVacuum = true)
        assertEquals(1, r.deleted)
        assertEquals(setOf("new", "fav", "later", "dl"), dao.allVideos().map { it.videoKey }.toSet())
        assertTrue(r.vacuumed)
        assertEquals(1, vacuumed)
    }

    @Test fun capDeletesOldestUnprotectedPerSource() = runBlocking {
        val dao = dao()
        val a = dao.insertSource(SourceEntity(inputUrl = "https://a.test", fetchUrl = "https://a.test", type = "FEED", name = "A", addedAt = 1))
        val b = dao.insertSource(SourceEntity(inputUrl = "https://b.test", fetchUrl = "https://b.test", type = "FEED", name = "B", addedAt = 1))
        dao.insertVideos((1..4).map { video(a, "a$it", it) } + (1..4).map { video(b, "b$it", it) })
        val repo = Repository(dao)
        val r = repo.pruneVideos(VideoPruner.Policy(days = 0, maxPerSource = 2, now = now))
        assertEquals(4, r.deleted)
        assertEquals(setOf("a1", "a2", "b1", "b2"), dao.allVideos().map { it.videoKey }.toSet())
    }
}
