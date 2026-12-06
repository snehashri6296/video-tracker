package com.sneha.videotracker.core

import android.content.SharedPreferences
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Thrown when a site needs the user to open it in the visible browser screen (challenge, 403/429/503, or an empty parse). */
class BrowserNeeded(reason: String, details: String = reason) : SourceException("$PREFIX$reason", details) {
    companion object {
        const val PREFIX = "Needs browser: "
        fun isMarked(error: String?) = error?.startsWith(PREFIX) == true
    }
}

/**
 * What the visible browser screen hands back to the app, per site: cookies and the user agent they were issued to
 * (persisted), plus the rendered page itself (kept briefly in memory so the next fetch of that URL parses it).
 * Also the OkHttp cookie jar, so later requests reuse the cookies until the site rejects them.
 */
object BrowserSession {
    private const val KEY = "browser_session"
    private const val PAGE_TTL_MS = 120_000L

    private class Entry(var cookies: String, var userAgent: String, var savedAt: Long)
    private class Html(val html: String, val at: Long)

    private val entries = ConcurrentHashMap<String, Entry>()
    private val pages = ConcurrentHashMap<String, Html>()
    @Volatile private var prefs: SharedPreferences? = null

    fun init(p: SharedPreferences) {
        prefs = p
        runCatching {
            val o = JSONObject(p.getString(KEY, null) ?: return)
            o.keys().forEach { k ->
                val e = o.getJSONObject(k)
                entries[k] = Entry(e.getString("c"), e.getString("ua"), e.optLong("t"))
            }
        }
    }

    private fun persist() {
        val o = JSONObject()
        entries.forEach { (k, e) -> o.put(k, JSONObject().put("c", e.cookies).put("ua", e.userAgent).put("t", e.savedAt)) }
        prefs?.edit()?.putString(KEY, o.toString())?.apply()
    }

    /** Sites are matched on their last two host labels, so www.x.com and x.com share one entry. */
    fun rootOf(host: String): String = host.removePrefix("www.").split('.').takeLast(2).joinToString(".")
    private fun rootOfUrl(url: String) = rootOf(SourceFetcher.hostOf(url))

    fun save(url: String, cookieHeader: String?, userAgent: String, allowEmpty: Boolean = false) {
        if (cookieHeader.isNullOrBlank() && !allowEmpty) return
        entries[rootOfUrl(url)] = Entry(cookieHeader.orEmpty().ifBlank { entries[rootOfUrl(url)]?.cookies.orEmpty() }, userAgent, System.currentTimeMillis())
        persist()
    }

    fun cookieHeader(url: String): String? = entries[rootOfUrl(url)]?.cookies
    fun userAgentFor(url: String): String? = entries[rootOfUrl(url)]?.userAgent
    fun hasSession(url: String) = entries.containsKey(rootOfUrl(url))

    /** Cookies the WebView still holds for [url], if the WebView cookie store is available. */
    fun webViewCookies(url: String): String? = runCatching {
        android.webkit.CookieManager.getInstance().getCookie(url)
    }.getOrNull()?.ifBlank { null }

    fun mergeCookies(vararg headers: String?): String? {
        val m = LinkedHashMap<String, String>()
        headers.filterNotNull().forEach { h ->
            h.split(';').forEach { p ->
                val i = p.indexOf('=')
                if (i > 0) m[p.substring(0, i).trim()] = p.substring(i + 1).trim()
            }
        }
        return m.entries.joinToString("; ") { "${it.key}=${it.value}" }.ifBlank { null }
    }

    /**
     * Headers for a media request: the WebView's user agent, Referer = the video page, Origin, and cookies that
     * belong to the media host (stored session for that site, plus any the WebView set for this URL).
     */
    fun playbackHeaders(pageUrl: String?, mediaUrl: String? = null): Map<String, String> {
        val page = pageUrl?.takeIf { it.startsWith("http") }
        val media = mediaUrl?.takeIf { it.startsWith("http") }
        val ua = listOfNotNull(media, page).firstNotNullOfOrNull { userAgentFor(it) }
            ?: if (page != null && hasSession(page)) SourceFetcher.BROWSER_UA else SourceFetcher.APP_UA
        val cookies = when {
            media != null && page != null && rootOfUrl(media) == rootOfUrl(page) ->
                mergeCookies(cookieHeader(media), cookieHeader(page), webViewCookies(media), webViewCookies(page))
            media != null -> mergeCookies(cookieHeader(media), webViewCookies(media))
            page != null -> mergeCookies(cookieHeader(page), webViewCookies(page))
            else -> null
        }
        val origin = page?.let { runCatching { java.net.URI(it) }.getOrNull() }
        return buildMap {
            put("User-Agent", ua)
            if (page != null) {
                put("Referer", page)
                if (origin != null) put("Origin", "${origin.scheme}://${origin.host}")
            }
            cookies?.let { put("Cookie", it) }
        }
    }

    fun clearCookies() {
        entries.clear(); pages.clear(); persist()
    }

    /** Drops the brief in-memory copy of pages loaded in the browser screen. Cookies are left alone. */
    fun clearPages() { pages.clear() }

    fun clearCookiesFor(url: String) { entries.remove(rootOfUrl(url)); persist() }

    fun putPage(urls: Collection<String>, html: String) {
        val h = Html(html, System.currentTimeMillis())
        urls.forEach { pages[SourceFetcher.normalize(it)] = h }
    }

    /** The page the user just loaded in the browser screen for this URL, if recent. */
    fun pageFor(url: String): String? {
        val now = System.currentTimeMillis()
        pages.entries.removeIf { now - it.value.at > PAGE_TTL_MS }
        return pages[url]?.html
    }

    /** Recognises a "checking your browser" page. Cloudflare's /cdn-cgi/challenge-platform beacon is on normal pages too, so it isn't a marker. */
    fun looksLikeChallenge(body: String): Boolean {
        val head = body.take(30000)
        val title = SourceFetcher.pageTitle(head)
        if (Regex("(?i)just a moment|attention required|checking your browser|verify you are human|are you a robot|ddos protection").containsMatchIn(title)) return true
        return Regex("cf-chl|_cf_chl_opt|cf-browser-verification|id=\"challenge-form\"|challenge-running").containsMatchIn(head) && body.length < 120000
    }

    val jar = object : CookieJar {
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val header = entries[rootOf(url.host)]?.cookies ?: return emptyList()
            return header.split(';').mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) null else runCatching {
                    Cookie.Builder().name(part.substring(0, i).trim()).value(part.substring(i + 1).trim()).domain(rootOf(url.host)).path("/").build()
                }.getOrNull()
            }
        }

        /** Keeps stored cookies fresh when the site rotates them; ignores sites the user never opened in the browser. */
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val e = entries[rootOf(url.host)] ?: return
            if (cookies.isEmpty()) return
            val m = LinkedHashMap<String, String>()
            e.cookies.split(';').forEach { p -> val i = p.indexOf('='); if (i > 0) m[p.substring(0, i).trim()] = p.substring(i + 1).trim() }
            cookies.forEach { c -> if (c.expiresAt > System.currentTimeMillis()) m[c.name] = c.value else m.remove(c.name) }
            e.cookies = m.entries.joinToString("; ") { "${it.key}=${it.value}" }
            persist()
        }
    }
}
