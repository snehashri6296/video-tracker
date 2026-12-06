package com.sneha.videotracker.core.plugin

import com.sneha.videotracker.core.Dates
import com.sneha.videotracker.core.FeedItem
import com.sneha.videotracker.core.Stream
import com.sneha.videotracker.core.VideoDetails
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/** Interprets a [SitePlugin]'s list / details / naming rules against a fetched page. */
object PluginEngine {

    private fun ctx(html: String, url: String, doc: Document? = Jsoup.parse(html, url)) = RuleContext(url, doc, html)

    /** A field spec is either a rule, or {"rule": rule, ...options}. */
    private fun ruleOf(spec: Any?): Any? = (spec as? JSONObject)?.takeIf { it.has("rule") }?.opt("rule") ?: spec
    private fun opts(spec: Any?): JSONObject = (spec as? JSONObject)?.takeIf { it.has("rule") } ?: JSONObject()

    // ---------------- listing ----------------

    /** Items of a listing page, or null when the plugin leaves listing to the generic gallery scanner. */
    fun listing(p: SitePlugin, html: String, url: String): List<FeedItem>? {
        val list = p.list ?: return null
        val itemsSpec = list.optJSONObject("items") ?: return null
        val doc = Jsoup.parse(html, url)
        val base = ctx(html, url, doc)
        val contexts: List<RuleContext> = when {
            itemsSpec.has("json") -> {
                val root = itemsSpec.optString("embedded").ifBlank { null }?.let { base.embedded(it) } ?: return emptyList()
                JsonPath.select(root, itemsSpec.optString("json")).filterIsInstance<JSONObject>().map { base.withJson(it, mutableMapOf()) }
            }
            else -> {
                val alts = when (val c = itemsSpec.opt("css")) { is JSONArray -> c.strings(); is String -> listOf(c); else -> emptyList() }
                alts.asSequence().map { sel -> runCatching { doc.select(sel).toList() }.getOrDefault(emptyList()) }
                    .firstOrNull { it.isNotEmpty() }.orEmpty().map { base.withElement(it, mutableMapOf()) }
            }
        }
        val fields = list.optJSONObject("fields") ?: JSONObject()
        return contexts.mapNotNull { c -> item(fields, c) }.distinctBy { it.key }
    }

    private val itemOrder = listOf("id", "link", "key", "title", "thumbnail", "date", "duration", "studio", "performers", "tags")

    private fun item(fields: JSONObject, c: RuleContext): FeedItem? {
        var dateRaw: String? = null
        for (name in itemOrder) {
            val spec = fields.opt(name) ?: continue
            if (name == "performers" || name == "tags") continue
            val v = if (name == "date") Rules.one(ruleOf(spec), c) { dateValue(it, opts(spec)) != null }.also { dateRaw = it }
            else Rules.one(ruleOf(spec), c)
            c.fields[name] = v
            if (name == "id" && v == null && opts(spec).optBoolean("required", true)) return null
        }
        val link = c.fields["link"] ?: return null
        val dOpts = opts(fields.opt("date"))
        return FeedItem(
            key = c.fields["key"] ?: link,
            title = c.fields["title"] ?: link.substringAfterLast('/'),
            link = link,
            thumbnail = c.fields["thumbnail"],
            publishedAt = dateRaw?.let { dateValue(it, dOpts) },
            performers = Rules.all(ruleOf(fields.opt("performers")), c),
            tags = Rules.all(ruleOf(fields.opt("tags")), c),
            studio = c.fields["studio"],
            dateOnly = dateRaw != null && dOpts.optString("epoch").isEmpty() && (dOpts.optBoolean("dayOnly") || Dates.isDayOnly(dateRaw)),
        )
    }

    private fun dateValue(raw: String, o: JSONObject): Long? = when (o.optString("epoch")) {
        "s" -> raw.toLongOrNull()?.takeIf { it > 0 }?.let { it * 1000 }
        "ms" -> raw.toLongOrNull()?.takeIf { it > 0 }
        else -> o.optString("dateFormat").ifBlank { null }?.let { f ->
            runCatching { java.text.SimpleDateFormat(f, java.util.Locale.US).parse(raw)?.time }.getOrNull()
        } ?: Dates.parse(raw)
    }

