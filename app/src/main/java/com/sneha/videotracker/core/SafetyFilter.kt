package com.sneha.videotracker.core

/**
 * Always-on block for sexual content involving minors on image boards (booru sources and image plugins).
 * It is hardcoded on purpose: there is no setting, plugin key or UI to turn it off. Nothing else is filtered.
 *
 * Applied twice: the most common tags are added to the site query as exclusions (-tag), and every returned
 * post is dropped client-side when any of its tags is on the list.
 */
object SafetyFilter {
    /** Exact tags (lower case, booru style with underscores). */
    val BLOCKED: Set<String> = setOf(
        "loli", "lolicon", "shota", "shotacon", "toddlercon", "toddler", "child", "children", "child_on_child", "kid", "kids",
        "underage", "young", "cub", "preteen", "pre-teen", "infant", "baby", "minor", "minors", "age_difference_minor",
        "elementary_school", "elementary_schooler", "grade_school", "kindergarten", "kindergartener", "jailbait",
        "child_porn", "cp", "pedo", "pedophilia", "pedophile", "lolita", "loli_(character)",
    )

    /** Tag families: anything starting with these words (e.g. loli_bait, shota_on_shota, toddlercon_art). */
    private val prefixRx = Regex("""^(loli|lolis|lolicon|shota|shotas|shotacon|toddlercon|cub)(_|\(|$)""")
    /** ... or ending with them (e.g. furry_loli, oppai_loli, younger_shota). */
    private val suffixRx = Regex("""(^|_)(loli|lolicon|shota|shotacon|toddlercon)$""")

    /** Added to every booru query as -tag (kept short: some sites cap how many tags a search may have). */
    val QUERY_EXCLUDES: List<String> = listOf("loli", "shota", "lolicon", "shotacon", "toddlercon", "cub", "young", "child", "underage")

    fun isBlockedTag(tag: String): Boolean {
        val t = tag.trim().lowercase().replace(' ', '_')
        if (t.isEmpty()) return false
        return t in BLOCKED || prefixRx.containsMatchIn(t) || suffixRx.containsMatchIn(t)
    }

    fun isBlocked(item: FeedItem): Boolean = item.tags.any(::isBlockedTag)

    fun filter(items: List<FeedItem>): List<FeedItem> = items.filterNot(::isBlocked)

    /**
     * A tag search as the site gets it: the user's terms minus any positive blocked tag, plus -tag for every
     * [QUERY_EXCLUDES] entry not already excluded. Returns the terms (not encoded).
     */
    fun safeTerms(userTerms: List<String>): List<String> {
        val kept = userTerms.map { it.trim() }.filter { it.isNotEmpty() }.filterNot { !it.startsWith("-") && isBlockedTag(it) }
        val excluded = kept.filter { it.startsWith("-") }.map { it.removePrefix("-").lowercase() }.toSet()
        return kept + QUERY_EXCLUDES.filter { it !in excluded }.map { "-$it" }
    }

    /** Terms the user typed that were removed because they're blocked (so the UI can say so). */
    fun removedTerms(userTerms: List<String>): List<String> =
        userTerms.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("-") && isBlockedTag(it) }
}
