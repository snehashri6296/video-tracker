package com.sneha.videotracker.core.plugin

import com.sneha.videotracker.core.SourceException
import com.sneha.videotracker.core.SourceFetcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.MessageDigest

/** One plugin offered by an index or the Drive store. [url] is where to download it. */
data class PluginOffer(
    val id: String, val name: String, val version: String, val description: String,
    val hosts: List<String>, val sites: String, val url: String, val sha256: String? = null, val origin: String = "",
)

data class InstalledPlugin(val plugin: SitePlugin, val file: File, val enabled: Boolean, val sourceUrl: String?, val lastError: String?)
data class RejectedPlugin(val fileName: String, val reason: String)

/**
 * Loads plugins only from [dir] (the app's filesDir/plugins), validates each file, and registers the valid, enabled ones
 * with [Plugins] (which SourceFetcher consults per URL). Installing = downloading a .rse-plugin into [dir].
 * Plugins are data only: nothing executable is ever downloaded or run.
 * Per-plugin state (enabled, where it came from, last error), index URLs and store settings live in [stateFile].
 */
class PluginManager(
    val dir: File,
    private val stateFile: File,
    private val client: OkHttpClient = SourceFetcher.sharedClient,
) {
    @Volatile var installed: List<InstalledPlugin> = emptyList(); private set
    @Volatile var rejected: List<RejectedPlugin> = emptyList(); private set
    private var state = JSONObject()

    init { dir.mkdirs(); state = runCatching { JSONObject(stateFile.readText()) }.getOrDefault(JSONObject()) }

    // ---------------- state ----------------
    private fun obj(k: String): JSONObject = state.optJSONObject(k) ?: JSONObject().also { state.put(k, it) }
    @Synchronized private fun save() { stateFile.parentFile?.mkdirs(); stateFile.writeText(state.toString(2)) }

    var indexUrls: List<String>
        get() = state.optJSONArray("indexUrls")?.strings() ?: listOf(DEFAULT_INDEX)
        set(v) { state.put("indexUrls", JSONArray(v.distinct())); save() }
    var storeFolder: String
        get() = state.optString("storeFolder").ifBlank { DEFAULT_STORE_FOLDER }
        set(v) { state.put("storeFolder", v.trim()); save() }
    var driveApiKey: String
        get() = state.optString("driveApiKey")
        set(v) { state.put("driveApiKey", v.trim()); save() }
    var firstRunOffered: Boolean
        get() = state.optBoolean("firstRunOffered")
        set(v) { state.put("firstRunOffered", v); save() }

    fun settingsOf(id: String): Map<String, String> = obj("settings").optJSONObject(id).toStringMap()
    fun setSettings(id: String, values: Map<String, String>) {
        obj("settings").put(id, JSONObject(values.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() })); save(); pushSettings()
    }
    private fun pushSettings() {
        val all = obj("settings")
        Plugins.setSettings(all.keys().asSequence().associateWith { all.optJSONObject(it).toStringMap() })
    }

    fun setEnabled(id: String, on: Boolean) { obj("enabled").put(id, on); save(); reload() }
    private fun setError(id: String, e: String?) { if (e == null) obj("errors").remove(id) else obj("errors").put(id, e); save() }
    fun reportError(id: String, e: String?) { setError(id, e); reload() }

    // ---------------- loading ----------------
    /** Reads every file in [dir], validates it, and registers the enabled valid plugins. */
    @Synchronized fun reload() {
        val ok = mutableListOf<InstalledPlugin>(); val bad = mutableListOf<RejectedPlugin>()
        dir.listFiles()?.sortedBy { it.name }?.forEach { f ->
            if (!f.isFile || f.name.startsWith(".")) return@forEach
            if (!f.name.endsWith(EXT)) { bad += RejectedPlugin(f.name, "Not a $EXT file"); return@forEach }
            try {
                val p = SitePlugin.parse(f.readText())
                val dup = ok.indexOfFirst { it.plugin.id == p.id }
                val entry = InstalledPlugin(p, f, obj("enabled").optBoolean(p.id, true), obj("sources").optString(p.id).ifBlank { null }, obj("errors").optString(p.id).ifBlank { null })
                if (dup < 0) ok += entry
                else if (SitePlugin.compareVersions(p.version, ok[dup].plugin.version) > 0) { bad += RejectedPlugin(ok[dup].file.name, "Older copy of ${p.id}"); ok[dup] = entry }
                else bad += RejectedPlugin(f.name, "Duplicate of ${p.id} ${ok[dup].plugin.version}")
            } catch (e: PluginException) {
                bad += RejectedPlugin(f.name, e.message ?: "Invalid plugin")
            } catch (e: Exception) {
                bad += RejectedPlugin(f.name, "Couldn't read: ${e.message}")
            }
        }
        installed = ok.sortedBy { it.plugin.name.lowercase() }; rejected = bad
        Plugins.set(installed.filter { it.enabled }.map { it.plugin })
        Plugins.setKnown(known())
        pushSettings()
    }

    /** Plugins known from cached indexes and the store, so sources can say "needs plugin X" before it's installed. */
    private fun known(): List<Plugins.Known> {
        val cache = state.optJSONArray("catalog") ?: JSONArray()
        return (0 until cache.length()).mapNotNull { cache.optJSONObject(it) }.mapNotNull { o ->
            val hosts = o.optJSONArray("hosts").strings().mapNotNull { h -> runCatching { Regex(h, RegexOption.IGNORE_CASE) }.getOrNull() }
            if (hosts.isEmpty()) null else Plugins.Known(o.optString("id"), o.optString("name"), hosts)
        }
    }

    private fun remember(offers: List<PluginOffer>) {
        val map = LinkedHashMap<String, JSONObject>()
        state.optJSONArray("catalog")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { map[it.optString("id")] = it } }
        offers.forEach { o -> map[o.id] = JSONObject().put("id", o.id).put("name", o.name).put("hosts", JSONArray(o.hosts)) }
        state.put("catalog", JSONArray(map.values.toList())); save()
        Plugins.setKnown(known())
    }

    // ---------------- installing ----------------
    fun installed(id: String) = installed.firstOrNull { it.plugin.id == id }

    /** Validates [text] and writes it into [dir] as <id>.rse-plugin, replacing an older copy. Returns the plugin. */
    @Synchronized fun installText(text: String, sourceUrl: String?): SitePlugin {
        val p = SitePlugin.parse(text)
        dir.listFiles()?.filter { it.name.endsWith(EXT) }?.forEach { f ->
            if (runCatching { SitePlugin.parse(f.readText()).id }.getOrNull() == p.id) f.delete()
        }
        File(dir, "${p.id}$EXT").writeText(text)
        if (sourceUrl != null) obj("sources").put(p.id, sourceUrl)
        obj("errors").remove(p.id); obj("enabled").put(p.id, true); save()
        reload()
        return p
    }

    /**
     * Installs from a pasted URL: a .rse-plugin file is installed; an index.json is remembered as an index and its
     * offers are returned so the caller can install them. A Drive file or folder link works too.
     */
    fun installFromUrl(input: String): Pair<SitePlugin?, List<PluginOffer>> {
        val url = SourceFetcher.normalize(input)
        DriveStore.folderId(url)?.takeIf { url.contains("/folders/") }?.let { folder ->
            return null to DriveStore(client).list(folder, driveApiKey.ifBlank { null }).also { remember(it) }
        }
        val text = download(DriveStore.fileId(url)?.let { DriveStore.downloadUrl(it) } ?: url)
        val o = runCatching { JSONObject(text) }.getOrElse { throw PluginException("That link isn't a plugin or plugin index (not JSON)") }
        if (o.has("plugins")) {
            indexUrls = indexUrls + url
            val offers = parseIndex(o, url); remember(offers)
            return null to offers
        }
        return installText(text, url) to emptyList()
    }

    fun install(offer: PluginOffer): SitePlugin {
        val text = download(offer.url)
        offer.sha256?.takeIf { it.isNotBlank() }?.let { want ->
            val got = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
            if (!got.equals(want, true)) throw PluginException("${offer.name}: downloaded file doesn't match the index (checksum)")
        }
        return installText(text, offer.url)
    }

    /** Built-ins don't exist any more; every plugin can be removed. */
    @Synchronized fun remove(id: String) {
        installed(id)?.file?.delete()
        obj("enabled").remove(id); obj("sources").remove(id); obj("errors").remove(id); save(); reload()
    }

    /** Offers from every index URL (errors per index are returned, not thrown). */
    fun fetchIndexes(): Pair<List<PluginOffer>, List<String>> {
        val offers = mutableListOf<PluginOffer>(); val errors = mutableListOf<String>()
        for (u in indexUrls) runCatching { offers += parseIndex(JSONObject(download(u)), u) }.onFailure { errors += "$u: ${it.message}" }
        remember(offers)
        return offers to errors
    }

    /** The Drive plugin store's offers. */
    fun fetchStore(): List<PluginOffer> = DriveStore(client).list(storeFolder, driveApiKey.ifBlank { null }).also { remember(it) }

    /** Installed plugins with a newer version on any index or the store. */
    fun updatesFrom(offers: List<PluginOffer>): List<PluginOffer> = offers.filter { status(it) == STATUS_UPDATE }
        .groupBy { it.id }.map { (_, l) -> l.maxWithOrNull { x, y -> SitePlugin.compareVersions(x.version, y.version) }!! }

    fun status(o: PluginOffer): String {
        val i = installed(o.id) ?: return STATUS_INSTALL
        return if (SitePlugin.compareVersions(o.version, i.plugin.version) > 0) STATUS_UPDATE else STATUS_INSTALLED
    }

    fun download(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", SourceFetcher.APP_UA).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw SourceException("HTTP ${r.code} downloading ${SourceFetcher.hostOf(url)}")
            val body = r.body?.string().orEmpty()
            if (r.request.url.host == "accounts.google.com") throw SourceException("That Google Drive file isn't public. Share it as \"Anyone with the link: Viewer\".")
            // Google Drive's "can't scan for viruses" page: follow its confirm form
            if (DriveStore.isDriveHost(url) && body.trimStart().startsWith("<")) {
                DriveStore.confirmUrl(body)?.let { return download(it) }
                if (body.contains("accounts.google.com") || body.contains("ServiceLogin")) throw SourceException("That Drive file isn't public. Share it as \"Anyone with the link\".")
            }
            return body
        }
    }

    // ---------------- backup ----------------
    fun exportJson(): JSONObject = JSONObject()
        .put("indexUrls", JSONArray(indexUrls)).put("storeFolder", storeFolder)
        .put("plugins", JSONArray(installed.map { i ->
            JSONObject().put("id", i.plugin.id).put("enabled", i.enabled).put("sourceUrl", i.sourceUrl ?: JSONObject.NULL).put("file", i.file.readText())
        }))

    /** Restores plugins and index URLs from a backup. Invalid plugin files are skipped and counted. */
    fun importJson(o: JSONObject, replace: Boolean): Pair<Int, Int> {
        if (replace) { dir.listFiles()?.forEach { it.delete() }; state.put("enabled", JSONObject()).put("sources", JSONObject()) }
        o.optJSONArray("indexUrls")?.strings()?.let { indexUrls = if (replace) it else indexUrls + it }
        o.optString("storeFolder").ifBlank { null }?.let { if (replace || state.optString("storeFolder").isBlank()) storeFolder = it }
        var ok = 0; var bad = 0
        o.optJSONArray("plugins")?.let { a ->
            for (i in 0 until a.length()) {
                val p = a.optJSONObject(i) ?: continue
                try {
                    val sp = SitePlugin.parse(p.optString("file"))
                    val have = installed(sp.id)
                    if (have == null || SitePlugin.compareVersions(sp.version, have.plugin.version) >= 0) installText(p.optString("file"), p.optString("sourceUrl").ifBlank { null }.takeIf { it != "null" })
                    if (!p.optBoolean("enabled", true)) obj("enabled").put(sp.id, false)
                    ok++
                } catch (e: Exception) { bad++ }
            }
        }
        save(); reload()
        return ok to bad
    }

    companion object {
        const val EXT = ".rse-plugin"
        const val DEFAULT_INDEX = "https://raw.githubusercontent.com/snehashri6296/video-tracker/v3-plugins/plugins/index.json"
        /** Sneha's "Video Tracker Plugins" Drive folder (shared "anyone with the link can view"). */
        const val DEFAULT_STORE_FOLDER = "12pY26IpGq3Nv-nHsaJOJjF8wKmxOxb_9"
        const val STATUS_INSTALL = "Install"
        const val STATUS_INSTALLED = "Installed"
        const val STATUS_UPDATE = "Update available"

        /** index.json: {schema, name, plugins:[{id, name, version, file|url|fileId, hosts, description, sha256}]} */
        fun parseIndex(o: JSONObject, indexUrl: String, driveIds: Map<String, String> = emptyMap()): List<PluginOffer> {
            val a = o.optJSONArray("plugins") ?: throw PluginException("Index has no \"plugins\" list")
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { e ->
                val url = e.optString("url").ifBlank { null }
                    ?: e.optString("fileId").ifBlank { null }?.let { DriveStore.downloadUrl(it) }
                    ?: e.optString("file").ifBlank { null }?.let { f -> driveIds[f]?.let { DriveStore.downloadUrl(it) } ?: runCatching { URI(indexUrl).resolve(f).toString() }.getOrNull() }
                    ?: return@mapNotNull null
                PluginOffer(e.optString("id"), e.optString("name", e.optString("id")), e.optString("version", "0"), e.optString("description"),
                    e.optJSONArray("hosts").strings(), e.optString("sites"), url, e.optString("sha256").ifBlank { null }, indexUrl)
            }.filter { it.id.isNotBlank() }
        }
    }
}
