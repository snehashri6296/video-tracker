package com.sneha.videotracker.core.plugin

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

/**
 * Evaluates the declarative extraction rules used in plugins.
 *
 * A rule is a JSON object (or an array of rules = alternatives, first non-empty wins):
 *  - where to look: "sel" (CSS, relative to the current element), "json" (path in the current JSON: a.b[0].c, a[*].b,
 *    a[?flag|other].b, a[?key=value].b), "embedded" (parse a JSON object assigned in the page, e.g. "window.__STATE__"),
 *    "fromUrl": true (the page URL), "page": true (whole document instead of the current element)
 *  - what to take: "attr" (name or list of names; "text", "ownText", "html" are special), "srcset": true, "abs": true
 *  - shaping: "regex" (group 1 when present), "replace" [[regex, with]], "removeSuffix" [..], "capitalize", "template"
 *    ("{}" = value, "{origin}", "{host}", "{$field}" = another field), "const"
 *  - filters: "match", "notMatch", "minLen", "maxLen", "parentContains", "differentFrom" (field name); data: URIs are skipped
 *  - "all": true returns every value (lists like performers / tags), de-duplicated in order
 */
class RuleContext(
    val pageUrl: String,
    val doc: Document?,
    val html: String,
    val element: Element? = null,
    val json: Any? = null,
    val fields: MutableMap<String, String?> = mutableMapOf(),
) {
    private val embeddedCache = HashMap<String, Any?>()
    fun embedded(marker: String): Any? = embeddedCache.getOrPut(marker) { Rules.embeddedJson(html, marker) }
    fun withElement(e: Element, f: MutableMap<String, String?> = fields) = RuleContext(pageUrl, doc, html, e, null, f).also { it.embeddedCache.putAll(embeddedCache) }
    fun withJson(j: Any?, f: MutableMap<String, String?> = fields) = RuleContext(pageUrl, doc, html, null, j, f).also { it.embeddedCache.putAll(embeddedCache) }
    val origin: String get() = runCatching { URI(pageUrl).let { "${it.scheme}://${it.host}" } }.getOrDefault("")
    val host: String get() = runCatching { URI(pageUrl).host }.getOrNull().orEmpty()
}

object Rules {
    /** One value (first that passes the filters and [accept]). */
    fun one(rule: Any?, ctx: RuleContext, accept: (String) -> Boolean = { true }): String? = when (rule) {
        null -> null
        is JSONArray -> (0 until rule.length()).firstNotNullOfOrNull { one(rule.opt(it), ctx, accept) }
        is JSONObject -> raw(rule, ctx).asSequence().mapNotNull { shape(rule, it, ctx) }.firstOrNull(accept)
        is String -> one(JSONObject().put("sel", rule), ctx, accept)
        else -> null
    }

    /** All values (for lists). For an array of rules, the first rule that yields anything. */
    fun all(rule: Any?, ctx: RuleContext): List<String> = when (rule) {
        null -> emptyList()
        is JSONArray -> (0 until rule.length()).asSequence().map { all(rule.opt(it), ctx) }.firstOrNull { it.isNotEmpty() }.orEmpty()
        is JSONObject -> raw(rule, ctx).mapNotNull { shape(rule, it, ctx) }.distinct()
        is String -> all(JSONObject().put("sel", rule), ctx)
        else -> emptyList()
    }

    /** Candidate raw strings, before shaping. */
    private fun raw(r: JSONObject, ctx: RuleContext): List<String> {
        if (r.has("const") && !r.has("sel") && !r.has("json") && !r.optBoolean("fromUrl") && !r.has("embedded")) return listOf("")
        if (r.optBoolean("fromUrl")) return listOf(ctx.pageUrl)
        // JSON source: the current JSON, or JSON embedded in the page
        val jsonRoot: Any? = r.optString("embedded").ifBlank { null }?.let { ctx.embedded(it) } ?: ctx.json
        if (r.has("json")) {
            if (jsonRoot == null) return emptyList()
            return JsonPath.select(jsonRoot, r.optString("json")).mapNotNull { v ->
                when (v) { null, JSONObject.NULL -> null; is String -> v; is Number, is Boolean -> v.toString(); else -> v.toString() }
            }
        }
        if (r.has("embedded") && !r.has("sel")) return listOfNotNull(jsonRoot?.toString())
        // HTML source
        val base: Element = (if (r.optBoolean("page")) ctx.doc else ctx.element ?: ctx.doc) ?: return emptyList()
        val els: List<Element> = r.optString("sel").ifBlank { null }?.let { sel -> runCatching { base.select(sel).toList() }.getOrDefault(emptyList()) } ?: listOf(base)
        val parentNeed = r.optString("parentContains").ifBlank { null }
        val attrs: List<String> = when (val a = r.opt("attr")) {
            is JSONArray -> a.strings()
            is String -> listOf(a)
            else -> listOf(if (r.optBoolean("srcset")) "srcset" else "text")
        }
        val out = mutableListOf<String>()
        for (e in els) {
            if (parentNeed != null && e.parent()?.text()?.contains(parentNeed) != true) continue
            val v = attrs.asSequence().mapNotNull { a -> value(e, a, r).takeIf { !it.isNullOrBlank() && !it.startsWith("data:") } }.firstOrNull()
            if (v != null) out += v
        }
        return out
    }

