package com.sneha.videotracker.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContract
import com.sneha.videotracker.core.BrowserSession
import com.sneha.videotracker.core.DetailsExtractor
import com.sneha.videotracker.core.SourceFetcher
import com.sneha.videotracker.core.StreamDebug
import com.sneha.videotracker.core.StreamPicker
import okhttp3.CookieJar
import okhttp3.Request
import java.io.ByteArrayInputStream
import org.json.JSONObject
import org.json.JSONTokener
import java.util.concurrent.Executors

/**
 * Three modes:
 * - capture (default): the user passes any check and taps Done, which saves the rendered page and cookies.
 * - play: the page itself is the player (fullscreen video works); media requests can go back to the app or YTDLnis.
 * - find: loads a player embed directly (Referer = the video page), keeps it behind a "Finding the video" cover,
 *   ignores ads, picks the real stream and hands it to the app's own player. The browser is revealed only when the
 *   embed shows a check, nothing is found in about [FIND_TIMEOUT_MS] ms, or the user taps Show browser.
 * Original description: visible full-screen browser. In capture mode the user passes any check and taps Done, which saves the rendered
 * page and cookies. In play mode the page itself is the player: fullscreen video is supported, and media requests
 * can be sent back to the app or to YTDLnis. Nothing is solved or hidden automatically.
 */
