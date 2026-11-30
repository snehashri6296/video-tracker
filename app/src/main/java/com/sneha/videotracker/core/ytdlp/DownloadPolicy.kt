package com.sneha.videotracker.core.ytdlp

import org.json.JSONArray
import org.json.JSONObject

/**
 * The one rule for yt-dlp downloads. A video may be saved only when the metadata yt-dlp extracted shows that
 * downloading is permitted:
 *  (a) its licence is Creative Commons or public domain, or
 *  (b) the site itself offers the file for download (Internet Archive items; a site "original/source" download
 *      that the site only exposes when its owner enabled downloads).
 * (c) Files a plugin marks as openly offered (e.g. trailers) keep using the normal Download button, not this path.
 *
 * Deliberately has no inputs from settings or plugins, so nothing can switch it off. DRM, login/subscriber-only,
 * paid and live videos are always refused.
 */
object DownloadPolicy {
    const val REFUSED = "Download not permitted. This video is stream-only."

    data class Option(val label: String, val selector: String, val sizeBytes: Long? = null)

    data class Decision(
        val allowed: Boolean,
        /** Why: the licence or site offer that permits it, or why it was refused. */
        val reason: String,
        val licence: String?,
        val options: List<Option> = emptyList(),
    ) {
        val message get() = if (allowed) reason else "$REFUSED $reason"
    }

    private val CC_SHORT = Regex("""^(cc[\s_-]?)?(by(-nc)?(-sa|-nd)?|cc0|zero|pd|pdm)([\s_-]?[0-9.]+)?(\s+international)?$""")

    /** True for a Creative Commons or public-domain licence string, URL or short code (YouTube, Vimeo, Archive, …). */
    fun isOpenLicence(raw: String?): Boolean {
        val l = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
        if (Regex("""\b(not|no|non)[\s-]+(creative|public)""").containsMatchIn(l)) return false
        return "creative commons" in l || "creativecommons.org/licenses/" in l || "creativecommons.org/publicdomain/" in l ||
            "public domain" in l || "publicdomain" in l || "cc0" in l || l.startsWith("cc by") || l.startsWith("cc-by") ||
            CC_SHORT.matches(l)
    }

    private fun JSONObject.str(k: String) = optString(k).takeIf { has(k) && !isNull(k) && it.isNotBlank() }

    /** [info] = yt-dlp's -J output (a playlist uses its first entry). */
    fun check(info: JSONObject): Decision {
        val v = entry(info)
        val licence = v.str("license")
        val extractor = (v.str("extractor_key") ?: v.str("extractor") ?: "").lowercase()

        if (v.optBoolean("_has_drm", false) || formats(v).any { it.optBoolean("has_drm", false) })
            return Decision(false, "It is DRM-protected.", licence)
        when (v.str("availability")) {
            null, "public", "unlisted" -> {}
            else -> return Decision(false, "It needs a login, subscription or payment (${v.str("availability")}).", licence)
        }
        when (v.str("live_status")) {
            "is_live", "is_upcoming", "post_live" -> return Decision(false, "Live streams can't be saved.", licence)
        }
        if (formats(v).isEmpty() && v.str("url") == null) return Decision(false, "No video files were found.", licence)

        // (a) open licence
        if (isOpenLicence(licence)) {
            val kind = if (licence!!.lowercase().let { "public" in it || "cc0" in it || "zero" in it || it == "pd" || it == "pdm" }) "Public domain" else "Creative Commons"
            return Decision(true, "$kind licence: $licence", licence, options(v, null))
        }
        // (b) the site offers the file as a download
        if (extractor.startsWith("archiveorg") || extractor == "archive.org")
            return Decision(true, "Internet Archive offers this item's files for download" + (licence?.let { " (licence: $it)" } ?: "") + ".", licence, options(v, null))
        val offered = formats(v).filter { f -> f.optString("format_id").lowercase().let { it == "original" || it == "source" } && f.optInt("quality", 0) >= 1 }
        if (extractor.startsWith("vimeo") && offered.isNotEmpty())
            return Decision(true, "The owner enabled downloads on Vimeo (original file).", licence, options(v, offered))

        val why = when {
            licence == null -> "No Creative Commons or public-domain licence and no download offered by the site."
            else -> "Licence \"$licence\" doesn't allow downloading, and the site offers no download."
        }
        return Decision(false, why, licence)
    }

    fun entry(info: JSONObject): JSONObject =
        if (info.optString("_type") == "playlist") info.optJSONArray("entries")?.optJSONObject(0) ?: info else info

    private fun formats(v: JSONObject): List<JSONObject> =
        (v.optJSONArray("formats") ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
            .filter { f -> f.optString("format_note") != "storyboard" && !(f.optString("vcodec") == "none" && f.optString("acodec") == "none" && f.optString("ext") == "mhtml") }

    /** Format choices among the permitted formats only. [only] restricts to specific formats (site-offered files). */
    fun options(v: JSONObject, only: List<JSONObject>?): List<Option> {
        val fs = (only ?: formats(v)).filter { !it.optBoolean("has_drm", false) }
        fun size(f: JSONObject) = f.optLong("filesize", 0).takeIf { it > 0 } ?: f.optLong("filesize_approx", 0).takeIf { it > 0 }
        val hasV = { f: JSONObject -> f.optString("vcodec").let { it.isNotEmpty() && it != "none" } || f.optInt("height", 0) > 0 }
        val hasA = { f: JSONObject -> f.optString("acodec").let { it.isNotEmpty() && it != "none" } }
        val separate = fs.any { hasV(it) && f(it, "acodec") == "none" } && fs.any { hasA(it) && f(it, "vcodec") == "none" }
        if (only != null || !separate) {
            // Each file is complete on its own (Internet Archive, direct files): offer the files themselves
            if (fs.isEmpty()) return listOf(Option("Best", "b"))
            return fs.sortedWith(compareByDescending<JSONObject> { it.optInt("height", 0) }.thenByDescending { size(it) ?: 0 })
                .map { f ->
                    val h = f.optInt("height", 0)
                    Option(listOfNotNull(if (h > 0) "${h}p" else if (!hasV(f) && hasA(f)) "Audio" else null, f.optString("ext").uppercase().ifBlank { null },
                        f.optString("format_note").ifBlank { null }).joinToString(" · ").ifBlank { f.optString("format_id") },
                        f.optString("format_id"), size(f))
                }.distinctBy { it.label }
        }
        // Separate video + audio (YouTube style): one choice per height, merged with ffmpeg
        // Label by the short side so portrait videos read as usual (a 1080x1920 short is "1080p")
        val sizes = fs.filter { hasV(it) && it.optInt("height", 0) in 144..4320 }
            .map { val h = it.optInt("height"); val w = it.optInt("width", 0); h to (if (w in 1 until h) w else h) }
            .distinctBy { it.first }.sortedByDescending { it.first }.filter { it.second <= 2160 }
        val out = sizes.map { (h, label) ->
            Option("${label}p", "bv*[height<=$h][ext=mp4]+ba[ext=m4a]/bv*[height<=$h]+ba/b[height<=$h]")
        }.distinctBy { it.label }.toMutableList()
        if (fs.any { hasA(it) && f(it, "vcodec") == "none" }) out += Option("Audio only", "ba[ext=m4a]/ba")
        return out.ifEmpty { listOf(Option("Best", "b")) }
    }

    private fun f(o: JSONObject, k: String) = o.optString(k)
}