    private fun value(e: Element, attr: String, r: JSONObject): String? = when (attr) {
        "text" -> e.text().trim()
        "ownText" -> e.ownText().trim()
        "html" -> e.html()
        "srcset", "data-srcset" -> bestFromSrcset(e.attr(attr))?.let { if (r.optBoolean("abs", true)) resolve(e, it) else it }
        else -> e.attr(attr).trim().takeIf { it.isNotEmpty() }?.let { if (r.optBoolean("abs")) resolve(e, it) else it }
    }

    private fun shape(r: JSONObject, input: String, ctx: RuleContext): String? {
        var v = input
        r.optString("regex").ifBlank { null }?.let { rx ->
            val m = Regex(rx).find(v) ?: return null
            v = m.groupValues.getOrNull(1)?.takeIf { m.groupValues.size > 1 } ?: m.value
        }
        r.optJSONArray("replace")?.let { arr ->
            for (i in 0 until arr.length()) { val p = arr.optJSONArray(i) ?: continue; v = v.replace(Regex(p.optString(0)), p.optString(1)) }
        }
        r.optJSONArray("removeSuffix")?.strings()?.forEach { v = v.removeSuffix(it) }
        v = v.trim()
        r.optString("match").ifBlank { null }?.let { if (!Regex(it).containsMatchIn(v)) return null }
        r.optString("notMatch").ifBlank { null }?.let { if (Regex(it).containsMatchIn(v)) return null }
        if (r.has("minLen") && v.length < r.optInt("minLen")) return null
        if (r.has("maxLen") && v.length > r.optInt("maxLen")) return null
        if (!r.has("const") && v.isEmpty()) return null
        r.optString("differentFrom").ifBlank { null }?.let { f -> if (v == ctx.fields[f]) return null }
        if (r.optBoolean("capitalize")) v = v.replaceFirstChar { it.uppercase() }
        if (r.has("const")) v = fill(r.optString("const"), v, ctx)
        r.optString("template").ifBlank { null }?.let { v = fill(it, v, ctx) }
        return v.ifBlank { null }
    }

    fun fill(template: String, value: String, ctx: RuleContext): String {
        var out = template.replace("{origin}", ctx.origin).replace("{host}", ctx.host).replace("{}", value)
        Regex("""\{\$([A-Za-z0-9_]+)\}""").findAll(template).forEach { m -> out = out.replace(m.value, ctx.fields[m.groupValues[1]].orEmpty()) }
        return out
    }

    private fun resolve(e: Element, url: String) =
        runCatching { URI(e.baseUri()).resolve(url.replace(" ", "%20")).toString() }.getOrDefault(url)

    /** Largest-but-reasonable srcset entry (closest to 640px wide). */
    fun bestFromSrcset(s: String): String? = s.split(",").map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { entry ->
        val parts = entry.split(Regex("""\s+"""))
        val w = parts.getOrNull(1)?.trimEnd('w', 'x')?.toDoubleOrNull() ?: 1.0
        parts[0].takeIf { !it.startsWith("data:") }?.let { it to w }
    }.sortedBy { kotlin.math.abs(it.second - 640) }.firstOrNull()?.first

    /** Parses a JSON object assigned in a script, e.g. `window.__STATE__ = {...};`. */
    fun embeddedJson(html: String, marker: String): Any? {
        val start = html.indexOf(marker).takeIf { it >= 0 } ?: return null
        val open = html.indexOfAny(charArrayOf('{', '['), start).takeIf { it >= 0 } ?: return null
        val raw = balanced(html, open)
        return runCatching { if (raw.startsWith("[")) JSONArray(raw) else JSONObject(raw) }.getOrNull()
    }

    /** Substring from an opening '[' or '{' to its matching close, ignoring brackets inside strings. */
    fun balanced(s: String, start: Int): String {
        var depth = 0; var inStr = false; var esc = false
        for (k in start until s.length) {
            val c = s[k]
            if (inStr) { if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false; continue }
            when (c) { '"' -> inStr = true; '[', '{' -> depth++; ']', '}' -> { depth--; if (depth == 0) return s.substring(start, k + 1) } }
        }
        return s.substring(start)
    }
}

/** Tiny JSON path: a.b, a[0], a[*], a[?x|y] (any of the boolean keys true), a[?k=v]. */
object JsonPath {
    private val seg = Regex("""([^.\[\]]+)|\[(\*|\d+|\?[^\]]+)]""")

    fun select(root: Any?, path: String): List<Any?> {
        var cur: List<Any?> = listOf(root)
        for (m in seg.findAll(path)) {
            val key = m.groupValues[1]; val idx = m.groupValues[2]
            cur = cur.flatMap { node ->
                when {
                    key.isNotEmpty() -> listOfNotNull((node as? JSONObject)?.opt(key)?.takeIf { it != JSONObject.NULL })
                    idx == "*" -> (node as? JSONArray)?.let { a -> (0 until a.length()).map { a.opt(it) } }.orEmpty()
                    idx.startsWith("?") -> (node as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { o -> test(o, idx.drop(1)) } }.orEmpty()
                    else -> listOfNotNull((node as? JSONArray)?.opt(idx.toInt()))
                }
            }
        }
        return cur
    }

    private fun test(o: JSONObject, cond: String): Boolean =
        if ('=' in cond) cond.substringBefore('=').let { k -> o.opt(k)?.toString() == cond.substringAfter('=') }
        else cond.split('|').any { o.optBoolean(it) }
}
