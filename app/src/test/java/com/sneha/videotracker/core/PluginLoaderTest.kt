package com.sneha.videotracker.core

import com.sneha.videotracker.core.plugin.DriveStore
import com.sneha.videotracker.core.plugin.PluginException
import com.sneha.videotracker.core.plugin.PluginManager
import com.sneha.videotracker.core.plugin.Plugins
import com.sneha.videotracker.core.plugin.SitePlugin
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PluginLoaderTest {
    private fun tmp(): PluginManager { val d = Files.createTempDirectory("pl").toFile(); return PluginManager(File(d, "plugins"), File(d, "state.json")) }
    private val minimal = """{"schema":1,"id":"demo","name":"Demo","version":"1.0.0","hosts":["(^|\\.)demo\\.test$"],"engine":"htmlScanner"}"""

    private fun rejects(json: String, contains: String) {
        val e = assertThrows(PluginException::class.java) { SitePlugin.parse(json) }
        assertTrue("${e.message} should mention $contains", e.message!!.contains(contains))
    }

    @Test fun validation() {
        SitePlugin.parse(minimal)
        rejects("not json", "invalid JSON")
        rejects(minimal.replace("\"schema\":1,", ""), "schema")
        rejects(minimal.replace("\"schema\":1", "\"schema\":99"), "newer app")
        rejects(minimal.replace("\"id\":\"demo\"", "\"id\":\"Bad Id\""), "id")
        rejects(minimal.replace("\"version\":\"1.0.0\"", "\"version\":\"one\""), "version")
        rejects(minimal.replace("[\"(^|\\\\.)demo\\\\.test$\"]", "[]"), "hosts")
        rejects(minimal.replace("[\"(^|\\\\.)demo\\\\.test$\"]", "[\"(unclosed\"]"), "host pattern")
        rejects(minimal.replace("htmlScanner", "javascript"), "unknown engine")
        rejects(minimal.replace("htmlScanner", "html"), "list.items")
        rejects(minimal.replace("}", ",\"list\":{\"next\":{\"sel\":\"a\",\"regex\":\"([\"}}}").replace("}}}}", "}}}"), "bad regex")
        rejects(minimal.replace("}", ",\"list\":{\"items\":{\"css\":\"div[[\"}}}").replace("}}}}", "}}}").replace("htmlScanner", "html"), "selector")
    }

    @Test fun networkSecureDns() {
        val withNet = minimal.replace("\"engine\"", "\"request\":{\"network\":{\"secureDns\":true,\"provider\":\"google\",\"hosts\":[\"(^|\\\\.)cdn\\\\.test$\"]}},\"engine\"")
        val p = SitePlugin.parse(withNet)
        assertTrue(p.forceSecureDns)
        assertEquals("google", p.secureDnsProvider)
        assertTrue(p.coversNetworkHost("www.demo.test")); assertTrue(p.coversNetworkHost("x.cdn.test")); assertFalse(p.coversNetworkHost("other.test"))
        rejects(withNet.replace("\"google\"", "\"quad9\""), "provider")
        rejects(withNet.replace("\"secureDns\":true", "\"secureDns\":\"yes\""), "secureDns")
        rejects(withNet.replace("(^|\\\\.)cdn", "(cdn"), "request.network host")
        try {
            Plugins.set(listOf(p))
            com.sneha.videotracker.core.SecureDns.provider = com.sneha.videotracker.core.SecureDns.Provider.OFF
            assertEquals(com.sneha.videotracker.core.SecureDns.Provider.GOOGLE, com.sneha.videotracker.core.SecureDns.providerFor("x.cdn.test"))
            assertEquals(com.sneha.videotracker.core.SecureDns.Provider.OFF, com.sneha.videotracker.core.SecureDns.providerFor("other.test"))
            Plugins.set(listOf(SitePlugin.parse(withNet.replace(",\"provider\":\"google\"", ""))))
            assertEquals(com.sneha.videotracker.core.SecureDns.Provider.CLOUDFLARE, com.sneha.videotracker.core.SecureDns.providerFor("www.demo.test"))
        } finally { Plugins.set(emptyList()); com.sneha.videotracker.core.SecureDns.provider = com.sneha.videotracker.core.SecureDns.Provider.CLOUDFLARE }
    }

    @Test fun loadsOnlyValidFilesFromItsDirectory() {
        val m = tmp()
        File(m.dir, "demo.rse-plugin").writeText(minimal)
        File(m.dir, "broken.rse-plugin").writeText(minimal.replace("htmlScanner", "javascript"))
        File(m.dir, "notes.txt").writeText("hi")
        m.reload()
        assertEquals(listOf("demo"), m.installed.map { it.plugin.id })
        assertEquals(setOf("broken.rse-plugin", "notes.txt"), m.rejected.map { it.fileName }.toSet())
        assertTrue(m.rejected.first { it.fileName == "broken.rse-plugin" }.reason.contains("unknown engine"))
        assertEquals("demo", Plugins.forUrl("https://www.demo.test/x")?.id)
        m.setEnabled("demo", false)
        assertNull(Plugins.forUrl("https://www.demo.test/x"))
        m.remove("demo")
        assertTrue(m.installed.isEmpty())
    }

    @Test fun newerInstallReplacesOlder() {
        val m = tmp()
        m.installText(minimal, null)
        m.installText(minimal.replace("1.0.0", "1.2.0"), "https://x.test/demo.rse-plugin")
        assertEquals("1.2.0", m.installed.single().plugin.version)
        assertEquals(1, m.dir.listFiles()!!.size)
        val offer = PluginManager.parseIndex(JSONObject("""{"plugins":[{"id":"demo","name":"Demo","version":"1.3","file":"demo.rse-plugin","hosts":["demo"]}]}"""),
            "https://raw.example/plugins/index.json").single()
        assertEquals("https://raw.example/plugins/demo.rse-plugin", offer.url)
        assertEquals(PluginManager.STATUS_UPDATE, m.status(offer))
    }

    @Test fun missingPluginIsNamed() {
        val m = tmp(); m.reload()
        Plugins.setKnown(listOf(Plugins.Known("pornhub", "Pornhub", listOf(Regex("pornhub")))))
        assertEquals("Pornhub", Plugins.missingFor("https://www.pornhub.org/channels/brazzers")?.name)
        val e = assertThrows(SourceException::class.java) { SourceFetcher().fetch(SourceType.SCRAPE, "https://www.pornhub.org/channels/brazzers") }
        assertTrue(e.message!!.contains("Needs the \"Pornhub\" plugin"))
        Plugins.setKnown(emptyList())
    }

    @Test fun driveFolderViewAndConfirmPage() {
        val html = """<div class="flip-entries"><div class="flip-entry" id="entry-1AbCdEfGhIjKlMnOp" tabindex="0" role="link"><div class="flip-entry-info">
            <a href="https://drive.google.com/file/d/1AbCdEfGhIjKlMnOp/view?usp=drive_web"><div class="flip-entry-title">index.json</div></a></div></div>
            <div class="flip-entry" id="entry-2ZyXwVuTsRqPoNm" tabindex="0"><div class="flip-entry-title">pornhub.rse-plugin</div></div></div>"""
        assertEquals(listOf("index.json" to "1AbCdEfGhIjKlMnOp", "pornhub.rse-plugin" to "2ZyXwVuTsRqPoNm"), DriveStore.parseFolderView(html).map { it.name to it.id })
        assertEquals("12pY26IpGq3Nv-nHsaJOJjF8wKmxOxb_9", DriveStore.folderId("https://drive.google.com/drive/folders/12pY26IpGq3Nv-nHsaJOJjF8wKmxOxb_9?usp=sharing"))
        assertEquals("12pY26IpGq3Nv-nHsaJOJjF8wKmxOxb_9", DriveStore.folderId("12pY26IpGq3Nv-nHsaJOJjF8wKmxOxb_9"))
        val warn = """<form id="download-form" action="https://drive.usercontent.google.com/download" method="get"><input type="hidden" name="id" value="X1"><input type="hidden" name="export" value="download"><input type="hidden" name="confirm" value="t"><input type="hidden" name="uuid" value="u-1"></form>"""
        assertEquals("https://drive.usercontent.google.com/download?id=X1&export=download&confirm=t&uuid=u-1", DriveStore.confirmUrl(warn))
        val offers = PluginManager.parseIndex(JSONObject("""{"plugins":[{"id":"pornhub","name":"Pornhub","version":"1.0.0","file":"pornhub.rse-plugin","hosts":["pornhub"]}]}"""),
            "https://drive.google.com/drive/folders/F", mapOf("pornhub.rse-plugin" to "2ZyXwVuTsRqPoNm"))
        assertEquals("https://drive.google.com/uc?export=download&id=2ZyXwVuTsRqPoNm", offers.single().url)
    }
}
