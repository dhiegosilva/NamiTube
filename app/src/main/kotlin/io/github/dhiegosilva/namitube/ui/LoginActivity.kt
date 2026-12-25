package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.tr

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.github.dhiegosilva.namitube.App
import io.github.dhiegosilva.namitube.R
import kotlinx.coroutines.launch

/**
 * Sign-in on Google's own page inside NamiTube (like the YouTube Music clients do): no QR code, no code to type, no Google Cloud
 * consent screen. When Google hands over to youtube.com, the youtube.com session cookies are taken over into [App.session]
 * (encrypted) and the WebView's own copy is wiped. The password is typed only into Google's page; NamiTube never sees it.
 */
class LoginActivity : AppCompatActivity() {
    private val app get() = application as App
    private var web: WebView? = null
    private var done = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Themes.window(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(screenBg()) }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(ImageView(this).apply { setImageDrawable(tinted(R.drawable.ic_back)); scaleType = ImageView.ScaleType.CENTER; background = selectable(); contentDescription = tr("Back"); setOnClickListener { finish() } }, LinearLayout.LayoutParams(dp(52), dp(52)))
        top.addView(text(18f, bold = true).apply { text = tr("Sign in with Google") }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(top, LinearLayout.LayoutParams(-1, -2))
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; isIndeterminate = false }
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(3)))

        val w = try { WebView(this) } catch (e: Exception) { null }     // no or broken system WebView
        if (w == null) {
            Toast.makeText(this, tr("This device has no working WebView for the Google page."), Toast.LENGTH_LONG).show()
            finish(); return
        }
        web = w
        root.addView(w, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true); cm.setAcceptThirdPartyCookies(w, true)
        w.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            // Google refuses sign-ins from pages it recognizes as an embedded WebView ("This browser or app may not be secure").
            userAgentString = userAgentString.replace("; wv", "").replace(Regex("Version/[\\d.]+ "), "")
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean = r.url.scheme != "https" && r.url.scheme != "http"
            override fun onPageStarted(v: WebView, url: String?, favicon: android.graphics.Bitmap?) { check(url) }
            override fun onPageFinished(v: WebView, url: String?) { check(url) }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) { bar.progress = p; bar.visibility = if (p >= 100) View.INVISIBLE else View.VISIBLE }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (web?.canGoBack() == true) web?.goBack() else finish() }
        })
        cm.removeAllCookies { web?.loadUrl(URL) }    // start clean: one account, nothing left from an earlier attempt
    }

    /** Signed in as soon as youtube.com has a SAPISID cookie. */
    private fun check(url: String?) {
        if (done || url == null || Uri.parse(url).host?.endsWith("youtube.com") != true) return
        val cookies = CookieManager.getInstance().getCookie("https://www.youtube.com") ?: return
        if (cookies.split(';').none { it.trim().startsWith("SAPISID=") || it.trim().startsWith("__Secure-3PAPISID=") }) return
        done = true
        web?.stopLoading(); web?.visibility = View.INVISIBLE
        app.session.save(cookies)
        app.auth.signedIn()
        app.repo.clear(); app.homeCache.clear()
        wipe()
        lifecycleScope.launch {
            val me = runCatching { app.repo.account() }.getOrNull()
            Toast.makeText(this@LoginActivity, if (me != null) tr("Signed in as {0}", me.first) else tr("Signed in"), Toast.LENGTH_SHORT).show()
            pending?.invoke(); pending = null
            finish()
        }
    }

    /** The WebView keeps nothing: cookies, storage and cache of the Google page are deleted. */
    private fun wipe() {
        CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
        web?.clearCache(true); web?.clearHistory(); web?.clearFormData()
    }

    override fun onDestroy() {
        if (!done) wipe()
        web?.destroy(); web = null
        super.onDestroy()
    }

    companion object {
        private const val URL = "https://accounts.google.com/ServiceLogin?service=youtube&passive=true&hl=en" +
            "&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Ddesktop%26next%3D%252F"
        private var pending: (() -> Unit)? = null

        fun open(a: Activity, done: () -> Unit) { pending = done; a.startActivity(Intent(a, LoginActivity::class.java)) }
    }
}
