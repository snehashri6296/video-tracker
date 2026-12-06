package com.sneha.videotracker.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContract
import com.sneha.videotracker.core.BrowserSession
import com.sneha.videotracker.core.SourceFetcher
import org.json.JSONTokener

/**
 * Visible full-screen browser. The user passes any check themselves; tapping Done captures the rendered page and the
 * site's cookies for the app's own requests. Nothing is solved or hidden automatically.
 */
class BrowserActivity : ComponentActivity() {
    private lateinit var web: WebView
    private lateinit var bar: ProgressBar
    private lateinit var title: TextView
    private lateinit var done: Button
    private var startUrl = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startUrl = intent.getStringExtra(EXTRA_URL) ?: run { finish(); return }
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(32), px(8), px(4)); setBackgroundColor(Color.parseColor("#EEEEEE"))
        }
        val cancel = Button(this).apply { text = "Cancel"; setOnClickListener { setResult(Activity.RESULT_CANCELED); finish() } }
        title = TextView(this).apply {
            text = SourceFetcher.hostOf(startUrl); maxLines = 1; setTextColor(Color.BLACK); setPadding(px(8), 0, px(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        done = Button(this).apply { text = "Done"; setOnClickListener { capture() } }
        top.addView(cancel); top.addView(title); top.addView(done)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        web = WebView(this)
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(3)))
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = SourceFetcher.BROWSER_UA // a normal mobile Chrome agent; the app reuses the same one for this site
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportZoom(true)
        }
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(web, true) }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                title.text = view.title?.takeIf { it.isNotBlank() } ?: SourceFetcher.hostOf(url ?: startUrl)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) { bar.progress = newProgress; bar.visibility = if (newProgress >= 100) android.view.View.GONE else android.view.View.VISIBLE }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (web.canGoBack()) web.goBack() else { setResult(Activity.RESULT_CANCELED); finish() } }
        })
        web.loadUrl(startUrl)
    }

    private fun capture() {
        done.isEnabled = false
        val current = web.url ?: startUrl
        web.evaluateJavascript("(function(){return document.documentElement.outerHTML;})()") { raw ->
            val html = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
            if (html.isBlank() || html == "null") {
                Toast.makeText(this, "Couldn't read the page. Wait for it to finish loading, then tap Done.", Toast.LENGTH_LONG).show()
                done.isEnabled = true
                return@evaluateJavascript
            }
            val cm = CookieManager.getInstance().also { it.flush() }
            val ua = web.settings.userAgentString
            // Save for the page we landed on and the page we were asked for (they can differ after redirects)
            listOf(current, startUrl).distinct().forEach { u -> BrowserSession.save(u, cm.getCookie(u), ua) }
            BrowserSession.putPage(listOf(startUrl, current), html)
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_URL, startUrl))
            finish()
        }
    }

    override fun onDestroy() {
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
        fun clearWebViewCookies() { CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush() }
    }
}

/** Opens [BrowserActivity] for a URL and returns that URL when the user tapped Done, null if cancelled. */
class OpenInBrowser : ActivityResultContract<String, String?>() {
    override fun createIntent(context: Context, input: String) = Intent(context, BrowserActivity::class.java).putExtra(BrowserActivity.EXTRA_URL, input)
    override fun parseResult(resultCode: Int, intent: Intent?): String? = if (resultCode == Activity.RESULT_OK) intent?.getStringExtra(BrowserActivity.EXTRA_URL) else null
}
