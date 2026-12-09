package com.sneha.videotracker.core

import com.sneha.videotracker.core.plugin.BooruEngine
import com.sneha.videotracker.core.plugin.Plugins
import com.sneha.videotracker.core.plugin.SiteSearch
import com.sneha.videotracker.core.plugin.SitePlugin
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.URLDecoder

/** rule34 plugin + booru engine: API (with key), HTML fallback (no key), paging, safety filter, search. */
class BooruEngineTest {
    private val p: SitePlugin get() = TestPlugins.get("rule34")
    private val list = "https://rule34.xxx/index.php?page=post&s=list&tags=all"

    @Before fun setUp() { TestPlugins.load(); Plugins.setSettings(emptyMap()) }
    @After fun tearDown() { Plugins.setSettings(emptyMap()) }

    private fun post(id: Int, tags: String, file: String = "https://api-cdn.rule34.xxx/images/1/abc$id.jpeg") = """
        {"preview_url":"https://api-cdn.rule34.xxx/thumbnails/1/thumbnail_abc$id.jpg","sample_url":"https://api-cdn.rule34.xxx/samples/1/sample_abc$id.jpg",
         "file_url":"$file","directory":1,"hash":"abc$id","width":1200,"height":1600,"id":$id,"image":"abc$id.jpeg","change":1733800000,
         "owner":"someone","parent_id":0,"rating":"explicit","sample":true,"sample_height":1133,"sample_width":850,"score":${id % 50},
         "tags":"$tags","source":"","status":"active","has_notes":false,"comment_count":0}""".trimIndent()

    private fun apiPage(n: Int, from: Int = 1000) = "[" + (0 until n).joinToString(",") { post(from - it, "1girl blonde_hair solo") } + "]"

    private fun html(n: Int, from: Int = 500) = """<html><body><div class="image-list">""" + (0 until n).joinToString("") { i ->
        val id = from - i
        """<span id="s$id" class="thumb"><a id="p$id" href="index.php?page=post&amp;s=view&amp;id=$id"><img src="https://wimg.rule34.xxx/thumbnails/9/thumbnail_h$id.jpg?$id" alt="1girl solo ${if (i == 1) "video animated" else "blonde_hair"}  score:${i} rating:explicit" title=" 1girl solo ${if (i == 1) "video animated" else "blonde_hair"}  score:${i} rating:explicit" class="preview"/></a></span>"""
    } + "</div></body></html>"

    @Test fun pluginParses() {
        assertEquals("booru", p.engine); assertTrue(p.isImageSite); assertTrue(p.tagSearch)
        assertEquals(listOf("api_key", "user_id"), p.settings.map { it.key })
        assertTrue(p.settings.first().secret)
        assertNotNull(p.search)
    }

    @Test fun withoutKeyUsesHtmlListWithSafetyExclusions() {
        val urls = mutableListOf<String>()
        val r = BooruEngine.page(p, BooruEngine.sourceUrl(p, list), null) { u -> urls += u; html(42) }
        assertEquals(1, urls.size)
        assertTrue(urls[0].startsWith("https://rule34.xxx/index.php?page=post&s=list"))
        val tags = URLDecoder.decode(urls[0].substringAfter("tags="), "UTF-8").split(" ")
        assertTrue(tags.containsAll(listOf("-loli", "-shota", "-cub", "-young", "-child", "-underage", "-toddlercon")))
        assertEquals(42, r.items.size)
        assertEquals("html:1", r.next)
        val first = r.items.first()
        assertEquals("500", first.key)
        assertEquals("https://rule34.xxx/index.php?page=post&s=view&id=500", first.link)
        assertEquals("https://wimg.rule34.xxx/thumbnails/9/thumbnail_h500.jpg?500", first.thumbnail)
        assertEquals(listOf("1girl", "solo", "blonde_hair"), first.tags)
        assertEquals(MediaTypes.IMAGE, first.mediaType)
        assertNull(first.mediaUrl) // resolved from the post page in the viewer
        assertEquals("Score 0 · explicit", first.info)
        assertEquals(MediaTypes.VIDEO, r.items[1].mediaType)
        // Page 2 = pid offset 42 on the same URL
        BooruEngine.page(p, BooruEngine.sourceUrl(p, list), r.next) { u -> urls += u; html(42, 458) }
        assertTrue(urls[1].endsWith("&pid=42") || urls[1].contains("pid=42"))
    }

