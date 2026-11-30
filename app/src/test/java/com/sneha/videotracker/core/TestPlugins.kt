package com.sneha.videotracker.core

import com.sneha.videotracker.core.plugin.Plugins
import com.sneha.videotracker.core.plugin.SitePlugin
import java.io.File

/** Loads the repo's plugins/ folder (the same files the app downloads) for unit tests. */
object TestPlugins {
    val dir: File get() = File(System.getProperty("pluginsDir") ?: "../plugins")
    val all: List<SitePlugin> by lazy {
        dir.listFiles { f -> f.name.endsWith(".rse-plugin") }!!.sortedBy { it.name }.map { SitePlugin.parse(it.readText()) }
    }
    fun load() = Plugins.set(all)
    fun get(id: String) = all.first { it.id == id }
}
