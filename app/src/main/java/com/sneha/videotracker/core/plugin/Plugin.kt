package com.sneha.videotracker.core.plugin

import org.json.JSONArray
import org.json.JSONObject

/**
 * A site plugin: one declarative JSON file (.rse-plugin). It holds data only (selectors, JSON paths, regexes,
 * templates, request settings); the app's built-in engines interpret it. No code is ever downloaded or run.
 * Format: docs/PLUGINS.md and docs/plugin.schema.json.
 */
class SitePlugin private constructor(val json: JSONObject) {
    val schema: Int = json.optInt("schema")
    val id: String = json.optString("id")
    val name: String = json.optString("name")
    val version: String = json.optString("version")
    val author: String? = json.optString("author").ifBlank { null }
    val description: String? = json.optString("description").ifBlank { null }
    val baseUrl: String? = json.optString("baseUrl").ifBlank { null }
    val engine: String = json.optString("engine", "html")
    val hostPatterns: List<Regex> = json.optJSONArray("hosts").strings().map { Regex(it, RegexOption.IGNORE_CASE) }
    val hosts: List<String> = json.optJSONArray("hosts").strings()
    val request: JSONObject = json.optJSONObject("request") ?: JSONObject()
    val list: JSONObject? = json.optJSONObject("list")
    val details: JSONObject? = json.optJSONObject("details")
    val sourceName: Any? = json.opt("sourceName")
    val urls: JSONObject = json.optJSONObject("urls") ?: JSONObject()

