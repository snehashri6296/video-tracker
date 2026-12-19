package com.sneha.videotracker.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app Settings screen: categories start closed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val dir = System.getProperty("screenshotDir") ?: "build/screenshots"

    @Config(sdk = [34], qualifiers = "w393dp-h851dp-port-xxhdpi")
    @Test fun settingsCollapsed() {
        val vm = MainViewModel(compose.activity.application)
        compose.setContent { MaterialTheme { SettingsScreen(vm, {}, {}, {}, {}, {}, SnackbarHostState()) } }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$dir/settings_collapsed.png")
    }
}
