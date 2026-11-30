package com.sneha.videotracker.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import com.sneha.videotracker.core.TestPlugins
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private fun db() = Room.inMemoryDatabaseBuilder(ctx, TrackerDb::class.java).allowMainThreadQueries().build().dao()

    /** In-memory logo store: "mem://n" URLs. */
    private class MemLogos : LogoStore {
        val files = HashMap<String, ByteArray>()
        override fun read(url: String) = files[url]
        override fun write(bytes: ByteArray, ext: String) = "mem://${files.size}.$ext".also { files[it] = bytes }
    }

    private fun video(sid: Long, key: String, fav: Boolean = false, later: Boolean = false, watched: Boolean = false, studio: String? = null) =
        VideoEntity(sid, key, "Title $key", "https://s.test/$key", "https://s.test/$key.jpg", 1000L, 1L, 1000L, isNew = true,
            isFavorite = fav, isWatched = watched, watchLater = later, performers = "A, B", tags = "t1", studio = studio)

    private suspend fun seed(dao: TrackerDao, logos: MemLogos) {
        logos.files["mem://gallery.jpg"] = byteArrayOf(1, 2, 3, 4)
        val n1 = dao.insertNetwork(NetworkEntity(name = "Nubiles Porn", logoUrl = "mem://gallery.jpg"))
        val n2 = dao.insertNetwork(NetworkEntity(name = "Web logo", logoUrl = "https://x.test/logo.png"))
        val s1 = dao.insertSource(SourceEntity(inputUrl = "https://a.test", fetchUrl = "https://a.test/list", type = "SCRAPE", name = "A",
            addedAt = 5, networkId = n1, nextCursor = "https://a.test/list/2", studioFilter = "MomsTeachSex, PrincessCum"))
        val s2 = dao.insertSource(SourceEntity(inputUrl = "https://b.test", fetchUrl = "https://b.test/feed", type = "FEED", name = "B", addedAt = 6, networkId = n2))
        dao.insertVideos(listOf(video(s1, "v1", fav = true, studio = "MomsTeachSex"), video(s1, "v2", later = true), video(s2, "v3", watched = true)))
    }

    @Test fun exportThenReplace() = runBlocking {
        val logos = MemLogos()
        val a = db(); seed(a, logos)
        val settings = LayoutPrefs(LayoutMode.GRID, CardSize.LARGE, hideWatched = true, watchedMode = WatchedMode.MANUAL)
        val bytes = Backup(a, logos).export(settings, "2.5")
        assertEquals('P'.code.toByte(), bytes[0]) // zip

        val b = db()
        b.insertSource(SourceEntity(inputUrl = "https://old.test", fetchUrl = "https://old.test", type = "SCRAPE", name = "Old", addedAt = 1))
        val logos2 = MemLogos()
        val bk = Backup(b, logos2)
        val parsed = bk.parse(bytes)
        assertEquals(settings, parsed.settings)
        assertEquals(3, parsed.videos)
        val sum = bk.import(parsed, ImportMode.REPLACE)
        assertEquals(2, sum.sourcesAdded); assertEquals(3, sum.videosAdded); assertEquals(2, sum.networksAdded)

        val sources = b.allSources().sortedBy { it.name }
        assertEquals(listOf("A", "B"), sources.map { it.name })
        assertEquals("MomsTeachSex, PrincessCum", sources[0].studioFilter)
        assertEquals("https://a.test/list/2", sources[0].nextCursor)
        val nets = b.allNetworks().associateBy { it.name }
        assertEquals(nets["Nubiles Porn"]!!.id, sources[0].networkId)
        assertEquals(nets["Web logo"]!!.id, sources[1].networkId)
        // gallery logo travelled inside the file; web logo stays a URL
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), logos2.files[nets["Nubiles Porn"]!!.logoUrl])
        assertEquals("https://x.test/logo.png", nets["Web logo"]!!.logoUrl)
        val vids = b.allVideos().associateBy { it.videoKey }
        assertTrue(vids["v1"]!!.isFavorite); assertTrue(vids["v2"]!!.watchLater); assertTrue(vids["v3"]!!.isWatched)
        assertEquals("MomsTeachSex", vids["v1"]!!.studio); assertEquals("A, B", vids["v1"]!!.performers)
        assertTrue(vids.values.all { it.isNew })
    }

    @Test fun exportThenMerge() = runBlocking {
        val logos = MemLogos()
        val a = db(); seed(a, logos)
        val bytes = Backup(a, logos).export(LayoutPrefs(), "2.5")

        // Phone already has source A (different flags), network with the same name, plus its own source C
        val b = db()
        val n = b.insertNetwork(NetworkEntity(name = "nubiles porn"))
        val sA = b.insertSource(SourceEntity(inputUrl = "https://a.test", fetchUrl = "https://a.test/list", type = "SCRAPE", name = "A here", addedAt = 9))
        val sC = b.insertSource(SourceEntity(inputUrl = "https://c.test", fetchUrl = "https://c.test", type = "SCRAPE", name = "C", addedAt = 9, networkId = n))
        b.insertVideos(listOf(video(sA, "v1", watched = true).copy(isNew = false, studio = null), video(sA, "v9", fav = true), video(sC, "c1")))

        val sum = Backup(b, MemLogos()).import(Backup(b, MemLogos()).parse(bytes), ImportMode.MERGE)
        assertEquals(1, sum.sourcesAdded); assertEquals(1, sum.sourcesMatched)
        assertEquals(1, sum.networksAdded); assertEquals(1, sum.networksMatched)
        assertEquals(2, sum.videosAdded); assertEquals(1, sum.videosUpdated)

        assertEquals(3, b.allSources().size)
        assertEquals(2, b.allNetworks().size)
        val a2 = b.sourceByFetchUrl("https://a.test/list")!!
        assertEquals("A here", a2.name)                       // existing source kept
        assertEquals(n, a2.networkId)                          // joined the matching network
        assertEquals("MomsTeachSex, PrincessCum", a2.studioFilter)
        val v1 = b.allVideos().single { it.videoKey == "v1" }
        assertTrue(v1.isFavorite && v1.isWatched && v1.isNew)  // union of flags
        assertEquals("MomsTeachSex", v1.studio)
        assertEquals(5, b.allVideos().size)                     // v1, v2, v3, v9, c1
        assertTrue(b.allVideos().single { it.videoKey == "v9" }.isFavorite)
    }

    @Test fun rejectsOtherFiles() {
        val bk = Backup(db(), MemLogos())
        assertThrows(BackupException::class.java) { bk.parse("hello".toByteArray()) }
        assertThrows(BackupException::class.java) { bk.parse("""{"format":"other","version":1,"sources":[]}""".toByteArray()) }
        assertThrows(BackupException::class.java) { bk.parse("""{"format":"videotracker-backup","version":99,"sources":[]}""".toByteArray()) }
        assertEquals(0, bk.parse("""{"format":"videotracker-backup","version":1,"sources":[]}""".toByteArray()).sources)
        assertTrue(Backup.fileName(0).matches(Regex("""VideoTracker-backup-\d{8}-\d{4}\.rse""")))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PluginBackupTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private fun db() = Room.inMemoryDatabaseBuilder(ctx, TrackerDb::class.java).allowMainThreadQueries().build().dao()
    private fun pm(name: String) = java.io.File(ctx.cacheDir, name).let { d ->
        d.deleteRecursively(); com.sneha.videotracker.core.plugin.PluginManager(java.io.File(d, "plugins"), java.io.File(d, "state.json"))
    }
    private class NoLogos : LogoStore { override fun read(url: String) = null; override fun write(bytes: ByteArray, ext: String) = null }

    @Test fun backupRoundTripIncludesPlugins() = runBlocking {
        val a = pm("a")
        com.sneha.videotracker.core.TestPlugins.dir.listFiles { f -> f.name.endsWith(".rse-plugin") }!!.forEach { a.installText(it.readText(), "https://example.test/${it.name}") }
        a.setEnabled("pornhub", false)
        a.indexUrls = a.indexUrls + "https://example.test/index.json"
        val dao = db()
        dao.insertSource(SourceEntity(inputUrl = "https://a.test", fetchUrl = "https://a.test", type = "SCRAPE", name = "A", addedAt = 1))
        val bytes = Backup(dao, NoLogos(), a).export(LayoutPrefs(), "3.0")

        val b = pm("b")
        val bk = Backup(db(), NoLogos(), b)
        val sum = bk.import(bk.parse(bytes), ImportMode.REPLACE)
        assertEquals(TestPlugins.all.size, sum.pluginsRestored)
        assertEquals(TestPlugins.all.size, b.installed.size)
        assertFalse(b.installed("pornhub")!!.enabled)
        assertTrue(b.installed("xhamster")!!.enabled)
        assertEquals("https://example.test/xhamster.rse-plugin", b.installed("xhamster")!!.sourceUrl)
        assertTrue("https://example.test/index.json" in b.indexUrls)
        assertTrue(sum.text().contains("Plugins: ${TestPlugins.all.size} restored"))
    }

    @Test fun v25BackupStillImports() = runBlocking {
        val v1 = """{"format":"videotracker-backup","version":1,"app":"2.5","exportedAt":1,"networks":[],
            "sources":[{"id":3,"inputUrl":"https://www.pornhub.org/channels/brazzers","fetchUrl":"https://www.pornhub.org/channels/brazzers","type":"SCRAPE","name":"Brazzers · Pornhub","addedAt":1}],
            "videos":[{"sourceId":3,"videoKey":"ph:abc","title":"T","link":"https://www.pornhub.org/view_video.php?viewkey=abc","firstSeenAt":1,"sortTime":1,"isNew":false,"isFavorite":true,"isWatched":false,"watchLater":false}]}"""
        val p = pm("c")
        val dao = db()
        val bk = Backup(dao, NoLogos(), p)
        val sum = bk.import(bk.parse(v1.toByteArray()), ImportMode.MERGE)
        assertEquals(1, sum.sourcesAdded); assertEquals(1, sum.favourites); assertEquals(0, sum.pluginsRestored)
        assertEquals("Brazzers · Pornhub", dao.allSources().single().name)
    }
}