class BrowserActivity : ComponentActivity() {
    private lateinit var web: WebView
    private lateinit var bar: ProgressBar
    private lateinit var title: TextView
    private lateinit var top: LinearLayout
    private lateinit var frame: FrameLayout
    private lateinit var sniffBar: LinearLayout
    private lateinit var sniffLabel: TextView
    private var done: Button? = null
    private var startUrl = ""
    private var playMode = false
    private var sniffed: String? = null
    private var findMode = false
    private var referer: String? = null
    private var preferHost: Regex? = null
    private var minMainSec = StreamPicker.DEFAULT_MIN_MAIN_SECONDS
    private lateinit var cover: LinearLayout
    private lateinit var coverText: TextView
    private lateinit var chooseBtn: Button
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)
    private val lock = Any()
    private val candidates = ArrayList<StreamPicker.Candidate>()
    private val variantOf = HashMap<String, String>()
    private val probing = HashSet<String>()
    @Volatile private var finished = false
    private var seq = 0
    private var firstLoadDone = false
    private var embedRoots = HashSet<String>()
    private var pageRoot: String? = null
    private var revealed = false
    private var barWanted = false
    private var dbg: StreamDebug.Session? = null
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startUrl = intent.getStringExtra(EXTRA_URL) ?: run { finish(); return }
        playMode = intent.getBooleanExtra(EXTRA_PLAY, false)
        findMode = intent.getBooleanExtra(EXTRA_FIND, false)
        referer = intent.getStringExtra(EXTRA_REFERER)
        preferHost = intent.getStringExtra(EXTRA_PREFER_HOST)?.takeIf { it.isNotBlank() }?.let { runCatching { Regex(it, RegexOption.IGNORE_CASE) }.getOrNull() }
        minMainSec = intent.getIntExtra(EXTRA_MIN_MAIN, 120).toDouble()
        if (findMode) dbg = StreamDebug.Session(startUrl, referer, minMainSec, intent.getStringExtra(EXTRA_PREFER_HOST)).also { StreamDebug.last = it }
        embedRoots += BrowserSession.rootOf(SourceFetcher.hostOf(startUrl))
        pageRoot = referer?.let { BrowserSession.rootOf(SourceFetcher.hostOf(it)) }
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        frame = FrameLayout(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(32), px(8), px(4)); setBackgroundColor(Color.parseColor("#EEEEEE"))
        }
        val cancel = Button(this).apply {
            text = if (playMode || findMode) "Close" else "Cancel"
            setOnClickListener { setResult(Activity.RESULT_CANCELED); finish() }
        }
        title = TextView(this).apply {
            text = SourceFetcher.hostOf(startUrl); maxLines = 1; setTextColor(Color.BLACK); setPadding(px(8), 0, px(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        top.addView(cancel); top.addView(title)
        if (!playMode && !findMode) {
            done = Button(this).apply { text = "Done"; setOnClickListener { capture() } }
            top.addView(done)
        }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        web = WebView(this)
        sniffBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(6), px(8), px(6)); setBackgroundColor(Color.parseColor("#222222"))
            visibility = View.GONE
        }
        sniffLabel = TextView(this).apply {
            setTextColor(Color.WHITE); text = "Media found"; maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val playInApp = Button(this).apply { text = "Play in app"; setOnClickListener { sniffed?.let { returnMedia(it) } } }
        val sendYtdl = Button(this).apply {
            text = if (findMode) "YTDLnis" else "Send to YTDLnis"
            setOnClickListener {
                val u = if (findMode) (bestSoFar()?.url ?: sniffed) else sniffed
                u?.let { sendToYtdlnis(this@BrowserActivity, it) }
            }
        }
        chooseBtn = Button(this).apply { text = "Choose stream"; setOnClickListener { chooseStream() } }
        val debugBtn = Button(this).apply { text = "Debug"; setOnClickListener { copyDebug() } }
        sniffBar.addView(sniffLabel)
        if (findMode) {
            listOf(chooseBtn, debugBtn, sendYtdl).forEach { it.textSize = 12f; it.minWidth = 0; it.minimumWidth = 0; sniffBar.addView(it) }
        } else { sniffBar.addView(playInApp); sniffBar.addView(sendYtdl) }
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(3)))
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(sniffBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        frame.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        cover = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F2111111")); isClickable = true
            setPadding(px(24), px(24), px(24), px(24))
            visibility = if (findMode) View.VISIBLE else View.GONE
        }
        coverText = TextView(this).apply {
            text = "Finding the video…"; setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER
        }
        val hint = TextView(this).apply {
            text = "Ads are skipped. The video will play in the app."; setTextColor(Color.parseColor("#BBBBBB")); gravity = Gravity.CENTER
            setPadding(0, px(8), 0, px(16))
        }
        cover.addView(ProgressBar(this)); cover.addView(coverText); cover.addView(hint)
        cover.addView(Button(this).apply { text = "Show browser"; setOnClickListener { reveal("Press play on the main video if it doesn't start.") } })
        cover.addView(Button(this).apply { text = "Copy debug info"; setOnClickListener { copyDebug() } })
        cover.addView(Button(this).apply { text = "Cancel"; setOnClickListener { setResult(Activity.RESULT_CANCELED); finish() } })
        frame.addView(cover, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = SourceFetcher.BROWSER_UA
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            mediaPlaybackRequiresUserGesture = false
            setSupportZoom(true)
            // Don't keep HLS segments and player files on disk; the session clears the cache on the way out too
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            // Popups and pop-unders open new windows; there is nothing to show them in
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(web, true) }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!findMode) return false
                val u = request.url?.toString().orEmpty()
                if (!u.startsWith("http")) return true // intent:, market:, etc. from ad scripts
                if (!request.isForMainFrame) return false
                val root = BrowserSession.rootOf(SourceFetcher.hostOf(u))
                // Until the embed has loaded once, follow its own redirects. After that, never leave the embed's site.
                if (!firstLoadDone) { embedRoots += root; return false }
                return root !in embedRoots
            }
            override fun onPageFinished(view: WebView, url: String?) {
                if (findMode) { firstLoadDone = true; onFindPageFinished(view) }
                title.text = view.title?.takeIf { it.isNotBlank() } ?: SourceFetcher.hostOf(url ?: startUrl)
                // Keep cookies fresh as the user moves through the check
                val u = url ?: return
                CookieManager.getInstance().getCookie(u)?.let { BrowserSession.save(u, it, view.settings.userAgentString) }
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url?.toString() ?: return null
                if (findMode) return onFindRequest(request)
                if (isSniffedMedia(u)) {
                    CookieManager.getInstance().getCookie(u)?.let { BrowserSession.save(u, it, web.settings.userAgentString) }
                    view.post { onSniffed(u) }
                }
                return null
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                bar.progress = newProgress
                bar.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
            }
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean = false
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) { onHideCustomView(); return }
                customView = view
                customCallback = callback
                top.visibility = View.GONE
                bar.visibility = View.GONE
                sniffBar.visibility = View.GONE
                web.visibility = View.GONE
                frame.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                hideSystemBars(true)
            }
            override fun onHideCustomView() {
                customView?.let { frame.removeView(it) }
                customView = null
                customCallback?.onCustomViewHidden()
                customCallback = null
                top.visibility = View.VISIBLE
                web.visibility = View.VISIBLE
                if (barWanted) sniffBar.visibility = View.VISIBLE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                hideSystemBars(false)
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> web.webChromeClient?.onHideCustomView()
                    findMode && !revealed -> { setResult(Activity.RESULT_CANCELED); finish() }
                    web.canGoBack() -> web.goBack()
                    else -> { setResult(Activity.RESULT_CANCELED); finish() }
                }
            }
        })
        val ref = referer
        if (ref != null && (findMode || playMode)) web.loadUrl(startUrl, mapOf("Referer" to ref)) else web.loadUrl(startUrl)
        if (findMode) {
            handler.postDelayed({ onFindTimeout() }, FIND_TIMEOUT_MS)
            handler.postDelayed(autoplay, 1200)
        }
    }

    // ---------------- find mode ----------------

    private val autoplay = object : Runnable {
        var runs = 0
        override fun run() {
            // Never click once the user can see and use the page: that pauses or restarts what they are watching
            if (finished || revealed || isDestroyed) return
            web.evaluateJavascript(AUTOPLAY_JS, null)
            if (++runs < 30) handler.postDelayed(this, 1500)
        }
    }

    /** A client with no cookie jar of its own, so the cookies we put on a request are exactly the WebView's. */
    private val rawClient by lazy {
        SourceFetcher.sharedClient.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false).build()
    }

    /**
     * Background thread: every request of the embed passes here. Media requests are recorded with the exact headers the
     * WebView sent. A playlist is fetched once, here, and the same bytes are handed back to the WebView, so reading its
     * length never spends a single-use link a second time. Returns that response, or null to let the WebView load normally.
     */
    private fun onFindRequest(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url?.toString() ?: return null
        if (finished || !isMediaRequest(url)) return null
        val session = dbg
        if (StreamPicker.isAdUrl(url)) { session?.reject(url, "ad url pattern"); return null }
        val hdrs = request.requestHeaders.orEmpty()
        val ref = hdrs.entries.firstOrNull { it.key.equals("Referer", true) }?.value
        if (StreamPicker.isAdUrl(ref)) { session?.reject(url, "requested by an ad page (${StreamDebug.short(ref)})"); return null }
        val refRoot = ref?.let { BrowserSession.rootOf(SourceFetcher.hostOf(it)) }
        val onHost = refRoot == null || refRoot in embedRoots || refRoot == pageRoot ||
            BrowserSession.rootOf(SourceFetcher.hostOf(url)) in embedRoots
        val cookie = CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }
        val sent = LinkedHashMap<String, String>(hdrs).also { m ->
            if (cookie != null && m.keys.none { it.equals("Cookie", true) }) m["Cookie"] = cookie
            if (m.keys.none { it.equals("User-Agent", true) }) m["User-Agent"] = web.settings.userAgentString
        }
        val cand: StreamPicker.Candidate
        synchronized(lock) {
            if (candidates.any { it.url == url }) return null
            cand = StreamPicker.Candidate(url, seq++, referer = ref, onHost = onHost, masterUrl = variantOf[url], headers = sent)
            candidates += cand
            session?.candidates = candidates.toList()
        }
        handler.post { updateFoundBar() }
        val isPlaylist = url.lowercase().contains(".m3u8")
        if (isPlaylist) return proxyPlaylist(request, url, sent)
        executor.execute {
            val size = runCatching {
                StreamPicker.probeFileSize(SourceFetcher.sharedClient, url, sent.filterKeys { !it.equals("Range", true) })
            }.getOrNull()
            synchronized(lock) {
                val i = candidates.indexOfFirst { it.url == url }
                if (i >= 0) candidates[i] = candidates[i].copy(bytes = size, probed = true)
                session?.candidates = candidates.toList()
            }
            handler.post { updateFoundBar(); evaluate(false) }
        }
        return null
    }

    private fun proxyPlaylist(request: WebResourceRequest, url: String, sent: Map<String, String>): WebResourceResponse? {
        val session = dbg
        if (!request.method.equals("GET", true)) return null
        try {
            val b = Request.Builder().url(url)
            sent.forEach { (k, v) ->
                if (!k.equals("Accept-Encoding", true) && !k.equals("Host", true) && !k.equals("Range", true)) b.header(k, v)
            }
            rawClient.newCall(b.build()).execute().use { r ->
                if (r.code != 200) {
                    session?.notes?.add("playlist ${StreamDebug.short(url)}: HTTP ${r.code} on our copy; the WebView loads it itself, length unknown")
                    markProbed(url, null)
                    return null
                }
                val body = r.body ?: return null
                if (body.contentLength() > 3_000_000) { markProbed(url, null); return null }
                val bytes = body.bytes()
                val text = String(bytes, Charsets.UTF_8)
                val info = StreamPicker.parseHls(text, url)
                if (info == null) { markProbed(url, null); return null }
                r.headers("Set-Cookie").forEach { CookieManager.getInstance().setCookie(url, it) }
                applyPlaylist(url, info)
                val out = LinkedHashMap<String, String>()
                r.headers.forEach { (k, v) ->
                    if (!k.equals("Content-Length", true) && !k.equals("Content-Encoding", true) && !k.equals("Transfer-Encoding", true) &&
                        !k.equals("Set-Cookie", true) && !k.equals("Connection", true)) out[k] = v
                }
                if (out.keys.none { it.equals("Access-Control-Allow-Origin", true) }) {
                    val origin = sent.entries.firstOrNull { it.key.equals("Origin", true) }?.value
                    out["Access-Control-Allow-Origin"] = origin ?: "*"
                    if (origin != null) out["Access-Control-Allow-Credentials"] = "true"
                }
                val mime = r.header("Content-Type")?.substringBefore(';')?.trim()?.ifBlank { null } ?: "application/vnd.apple.mpegurl"
                return WebResourceResponse(mime, "utf-8", 200, "OK", out, ByteArrayInputStream(bytes))
            }
        } catch (e: Exception) {
            session?.notes?.add("playlist ${StreamDebug.short(url)}: ${e.javaClass.simpleName}; the WebView loads it itself, length unknown")
            markProbed(url, null)
            return null
        }
    }

    private fun markProbed(url: String, dur: Double?) {
        synchronized(lock) {
            val i = candidates.indexOfFirst { it.url == url }
            if (i >= 0) candidates[i] = candidates[i].copy(durationSec = dur, probed = true)
            dbg?.candidates = candidates.toList()
        }
        handler.post { updateFoundBar(); evaluate(false) }
    }

    private fun applyPlaylist(url: String, info: StreamPicker.HlsInfo) {
        synchronized(lock) {
            if (info.isMaster) {
                info.variants.forEach { variantOf[it.url] = url }
                val i = candidates.indexOfFirst { it.url == url }
                if (i >= 0) candidates[i] = candidates[i].copy(isMaster = true, probed = true)
                candidates.replaceAll { c -> if (c.masterUrl == null && variantOf[c.url] != null) c.copy(masterUrl = variantOf[c.url]) else c }
            } else {
                val dur = info.durationSec?.takeIf { info.endList }
                val i = candidates.indexOfFirst { it.url == url }
                if (i >= 0) candidates[i] = candidates[i].copy(durationSec = dur, audioOnly = info.audioOnly, probed = true)
                val m = variantOf[url]
                if (m != null && dur != null && !info.audioOnly) {
                    val j = candidates.indexOfFirst { it.url == m }
                    if (j >= 0 && (candidates[j].durationSec ?: 0.0) < dur) candidates[j] = candidates[j].copy(durationSec = dur)
                }
            }
            dbg?.candidates = candidates.toList()
        }
        handler.post { updateFoundBar(); evaluate(false) }
    }

    private fun snapshot(): List<StreamPicker.Candidate> = synchronized(lock) { candidates.toList() }

    private fun bestSoFar(): StreamPicker.Candidate? =
        StreamPicker.choose(snapshot(), preferHost, minMainSec, timedOut = true)
            ?: StreamPicker.ranked(snapshot().filterNot { StreamPicker.isAdUrl(it.url) }, minMainSec).firstOrNull()

    private fun evaluate(timedOut: Boolean) {
        if (finished) return
        val pick = StreamPicker.choose(snapshot(), preferHost, minMainSec, timedOut) ?: return
        handoff(pick, if (timedOut) "only non-ad stream after timeout" else "longest non-ad stream")
    }

    private fun onFindTimeout() {
        if (finished || isDestroyed) return
        evaluate(true)
        if (finished) return
        val live = snapshot().filterNot { StreamPicker.isAdUrl(it.url) }
        reveal(when {
            live.isEmpty() -> "No video found yet. Press play on the video."
            live.all { StreamPicker.isKnownShort(it, minMainSec) || it.isTeaser } ->
                "Only short preview clips so far. Press play on the main video; it will open in the app when its stream starts."
            else -> "Couldn't tell which stream is the video. Pick one with Choose stream."
        })
    }

    private fun onFindPageFinished(view: WebView) {
        view.evaluateJavascript("(function(){return document.title;})()") { raw ->
            val t = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
            if (Regex("(?i)just a moment|attention required|checking your browser|captcha|are you human|verify you are").containsMatchIn(t))
                reveal("The player is showing a check. Complete it here and the video starts on its own.")
        }
        if (!revealed) view.evaluateJavascript(AUTOPLAY_JS, null)
    }

    /** Shows the real page: the cover goes away entirely (so nothing can sit over the player), sound comes on, clicking stops. */
    private fun reveal(message: String) {
        if (revealed) return
        revealed = true
        handler.removeCallbacks(autoplay)
        frame.removeView(cover)
        top.visibility = View.VISIBLE
        unmute()
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        updateFoundBar()
    }

    /** The cover phase mutes the player; undo that whenever the user is going to look at it, and again as late players appear. */
    private fun unmute() {
        web.evaluateJavascript(UNMUTE_JS, null)
        handler.postDelayed({ if (!isDestroyed && !finished) web.evaluateJavascript(UNMUTE_JS, null) }, 800)
        handler.postDelayed({ if (!isDestroyed && !finished) web.evaluateJavascript(UNMUTE_JS, null) }, 3000)
    }

    private fun updateFoundBar() {
        val all = snapshot().filterNot { StreamPicker.isAdUrl(it.url) }
        if (all.isEmpty()) return
        val busy = all.any { !it.probed }
        sniffLabel.text = "${all.size} found" + if (busy) " · checking…" else ""
        if (revealed && customView == null) { barWanted = true; sniffBar.visibility = View.VISIBLE }
        if (!revealed) coverText.text = "Found ${all.size} stream${if (all.size == 1) "" else "s"}, picking the video…"
    }

    private fun copyDebug() {
        val s = dbg
        s?.candidates = snapshot()
        val text = StreamDebug.report(s, null, com.sneha.videotracker.BuildConfig.VERSION_NAME)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Video Tracker debug", text))
        Toast.makeText(this, "Debug info copied", Toast.LENGTH_SHORT).show()
    }

    private fun chooseStream() {
        val all = StreamPicker.ranked(snapshot().filterNot { StreamPicker.isAdUrl(it.url) || it.audioOnly }, minMainSec)
        if (all.isEmpty()) { Toast.makeText(this, "No streams found yet", Toast.LENGTH_SHORT).show(); return }
        val labels = all.map { c ->
            val len = c.durationSec?.let { StreamPicker.fmtDuration(it) } ?: c.bytes?.let { "%.0f MB".format(it / 1_000_000.0) } ?: if (c.probed) "length unknown" else "checking…"
            val flags = StreamPicker.flags(c, minMainSec).filter { it != "other host" }
            len + (if (flags.isNotEmpty()) "  (${flags.joinToString(", ")})" else "") + "\n" + StreamDebug.short(c.url, 60)
        }
        android.app.AlertDialog.Builder(this).setTitle("Choose stream")
            .setItems(labels.toTypedArray()) { _, i -> all[i].let { c ->
                val m = c.masterUrl?.let { mu -> snapshot().firstOrNull { it.url == mu } } ?: c
                handoff(m, "chosen by you")
            } }
            .setNegativeButton("Cancel", null).show()
    }

    private fun handoff(c: StreamPicker.Candidate, how: String) {
        if (finished) return
        finished = true
        handler.removeCallbacksAndMessages(null)
        web.evaluateJavascript(UNMUTE_JS, null)
        val cm = CookieManager.getInstance().also { it.flush() }
        val ua = web.settings.userAgentString
        val ref = c.referer ?: startUrl
        // The exact request headers the WebView used, with Referer and Origin from the embed filled in if they were missing
        val headers = LinkedHashMap(c.headers)
        if (headers.keys.none { it.equals("Referer", true) }) headers["Referer"] = ref
        if (headers.keys.none { it.equals("Origin", true) }) runCatching { java.net.URI(ref) }.getOrNull()?.let { headers["Origin"] = "${it.scheme}://${it.host}" }
        if (headers.keys.none { it.equals("User-Agent", true) }) headers["User-Agent"] = ua
        listOf(c.url, ref, startUrl).distinct().forEach { u -> BrowserSession.save(u, cm.getCookie(u), ua, allowEmpty = true) }
        // A video-only playlist needs its separate audio playlist; a master playlist already lists its own
        val audio = if (c.isMaster || c.masterUrl != null) null else snapshot()
            .filter { it.audioOnly && BrowserSession.rootOf(SourceFetcher.hostOf(it.url)) == BrowserSession.rootOf(SourceFetcher.hostOf(c.url)) }
            .maxByOrNull { it.seq }?.url
        dbg?.let { it.chosenUrl = c.url; it.chosenHow = how; it.chosenHeaders = headers; it.audioUrl = audio; it.candidates = snapshot() }
        val out = Intent().putExtra(EXTRA_MEDIA_URL, c.url).putExtra(EXTRA_REFERER, ref)
            .putExtra(EXTRA_HEADERS, JSONObject(headers as Map<*, *>).toString())
        audio?.let { out.putExtra(EXTRA_AUDIO, it) }
        setResult(Activity.RESULT_OK, out)
        finish()
    }

    private fun hideSystemBars(hide: Boolean) {
        val flags = if (hide)
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        else View.SYSTEM_UI_FLAG_VISIBLE
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = flags
    }

    private fun onSniffed(url: String) {
        if (sniffed == url) return
        sniffed = url
        sniffLabel.text = "Media found"
        barWanted = true
        sniffBar.visibility = View.VISIBLE
    }

    private fun returnMedia(url: String) {
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_URL, startUrl).putExtra(EXTRA_MEDIA_URL, url).putExtra(EXTRA_REFERER, startUrl))
        finish()
    }

    private fun capture() {
        val button = done ?: return
        button.isEnabled = false
        val current = web.url ?: startUrl
        web.evaluateJavascript("(function(){return document.documentElement.outerHTML;})()") { raw ->
            val html = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
            if (html.isBlank() || html == "null") {
                Toast.makeText(this, "Couldn't read the page. Wait for it to finish loading, then tap Done.", Toast.LENGTH_LONG).show()
                button.isEnabled = true
                return@evaluateJavascript
            }
            val cm = CookieManager.getInstance().also { it.flush() }
            val ua = web.settings.userAgentString
            listOf(current, startUrl).distinct().forEach { u -> BrowserSession.save(u, cm.getCookie(u), ua) }
            BrowserSession.putPage(listOf(startUrl, current), html)
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_URL, startUrl))
            finish()
        }
    }

    override fun onDestroy() {
        finished = true
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        if (customView != null) {
            runCatching { customCallback?.onCustomViewHidden() }
            customView = null
        }
        runCatching { web.clearCache(true) }
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        runCatching { com.sneha.videotracker.data.AppStorage.clearBrowserCache(this) }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_PLAY = "play"
        const val EXTRA_MEDIA_URL = "mediaUrl"
        const val EXTRA_FIND = "find"
        const val EXTRA_REFERER = "referer"
        const val EXTRA_PREFER_HOST = "preferHost"
        const val EXTRA_MIN_MAIN = "minMain"
        const val EXTRA_HEADERS = "headers"
        const val EXTRA_AUDIO = "audio"
        const val FIND_TIMEOUT_MS = 20_000L

        /** Mutes (while the page is covered), skips ads and presses play, but only while nothing is playing yet. */
        private const val AUTOPLAY_JS = """(function(){try{
var vs=[].slice.call(document.querySelectorAll('video'));
vs.forEach(function(v){try{v.muted=true;v.volume=0;}catch(e){}});
['.videoAdUiSkipButton','.ytp-ad-skip-button','.jw-skip','.vjs-skip-button','.ima-skip','[class*="skip-ad" i]','[id*="skip-ad" i]','[class*="skipAd" i]'].forEach(function(s){
  document.querySelectorAll(s).forEach(function(b){try{b.click();}catch(e){}});});
var playing=vs.some(function(v){return !v.paused&&!v.ended&&v.currentTime>0;});
if(!playing){
 ['.jw-icon-display','.vjs-big-play-button','.plyr__control--overlaid','.fp-play','.fp-ui','.play-button','.big-play-button','[aria-label="Play" i]','button.play','.jw-display-icon-container'].forEach(function(s){
  document.querySelectorAll(s).forEach(function(b){try{b.click();}catch(e){}});});
 vs.forEach(function(v){try{if(v.paused){var p=v.play();if(p&&p.catch)p.catch(function(){});}}catch(e){}});
}
}catch(e){}})();"""

        /** Sound back on, full volume. */
        private const val UNMUTE_JS = """(function(){try{document.querySelectorAll('video,audio').forEach(function(v){try{v.muted=false;v.volume=1;}catch(e){}});}catch(e){}})();"""

        /** A request that may be a video: a media file or HLS playlist, not subtitles, images, scripts, segments or DASH. */
        fun isMediaRequest(url: String): Boolean {
            val u = url.substringBefore('#').lowercase()
            if (listOf(".vtt", ".srt", ".jpg", ".jpeg", ".png", ".gif", ".webp", ".js", ".css", ".woff", ".mpd").any { it in u }) return false
            if (u.contains(".ts") && !u.contains(".m3u8")) return false
            return DetailsExtractor.isMediaUrl(url)
        }
        fun clearWebViewCookies() { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush() }
        fun isSniffedMedia(url: String): Boolean {
            val u = url.substringBefore('#').lowercase()
            if (listOf(".vtt", ".srt", ".jpg", ".jpeg", ".png", ".gif", ".webp", ".js", ".css", ".woff").any { it in u }) return false
            if (u.contains(".ts") && !u.contains(".m3u8")) return false
            return DetailsExtractor.isSniffedMedia(url)
        }
    }
}

