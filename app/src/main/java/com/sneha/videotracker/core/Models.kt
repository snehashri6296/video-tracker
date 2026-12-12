package com.sneha.videotracker.core

enum class SourceType {
    FEED,
    SCRAPE,
    /** Sites whose plugin uses the search-index engine: the page is JS-rendered from a public Algolia search index. */
    GAMMA,
}

/** One video found in a feed or on a page. [key] is stable across refreshes (used for dedupe). */
data class FeedItem(
    val key: String,
    val title: String,
    val link: String,
    val thumbnail: String? = null,
    val publishedAt: Long? = null,
    val performers: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    /** Studio / label that made the video, when the site says (some sites show it on each video page). */
    val studio: String? = null,
    /** True when the site only gives the day, not the time (ordering then keeps the site's order within a day). */
    val dateOnly: Boolean = false,
    /** "image", "gif" or "video" for image-board posts; null = an ordinary video page. */
    val mediaType: String? = null,
    /** The picture / clip to show full screen (a booru's sample or original), when the listing gives it. */
    val mediaUrl: String? = null,
    /** The original file (for save / download), when the listing gives it. */
    val fileUrl: String? = null,
    /** Short extra line for the viewer, e.g. "Score 42 · explicit · 1920×1080". */
    val info: String? = null,
    /** Width / height of the picture, when known (lets the image grid reserve space before it loads). */
    val aspect: Float? = null,
)

object MediaTypes {
    const val IMAGE = "image"; const val GIF = "gif"; const val VIDEO = "video"
    private val videoExt = Regex("""\.(mp4|webm|m4v|mov|mkv)(\?|#|$)""", RegexOption.IGNORE_CASE)
    private val gifExt = Regex("""\.gif(\?|#|$)""", RegexOption.IGNORE_CASE)
    /** Media type from a file URL's extension: video for mp4/webm, gif for .gif, image otherwise. */
    fun fromUrl(url: String?): String = when {
        url == null -> IMAGE
        videoExt.containsMatchIn(url) -> VIDEO
        gifExt.containsMatchIn(url) -> GIF
        else -> IMAGE
    }
    fun isPicture(t: String?) = t == IMAGE || t == GIF
}

/** One page of a source. [next] is an opaque cursor for the following (older) page, or null when there is none. */
data class FetchResult(val items: List<FeedItem>, val next: String?)

data class ParsedFeed(val title: String?, val items: List<FeedItem>)

/** What a pasted URL turned into: where to fetch from and how. */
data class ResolvedSource(
    val type: SourceType,
    val fetchUrl: String,
    val name: String,
)

data class Stream(
    val url: String, val label: String, val isHls: Boolean = url.contains(".m3u8"),
    /** For a stream found in a player: the embed page that requested it (sent as Referer / Origin). */
    val referer: String? = null,
    /** For a stream found in a player: the exact request headers the browser sent for it (replayed by the player). */
    val headers: Map<String, String> = emptyMap(),
    /** A separate audio playlist to play together with a video-only playlist. */
    val audioUrl: String? = null,
) {
    /** Rough vertical resolution parsed from the label/URL, used to sort qualities. */
    val height: Int get() =
        Regex("""(\d{3,4})p""").find(label)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""\d{3,4}x(\d{3,4})""").find(label)?.groupValues?.get(1)?.toIntOrNull()
            ?: if (label.contains("4k", true)) 2160 else 0
}

data class VideoDetails(
    val pageUrl: String,
    val title: String,
    val description: String? = null,
    val thumbnail: String? = null,
    val publishedAt: Long? = null,
    val siteName: String? = null,
    val performers: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val durationSeconds: Long? = null,
    /** Playable streams, best first. On paysites these are usually public trailers. */
    val streams: List<Stream> = emptyList(),
    /** A direct file (not HLS) that DownloadManager can save, or null. */
    val downloadUrl: String? = null,
    val youTubeId: String? = null,
    val studio: String? = null,
    /** Iframe / embed page URLs on the video page (not direct media files). */
    val embedUrls: List<String> = emptyList(),
    /** The page's main player iframe (plugin `details.player.embedSelector`, else the first non-ad iframe), or null. */
    val playerEmbed: String? = null,
)
