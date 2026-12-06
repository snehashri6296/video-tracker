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
import com.sneha.videotracker.core.StreamPicker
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
            text = "Send to YTDLnis"
            setOnClickListener {
                val u = if (findMode) (bestSoFar()?.url ?: sniffed) else sniffed
                u?.let { sendToYtdlnis(this@BrowserActivity, it) }
            }
        }
        chooseBtn = Button(this).apply { text = "Choose stream"; setOnClickListener { chooseStream() } }
        sniffBar.addView(sniffLabel)
        if (findMode) sniffBar.addView(chooseBtn) else sniffBar.addView(playInApp)
        sniffBar.addView(sendYtdl)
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
        cover.addView(Button(this).apply { text = "Show browser"; setOnClickListener { reveal("Pick the video if it needs a tap.") } })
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
                if (findMode) { onFindRequest(u, request.requestHeaders.orEmpty()); return null }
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
                if (sniffed != null) sniffBar.visibility = View.VISIBLE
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
            if (finished || isDestroyed) return
            web.evaluateJavascript(AUTOPLAY_JS, null)
            if (++runs < 40) handler.postDelayed(this, 1500)
        }
    }

    /** Background thread: every media request of the embed passes here. */
    private fun onFindRequest(url: String, headers: Map<String, String>) {
        if (finished) return
        if (!isSniffedMedia(url) || url.substringBefore('?').lowercase().endsWith(".mpd")) return
        if (StreamPicker.isAdUrl(url)) return
        val ref = headers["Referer"] ?: headers["referer"]
        if (StreamPicker.isAdUrl(ref)) return
        val refRoot = ref?.let { BrowserSession.rootOf(SourceFetcher.hostOf(it)) }
        val onHost = refRoot == null || refRoot in embedRoots || refRoot == pageRoot ||
            BrowserSession.rootOf(SourceFetcher.hostOf(url)) in embedRoots
        val cand: StreamPicker.Candidate
        synchronized(lock) {
            if (candidates.any { it.url == url }) return
            cand = StreamPicker.Candidate(url, seq++, referer = ref, onHost = onHost, masterUrl = variantOf[url])
            candidates += cand
            probing += url
        }
        val cm = CookieManager.getInstance()
        val ua = web.settings.userAgentString
        val hdr = buildMap {
            put("User-Agent", ua)
            put("Referer", ref ?: startUrl)
            runCatching { java.net.URI(ref ?: startUrl) }.getOrNull()?.let { put("Origin", "${it.scheme}://${it.host}") }
            cm.getCookie(url)?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
        }
        handler.post { updateFoundBar() }
        executor.execute {
            val r = runCatching { StreamPicker.probe(SourceFetcher.sharedClient, url, hdr) }.getOrNull()
            synchronized(lock) {
                probing -= url
                val i = candidates.indexOfFirst { it.url == url }
                if (i >= 0) candidates[i] = candidates[i].copy(
                    durationSec = r?.durationSec, bytes = r?.bytes, isMaster = r?.isMaster ?: false, probed = true,
                )
                // Variant playlists the player asks for next belong to this master
                r?.variants?.forEach { v -> variantOf[v] = url }
                candidates.replaceAll { c -> if (c.masterUrl == null && variantOf[c.url] != null) c.copy(masterUrl = variantOf[c.url]) else c }
            }
            handler.post { updateFoundBar(); evaluate(false) }
        }
    }

    private fun snapshot(): List<StreamPicker.Candidate> = synchronized(lock) { candidates.toList() }

    private fun bestSoFar(): StreamPicker.Candidate? =
        StreamPicker.choose(snapshot(), preferHost, minMainSec, timedOut = true)
            ?: snapshot().filterNot { StreamPicker.isAdUrl(it.url) }.maxByOrNull { it.weight }

    private fun evaluate(timedOut: Boolean) {
        if (finished) return
        val pick = StreamPicker.choose(snapshot(), preferHost, minMainSec, timedOut) ?: return
        handoff(pick.url, pick.referer)
    }

    private fun onFindTimeout() {
        if (finished || isDestroyed) return
        // Playlists still being read count as unknown, so give them a moment before deciding
        evaluate(true)
        if (!finished) reveal(
            if (snapshot().isEmpty()) "No video found yet. Tap play in the page if it shows a button."
            else "Couldn't tell which stream is the video. Pick one with Choose stream.",
        )
    }

    private fun onFindPageFinished(view: WebView) {
        view.evaluateJavascript("(function(){return document.title;})()") { raw ->
            val t = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
            if (Regex("(?i)just a moment|attention required|checking your browser|captcha|are you human|verify you are").containsMatchIn(t))
                reveal("The player is showing a check. Complete it here and the video starts on its own.")
        }
        view.evaluateJavascript(AUTOPLAY_JS, null)
    }

    private fun reveal(message: String) {
        revealed = true
        cover.visibility = View.GONE
        top.visibility = View.VISIBLE
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        updateFoundBar()
    }

    private fun updateFoundBar() {
        val all = snapshot().filterNot { StreamPicker.isAdUrl(it.url) }
        if (all.isEmpty()) return
        val busy = synchronized(lock) { probing.isNotEmpty() }
        sniffLabel.text = "${all.size} stream${if (all.size == 1) "" else "s"} found" + if (busy) " · checking…" else ""
        if (revealed) sniffBar.visibility = View.VISIBLE
        coverText.text = "Found ${all.size} stream${if (all.size == 1) "" else "s"}, picking the video…"
    }

    private fun chooseStream() {
        val all = snapshot().filterNot { StreamPicker.isAdUrl(it.url) }.sortedByDescending { it.weight }
        if (all.isEmpty()) { Toast.makeText(this, "No streams found yet", Toast.LENGTH_SHORT).show(); return }
        val labels = all.map { c ->
            val len = c.durationSec?.let { StreamPicker.fmtDuration(it) + if (it < StreamPicker.AD_MAX_SECONDS) " (probably an ad)" else "" }
                ?: c.bytes?.let { "%.0f MB".format(it / 1_000_000.0) } ?: if (c.probed) "length unknown" else "checking…"
            val path = runCatching { java.net.URI(c.url) }.getOrNull()?.let { it.host.orEmpty() + it.path.orEmpty().takeLast(36) } ?: c.url.takeLast(48)
            "$len\n$path"
        }
        android.app.AlertDialog.Builder(this).setTitle("Choose stream")
            .setItems(labels.toTypedArray()) { _, i -> all[i].let { c -> handoff((c.masterUrl ?: c.url), c.referer) } }
            .setNegativeButton("Cancel", null).show()
    }

    private fun handoff(mediaUrl: String, mediaReferer: String?) {
        if (finished) return
        finished = true
        handler.removeCallbacksAndMessages(null)
        val cm = CookieManager.getInstance().also { it.flush() }
        val ua = web.settings.userAgentString
        val ref = mediaReferer ?: startUrl
        listOf(mediaUrl, ref, startUrl).distinct().forEach { u -> BrowserSession.save(u, cm.getCookie(u), ua, allowEmpty = true) }
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_MEDIA_URL, mediaUrl).putExtra(EXTRA_REFERER, ref))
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
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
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
        const val FIND_TIMEOUT_MS = 20_000L

        /** Mutes, skips ads and presses play inside the embed. Runs repeatedly until the stream is found. */
        private const val AUTOPLAY_JS = """(function(){try{
document.querySelectorAll('video,audio').forEach(function(v){try{v.muted=true;v.volume=0;}catch(e){}});
['.videoAdUiSkipButton','.ytp-ad-skip-button','.jw-skip','.vjs-skip-button','.ima-skip','[class*="skip-ad" i]','[id*="skip-ad" i]','[class*="skipAd" i]'].forEach(function(s){
  document.querySelectorAll(s).forEach(function(b){try{b.click();}catch(e){}});});
['.jw-icon-display','.vjs-big-play-button','.plyr__control--overlaid','.fp-play','.fp-ui','.play-button','.big-play-button','[aria-label="Play" i]','button.play','.jw-display-icon-container'].forEach(function(s){
  document.querySelectorAll(s).forEach(function(b){try{b.click();}catch(e){}});});
document.querySelectorAll('video').forEach(function(v){try{if(v.paused){var p=v.play();if(p&&p.catch)p.catch(function(){});}}catch(e){}});
}catch(e){}})();"""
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
class FoundStream(val media: String, val referer: String?)

private fun parseFound(resultCode: Int, intent: Intent?): FoundStream? =
    if (resultCode == Activity.RESULT_OK) intent?.getStringExtra(BrowserActivity.EXTRA_MEDIA_URL)?.let { FoundStream(it, intent.getStringExtra(BrowserActivity.EXTRA_REFERER)) } else null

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
