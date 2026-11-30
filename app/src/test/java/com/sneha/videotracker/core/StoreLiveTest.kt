package com.sneha.videotracker.core

import com.sneha.videotracker.core.plugin.PluginManager
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** -Dlive=true -Dstore=<drive folder> and/or -Dindex=<index url>: lists and installs every plugin into a temp plugins dir. */
class StoreLiveTest {
    private fun run(block: (PluginManager) -> List<com.sneha.videotracker.core.plugin.PluginOffer>) {
        val d = Files.createTempDirectory("store").toFile()
        val m = PluginManager(File(d, "plugins"), File(d, "state.json"))
        val offers = block(m)
        println("OFFERS ${offers.size}: " + offers.joinToString { "${it.name} ${it.version} [${m.status(it)}]" })
        offers.forEach { o -> val p = m.install(o); println("INSTALLED ${p.id} ${p.version} -> ${File(m.dir, p.id + ".rse-plugin").length()} bytes, status now ${m.status(o)}") }
        println("REGISTERED ${m.installed.size}, rejected ${m.rejected.size}")
    }

    @Test fun driveStore() {
        assumeTrue(System.getProperty("live") == "true" && !System.getProperty("store").isNullOrBlank())
        run { m -> m.storeFolder = System.getProperty("store")!!; m.fetchStore() }
    }

    @Test fun githubIndex() {
        assumeTrue(System.getProperty("live") == "true" && !System.getProperty("index").isNullOrBlank())
        run { m -> m.indexUrls = listOf(System.getProperty("index")!!); m.fetchIndexes().also { require(it.second.isEmpty()) { it.second.toString() } }.first }
    }
}
