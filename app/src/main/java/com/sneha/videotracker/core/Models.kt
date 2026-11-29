package com.sneha.videotracker.core

enum class SourceType { FEED, SCRAPE }

/** One video found in a feed or on a page. [key] is stable across refreshes (used for dedupe). */
data class FeedItem(
    val key: String,
    val title: String,
    val link: String,
    val thumbnail: String? = null,
    val publishedAt: Long? = null,
)

data class ParsedFeed(val title: String?, val items: List<FeedItem>)

/** What a pasted URL turned into: where to fetch from and how. */
data class ResolvedSource(
    val type: SourceType,
    val fetchUrl: String,
    val name: String,
)