    private fun duration(raw: String, o: JSONObject): Long? = when (o.optString("durationFormat")) {
        "hms" -> raw.split(":").mapNotNull { it.trim().toLongOrNull() }.fold(0L) { acc, x -> acc * 60 + x }
        else -> raw.toLongOrNull() ?: com.sneha.videotracker.core.DetailsExtractor.isoDuration(raw)
            ?: com.sneha.videotracker.core.DetailsExtractor.clockDuration(raw)
    }?.takeIf { it > 0 }

    /** "generic" (or absent) -> null so the caller uses the generic next-link finder. */
    fun usesGenericNext(p: SitePlugin): Boolean = p.list?.opt("next").let { it == null || it == "generic" }

    fun nextPage(p: SitePlugin, html: String, url: String): String? {
        val spec = p.list?.opt("next") ?: return null
        if (spec == "generic" || spec == "none") return null
        val c = ctx(html, url)
        val pg = (spec as? JSONObject)?.optJSONObject("pagination")
        if (pg != null) {
            val root = pg.optString("embedded").ifBlank { null }?.let { c.embedded(it) } ?: return null
            val o = pg.optJSONArray("objects").strings().firstNotNullOfOrNull { JsonPath.select(root, it).firstOrNull() as? JSONObject } ?: return null
            val cur = o.optInt(pg.optString("current", "currentPageNumber"), 1)
            val last = o.optInt(pg.optString("last", "lastPageNumber"), cur)
            val tpl = o.optString(pg.optString("template", "pageLinkTemplate")).ifBlank { return null }
            return if (cur < last) tpl.replace(pg.optString("placeholder", "{#}"), (cur + 1).toString()) else null
        }
        return Rules.one(spec, c)
    }

    fun sourceName(p: SitePlugin, html: String, url: String): String? = p.sourceName?.let { Rules.one(it, ctx(html, url)) }

    /** The studio / sub-site named on one video page (used for list items whose card doesn't say). */
    fun studioFromPage(p: SitePlugin, html: String, url: String): String? {
        val rule = p.studioLookup ?: ruleOf(p.details?.optJSONObject("fields")?.opt("studio")) ?: return null
        return Rules.one(rule, ctx(html, url))
    }

    /** Rule for the studio printed on generic gallery cards (htmlScanner engine). */
    fun cardStudioRule(p: SitePlugin?): Any? = p?.list?.opt("cardStudio")

    fun cardStudio(rule: Any?, card: org.jsoup.nodes.Element, url: String): String? =
        if (rule == null) null else Rules.one(rule, RuleContext(url, null, "", card))

    // ---------------- details ----------------

    /** Applies the plugin's details rules on top of the generic extraction [d]. */
    fun enrich(p: SitePlugin, d: VideoDetails, html: String, url: String): VideoDetails {
        val det = p.details ?: return d
        val doc = Jsoup.parse(html, url)
        val base = ctx(html, url, doc)
        val c = det.optString("embedded").ifBlank { null }?.let { base.withJson(base.embedded(it)) } ?: base
        val f = det.optJSONObject("fields") ?: JSONObject()
        val clear = det.optJSONArray("clear").strings().toSet()

        fun str(name: String, generic: String?): String? {
            val g = generic.takeIf { name !in clear }
            val spec = f.opt(name) ?: return g.also { c.fields[name] = it }
            val o = opts(spec)
            val v = if (o.optBoolean("fill") && !g.isNullOrBlank()) g else Rules.one(ruleOf(spec), c) ?: g
            return (v ?: o.optString("default").ifBlank { null }).also { c.fields[name] = it }
        }
        fun list(name: String, generic: List<String>): List<String> {
            val spec = f.opt(name) ?: return generic
            return Rules.all(ruleOf(spec), c).ifEmpty { generic }
        }

        var title = str("title", d.title) ?: d.title
        det.optJSONArray("titleRemoveSuffix").strings().forEach { title = title.removeSuffix(it) }
        c.fields["title"] = title
        val description = str("description", d.description)
        val thumbnail = str("thumbnail", d.thumbnail)
        val siteName = str("siteName", d.siteName)
        val studio = str("studio", d.studio)
        val published = f.opt("date")?.let { spec ->
            if (opts(spec).optBoolean("fill") && d.publishedAt != null) d.publishedAt
            else Rules.one(ruleOf(spec), c) { dateValue(it, opts(spec)) != null }?.let { dateValue(it, opts(spec)) } ?: d.publishedAt
        } ?: d.publishedAt
        val dur = f.opt("duration")?.let { spec ->
            if (opts(spec).optBoolean("fill") && d.durationSeconds != null) d.durationSeconds
            else Rules.one(ruleOf(spec), c) { duration(it, opts(spec)) != null }?.let { duration(it, opts(spec)) } ?: d.durationSeconds
        } ?: d.durationSeconds

        val own = streams(det.optJSONObject("streams"), base, doc, html)
        val streams = order(own.ifEmpty { d.streams }, det.optString("streamOrder", "asIs"))
        val download = when (val dl = det.opt("download") ?: "generic") {
            "none" -> null
            "bestUpTo720" -> (own.filter { com.sneha.videotracker.core.DetailsExtractor.isMediaUrl(it.url) }.sortedByDescending { it.height }.let { s -> s.firstOrNull { it.height in 1..720 && !it.isHls } ?: s.firstOrNull { !it.isHls } })?.url ?: d.downloadUrl
            is JSONObject -> dl.optString("jsonFlag").ifBlank { null }?.let { path ->
                val root = dl.optString("embedded").ifBlank { null }?.let { base.embedded(it) } ?: c.json
                if (JsonPath.select(root, path).firstOrNull() == true) d.downloadUrl else null
            }
            else -> d.downloadUrl
        }
        return d.copy(
            title = title, description = description, thumbnail = thumbnail, siteName = siteName, studio = studio,
            publishedAt = published, durationSeconds = dur,
            performers = list("performers", d.performers), tags = list("tags", d.tags),
            streams = streams, downloadUrl = download,
            playerEmbed = playerEmbed(p, doc) ?: d.playerEmbed,
        )
    }

