package com.sneha.videotracker.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sneha.videotracker.MainActivity
import com.sneha.videotracker.VideoTrackerApp
import com.sneha.videotracker.core.TestPlugins
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Live end-to-end on Robolectric: add momlover as a source through the repository, then draw the app UI. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MomLoverUiTest {
    private fun installPlugins(withNubiles: Boolean) {
        val app = ApplicationProvider.getApplicationContext<VideoTrackerApp>()
        val dir = File(app.filesDir, "plugins").apply { mkdirs() }
        if (withNubiles) File(dir, "nubiles.rse-plugin").writeText(File(TestPlugins.dir, "nubiles.rse-plugin").readText())
        app.plugins.reload()
    }

    private fun run(withNubiles: Boolean, grid: Boolean = false) {
        if (System.getProperty("live") != "true") return
        installPlugins(withNubiles)
        val app = ApplicationProvider.getApplicationContext<VideoTrackerApp>()
        val name = runBlocking { app.repository.addSource("https://momlover.com/video/recent/") }
        println("ADDED '$name' nubiles=$withNubiles")
        val vids = runBlocking { app.db.dao().allVideos() }.map { com.sneha.videotracker.data.VideoWithSource(it, "", null, null) }
        println("VIDEOS ${vids.size}: " + vids.take(30).joinToString(" || ") { "${it.video.title} <${it.video.link}>" })
        println("SOURCES " + runBlocking { app.db.dao().allSources() }.map { "${it.name} ${it.fetchUrl} net=${it.networkId} cursor=${it.nextCursor} err=${it.lastError}" })
        println("NETWORKS " + runBlocking { emptyList<com.sneha.videotracker.data.NetworkEntity>() }.map { it.name })
        val crashes = mutableListOf<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e; println("UNCAUGHT $e") }
        if (grid) runBlocking { app.prefs.setLayout(com.sneha.videotracker.data.LayoutPrefs(mode = com.sneha.videotracker.data.LayoutMode.GRID, endlessScroll = true)) }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = controller.get()
        fun idle() { try { shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(300); shadowOf(android.os.Looper.getMainLooper()).idle() } catch (e: Throwable) { println("IDLE THREW $e"); throw e } }
        idle()
        val texts = mutableListOf<String>()
        fun walk(v: android.view.View) {
            if (v is android.widget.TextView) texts += v.text.toString()
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(act.window.decorView)
        // Compose semantics: dump via accessibility nodes
        val root = act.window.decorView.createAccessibilityNodeInfo()
        fun dump(n: android.view.accessibility.AccessibilityNodeInfo?) {
            n ?: return
            n.text?.let { texts += it.toString() }
            n.contentDescription?.let { texts += it.toString() }
            for (i in 0 until n.childCount) dump(n.getChild(i))
        }
        dump(root)
        println("UI texts: " + texts.distinct().take(60))
        runBlocking { app.repository.refreshAll() }
        idle()
        val vm = androidx.lifecycle.ViewModelProvider(act)[MainViewModel::class.java]
        val src = runBlocking { app.db.dao().allSources() }.first()
        val net = src.networkId
        if (net != null) vm.go(Section.Network(net)) else vm.go(Section.All)
        idle(); Thread.sleep(1500); idle()
        vm.loadMore(); Thread.sleep(4000); idle()
        vm.loadMore(); Thread.sleep(4000); idle()
        val vids2 = runBlocking { app.db.dao().allVideos() }.map { com.sneha.videotracker.data.VideoWithSource(it, "", null, null) }
        println("AFTER LOAD MORE ${vids2.size}")
        val first = vids2.firstOrNull { it.video.link.contains("/video/watch/") } ?: vids2.firstOrNull()
        if (first != null) { vm.open(first); Thread.sleep(5000); idle(); println("OPENED ${first.video.link} details=${vm.details.value.details?.title} streams=${vm.details.value.details?.streams?.size} err=${vm.details.value.error}") }
        vm.closeVideo(); idle()
        // tap the first card's title if present
        controller.pause().stop().destroy()
        println("CRASHES ${crashes.size}")
    }

    @Test fun withNubilesPlugin() = run(true)
    @Test fun withoutPlugin() = run(false)
    @Test fun withPluginGridEndless() = run(true, grid = true)
    @Test fun withoutPluginGrid() = run(false, grid = true)
}