/** Opens [BrowserActivity] for a URL and returns that URL when the user tapped Done, null if cancelled. */
class OpenInBrowser : ActivityResultContract<String, String?>() {
    override fun createIntent(context: Context, input: String) = Intent(context, BrowserActivity::class.java).putExtra(BrowserActivity.EXTRA_URL, input)
    override fun parseResult(resultCode: Int, intent: Intent?): String? = if (resultCode == Activity.RESULT_OK) intent?.getStringExtra(BrowserActivity.EXTRA_URL) else null
}

/** What to open in a browser-based player: [url] (an embed or the video page), the page it belongs to, and how to tell the real stream. */
class FindRequest(val url: String, val referer: String? = null, val preferHost: String? = null, val minMainSec: Int = 120)

/** A media URL chosen in the browser, with the embed page that requested it (the Referer the CDN expects). */
class FoundStream(val media: String, val referer: String?, val headers: Map<String, String> = emptyMap(), val audioUrl: String? = null)

private fun parseFound(resultCode: Int, intent: Intent?): FoundStream? =
    if (resultCode == Activity.RESULT_OK) intent?.getStringExtra(BrowserActivity.EXTRA_MEDIA_URL)?.let { m ->
        val headers = runCatching {
            JSONObject(intent.getStringExtra(BrowserActivity.EXTRA_HEADERS) ?: "{}").let { o -> o.keys().asSequence().associateWith { o.optString(it) } }
        }.getOrDefault(emptyMap())
        FoundStream(m, intent.getStringExtra(BrowserActivity.EXTRA_REFERER), headers, intent.getStringExtra(BrowserActivity.EXTRA_AUDIO))
    } else null

