package com.sneha.videotracker.data

import java.io.File

import org.junit.Assert.*
import org.junit.Test

class VideoPrunerTest {
    private val now = 1_700_000_000_000L
    private val day = 86_400_000L
    private fun v(
        sid: Long, key: String, ageDays: Int = 0,
        fav: Boolean = false, later: Boolean = false, watched: Boolean = false,
        sort: Long? = null, firstSeenDays: Int? = null,
    ) = VideoEntity(
        sourceId = sid, videoKey = key, title = key, link = "https://s.test/$key", thumbnail = "https://s.test/$key.jpg",
        publishedAt = now - ageDays * day, firstSeenAt = now - (firstSeenDays ?: ageDays) * day,
        sortTime = sort ?: (now - ageDays * day), isNew = false, isFavorite = fav, isWatched = watched, watchLater = later,
    )

    private fun keys(list: List<VideoEntity>, saved: Set<Pair<Long, String>> = emptySet(), days: Int = 60, max: Int = 500) =
        VideoPruner.victims(list, saved, VideoPruner.Policy(days, max, now)).map { it.second }.toSet()

    @Test fun favouritesWatchLaterAndDownloadsAreKeptEvenWhenOld() {
        val fav = v(1, "fav", 400, fav = true)
        val later = v(1, "later", 400, later = true)
        val saved = v(1, "dl", 400)
        val old = v(1, "old", 400)
        assertEquals(setOf("old"), keys(listOf(fav, later, saved, old), saved = setOf(1L to "dl")))
        assertTrue(VideoPruner.isKept(fav, emptySet()))
        assertTrue(VideoPruner.isKept(later, emptySet()))
        assertTrue(VideoPruner.isKept(saved, setOf(1L to "dl")))
        assertFalse(VideoPruner.isKept(old, emptySet()))
    }

    @Test fun watchedDoesNotProtect() {
        assertEquals(setOf("w"), keys(listOf(v(1, "w", 100, watched = true))))
    }

    @Test fun recentUnprotectedVideosAreKept() {
        val recent = v(1, "new", 10)
        val old = v(1, "old", 90)
        assertEquals(setOf("old"), keys(listOf(recent, old), days = 60))
        assertTrue(keys(listOf(recent, v(1, "edge", 60)), days = 60).isEmpty()) // exactly 60 days: cutoff is now-60d, publishedAt is now-60d, so < cutoff is false
    }

    @Test fun ageUsesPublishedDateFallingBackToFirstSeen() {
        val noDate = VideoEntity(1, "x", "x", "https://s.test/x", null, publishedAt = null, firstSeenAt = now - 90 * day, sortTime = now, isNew = false)
        assertEquals(setOf("x"), keys(listOf(noDate), days = 60))
    }

    @Test fun perSourceCapKeepsNewestAndNeverDropsProtected() {
        val rows = (1..8).map { i -> v(1, "v$i", ageDays = i, sort = now - i) } +
            listOf(v(1, "fav", 400, fav = true, sort = 0))
        // max 5: 1 protected + 4 newest unprotected (v1..v4). v5..v8 dropped. fav kept despite being oldest.
        assertEquals(setOf("v5", "v6", "v7", "v8"), keys(rows, days = 0, max = 5))
    }

    @Test fun capIsPerSource() {
        val a = (1..3).map { v(1, "a$it", sort = now - it) }
        val b = (1..3).map { v(2, "b$it", sort = now - it) }
        assertEquals(setOf("a3", "b3"), keys(a + b, days = 0, max = 2))
    }

    @Test fun zeroDaysOrZeroCapDisablesThatRule() {
        val old = v(1, "old", 400)
        assertTrue(keys(listOf(old), days = 0, max = 0).isEmpty())
        assertTrue("age off, under cap", keys(listOf(old), days = 0, max = 500).isEmpty())
        assertEquals(setOf("old"), keys(listOf(old), days = 60, max = 0))
    }

    @Test fun manyFavouritesMayExceedTheCap() {
        val favs = (1..7).map { v(1, "f$it", 400, fav = true) }
        assertTrue(keys(favs, days = 60, max = 5).isEmpty())
    }

    @Test fun formatSize() {
        assertEquals("0 B", AppStorage.formatSize(0))
        assertEquals("999 B", AppStorage.formatSize(999))
        assertEquals("1.5 KB", AppStorage.formatSize(1500))
        assertEquals("1.0 MB", AppStorage.formatSize(1_000_000))
        assertEquals("1.5 GB", AppStorage.formatSize(1_500_000_000))
    }

    @Test fun directorySizeSkipsExcludedTrees() {
        val root = kotlin.io.path.createTempDirectory("vt-store").toFile()
        try {
            File(root, "keep/a.txt").apply { parentFile.mkdirs(); writeText("hello") } // 5
            File(root, "skip/b.txt").apply { parentFile.mkdirs(); writeText("worlds") } // 6
            File(root, "skip/nested/c.txt").apply { parentFile.mkdirs(); writeText("!") }
            val skip = setOf(File(root, "skip").canonicalFile)
            assertEquals(5, AppStorage.sizeOf(root, skip))
            assertEquals(5 + 6 + 1, AppStorage.sizeOf(root, emptySet()))
        } finally {
            root.deleteRecursively()
        }
    }
}