    @Test fun firstHtmlPageIsTheStoredSourceUrl() {
        // The browser fallback opens the source URL; page 0 must be exactly that URL so the captured page is reused
        val src = BooruEngine.sourceUrl(p, "https://rule34.xxx/index.php?page=post&s=list&tags=blonde_hair+-sketch")
        var asked = ""
        BooruEngine.page(p, src, null) { u -> asked = u; html(3) }
        assertEquals(src, asked)
        assertEquals(listOf("blonde_hair", "-sketch"), BooruEngine.tagsOf(p, src).take(2))
    }

    @Test fun withKeyUsesApi() {
        Plugins.setSettings(mapOf("rule34" to mapOf("api_key" to "KEY123", "user_id" to "42")))
        val urls = mutableListOf<String>()
        val src = BooruEngine.sourceUrl(p, "https://rule34.xxx/index.php?page=post&s=list&tags=blonde_hair")
        val r = BooruEngine.page(p, src, null) { u -> urls += u; apiPage(100) }
        val u = urls.single()
        assertTrue(u, u.startsWith("https://api.rule34.xxx/index.php?page=dapi&s=post&q=index&json=1&limit=100&pid=0&tags="))
        assertTrue(u.contains("api_key=KEY123") && u.contains("user_id=42"))
        assertTrue(URLDecoder.decode(u.substringAfter("tags=").substringBefore("&"), "UTF-8").startsWith("blonde_hair -loli"))
        assertEquals(100, r.items.size)
        assertEquals("api:1", r.next)
        val it = r.items.first()
        assertEquals("1000", it.key)
        assertEquals("https://rule34.xxx/index.php?page=post&s=view&id=1000", it.link)
        assertEquals("https://api-cdn.rule34.xxx/thumbnails/1/thumbnail_abc1000.jpg", it.thumbnail)
        assertEquals("https://api-cdn.rule34.xxx/samples/1/sample_abc1000.jpg", it.mediaUrl)
        assertEquals("https://api-cdn.rule34.xxx/images/1/abc1000.jpeg", it.fileUrl)
        assertEquals(0.75f, it.aspect!!, 0.001f)
        assertEquals("Score 0 · explicit · 1200×1600", it.info)
        assertEquals(listOf("1girl", "blonde_hair", "solo"), it.tags)
        // Short page = last page
        val last = BooruEngine.page(p, src, "api:1") { u2 -> urls += u2; apiPage(12, 900) }
        assertTrue(urls[1].contains("&pid=1&"))
        assertNull(last.next)
        assertNull(BooruEngine.page(p, src, "api:2") { "" }.next)
    }

    @Test fun apiMediaTypes() {
        Plugins.setSettings(mapOf("rule34" to mapOf("api_key" to "k", "user_id" to "1")))
        val body = "[" + post(1, "a", "https://x.test/images/1/a.mp4") + "," + post(2, "b", "https://x.test/images/1/b.gif") + "," + post(3, "c", "https://x.test/images/1/c.webm?3") + "]"
        val items = BooruEngine.parseApi(p, body)
        assertEquals(listOf("video", "gif", "video"), items.map { it.mediaType })
        assertEquals("https://x.test/images/1/a.mp4", items[0].mediaUrl) // clips play the file, not the sample
    }

    @Test fun apiAuthErrorIsReported() {
        Plugins.setSettings(mapOf("rule34" to mapOf("api_key" to "bad", "user_id" to "1")))
        val e = runCatching { BooruEngine.page(p, list, null) { "\"Missing authentication. Go to api.rule34.xxx for more information\"" } }.exceptionOrNull()
        assertTrue(e is SourceException)
        assertTrue(e!!.message!!.contains("Missing authentication"))
    }

