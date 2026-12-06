package com.sneha.videotracker.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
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
import org.json.JSONTokener

/**
 * Visible full-screen browser. In capture mode the user passes any check and taps Done, which saves the rendered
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
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startUrl = intent.getStringExtra(EXTRA_URL) ?: run { finish(); return }
        playMode = intent.getBooleanExtra(EXTRA_PLAY, false)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        frame = FrameLayout(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(32), px(8), px(4)); setBackgroundColor(Color.parseColor("#EEEEEE"))
        }
        val cancel = Button(this).apply {
            text = if (playMode) "Close" else "Cancel"
            setOnClickListener { setResult(Activity.RESULT_CANCELED); finish() }
        }
        title = TextView(this).apply {
            text = SourceFetcher.hostOf(startUrl); maxLines = 1; setTextColor(Color.BLACK); setPadding(px(8), 0, px(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        top.addView(cancel); top.addView(title)
        if (!playMode) {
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
        val sendYtdl = Button(this).apply { text = "Send to YTDLnis"; setOnClickListener { sniffed?.let { sendToYtdlnis(this@BrowserActivity, it) } } }
        sniffBar.addView(sniffLabel); sniffBar.addView(playInApp); sniffBar.addView(sendYtdl)
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(3)))
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(sniffBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        frame.addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = SourceFetcher.BROWSER_UA
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            mediaPlaybackRequiresUserGesture = false
            setSupportZoom(true)
        }
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(web, true) }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                title.text = view.title?.takeIf { it.isNotBlank() } ?: SourceFetcher.hostOf(url ?: startUrl)
                // Keep cookies fresh as the user moves through the check
                val u = url ?: return
                CookieManager.getInstance().getCookie(u)?.let { BrowserSession.save(u, it, view.settings.userAgentString) }
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url?.toString() ?: return null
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
                    web.canGoBack() -> web.goBack()
                    else -> { setResult(Activity.RESULT_CANCELED); finish() }
                }
            }
        })
        web.loadUrl(startUrl)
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
        setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_URL, startUrl).putExtra(EXTRA_MEDIA_URL, url))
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

/** Opens the video page in the browser as a last-resort player. Returns a sniffed media URL if the user chose Play in app. */
class PlayInBrowser : ActivityResultContract<String, String?>() {
    override fun createIntent(context: Context, input: String) =
        Intent(context, BrowserActivity::class.java).putExtra(BrowserActivity.EXTRA_URL, input).putExtra(BrowserActivity.EXTRA_PLAY, true)
    override fun parseResult(resultCode: Int, intent: Intent?): String? =
        if (resultCode == Activity.RESULT_OK) intent?.getStringExtra(BrowserActivity.EXTRA_MEDIA_URL) else null
}
