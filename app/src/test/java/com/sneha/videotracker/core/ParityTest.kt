package com.sneha.videotracker.core

import com.sneha.videotracker.core.plugin.AlgoliaEngine
import com.sneha.videotracker.core.plugin.PluginEngine
import com.sneha.videotracker.core.plugin.Plugins
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Parity: every downloadable plugin must parse the saved pages exactly like v2.5's compiled-in rules did
 * (golden files were recorded from v2.5 before those rules were deleted).
 */
class ParityTest {
    @Before fun setUp() = TestPlugins.load()

    private val api = object : ParityDump.Api {
        override fun list(html: String, url: String) = HtmlScanner.scrapeVideos(html, url)
        override fun next(html: String, url: String) = HtmlScanner.nextPageUrl(html, url)
        override fun sourceName(html: String, url: String) = Plugins.forUrl(url)?.let { PluginEngine.sourceName(it, html, url) }
        override fun details(html: String, url: String): VideoDetails {
            val p = Plugins.forUrl(url)
            val g = DetailsExtractor.extract(html, url)
            val d = p?.let { PluginEngine.enrich(it, g, html, url) } ?: g
            return d.copy(studio = d.studio ?: p?.let { PluginEngine.studioFromPage(it, html, url) })
        }
        override fun studioFromPage(html: String, url: String) = Plugins.forUrl(url)?.let { PluginEngine.studioFromPage(it, html, url) }
    }

    private fun golden(name: String) = JSONObject(ParityTest::class.java.getResourceAsStream("/golden/$name.json")!!.bufferedReader().readText())

    @Test fun pluginsMatchV25() {
        val report = StringBuilder()
        val failures = mutableListOf<String>()
        for (f in ParityDump.fixtures) {
            val now = if (f.kind == "gamma") gammaDump(f) else ParityDump.dump(f, api)
            val old = golden(f.name)
            val same = now.similar(old)
            val summary = when (f.kind) {
                "list" -> "items ${old.optInt("count")} -> ${now.optInt("count")}, next ${now.opt("next")}, name ${now.opt("sourceName")}, studios ${studios(now)}"
                "details" -> "streams ${old.getJSONArray("streams").length()} -> ${now.getJSONArray("streams").length()}, studio ${now.opt("studio")}, tags ${now.getJSONArray("tags").length()}, download ${if (now.isNull("download")) "none" else "yes"}"
                else -> "config ${now.opt("config")}"
            }
            report.append("${if (same) "SAME   " else "DIFFERS"} ${f.name}: $summary\n")
            if (!same) {
                diff(old, now, f.name, report)
                // nb_*: Nubiles 1.1.0 intentionally changed these (day-only dates, only this video's models)
                if (f.name != "ph_list_alt" && f.name != "nb_list" && f.name != "nb_video") failures += f.name
            }
        }
        println(report)
        assertTrue("Parity differences: $failures\n$report", failures.isEmpty())
        // The alternate Pornhub layout v2.5 couldn't read now works
        assertTrue(ParityDump.dump(ParityDump.fixtures.first { it.name == "ph_list_alt" }, api).getInt("count") > 0)
    }

    private fun studios(o: JSONObject): String {
        val a = o.getJSONArray("items")
        return (0 until a.length()).mapNotNull { a.getJSONObject(it).optString("studio").takeIf { s -> s.isNotEmpty() && s != "null" } }.distinct().size.toString()
    }

    private fun diff(a: JSONObject, b: JSONObject, name: String, out: StringBuilder) {
        (a.keySet() + b.keySet()).forEach { k ->
            val x = a.opt(k); val y = b.opt(k)
            if (x.toString() != y.toString()) out.append("    $name.$k: ${x.toString().take(300)}\n         -> ${y.toString().take(300)}\n")
        }
    }

    private fun gammaDump(f: ParityDump.Fixture): JSONObject {
        val p = Plugins.forUrl(f.url)!!
        val c = AlgoliaEngine.config(p, ParityDump.html(f.name), f.url)
        return JSONObject().put("url", f.url).put("config", c?.let { JSONObject().put("app", it.appId).put("filter", it.filter).put("origin", it.origin) } ?: JSONObject.NULL)
    }

    @Test fun everyPluginIsValidAndListedInIndex() {
        val index = JSONObject(java.io.File(TestPlugins.dir, "index.json").readText())
        val ids = (0 until index.getJSONArray("plugins").length()).map { index.getJSONArray("plugins").getJSONObject(it).getString("id") }.toSet()
        assertEquals(TestPlugins.all.map { it.id }.toSet(), ids)
        assertEquals(12, TestPlugins.all.size)
    }
}
