package com.sneha.videotracker.core

import java.net.URI

object YouTube {
    private val idPatterns = listOf(
        Regex("""youtube(?:-nocookie)?\.com/(?:embed|shorts|live|v)/([A-Za-z0-9_-]{11})"""),
        Regex("""youtube\.com/watch\?(?:.*&)?v=([A-Za-z0-9_-]{11})"""),
        Regex("""youtu\.be/([A-Za-z0-9_-]{11})"""),
    )

    fun videoId(url: String): String? =
        idPatterns.firstNotNullOfOrNull { it.find(url)?.groupValues?.get(1) }

    fun watchUrl(id: String) = "https://www.youtube.com/watch?v=$id"
    fun thumbnail(id: String) = "https://i.ytimg.com/vi/$id/hqdefault.jpg"

    fun isYouTubeHost(url: String): Boolean {
        val host = runCatching { URI(url).host }.getOrNull()?.lowercase() ?: return false
        return host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
    }

    fun channelFeed(channelId: String) = "https://www.youtube.com/feeds/videos.xml?channel_id=$channelId"
    fun userFeed(user: String) = "https://www.youtube.com/feeds/videos.xml?user=$user"
    fun playlistFeed(id: String) = "https://www.youtube.com/feeds/videos.xml?playlist_id=$id"

    /** Feed URL that can be built from the URL alone, without a network request. */
    fun directFeedUrl(url: String): String? {
        Regex("""youtube\.com/feeds/videos\.xml""").find(url)?.let { return url }
        Regex("""[?&]list=([A-Za-z0-9_-]+)""").find(url)?.let {
            if (url.contains("/playlist")) return playlistFeed(it.groupValues[1])
        }
        Regex("""youtube\.com/channel/(UC[A-Za-z0-9_-]{22})""").find(url)?.let {
            return channelFeed(it.groupValues[1])
        }
        Regex("""youtube\.com/user/([A-Za-z0-9_.-]+)""").find(url)?.let {
            return userFeed(it.groupValues[1])
        }
        return null
    }

    /** Pull the channel ID out of a channel page's HTML (for /@handle and /c/name URLs). */
    fun channelIdFromHtml(html: String): String? {
        val patterns = listOf(
            Regex("""<link rel="canonical" href="https://www\.youtube\.com/channel/(UC[A-Za-z0-9_-]{22})""""),
            Regex("""<meta itemprop="(?:identifier|channelId)" content="(UC[A-Za-z0-9_-]{22})""""),
            Regex(""""externalId":"(UC[A-Za-z0-9_-]{22})""""),
            Regex(""""browseId":"(UC[A-Za-z0-9_-]{22})""""),
            Regex(""""channelId":"(UC[A-Za-z0-9_-]{22})""""),
        )
        return patterns.firstNotNullOfOrNull { it.find(html)?.groupValues?.get(1) }
    }
}
