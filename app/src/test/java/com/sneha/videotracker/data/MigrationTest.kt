package com.sneha.videotracker.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A v1.x database (sources + videos) must open in the current version (1→2→3) with everything kept. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {
    @Test fun v1DataSurvivesUpgrade() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val file = ctx.getDatabasePath("tracker.db").apply { parentFile?.mkdirs(); delete() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            // Exactly what Room 2.6 generated for schema v1
            db.execSQL("CREATE TABLE IF NOT EXISTS `sources` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `inputUrl` TEXT NOT NULL, `fetchUrl` TEXT NOT NULL, `type` TEXT NOT NULL, `name` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, `lastRefreshedAt` INTEGER, `lastError` TEXT)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_sources_fetchUrl` ON `sources` (`fetchUrl`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `videos` (`sourceId` INTEGER NOT NULL, `videoKey` TEXT NOT NULL, `title` TEXT NOT NULL, `link` TEXT NOT NULL, `thumbnail` TEXT, `publishedAt` INTEGER, `firstSeenAt` INTEGER NOT NULL, `sortTime` INTEGER NOT NULL, `isNew` INTEGER NOT NULL, PRIMARY KEY(`sourceId`, `videoKey`), FOREIGN KEY(`sourceId`) REFERENCES `sources`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_videos_sortTime` ON `videos` (`sortTime`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            db.execSQL("INSERT INTO sources VALUES (1,'https://site.test','https://site.test','SCRAPE','Site',1,1,NULL)")
            db.execSQL("INSERT INTO videos VALUES (1,'k1','Video one','https://site.test/v/1',NULL,100,1,100,1)")
            db.version = 1
        }
        val dao = TrackerDb.create(ctx).dao()
        val src = dao.allSources().single()
        assertEquals("Site", src.name)
        assertNull(src.networkId)
        val v = dao.observeVideos().first().single()
        assertEquals("Video one", v.video.title)
        assertFalse(v.video.isFavorite)
        dao.toggleFavorite(1, "k1")
        assertEquals(1, dao.observeFavorites().first().size)
        val nid = dao.insertNetwork(NetworkEntity(name = "Net"))
        dao.setSourceNetwork(1, nid)
        assertEquals("Net", dao.observeVideos().first().single().networkName)
        // v3 columns
        dao.toggleWatchLater(1, "k1"); dao.setWatched(1, "k1", true); dao.setCursor(1, "https://site.test/page/2")
        val v3 = dao.observeVideos().first().single().video
        assertTrue(v3.watchLater && v3.isWatched && v3.isFavorite)
        assertEquals("https://site.test/page/2", dao.allSources().single().nextCursor)
        // v4 columns: studio per video, studio filter per source
        assertNull(v3.studio)
        dao.setStudio(1, "k1", "ActorFabxxx")
        assertEquals(listOf(StudioCount("ActorFabxxx", 1)), dao.observeStudios(1).first())
        dao.setStudioFilter(1, "actorfab, Other")
        val v4 = dao.observeVideos().first().single()
        assertEquals("actorfab, Other", v4.studioFilter)
        assertTrue(v4.passesStudioFilter)
        dao.setStudioFilter(1, "Nope")
        assertFalse(dao.observeVideos().first().single().passesStudioFilter)
        assertTrue(v4.video.isFavorite)
        dao.setStudioIfMissing(1, "k1", "Other.com")
        assertEquals("ActorFabxxx", dao.observeVideos().first().single().video.studio)
        // v5 columns: image-board posts
        val v5 = dao.observeVideos().first().single().video
        assertNull(v5.mediaType); assertNull(v5.mediaUrl); assertNull(v5.fileUrl); assertNull(v5.info); assertNull(v5.aspect)
        assertFalse(v5.isPicture)
        dao.insertVideos(listOf(VideoEntity(1, "p9", "Post 9", "https://site.test/p/9", "https://site.test/t9.jpg", null, 2, 2, false,
            mediaType = "image", mediaUrl = "https://site.test/s9.jpg", fileUrl = "https://site.test/o9.png", info = "Score 3", aspect = 0.75f)))
        val img = dao.observeVideos().first().first { it.video.videoKey == "p9" }.video
        assertEquals("https://site.test/o9.png", img.fileUrl); assertEquals(0.75f, img.aspect!!, 0.001f); assertTrue(img.isPicture)
    }

    @Test fun studioMatching() {
        assertTrue(studioMatches(null, emptyList()))
        assertFalse(studioMatches(null, studioTerms("x")))
        assertTrue(studioMatches("Private Black", studioTerms(" private ,Other")))
        assertFalse(studioMatches("Legal Porno", studioTerms("private")))
    }
}