private fun playIntent(context: Context, input: FindRequest, find: Boolean) =
    Intent(context, BrowserActivity::class.java).putExtra(BrowserActivity.EXTRA_URL, input.url).putExtra(BrowserActivity.EXTRA_PLAY, !find)
        .putExtra(BrowserActivity.EXTRA_FIND, find).putExtra(BrowserActivity.EXTRA_REFERER, input.referer)
        .putExtra(BrowserActivity.EXTRA_PREFER_HOST, input.preferHost).putExtra(BrowserActivity.EXTRA_MIN_MAIN, input.minMainSec)

/** Visible browser as a player: the user taps play and chooses Play in app. */
class PlayInBrowser : ActivityResultContract<FindRequest, FoundStream?>() {
    override fun createIntent(context: Context, input: FindRequest) = playIntent(context, input, find = false)
    override fun parseResult(resultCode: Int, intent: Intent?) = parseFound(resultCode, intent)
}

/** Finds the real stream of a player embed (browser kept behind a cover, ads skipped) and returns it for the app's own player. */
class FindStream : ActivityResultContract<FindRequest, FoundStream?>() {
    override fun createIntent(context: Context, input: FindRequest) = playIntent(context, input, find = true)
    override fun parseResult(resultCode: Int, intent: Intent?) = parseFound(resultCode, intent)
}
