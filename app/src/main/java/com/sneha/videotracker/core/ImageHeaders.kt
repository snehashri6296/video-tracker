package com.sneha.videotracker.core

import com.sneha.videotracker.core.plugin.Plugins
import okhttp3.Interceptor
import okhttp3.OkHttpClient

/**
 * Thumbnails are often hotlink-protected (Referer check) or behind the same bot check as the pages. Image requests get a
 * browser User-Agent, the site as Referer, and (through the shared cookie jar) the cookies saved from the browser screen.
 */
object ImageHeaders {
    /** Headers for an image URL. [existing] names are never overridden. */
    fun forUrl(url: String): Map<String, String> {
        val u = runCatching { java.net.URI(url) }.getOrNull() ?: return emptyMap()
        val host = u.host ?: return emptyMap()
        val origin = "${u.scheme}://$host/"
        // A plugin covering the image host (e.g. a CDN listed in request.network.hosts) names the site to claim as Referer
        val plugin = Plugins.forUrl(url)
        val referer = plugin?.baseUrl?.let { b -> if (b.endsWith("/")) b else "$b/" } ?: origin
        return mapOf(
            "User-Agent" to (BrowserSession.userAgentFor(url) ?: SourceFetcher.BROWSER_UA),
            "Referer" to referer,
            "Accept" to "image/avif,image/webp,image/apng,image/*,*/*;q=0.8",
        )
    }

    val interceptor = Interceptor { chain ->
        val req = chain.request()
        val b = req.newBuilder()
        forUrl(req.url.toString()).forEach { (k, v) -> if (req.header(k) == null || k == "User-Agent") b.header(k, v) }
        chain.proceed(b.build())
    }

    /**
     * Same DNS and cookie jar as page loads, plus the image headers. No OkHttp disk cache: Coil has its own
     * (capped) thumbnail cache, and sharing the page cache would store every thumbnail twice.
     */
    fun client(): OkHttpClient = SourceFetcher.sharedClient.newBuilder().cache(null).addInterceptor(interceptor).build()
}