    /** The player iframe named by details.player.embedSelector: first match that isn't an ad. */
    internal fun playerEmbed(p: SitePlugin, doc: Document): String? {
        val sel = p.embedSelector ?: return null
        return runCatching { doc.select(sel).toList() }.getOrDefault(emptyList())
            .map { e -> e.absUrl("src").ifBlank { e.absUrl("data-src") } }
            .firstOrNull { it.startsWith("http") && !com.sneha.videotracker.core.StreamPicker.isAdUrl(it) }
    }

    private fun streams(s: JSONObject?, base: RuleContext, doc: Document, html: String): List<Stream> {
        if (s == null) return emptyList()
        return when (s.optString("type", "css")) {
            "jsonArrayAfter" -> {
                val i = html.indexOf(s.optString("marker")).takeIf { it >= 0 } ?: return emptyList()
                val open = html.indexOf('[', i).takeIf { it >= 0 } ?: return emptyList()
                val arr = runCatching { JSONArray(Rules.balanced(html, open)) }.getOrNull() ?: return emptyList()
                val where = s.optJSONObject("where").toStringMap()
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                    .filter { o -> where.all { (k, v) -> o.opt(k)?.toString() == v } }
                    .mapNotNull { o ->
                        val u = o.optString(s.optString("url", "videoUrl")).replace("\\/", "/").ifBlank { return@mapNotNull null }
                        val label = Regex("""\{([A-Za-z0-9_]+)\}""").replace(s.optString("label", "{quality}p")) { m -> o.opt(m.groupValues[1])?.toString().orEmpty() }
                        if (s.has("hls")) Stream(u, label, isHls = s.optBoolean("hls")) else Stream(u, label)
                    }
            }
            else -> {
                val els = runCatching { doc.select(s.optString("items")).toList() }.getOrDefault(emptyList())
                els.mapNotNull { e ->
                    val ec = base.withElement(e)
                    val u = Rules.one(s.opt("url") ?: JSONObject().put("attr", "src").put("abs", true), ec) ?: return@mapNotNull null
                    Stream(u, Rules.one(s.opt("label"), ec) ?: s.optString("labelDefault", "Video"))
                }.distinctBy { it.url }
            }
        }
    }

    fun order(s: List<Stream>, how: String): List<Stream> = when (how) {
        "hlsFirst" -> s.sortedBy { if (it.isHls) 0 else 1 }
        "near720" -> s.sortedBy { kotlin.math.abs(it.height - 720) }
        "highestFirst" -> s.sortedByDescending { it.height }
        else -> s
    }
}
