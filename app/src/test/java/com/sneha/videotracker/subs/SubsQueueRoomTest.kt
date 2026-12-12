package com.sneha.videotracker.subs

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.sneha.videotracker.core.subs.*
import com.sneha.videotracker.data.TrackerDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The queue on a real (file) Room database: enqueue, generate, "kill" the process, reopen, resume, load for the player. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SubsQueueRoomTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val name = "subs-test.db"
    private fun open() = Room.databaseBuilder(ctx, TrackerDb::class.java, name).allowMainThreadQueries()
        .addMigrations(TrackerDb.MIGRATION_6_7).build()
    private lateinit var db: TrackerDb

    @Before fun setUp() { ctx.deleteDatabase(name); db = open(); SubsQueue.daoOverride = db.dao(); SubsQueue.autoStart = false }
    @After fun tearDown() { db.close(); SubsQueue.daoOverride = null; SubsQueue.autoStart = true; ctx.deleteDatabase(name) }

    private val audio = SubQueueCoreTest.FakeAudio(95_000)

    @Test fun enqueueGenerateResumeAndLoad() = runBlocking<Unit> {
        val key = "https://site/v/42"
        SubsQueue.enqueue(ctx, key, 3, "42", "A video", null, SubsSettings(queueModel = WhisperModel.MEDIUM_Q5, queueTranslate = true))
        val queued = db.dao().subJob(key)!!
        assertEquals("QUEUED", queued.state); assertEquals("local:MEDIUM_Q5", queued.engine); assertTrue(queued.translate)
        assertEquals(key, db.dao().nextSubJob()!!.key)

        // first run dies on the 3rd chunk
        val engine = SubQueueCoreTest.FakeEngine(dieAt = 2)
        assertThrows(IllegalStateException::class.java) { runBlocking { SubtitleGenerator(RoomSubJobStore(db.dao())).run(key, audio, engine) } }
        assertEquals(2, db.dao().subCues(key).size)
        // process death: the database is closed and reopened
        db.close(); db = open(); SubsQueue.daoOverride = db.dao()
        val after = db.dao().subJob(key)!!
        assertEquals("RUNNING", after.state); assertEquals(2, after.chunksDone); assertEquals(4, after.chunksTotal)
        assertEquals(key, db.dao().nextSubJob()!!.key) // a RUNNING job is picked up first

        val done = SubtitleGenerator(RoomSubJobStore(db.dao())).run(key, audio, engine)
        assertEquals(SubJobState.READY, done.state)
        val gen = SubsQueue.generated(ctx, key)!!
        assertEquals(listOf(1000L, 31_000L, 61_000L, 91_000L), gen.cues.map { it.startMs })
        assertEquals("Generated (Medium, Spanish → English)", gen.label)
        assertNull(db.dao().nextSubJob())
    }

    @Test fun cancelRetryRemove() = runBlocking<Unit> {
        val key = "https://site/v/7"
        SubsQueue.enqueue(ctx, key, 1, "7", "B", null, SubsSettings())
        SubsQueue.cancel(ctx, key)
        assertEquals("CANCELLED", db.dao().subJob(key)!!.state)
        assertNull(db.dao().nextSubJob())
        // a worker writing progress after a cancel stops instead of overwriting it
        assertThrows(JobCancelled::class.java) { runBlocking { RoomSubJobStore(db.dao()).save(db.dao().subJob(key)!!.toJob().copy(state = SubJobState.RUNNING)) } }
        SubsQueue.retry(ctx, key)
        assertEquals("QUEUED", db.dao().subJob(key)!!.state)
        assertNull(SubsQueue.generated(ctx, key)) // not ready yet
        SubsQueue.remove(ctx, key)
        assertNull(db.dao().subJob(key))
    }

    @Test fun turboQueuesAsTranscript() = runBlocking<Unit> {
        SubsQueue.enqueue(ctx, "k", 1, "k", "C", null, SubsSettings(queueModel = WhisperModel.TURBO_Q5, queueTranslate = true))
        assertFalse(db.dao().subJob("k")!!.translate)
    }
}
