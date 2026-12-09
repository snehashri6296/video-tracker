package com.sneha.videotracker.data

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Reads/writes network logos that live on the phone (gallery picks), so they can travel inside a backup. */
interface LogoStore {
    /** Bytes of a local logo (file:// or content://), or null for web URLs / unreadable files. */
    fun read(url: String): ByteArray?
    /** Saves logo bytes and returns a URI to store in the network. */
    fun write(bytes: ByteArray, ext: String): String?
}

class BackupException(message: String) : Exception(message)

enum class ImportMode { MERGE, REPLACE }

data class ImportSummary(
    val mode: ImportMode,
    val networksAdded: Int, val networksMatched: Int,
    val sourcesAdded: Int, val sourcesMatched: Int,
    val videosAdded: Int, val videosUpdated: Int,
    val favourites: Int, val watchLater: Int, val watched: Int,
    val settingsRestored: Boolean,
    val exportedAt: Long?, val fromVersion: String?,
    val pluginsRestored: Int = 0, val pluginsRejected: Int = 0,
) {
    fun text() = buildString {
        append(if (mode == ImportMode.REPLACE) "Replaced everything with the backup.\n" else "Merged the backup into your data.\n")
        append("Networks: $networksAdded added" + (if (networksMatched > 0) ", $networksMatched already there" else "") + "\n")
        append("Sources: $sourcesAdded added" + (if (sourcesMatched > 0) ", $sourcesMatched already there" else "") + "\n")
        append("Videos: $videosAdded added" + (if (videosUpdated > 0) ", $videosUpdated updated" else "") + "\n")
        append("In the backup: $favourites favourites, $watchLater watch later, $watched watched")
        if (settingsRestored) append("\nLayout settings restored")
        if (pluginsRestored > 0 || pluginsRejected > 0) append("\nPlugins: $pluginsRestored restored" + (if (pluginsRejected > 0) ", $pluginsRejected invalid skipped" else ""))
    }
}

/**
 * Backup file (.rse): a zip with one entry, backup.json — versioned JSON with networks (logos embedded as base64),
 * sources (URLs, filters, network), videos (with favourite / watch later / watched / new flags and sub-site) and
 * settings, and (format 2) installed plugins and plugin index URLs. Downloads aren't included (they're files on the phone).
 */
class Backup(private val dao: TrackerDao, private val logos: LogoStore, private val plugins: com.sneha.videotracker.core.plugin.PluginManager? = null) {

