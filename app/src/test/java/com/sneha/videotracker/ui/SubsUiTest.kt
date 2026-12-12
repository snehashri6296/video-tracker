package com.sneha.videotracker.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.sneha.videotracker.core.Stream
import com.sneha.videotracker.data.*
import com.sneha.videotracker.subs.SubsPrefs
import com.sneha.videotracker.subs.SubsQueue
import com.sneha.videotracker.subs.WhisperModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The card icon in every state, the Subtitles tab, the queue model picker, and the player using generated subtitles. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SubsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val dir = System.getProperty("screenshotDir") ?: "build/screenshots"
    private val now = 1_765_000_000_000L

    private fun video(i: Int, title: String) = VideoWithSource(VideoEntity(sourceId = 1, videoKey = "$i", title = title, link = "https://site/v/$i",
        thumbnail = null, publishedAt = now, firstSeenAt = now, sortTime = now - i, isNew = false), "Example source", null, null)
    private fun job(i: Int, state: String, done: Int = 0, total: Int = 0, stage: String = "", err: String? = null, eta: Long = 0, engine: String = "local:SMALL_Q5", lang: String? = null) =
        SubJobEntity("https://site/v/$i", 1, "$i", listOf("", "Not queued", "Queued video", "Generating video", "Ready video", "Failed video")[i], null, state, engine, true,
            stage, done, total, total * 30_000L, lang, err, eta, now - i, now)

    private val videos = (1..5).map { video(it, listOf("", "Not queued", "Queued video", "Generating video", "Ready video", "Failed video")[it]) }
    private val jobs = listOf(job(2, "QUEUED"), job(3, "RUNNING", 12, 40, "Recognising chunk 13 of 40", eta = 33 * 60_000L, lang = "Spanish"),
        job(4, "READY", 40, 40, "Done", lang = "Spanish"), job(5, "FAILED", 3, 40, err = "HTTP 403 for audio (members-only?)")).associateBy { it.key }

    private fun cards(mode: LayoutMode, name: String, taps: MutableList<String>) {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalSubs provides SubsUiState(jobs) { k, _, _, _, _ -> taps += k }) {
                    Surface { VideoCollection(listOf(VideoGroup(null, null, videos)), LayoutPrefs(mode = mode), "empty", {}, {}) }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$dir/$name.png")
    }

    @Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xxhdpi")
    @Test fun cardIconStatesGrid() {
        val taps = mutableListOf<String>()
        cards(LayoutMode.GRID, "subs_card_icons_grid", taps)
        compose.onNodeWithContentDescription("Generate subs").assertExists()
        compose.onNodeWithContentDescription("Subs queued").assertExists()
        compose.onNodeWithContentDescription("Generating subs 30%").assertExists()
        compose.onNodeWithContentDescription("Subs ready").assertExists()
        compose.onNodeWithContentDescription("Subs failed").assertExists()
        compose.onNodeWithContentDescription("Generate subs").performClick()
        assertEquals(listOf("https://site/v/1"), taps)
    }

    @Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xxhdpi")
    @Test fun cardIconStatesList() {
        cards(LayoutMode.LIST, "subs_card_icons_list", mutableListOf())
        assertEquals(5, compose.onAllNodesWithTag("subs-icon").fetchSemanticsNodes().size)
    }

    @Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xxhdpi")
    @Test fun cardIconStatesCompact() {
        cards(LayoutMode.COMPACT, "subs_card_icons_compact", mutableListOf())
        assertEquals(5, compose.onAllNodesWithTag("subs-icon").fetchSemanticsNodes().size)
    }

    @Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xxhdpi")
    @Test fun subtitlesTab() {
        val retried = mutableListOf<String>(); val opened = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                SubtitlesScreen(jobs.values.toList() + job(1, "CANCELLED"), onBack = {}, onOpen = { opened += it.key }, onRetry = { retried += it.key }, onCancel = {}, onRemove = {}, onModels = {})
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$dir/subs_tab.png")
        compose.onNodeWithText("Recognising chunk 13 of 40 · 30% · ~33 min left · Small · to English").assertExists()
        compose.onNodeWithText("Failed: HTTP 403 for audio (members-only?)").assertExists()
        compose.onNodeWithText("Ready · Spanish · Small · to English").assertExists()
        compose.onNodeWithTag("subjob-FAILED").onChildren().filterToOne(hasText("Retry")).performClick()
        assertEquals(listOf("https://site/v/5"), retried)
        compose.onNodeWithText("Watch").performClick()
        assertEquals(listOf("https://site/v/4"), opened)
    }

    @Config(sdk = [34], qualifiers = "w393dp-h1600dp-port-xxhdpi")
    @Test fun queueModelPicker() {
        SubsPrefs.set(com.sneha.videotracker.subs.SubsSettings(queueModel = WhisperModel.MEDIUM_Q5, queueTranslate = true))
        compose.setContent { MaterialTheme { Surface { Column { QueueModelList {} } } } }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$dir/subs_model_picker.png")
        compose.onNodeWithText("Original language only (no translation)").assertExists()
        compose.onNodeWithText("For translating to English, Medium is the recommended choice.").assertExists()
        compose.onNodeWithTag("queue-model-LARGE_Q5").performClick()
        assertEquals(WhisperModel.LARGE_Q5, SubsPrefs.state.value.queueModel)
    }

    @Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xxhdpi")
    @Test fun playerLoadsGeneratedSubtitles() = runBlocking<Unit> {
        val db = androidx.room.Room.inMemoryDatabaseBuilder(compose.activity, TrackerDb::class.java).allowMainThreadQueries().build()
        SubsQueue.daoOverride = db.dao()
        try {
            val key = "https://site/v/4"
            db.dao().upsertSubJob(job(4, "READY", 40, 40, "Done", lang = "Spanish"))
            db.dao().insertSubCues(listOf(SubCueEntity(jobKey = key, chunk = 0, startMs = 0, endMs = 60_000, text = "Hello from generated subtitles")))
            SubsPrefs.update(compose.activity) { it.copy(enabled = false, backgroundAudio = false) }
            val p = ExoPlayer.Builder(compose.activity).build()
            compose.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                        VideoPlayer(p, Stream("https://example.com/a.mp4", "720p"), key, false, {}, generatedKey = key)
                    }
                }
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Hello from generated subtitles").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("CC ●").assertExists() // turned on by itself
            captureScreenRoboImage("$dir/subs_player_generated.png")
            compose.onNodeWithText("⚙").performClick()
            compose.waitForIdle()
            compose.onAllNodesWithText("Generated (Small, Spanish → English)").onFirst().assertExists()
            captureScreenRoboImage("$dir/subs_player_panel_generated.png")
            p.release()
        } finally { SubsQueue.daoOverride = null; db.close() }
    }
}
