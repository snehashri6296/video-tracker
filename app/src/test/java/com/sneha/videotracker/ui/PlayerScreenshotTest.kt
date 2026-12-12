package com.sneha.videotracker.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.sneha.videotracker.core.Stream
import com.sneha.videotracker.subs.SubsPrefs
import com.sneha.videotracker.subs.SubsSettings
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders the player panel and the player inline/fullscreen to PNGs in app/screenshots for a visual check. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class PlayerScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val dir = System.getProperty("screenshotDir") ?: "build/screenshots"
    private val streams = listOf(Stream("https://example.com/a.mp4", "1080p"), Stream("https://example.com/b.mp4", "720p"))

    @Composable private fun Panel() = PlayerPanelContent(
        speed = 1.5f, onSpeed = {}, fit = FitMode.FIT, onFit = {}, zoom = 1f, onResetZoom = {}, rotationLocked = false, onToggleRotationLock = {},
        quality = listOf(Opt("Auto", true) {}, Opt("1080p · 4200 kbps", false) {}, Opt("720p · 2400 kbps", false) {}, Opt("Stream: 720p", false) {}),
        audio = listOf(Opt("English · en", true) {}, Opt("Japanese · ja", false) {}),
        ccOn = true, onCc = {}, settings = SubsSettings(enabled = true), onSettings = {},
    )

    private fun panel(name: String, open: Boolean) {
        compose.setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface { CompositionLocalProvider(LocalSectionsOpen provides open) { Panel() } } } }
        compose.onRoot().captureRoboImage("$dir/$name.png")
    }

    @Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xxhdpi") @Test fun panelCollapsedPortrait() = panel("player_panel_collapsed_portrait", false)
    @Config(sdk = [34], qualifiers = "w393dp-h2000dp-port-xxhdpi") @Test fun panelExpandedPortrait() = panel("player_panel_expanded_portrait", true)

    private fun player(name: String, fullscreen: Boolean, sheet: Boolean) {
        SubsPrefs.update(androidx.test.core.app.ApplicationProvider.getApplicationContext()) { it.copy(enabled = true, backgroundAudio = false) }
        val p = ExoPlayer.Builder(compose.activity).build()
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(if (fullscreen) Modifier.fillMaxSize().background(Color.Black) else Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                    VideoPlayer(p, streams[0], "https://example.com/v", fullscreen, {}, streams = streams)
                }
                if (sheet) PlayerPanelSheet({}) { Panel() }
            }
        }
        compose.waitForIdle()
        captureScreenRoboImage("$dir/$name.png")
        p.release()
    }

    @Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xxhdpi") @Test fun inlinePortrait() = player("player_inline_portrait", false, false)
    @Config(sdk = [34], qualifiers = "w851dp-h393dp-land-xxhdpi") @Test fun fullscreenLandscape() = player("player_fullscreen_landscape", true, false)
    @Config(sdk = [34], qualifiers = "w851dp-h393dp-land-xxhdpi") @Test fun panelOverFullscreenLandscape() = player("player_panel_over_fullscreen_landscape", true, true)
    @Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xxhdpi") @Test fun panelOverPortrait() = player("player_panel_over_portrait", false, true)
}