    suspend fun export(settings: LayoutPrefs, appVersion: String, now: Long = System.currentTimeMillis()): ByteArray {
        val root = JSONObject()
            .put("format", FORMAT).put("version", VERSION).put("app", appVersion).put("exportedAt", now)
            .put("settings", JSONObject().put("mode", settings.mode.name).put("size", settings.size.name)
                .put("hideWatched", settings.hideWatched).put("watchedMode", settings.watchedMode.name))
        root.put("networks", JSONArray().apply {
            dao.allNetworks().forEach { n ->
                put(JSONObject().put("id", n.id).put("name", n.name).put("createdAt", n.createdAt).putOpt("logoUrl", n.logoUrl).apply {
                    n.logoUrl?.takeIf { !it.startsWith("http") }?.let { logos.read(it) }?.let { bytes ->
                        put("logoData", Base64.encodeToString(bytes, Base64.NO_WRAP))
                        put("logoExt", n.logoUrl.substringAfterLast('.', "jpg").take(4).lowercase())
                    }
                })
            }
        })
        root.put("sources", JSONArray().apply {
            dao.allSources().forEach { s ->
                put(JSONObject().put("id", s.id).put("inputUrl", s.inputUrl).put("fetchUrl", s.fetchUrl).put("type", s.type)
                    .put("name", s.name).put("addedAt", s.addedAt).putOpt("lastRefreshedAt", s.lastRefreshedAt)
                    .putOpt("networkId", s.networkId).putOpt("nextCursor", s.nextCursor).putOpt("studioFilter", s.studioFilter))
            }
        })
        root.put("videos", JSONArray().apply {
            dao.allVideos().forEach { v ->
                put(JSONObject().put("sourceId", v.sourceId).put("videoKey", v.videoKey).put("title", v.title).put("link", v.link)
                    .putOpt("thumbnail", v.thumbnail).putOpt("publishedAt", v.publishedAt).put("firstSeenAt", v.firstSeenAt)
                    .put("sortTime", v.sortTime).put("isNew", v.isNew).put("isFavorite", v.isFavorite).put("isWatched", v.isWatched)
                    .put("watchLater", v.watchLater).putOpt("performers", v.performers).putOpt("tags", v.tags).putOpt("studio", v.studio)
                    .putOpt("mediaType", v.mediaType).putOpt("mediaUrl", v.mediaUrl).putOpt("fileUrl", v.fileUrl).putOpt("info", v.info)
                    .putOpt("aspect", v.aspect?.toDouble()))
            }
        })
        // v2: installed plugin files (with enabled state) and plugin index / store settings
        plugins?.let { root.put("plugins", it.exportJson()) }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(ENTRY))
            zip.write(root.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    /** Parsed and checked backup, before anything is changed. */
    class Parsed internal constructor(val root: JSONObject) {
        val sources get() = root.optJSONArray("sources")?.length() ?: 0
        val videos get() = root.optJSONArray("videos")?.length() ?: 0
        val networks get() = root.optJSONArray("networks")?.length() ?: 0
        val exportedAt: Long? get() = root.optLong("exportedAt").takeIf { it > 0 }
        val settings: LayoutPrefs? get() = root.optJSONObject("settings")?.let { s ->
            LayoutPrefs(
                mode = enumOr(s.optString("mode"), LayoutMode.LIST),
                size = enumOr(s.optString("size"), CardSize.MEDIUM),
                hideWatched = s.optBoolean("hideWatched", false),
                watchedMode = enumOr(s.optString("watchedMode"), WatchedMode.AFTER_80),
            )
        }
    }

    /** Accepts the zip we write, a gzip, or plain JSON; throws [BackupException] if it isn't a Video Tracker backup. */
    fun parse(bytes: ByteArray): Parsed {
        val text = runCatching { unpack(bytes) }.getOrNull() ?: throw BackupException("This file isn't a Video Tracker backup (couldn't read it)")
        val root = runCatching { JSONObject(text) }.getOrNull() ?: throw BackupException("This file isn't a Video Tracker backup (not valid data)")
        if (root.optString("format") != FORMAT) throw BackupException("This file isn't a Video Tracker backup")
        val v = root.optInt("version", 0)
        if (v < 1) throw BackupException("Unknown backup version")
        if (v > VERSION) throw BackupException("This backup was made by a newer Video Tracker (format $v). Update the app first.")
        if (root.optJSONArray("sources") == null) throw BackupException("The backup has no sources list")
        return Parsed(root)
    }

    suspend fun import(p: Parsed, mode: ImportMode): ImportSummary {
        val root = p.root
        if (mode == ImportMode.REPLACE) { dao.deleteAllVideos(); dao.deleteAllSources(); dao.deleteAllNetworks() }

        // Networks: matched by name on merge
        val existingNets = if (mode == ImportMode.MERGE) dao.allNetworks().associateBy { it.name.trim().lowercase() } else emptyMap()
        val netIds = HashMap<Long, Long>()
        var netAdded = 0; var netMatched = 0
        root.optJSONArray("networks").objects().forEach { n ->
            val name = n.optString("name").trim().ifBlank { return@forEach }
            val old = existingNets[name.lowercase()]
            val logo = n.optString("logoData").ifBlank { null }
                ?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
                ?.let { logos.write(it, n.optString("logoExt").ifBlank { "jpg" }) }
                ?: n.optString("logoUrl").ifBlank { null }?.takeIf { it.startsWith("http") }
            val id = if (old != null) {
                netMatched++
                if (old.logoUrl == null && logo != null) dao.updateNetwork(old.copy(logoUrl = logo))
                old.id
            } else {
                netAdded++
                dao.insertNetwork(NetworkEntity(name = name, logoUrl = logo, createdAt = n.optLong("createdAt", System.currentTimeMillis())))
            }
            netIds[n.optLong("id")] = id
        }

        // Sources: matched by fetch URL on merge
        val srcIds = HashMap<Long, Long>()
        var srcAdded = 0; var srcMatched = 0
        root.optJSONArray("sources").objects().forEach { s ->
            val fetchUrl = s.optString("fetchUrl").ifBlank { return@forEach }
            val networkId = s.optLongOrNull("networkId")?.let { netIds[it] }
            val filter = s.optString("studioFilter").ifBlank { null }
            val old = if (mode == ImportMode.MERGE) dao.sourceByFetchUrl(fetchUrl) else null
            val id = if (old != null) {
                srcMatched++
                dao.updateSource(old.copy(networkId = old.networkId ?: networkId, studioFilter = old.studioFilter ?: filter))
                old.id
            } else {
                srcAdded++
                dao.insertSource(SourceEntity(
                    inputUrl = s.optString("inputUrl").ifBlank { fetchUrl }, fetchUrl = fetchUrl,
                    type = s.optString("type").ifBlank { "SCRAPE" }, name = s.optString("name").ifBlank { fetchUrl },
                    addedAt = s.optLong("addedAt", System.currentTimeMillis()), lastRefreshedAt = s.optLongOrNull("lastRefreshedAt"),
                    networkId = networkId, nextCursor = s.optString("nextCursor").ifBlank { null }, studioFilter = filter,
                ))
            }
            srcIds[s.optLong("id")] = id
        }

        // Videos: matched by (source, video id); merge keeps the union of the flags
        var vAdded = 0; var vUpdated = 0; var fav = 0; var later = 0; var watched = 0
        val videos = root.optJSONArray("videos").objects().mapNotNull { v ->
            val sid = srcIds[v.optLong("sourceId")] ?: return@mapNotNull null
            val key = v.optString("videoKey").ifBlank { return@mapNotNull null }
            val first = v.optLong("firstSeenAt", System.currentTimeMillis())
            VideoEntity(
                sourceId = sid, videoKey = key, title = v.optString("title"), link = v.optString("link"),
                thumbnail = v.optString("thumbnail").ifBlank { null }, publishedAt = v.optLongOrNull("publishedAt"),
                firstSeenAt = first, sortTime = v.optLong("sortTime", first), isNew = v.optBoolean("isNew"),
                isFavorite = v.optBoolean("isFavorite"), isWatched = v.optBoolean("isWatched"), watchLater = v.optBoolean("watchLater"),
                performers = v.optString("performers").ifBlank { null }, tags = v.optString("tags").ifBlank { null },
                studio = v.optString("studio").ifBlank { null },
                mediaType = v.optString("mediaType").ifBlank { null }, mediaUrl = v.optString("mediaUrl").ifBlank { null },
                fileUrl = v.optString("fileUrl").ifBlank { null }, info = v.optString("info").ifBlank { null },
                aspect = v.optDouble("aspect").takeIf { !it.isNaN() }?.toFloat(),
            )
        }
        videos.chunked(500).forEach { chunk ->
            val ids = dao.insertVideos(chunk)
            chunk.zip(ids).forEach { (v, id) ->
                if (id != -1L) vAdded++ else {
                    vUpdated++
                    dao.mergeVideoFlags(v.sourceId, v.videoKey, v.isFavorite, v.isWatched, v.watchLater, v.isNew, v.studio, v.performers, v.tags, v.publishedAt)
                }
            }
        }
        videos.forEach { if (it.isFavorite) fav++; if (it.watchLater) later++; if (it.isWatched) watched++ }

        val (pOk, pBad) = root.optJSONObject("plugins")?.let { pl -> plugins?.importJson(pl, mode == ImportMode.REPLACE) } ?: (0 to 0)
        return ImportSummary(mode, netAdded, netMatched, srcAdded, srcMatched, vAdded, vUpdated, fav, later, watched,
            settingsRestored = p.settings != null, exportedAt = p.exportedAt, fromVersion = root.optString("app").ifBlank { null },
            pluginsRestored = pOk, pluginsRejected = pBad)
    }

    companion object {
        const val FORMAT = "videotracker-backup"
        /** 1 = v2.5 (still imported); 2 = v3.0, adds "plugins". */
        const val VERSION = 2
        const val ENTRY = "backup.json"
        const val EXT = "rse"

        fun fileName(now: Long = System.currentTimeMillis()): String =
            "VideoTracker-backup-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date(now)) + ".$EXT"

        private fun unpack(bytes: ByteArray): String {
            // zip ("PK"), gzip (1f 8b) or plain JSON
            if (bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
                ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                    while (true) {
                        val e = zip.nextEntry ?: break
                        if (!e.isDirectory && e.name.endsWith(".json")) return zip.readBytes().toString(Charsets.UTF_8)
                    }
                }
                throw BackupException("No backup data inside the file")
            }
            if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte())
                return GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }.toString(Charsets.UTF_8)
            return bytes.toString(Charsets.UTF_8)
        }

        private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
        private fun JSONObject.optLongOrNull(k: String): Long? = if (has(k) && !isNull(k)) optLong(k) else null
        private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
            runCatching { enumValueOf<T>(name.orEmpty()) }.getOrDefault(default)
    }
}
