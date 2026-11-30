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
    }
}
