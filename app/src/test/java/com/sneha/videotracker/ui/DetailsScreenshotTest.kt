package com.sneha.videotracker.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.ui.PlayerView
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.sneha.videotracker.data.VideoEntity
import com.sneha.videotracker.data.VideoWithSource
import com.sneha.videotracker.subs.SubsPrefs
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real DetailsScreen: inline player, fullscreen, and the settings sheet over fullscreen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class DetailsScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val dir = System.getProperty("screenshotDir") ?: "build/screenshots"

    private fun playerViews(v: android.view.View, out: MutableList<PlayerView>) {
        if (v is PlayerView) out += v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) playerViews(v.getChildAt(i), out)
    }

    private fun shoot(prefix: String) {
        val app = compose.activity.application as com.sneha.videotracker.VideoTrackerApp
        SubsPrefs.update(app) { it.copy(enabled = true, backgroundAudio = false) }
        val vm = MainViewModel(app)
        val video = VideoEntity(sourceId = -1, videoKey = "s1", title = "Test clip", link = "https://example.com/v/2", thumbnail = null,
            publishedAt = null, firstSeenAt = 0, sortTime = 0, isNew = false, mediaType = "video", fileUrl = "https://example.com/v/2.mp4")
        vm.open(VideoWithSource(video, "Example", null, null))
        compose.setContent { MaterialTheme { DetailsScreen(vm, onBack = {}) } }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Play", useUnmergedTree = true).onFirst().performClick()
        compose.waitForIdle()
        captureScreenRoboImage("$dir/${prefix}_inline.png")
        val pv = mutableListOf<PlayerView>().also { playerViews(compose.activity.window.decorView, it) }.single()
        compose.runOnUiThread { pv.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_fullscreen).performClick() }
        compose.waitForIdle()
        captureScreenRoboImage("$dir/${prefix}_fullscreen.png")
        compose.onAllNodesWithText("⚙", useUnmergedTree = true).onFirst().performClick()
        compose.waitForIdle()
        captureScreenRoboImage("$dir/${prefix}_panel_over_fullscreen.png")
        assertEquals(1, mutableListOf<PlayerView>().also { playerViews(compose.activity.window.decorView, it) }.size)
    }

    @Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xxhdpi") @Test fun portrait() = shoot("details_portrait")
    @Config(sdk = [34], qualifiers = "w851dp-h393dp-land-xxhdpi") @Test fun landscape() = shoot("details_landscape")
}