    /** "video" (default) or "image": an image site shows a thumbnail-only grid and opens posts in the image viewer. */
    val mediaType: String = json.optString("mediaType", "video").ifBlank { "video" }
    val isImageSite: Boolean get() = mediaType == "image"
    /** Generic site search: {"url": template with {query}, "mode": "tags"|"text", "autocomplete": {...}}. */
    val search: JSONObject? = json.optJSONObject("search")?.takeIf { it.optString("url").contains("{query}") }
    /** Values the user fills in under Plugins > Settings (e.g. an API key): [{"key","label","help","secret"}]. */
    val settings: List<PluginSetting> = json.optJSONArray("settings")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
            val k = o.optString("key").ifBlank { null } ?: return@mapNotNull null
            PluginSetting(k, o.optString("label", k), o.optString("help").ifBlank { null }, o.optBoolean("secret", false))
        }
    } ?: emptyList()
    /** Image-board (booru) engine settings. */
    val booru: JSONObject? = json.optJSONObject("booru")
    /** Tag searches on image boards are always run through the hardcoded safety filter. */
    val tagSearch: Boolean get() = search?.optString("mode") == "tags" || engine == "booru"

    fun matchesHost(host: String): Boolean = hostPatterns.any { it.containsMatchIn(host.lowercase()) }

    // ---- request settings ----
    val cookies: String? get() = request.optString("cookies").ifBlank { null }
    val headers: Map<String, String> get() = request.optJSONObject("headers").toStringMap()
    /** "app" (honest app UA first), "browser" (browser UA first) or "auto" (app first, browser on retry codes). */
    val userAgent: String get() = request.optString("userAgent", "auto")
    val retryOn: Set<Int> get() = request.optJSONArray("retryOn")?.let { a -> (0 until a.length()).map { a.optInt(it) }.toSet() } ?: setOf(403, 429, 503)
    val backoffMs: Long get() = request.optLong("backoffMs", 800)
    val retries: Int get() = request.optInt("retries", 1)
    val blockHint: String? get() = request.optJSONObject("block")?.optString("hint")?.ifBlank { null }
    val blockMarkers: List<Regex> get() = request.optJSONObject("block")?.optJSONArray("bodyMarkers").strings().map { Regex(it, RegexOption.IGNORE_CASE) }
    val statusMessages: Map<String, String> get() = request.optJSONObject("block")?.optJSONObject("statusMessages").toStringMap()
    val playerReferer: Boolean get() = request.optJSONObject("player")?.optBoolean("referer", true) ?: true
    val playerOrigin: Boolean get() = request.optJSONObject("player")?.optBoolean("origin", true) ?: true
    val playerHeaders: Map<String, String> get() = request.optJSONObject("player")?.optJSONObject("headers").toStringMap()

    // ---- network: force DNS-over-HTTPS for this site even when the app setting is off ----
    private val network: JSONObject? get() = request.optJSONObject("network")
    val forceSecureDns: Boolean get() = network?.optBoolean("secureDns", false) ?: false
    /** "cloudflare" | "google" | null (= the app's setting, or Cloudflare when that is off) */
    val secureDnsProvider: String? get() = network?.optString("provider")?.ifBlank { null }
    /** Extra hosts (e.g. the site's video CDN) that get the same DNS treatment. */
    val networkHostPatterns: List<Regex> by lazy { network?.optJSONArray("hosts").strings().map { Regex(it, RegexOption.IGNORE_CASE) } }
    fun coversNetworkHost(host: String) = matchesHost(host) || networkHostPatterns.any { it.containsMatchIn(host.lowercase()) }

    // ---- details.player: how to find the real video in an embedded player that only plays after JavaScript runs ----
    private val detailsPlayer: JSONObject? get() = details?.optJSONObject("player")
    /** CSS selector of the player iframe on the video page; the app loads that embed directly (Referer = the video page). */
    val embedSelector: String? get() = detailsPlayer?.optString("embedSelector")?.ifBlank { null }
    /** Host regex of the real stream (its CDN); a matching stream beats the others. */
    val preferStreamHost: String? get() = detailsPlayer?.optString("preferStreamHost")?.ifBlank { null }
    /** A stream at least this long (seconds) counts as the main video; shorter ones are treated as ads. */
    val minMainSeconds: Int get() = detailsPlayer?.optInt("minMainSeconds", 120)?.coerceAtLeast(30) ?: 120

    val requireItems: Boolean get() = list?.optBoolean("requireItems", false) ?: false
    val studioLookup: Any? get() = list?.opt("studioLookup")

    override fun toString() = "$id $version"

    companion object {
        const val SCHEMA = 1
        val ENGINES = setOf("html", "jsonEmbedded", "htmlScanner", "gamma", "rss", "youtube", "booru")
        private val idRx = Regex("^[a-z0-9][a-z0-9._-]{1,63}$")

        /** Parses and validates a plugin file. Throws [PluginException] with a readable reason. */
        fun parse(text: String): SitePlugin {
            val o = runCatching { JSONObject(text) }.getOrElse { throw PluginException("Not a plugin file (invalid JSON: ${it.message?.take(80)})") }
            val schema = o.optInt("schema", 0)
            if (schema < 1) throw PluginException("Not a Video Tracker plugin (missing \"schema\")")
            if (schema > SCHEMA) throw PluginException("This plugin needs a newer app (schema $schema)")
            val id = o.optString("id")
            if (!idRx.matches(id)) throw PluginException("Plugin id must be lowercase letters, digits, . _ - (got \"$id\")")
            if (o.optString("name").isBlank()) throw PluginException("Plugin \"$id\" has no name")
            if (!Regex("""^\d+(\.\d+){0,3}$""").matches(o.optString("version"))) throw PluginException("Plugin \"$id\" needs a version like 1.0.0")
            val hosts = o.optJSONArray("hosts").strings()
            if (hosts.isEmpty()) throw PluginException("Plugin \"$id\" lists no hosts")
            hosts.forEach { h -> runCatching { Regex(h) }.getOrElse { throw PluginException("Plugin \"$id\": bad host pattern \"$h\"") } }
            val engine = o.optString("engine", "html")
            if (engine !in ENGINES) throw PluginException("Plugin \"$id\": unknown engine \"$engine\"")
            if (engine in setOf("html", "jsonEmbedded") && o.optJSONObject("list")?.opt("items") == null)
                throw PluginException("Plugin \"$id\": list.items is required for the $engine engine")
            if (engine == "booru") {
                val b = o.optJSONObject("booru") ?: throw PluginException("Plugin \"$id\": the booru engine needs a \"booru\" block")
                if (b.optJSONObject("api") == null && b.optJSONObject("html") == null) throw PluginException("Plugin \"$id\": booru needs \"api\" and/or \"html\"")
            }
            o.optString("mediaType").takeIf { it.isNotBlank() }?.let { m ->
                if (m !in setOf("video", "image")) throw PluginException("Plugin \"$id\": mediaType must be \"video\" or \"image\" (got \"$m\")")
            }
            o.optJSONObject("search")?.let { sb ->
                if (!sb.optString("url").contains("{query}")) throw PluginException("Plugin \"$id\": search.url must contain {query}")
                sb.optJSONObject("autocomplete")?.let { ac -> if (!ac.optString("url").contains("{term}")) throw PluginException("Plugin \"$id\": search.autocomplete.url must contain {term}") }
            }
            o.optJSONObject("request")?.opt("network")?.let { n ->
                if (n !is JSONObject) throw PluginException("Plugin \"$id\": request.network must be an object")
                if (n.has("secureDns") && n.opt("secureDns") !is Boolean) throw PluginException("Plugin \"$id\": request.network.secureDns must be true or false")
                n.optString("provider").takeIf { it.isNotBlank() }?.let { pr ->
                    if (pr !in setOf("cloudflare", "google")) throw PluginException("Plugin \"$id\": request.network.provider must be \"cloudflare\" or \"google\" (got \"$pr\")")
                }
                n.optJSONArray("hosts").strings().forEach { h -> runCatching { Regex(h) }.getOrElse { throw PluginException("Plugin \"$id\": bad request.network host pattern \"$h\"") } }
            }
            // Every regex in the file must compile, so a bad plugin fails at install, not during a refresh
            checkRegexes(o, id)
            return SitePlugin(o)
        }

        private val regexKeys = setOf("preferStreamHost", "regex", "match", "notMatch", "urlMatch", "keyRegex", "filterRegex", "siteRegex", "clipIdRegex", "langRegex")
        private val selectorKeys = setOf("sel", "css", "items", "embedSelector")
        private fun checkSelector(sel: String, id: String) {
            runCatching { org.jsoup.select.QueryParser.parse(sel) }.getOrElse { throw PluginException("Plugin \"$id\": bad CSS selector \"$sel\"") }
        }
        private fun checkRegexes(v: Any?, id: String) {
            when (v) {
                is JSONObject -> v.keys().forEach { k ->
                    val x = v.opt(k)
                    if (k in selectorKeys) when (x) { is String -> checkSelector(x, id); is JSONArray -> x.strings().forEach { checkSelector(it, id) } }
                    if (k in regexKeys && x is String) runCatching { Regex(x) }.getOrElse { throw PluginException("Plugin \"$id\": bad regex in \"$k\": $x") }
                    if (k == "bodyMarkers" && x is JSONArray) x.strings().forEach { r -> runCatching { Regex(r) }.getOrElse { throw PluginException("Plugin \"$id\": bad regex $r") } }
                    checkRegexes(x, id)
                }
                is JSONArray -> for (i in 0 until v.length()) checkRegexes(v.opt(i), id)
            }
        }

        /** Compares "1.2.0" style versions. */
        fun compareVersions(a: String, b: String): Int {
            val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(x.size, y.size)) { val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 }); if (c != 0) return c }
            return 0
        }
    }
}

