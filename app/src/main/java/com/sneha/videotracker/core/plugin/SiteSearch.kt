package com.sneha.videotracker.core.plugin

import com.sneha.videotracker.core.SafetyFilter
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URLEncoder

/**
 * A plugin's `search` block: {"url": "...{query}...", "mode": "tags"|"text", "placeholder": "...",
 * "autocomplete": {"url": "...{term}...", "items": "json path (empty = the whole answer)", "value": "value", "label": "label"}}.
 * Tag searches split on spaces and keep -tag exclusions; image boards always get the safety exclusions.
 */
object SiteSearch {
    data class Suggestion(val value: String, val label: String)

    fun isTags(p: SitePlugin) = p.search?.optString("mode", "text") == "tags"

    /** Splits a typed tag search into terms ("blonde_hair -sketch" -> [blonde_hair, -sketch]). */
    fun terms(query: String): List<String> = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() && it != "-" }

    fun buildUrl(p: SitePlugin, query: String): String? {
        val s = p.search ?: return null
        val value = if (isTags(p)) {
            val t = if (p.tagSearch) SafetyFilter.safeTerms(terms(query)) else terms(query)
            URLEncoder.encode(t.joinToString(" "), "UTF-8")
        } else URLEncoder.encode(query.trim(), "UTF-8")
        return s.optString("url").replace("{query}", value)
    }

    /** Autocomplete URL for the word being typed (the last term, without its leading -). */
    fun autocompleteUrl(p: SitePlugin, typed: String): String? {
        val ac = p.search?.optJSONObject("autocomplete") ?: return null
        val term = (if (isTags(p)) terms(typed).lastOrNull()?.removePrefix("-") else typed.trim()) ?: return null
        if (term.length < ac.optInt("minChars", 2)) return null
        return ac.optString("url").replace("{term}", URLEncoder.encode(term, "UTF-8"))
    }

    fun parseSuggestions(p: SitePlugin, body: String): List<Suggestion> {
        val ac = p.search?.optJSONObject("autocomplete") ?: return emptyList()
        val root = runCatching { JSONTokener(body.trim()).nextValue() }.getOrNull() ?: return emptyList()
        val path = ac.optString("items")
        val nodes: List<Any?> = if (path.isBlank()) (root as? JSONArray)?.let { a -> (0 until a.length()).map { a.opt(it) } }.orEmpty()
            else JsonPath.select(root, path).flatMap { n -> if (n is JSONArray) (0 until n.length()).map { n.opt(it) } else listOf(n) }
        return nodes.mapNotNull { n ->
            when (n) {
                is String -> Suggestion(n, n)
                is JSONObject -> n.optString(ac.optString("value", "value")).ifBlank { null }?.let { v -> Suggestion(v, n.optString(ac.optString("label", "label")).ifBlank { v }) }
                else -> null
            }
        }.filterNot { p.tagSearch && SafetyFilter.isBlockedTag(it.value) }.distinctBy { it.value }.take(ac.optInt("max", 15))
    }

    /** Replaces the word being typed with the chosen suggestion (keeping a leading -), plus a trailing space. */
    fun applySuggestion(p: SitePlugin, typed: String, value: String): String {
        if (!isTags(p)) return value
        val t = terms(typed)
        if (t.isEmpty() || typed.endsWith(" ")) return (typed + value + " ")
        val last = t.last()
        return (t.dropLast(1) + ((if (last.startsWith("-")) "-" else "") + value)).joinToString(" ") + " "
    }
}
