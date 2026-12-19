package com.sneha.videotracker.ui

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Rotation bug (v4.1): MainActivity declared no configChanges, so turning the phone destroyed and recreated the
 * activity, which released the ExoPlayer in DetailsScreen and dropped back to the poster. This test fails on v4.1's
 * manifest and passes now: rotation keeps the same activity, composition and player.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerConfigTest {
    private fun info(): ActivityInfo {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        return ctx.packageManager.getActivityInfo(ComponentName(ctx, com.sneha.videotracker.MainActivity::class.java), PackageManager.GET_META_DATA)
    }

    @Test fun rotationDoesNotRecreateTheActivity() {
        val c = info().configChanges
        for ((name, flag) in listOf("orientation" to ActivityInfo.CONFIG_ORIENTATION, "screenSize" to ActivityInfo.CONFIG_SCREEN_SIZE,
                "smallestScreenSize" to ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE, "screenLayout" to ActivityInfo.CONFIG_SCREEN_LAYOUT))
            assertTrue("MainActivity must handle $name itself", c and flag != 0)
    }

    @Test fun pictureInPictureDeclared() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val xml = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SERVICES).services.orEmpty().map { it.name }
        assertTrue(xml.contains("com.sneha.videotracker.ui.PlaybackService"))
    }

    @Test fun gestureMath() {
        assertEquals(55_000L, seekTargetFor(10_000, 0.5f, 600_000))
        assertEquals(0L, seekTargetFor(10_000, -1f, 600_000))
        assertEquals(600_000L, seekTargetFor(590_000, 1f, 600_000))
        assertEquals("1:05", formatMs(65_000)); assertEquals("1:01:01", formatMs(3_661_000))
        assertEquals(listOf(0.25f, 3f), listOf(SPEEDS.first(), SPEEDS.last()))
    }
}
