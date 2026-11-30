package com.sneha.videotracker.core.plugin

import com.sneha.videotracker.core.SourceException
import com.sneha.videotracker.core.SourceFetcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

/**
 * The plugin store: a Google Drive folder shared "Anyone with the link can view". No sign-in is needed:
 *  1. List the folder: Drive API v3 files.list when the user set an API key, otherwise the public
 *     embeddedfolderview page (file names + ids).
 *  2. If the folder has index.json, read it (name, version, hosts, file or fileId per plugin).
 *     Otherwise download each .rse-plugin and read its header.
 *  3. Files download via drive.google.com/uc?export=download&id=… (the virus-scan confirm page is followed).
 */
class DriveStore(private val client: OkHttpClient = SourceFetcher.sharedClient) {
    data class DriveFile(val id: String, val name: String)

    fun listFiles(folderId: String, apiKey: String?): List<DriveFile> {
        if (!apiKey.isNullOrBlank()) {
            val q = URLEncoder.encode("'$folderId' in parents and trashed = false", "UTF-8")
            val o = JSONObject(get("https://www.googleapis.com/drive/v3/files?q=$q&fields=files(id,name)&pageSize=1000&key=${URLEncoder.encode(apiKey, "UTF-8")}"))
            val a = o.optJSONArray("files") ?: return emptyList()
            return (0 until a.length()).map { a.getJSONObject(it) }.map { DriveFile(it.getString("id"), it.getString("name")) }
        }
        val html = get("https://drive.google.com/embeddedfolderview?id=$folderId")
        val files = parseFolderView(html)
        if (files.isEmpty() && (html.contains("ServiceLogin") || html.contains("accounts.google.com/v3/signin")))
            throw SourceException("The plugin store folder isn't public. In Google Drive, share it as \"Anyone with the link: Viewer\".")
        return files
    }

    fun list(folder: String, apiKey: String?): List<PluginOffer> {
        val id = folderId(folder) ?: throw SourceException("Plugin store: \"$folder\" isn't a Drive folder link or ID")
        val files = listFiles(id, apiKey)
        if (files.isEmpty()) throw SourceException("The plugin store folder is empty or not shared publicly")
        val ids = files.associate { it.name to it.id }
        files.firstOrNull { it.name.equals("index.json", true) }?.let { idx ->
            return PluginManager.parseIndex(JSONObject(get(downloadUrl(idx.id))), "https://drive.google.com/drive/folders/$id", ids)
        }
        // No index: read each plugin's header
        return files.filter { it.name.endsWith(PluginManager.EXT) }.mapNotNull { f ->
            runCatching { SitePlugin.parse(get(downloadUrl(f.id))) }.getOrNull()?.let { p ->
                PluginOffer(p.id, p.name, p.version, p.description.orEmpty(), p.hosts, p.baseUrl.orEmpty(), downloadUrl(f.id), null, "drive:$id")
            }
        }
    }

    private fun get(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", SourceFetcher.BROWSER_UA).build()
        client.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (r.request.url.host == "accounts.google.com" || r.code == 401) throw SourceException(NOT_PUBLIC, "$NOT_PUBLIC\nHTTP ${r.code}\nRequested: $url\nLanded on: ${r.request.url}")
            if (!r.isSuccessful) throw SourceException(
                if (r.code == 404 || r.code == 403) "Plugin store folder not found or not public (HTTP ${r.code})" else "Plugin store: HTTP ${r.code}",
                "HTTP ${r.code} for $url\n${body.take(300)}")
            if (isDriveHost(url) && url.contains("export=download") && body.trimStart().startsWith("<")) confirmUrl(body)?.let { return get(it) }
            return body
        }
    }

    companion object {
        const val NOT_PUBLIC = "The plugin store folder isn't public yet. In Google Drive, share the folder as \"Anyone with the link: Viewer\"."
        fun downloadUrl(fileId: String) = "https://drive.google.com/uc?export=download&id=$fileId"
        fun isDriveHost(url: String) = Regex("""^https://(drive|docs|drive\.usercontent)\.google\.com/""").containsMatchIn(url)

        /** Folder ID from a folder URL (…/folders/<id>), an ?id= link, or a bare ID. */
        fun folderId(input: String): String? {
            val t = input.trim()
            Regex("""/folders/([A-Za-z0-9_-]{10,})""").find(t)?.let { return it.groupValues[1] }
            Regex("""[?&]id=([A-Za-z0-9_-]{10,})""").find(t)?.let { return it.groupValues[1] }
            return t.takeIf { Regex("""^[A-Za-z0-9_-]{10,}$""").matches(it) }
        }

        fun fileId(url: String): String? = if (!isDriveHost(url)) null else
            Regex("""/file/d/([A-Za-z0-9_-]{10,})""").find(url)?.groupValues?.get(1)
                ?: Regex("""[?&]id=([A-Za-z0-9_-]{10,})""").find(url)?.groupValues?.get(1)?.takeIf { !url.contains("/folders/") }

        /** Files in Drive's public embedded folder view. */
        fun parseFolderView(html: String): List<DriveFile> {
            val doc = Jsoup.parse(html)
            return doc.select("div.flip-entry[id^=entry-]").mapNotNull { e ->
                val id = e.id().removePrefix("entry-").ifBlank { return@mapNotNull null }
                val name = e.selectFirst(".flip-entry-title")?.text()?.trim()?.ifBlank { null } ?: return@mapNotNull null
                DriveFile(id, name)
            }
        }

        /** The "Download anyway" target on Drive's virus-scan warning page, if this is that page. */
        fun confirmUrl(html: String): String? {
            val doc = Jsoup.parse(html, "https://drive.google.com/")
            val form = doc.selectFirst("form#download-form, form[action*=download]") ?: return null
            val action = form.absUrl("action").ifBlank { return null }
            val params = form.select("input[type=hidden][name]").joinToString("&") { "${it.attr("name")}=${URLEncoder.encode(it.attr("value"), "UTF-8")}" }
            return if (params.isEmpty()) action else "$action${if ('?' in action) "&" else "?"}$params"
        }
    }
}
