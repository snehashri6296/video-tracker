package com.sneha.videotracker.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.ui.PlayerView
import com.sneha.videotracker.data.VideoEntity
import com.sneha.videotracker.data.VideoWithSource
import com.sneha.videotracker.subs.SubsPrefs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v4.3 crash (Sneha's log, 00:13 IST): "Cannot insert LayoutNode … because it already has a parent", from movableContentOf
 * moving the player between the inline box and the fullscreen box. Toggles fullscreen 10 times, rotates, toggles CC and
 * opens the settings panel while toggling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xxhdpi")
class FullscreenToggleTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun playerViews(v: android.view.View, out: MutableList<PlayerView>) {
        if (v is PlayerView) out += v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) playerViews(v.getChildAt(i), out)
    }
    private fun views(): List<PlayerView> = mutableListOf<PlayerView>().also { playerViews(compose.activity.window.decorView, it) }

    private fun clickDesc(desc: String) {
        val nodes = compose.onAllNodesWithContentDescription(desc, useUnmergedTree = true)
        if (nodes.fetchSemanticsNodes().isNotEmpty()) { nodes.onFirst().performClick(); return }
        // clickable nodes without a description: find by text
        compose.onAllNodesWithText(desc, useUnmergedTree = true).onFirst().performClick()
    }

    @Test fun fullscreenTogglesDoNotCrash() {
        val app = compose.activity.application as com.sneha.videotracker.VideoTrackerApp
        SubsPrefs.update(app) { it.copy(enabled = true, backgroundAudio = false) }
        val vm = MainViewModel(app)
        val video = VideoEntity(sourceId = -1, videoKey = "t1", title = "Test clip", link = "https://example.com/v/1", thumbnail = null,
            publishedAt = null, firstSeenAt = 0, sortTime = 0, isNew = false, mediaType = "video", fileUrl = "https://example.com/v/1.mp4")
        vm.open(VideoWithSource(video, "Example", null, null))
        compose.setContent { MaterialTheme { DetailsScreen(vm, onBack = {}) } }
        compose.waitForIdle()
        if (compose.onAllNodesWithContentDescription("Play", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            println("SEMANTICS: " + compose.onRoot(useUnmergedTree = true).printToString())
        clickDesc("Play")
        compose.waitForIdle()
        println("PLAYERVIEWS after play: ${views().size} slot?")
        val first = views().singleOrNull()
        assertNotNull("player shown after Play", first)

        fun toggle() {
            val pv = runCatching { views().first() }.getOrElse {
                println("SEMANTICS at toggle: " + compose.onRoot(useUnmergedTree = true).printToString())
                println("DETAILS error: " + vm.details.value)
                throw it
            }
            compose.runOnUiThread { pv.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_fullscreen).performClick() }
            compose.waitForIdle()
        }
        repeat(10) { i ->
            toggle()
            val pv = views().single()
            println("TOGGLE ${i + 1}: player ${pv.width}x${pv.height} same=${pv === first}")
            assertSame("same PlayerView after toggle ${i + 1}", first, pv)
        }
        // rotate to landscape and back
        compose.activityRule.scenario.onActivity { it.resources.configuration.orientation }
        RuntimeEnvironmentRotate(android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        RuntimeEnvironmentRotate(android.content.res.Configuration.ORIENTATION_PORTRAIT)
        // CC and the settings panel while toggling
        repeat(4) {
            runCatching { compose.onAllNodesWithText("CC", substring = true, useUnmergedTree = true).onFirst().performClick() }
            compose.waitForIdle()
            runCatching { compose.onAllNodesWithText("⚙", useUnmergedTree = true).onFirst().performClick() }
            compose.waitForIdle()
            // close the sheet if it is open (not the screen itself)
            if (compose.onAllNodesWithText("Player settings", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
                compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
                compose.waitForIdle()
            }
            toggle()
        }
        assertEquals("one PlayerView", 1, views().size)
        assertSame("the same PlayerView instance throughout", first, views().first())
    }

    private fun RuntimeEnvironmentRotate(o: Int) {
        compose.activityRule.scenario.onActivity { a ->
            a.resources.configuration.orientation = o
            // deliver the configuration change the way Android does when the activity handles it itself (no recreation)
            val cfg = android.content.res.Configuration(a.resources.configuration).apply { orientation = o }
            a.onConfigurationChanged(cfg)
        }
        compose.waitForIdle()
        println("ROTATE $o: players=${views().size} ${views().firstOrNull()?.let { "${it.width}x${it.height}" }}")
    }
}