    @Test fun safetyFilterDropsUnderagePostsAlways() {
        Plugins.setSettings(mapOf("rule34" to mapOf("api_key" to "k", "user_id" to "1")))
        val body = "[" + listOf(post(1, "1girl solo"), post(2, "1girl loli"), post(3, "shota 1boy"), post(4, "furry cub"), post(5, "oppai_loli big_breasts"),
            post(6, "young adult"), post(7, "childhood_friend 1girl"), post(8, "toddlercon"), post(9, "Underage")).joinToString(",") + "]"
        val r = BooruEngine.page(p, list, null) { body }
        assertEquals(listOf("1", "7"), r.items.map { it.key })
        assertTrue(SafetyFilter.isBlockedTag("loli_bait"))
        assertFalse(SafetyFilter.isBlockedTag("lolipop_chainsaw".replace("lolipop", "lollipop")))
        assertFalse(SafetyFilter.isBlockedTag("blonde_hair"))
    }

    @Test fun searchBuildsSafeTagQuery() {
        val u = SiteSearch.buildUrl(p, "blonde_hair  -sketch loli")!!
        val terms = URLDecoder.decode(u.substringAfter("tags="), "UTF-8").split(" ")
        assertEquals(listOf("blonde_hair", "-sketch"), terms.take(2))
        assertFalse("loli" in terms)
        assertTrue("-loli" in terms && "-shota" in terms)
        assertEquals(listOf("loli"), SafetyFilter.removedTerms(SiteSearch.terms("blonde_hair -sketch loli")))
        // Resolving the search URL as a source keeps tags and exclusions
        assertEquals("blonde_hair", BooruEngine.tagsOf(p, u).first())
    }

    @Test fun autocomplete() {
        assertEquals("https://ac.rule34.xxx/autocomplete.php?q=blon", SiteSearch.autocompleteUrl(p, "1girl -blon"))
        assertNull(SiteSearch.autocompleteUrl(p, "1girl b"))
        val body = """[{"label":"blonde_hair (1742997)","value":"blonde_hair","type":"general"},{"label":"loli (1)","value":"loli","type":"general"},{"label":"blonde (9)","value":"blonde","type":"general"}]"""
        val s = SiteSearch.parseSuggestions(p, body)
        assertEquals(listOf("blonde_hair", "blonde"), s.map { it.value })
        assertEquals("blonde_hair (1742997)", s.first().label)
        assertEquals("1girl -blonde_hair ", SiteSearch.applySuggestion(p, "1girl -blon", "blonde_hair"))
        assertEquals("1girl blonde_hair ", SiteSearch.applySuggestion(p, "1girl blo", "blonde_hair"))
    }

    @Test fun postPageMedia() {
        val pageHtml = """<html><head><meta property="og:image" content="https://wimg.rule34.xxx/samples/9/sample_h5.jpg"></head><body>
            <img id="image" src="https://wimg.rule34.xxx/samples/9/sample_h5.jpg?5">
            <ul><li><a href="https://wimg.rule34.xxx/images/9/h5.png?5">Original image</a></li></ul></body></html>"""
        val m = BooruEngine.postMedia(p, pageHtml, "https://rule34.xxx/index.php?page=post&s=view&id=5")!!
        assertEquals("https://wimg.rule34.xxx/samples/9/sample_h5.jpg?5", m.mediaUrl)
        assertEquals("https://wimg.rule34.xxx/images/9/h5.png?5", m.fileUrl)
        assertEquals("image", m.mediaType)
        val vid = BooruEngine.postMedia(p, """<video id="gelcomVideoPlayer"><source src="https://ws.rule34.xxx/images/1/v.mp4?1"></video>""", "https://rule34.xxx/x")!!
        assertEquals("video", vid.mediaType)
    }

    @Test fun noKeyAndNoHtmlBlockAsksForKey() {
        val noHtml = SitePlugin.parse(TestPlugins.dir.resolve("rule34.rse-plugin").readText().replace("\"html\": {", "\"htmlOff\": {"))
        val e = runCatching { BooruEngine.page(noHtml, list, null) { "" } }.exceptionOrNull()
        assertTrue(e?.message.orEmpty().contains("API key"))
    }
}