class PluginException(message: String) : Exception(message)

data class PluginSetting(val key: String, val label: String, val help: String?, val secret: Boolean)

internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).ifBlank { null } }
internal fun JSONObject?.toStringMap(): Map<String, String> = if (this == null) emptyMap() else keys().asSequence().associateWith { optString(it) }

/** The plugins in use right now (enabled ones), looked up by the host of a URL. */
object Plugins {
    @Volatile private var active: List<SitePlugin> = emptyList()

    fun set(list: List<SitePlugin>) { active = list }

    /** User-entered plugin settings (Plugins > Settings), pluginId -> key -> value. */
    @Volatile private var settings: Map<String, Map<String, String>> = emptyMap()
    fun setSettings(m: Map<String, Map<String, String>>) { settings = m }
    fun setting(pluginId: String, key: String): String? = settings[pluginId]?.get(key)?.trim()?.ifBlank { null }
    fun all(): List<SitePlugin> = active

    /** Plugins known from the plugin index / store (installed or not): id, name and host patterns. */
    data class Known(val id: String, val name: String, val hosts: List<Regex>)
    @Volatile private var known: List<Known> = emptyList()
    fun setKnown(list: List<Known>) { known = list }

    /** Name of a plugin that covers [url] but isn't installed (or is disabled), so the UI can say "needs plugin X". */
    fun missingFor(url: String?): Known? {
        if (forUrl(url) != null) return null
        val host = runCatching { java.net.URI(url ?: return null).host }.getOrNull()?.lowercase() ?: return null
        return known.firstOrNull { k -> k.hosts.any { it.containsMatchIn(host) } }
    }

    /** Plugin that asks for DNS-over-HTTPS for [host] (its own hosts or request.network.hosts), if any. */
    fun forcingSecureDns(host: String): SitePlugin? = active.firstOrNull { it.forceSecureDns && it.coversNetworkHost(host) }

    fun forUrl(url: String?): SitePlugin? {
        val host = runCatching { java.net.URI(url ?: return null).host }.getOrNull()?.lowercase() ?: return null
        return active.firstOrNull { it.matchesHost(host) }
    }
}
