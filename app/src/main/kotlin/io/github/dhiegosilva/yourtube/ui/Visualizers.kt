package io.github.dhiegosilva.yourtube.ui

import io.github.dhiegosilva.yourtube.tr

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.player.AudioTap
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The music visualizers: Winamp's classic spectrum analyser and oscilloscope (drawn here), MilkDrop and Geiss (WebGL in a WebView). */
@UnstableApi
object Vis {
    /** id to label; "theme" uses what the theme suggests (Winamp: the analyser), else nothing. */
    fun kinds(): List<Pair<String, String>> = listOf(
        "theme" to tr("From the theme ({0})", label(Themes.cur.visualizer ?: "off")),
        "off" to tr("Off"),
        "spectrum" to label("spectrum"),
        "scope" to label("scope"),
        "milkdrop" to label("milkdrop"),
        "geiss" to label("geiss"),
    )

    fun label(id: String) = when (id) {
        "spectrum" -> tr("Spectrum analyser (Winamp classic)")
        "scope" -> tr("Oscilloscope (Winamp classic)")
        "milkdrop" -> tr("MilkDrop (butterchurn)")
        "geiss" -> tr("Geiss (classic warp and palette)")
        else -> tr("Off")
    }

    /** The visualizer to show: the setting, or the theme's suggestion. */
    fun active(c: Context): String {
        val p = (c.applicationContext as App).prefs.visualizer
        return if (p == "theme") Themes.cur.visualizer ?: "off" else p
    }

    fun view(c: Context, kind: String): View? = when (kind) {
        "spectrum", "scope" -> ClassicVisView(c, kind == "scope")
        "milkdrop", "geiss" -> WebVisView(c, kind)
        else -> null
    }

    fun fullscreen(c: Context, kind: String) = c.startActivity(Intent(c, VisualizerActivity::class.java).putExtra("kind", kind))
}

/** The current sound as Winamp shows it: unsigned bytes per channel for the web visualizers, floats for the native ones. */
@UnstableApi
private class Samples(n: Int) {
    val l = FloatArray(n); val r = FloatArray(n)
    fun read() = AudioTap.read(l, r)
}

// ---------------------------------------------------------------- Winamp's classic analyser and oscilloscope

/**
 * Winamp 2's built-in visualisation, rebuilt at today's resolution: the analyser's bars in the default skin's 16 colours
 * (red at the top, green at the bottom) with falling peak dots on a dotted black field, or the oscilloscope in its five greys.
 */
@UnstableApi
class ClassicVisView(c: Context, private val scope: Boolean) : View(c) {
    private val n = 1024
    private val s = Samples(n)
    private val re = FloatArray(n); private val im = FloatArray(n)
    private val window = FloatArray(n) { (0.5 - 0.5 * cos(2 * Math.PI * it / (n - 1))).toFloat() }
    private val bars = 40
    private val level = FloatArray(bars); private val peak = FloatArray(bars); private val peakHold = IntArray(bars)
    private val p = Paint()
    // Winamp 2.x default viscolor.txt
    private val dots = Color.rgb(24, 33, 41)
    private val spec = intArrayOf(0xef3110, 0xce2910, 0xd65a00, 0xd66600, 0xd67300, 0xc67b08, 0xdea518, 0xd6b521, 0xbdde29, 0x94de21,
        0x29ce10, 0x32be10, 0x39b510, 0x319c08, 0x299400, 0x188408).map { it or 0xff000000.toInt() }
    private val osc = intArrayOf(0xffffff, 0xd6d6de, 0xb5bdbd, 0xa0aaaf, 0x949ca5).map { it or 0xff000000.toInt() }
    private val peakColor = Color.rgb(150, 150, 150)

    override fun onAttachedToWindow() { super.onAttachedToWindow(); AudioTap.listeners++ }
    override fun onDetachedFromWindow() { AudioTap.listeners--; super.onDetachedFromWindow() }

    override fun onDraw(cv: Canvas) {
        cv.drawColor(Color.BLACK)
        if (!s.read()) { s.l.fill(0f); s.r.fill(0f) } // paused: the bars fall, as in Winamp
        if (scope) drawScope(cv) else drawBars(cv)
        if (isShown) postInvalidateOnAnimation()
    }

    private fun drawBars(cv: Canvas) {
        for (i in 0 until n) { re[i] = (s.l[i] + s.r[i]) * 0.5f * window[i]; im[i] = 0f }
        fft(re, im)
        val w = width.toFloat(); val h = height.toFloat()
        val rows = 16
        val cell = h / rows
        val colW = w / bars
        // the dotted field
        p.color = dots
        for (x in 0 until bars) for (y in 0 until rows) if ((x + y) % 2 == 0) cv.drawRect(x * colW + colW * 0.45f, y * cell + cell * 0.45f, x * colW + colW * 0.55f, y * cell + cell * 0.55f, p)
        // log-spaced bands from 40 Hz to 16 kHz (bins of 47 Hz at 48 kHz)
        for (b in 0 until bars) {
            // bins are 46.9 Hz wide (48 kHz / 1024); the lowest bands get one bin each, then the log spacing takes over
            val lo = max(b + 1, (60.0 * Math.pow(266.0, b / bars.toDouble()) / 46.875).toInt()).coerceIn(1, n / 2 - 1)
            val hi = max(lo + 1, (60.0 * Math.pow(266.0, (b + 1) / bars.toDouble()) / 46.875).toInt()).coerceIn(lo + 1, n / 2)
            var m = 0f
            for (k in lo until hi) m = max(m, hypot(re[k], im[k]))
            val db = 20 * ln(max(m, 1e-6f).toDouble()) / ln(10.0)
            val v = ((db - 4) / 40).toFloat().coerceIn(0f, 1f)      // 4..44 dB; a full-scale sine peaks near 48 dB in a windowed 1024-point FFT
            level[b] = if (v > level[b]) v else max(v, level[b] - 0.035f)   // Winamp's "falloff"
            if (level[b] >= peak[b]) { peak[b] = level[b]; peakHold[b] = 18 } else if (peakHold[b]-- <= 0) peak[b] = max(0f, peak[b] - 0.012f)
            val lit = (level[b] * rows).toInt()
            for (y in 0 until lit) {
                val row = rows - 1 - y
                p.color = spec[row]
                cv.drawRect(b * colW + 1, row * cell + 1, (b + 1) * colW - 2, (row + 1) * cell - 1, p)
            }
            if (peak[b] > 0.02f) {
                val row = (rows - 1 - (peak[b] * rows).toInt()).coerceAtLeast(0)
                p.color = peakColor
                cv.drawRect(b * colW + 1, row * cell + cell * 0.6f, (b + 1) * colW - 2, (row + 1) * cell - 1, p)
            }
        }
    }

    private fun drawScope(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val mid = h / 2
        p.strokeWidth = max(2f, h / 60)
        val step = max(1, n / 288)
        var px = 0f; var py = mid
        var i = 0
        while (i < n) {
            val v = ((s.l[i] + s.r[i]) * 0.5f).coerceIn(-1f, 1f)
            val x = w * i / n; val y = mid - v * mid * 0.9f
            val band = min(4, (kotlin.math.abs(v) * 8).toInt())
            p.color = osc[band]
            if (i > 0) cv.drawLine(px, py, x, y, p)
            px = x; py = y; i += step
        }
    }

    /** In-place radix-2 FFT. */
    private fun fft(x: FloatArray, y: FloatArray) {
        val size = x.size
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = x[i]; x[i] = x[j]; x[j] = t; t = y[i]; y[i] = y[j]; y[j] = t }
        }
        var len = 2
        while (len <= size) {
            val ang = -2 * Math.PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < size) {
                var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val tr = x[b] * cr - y[b] * ci; val ti = x[b] * ci + y[b] * cr
                    x[b] = x[a] - tr; y[b] = y[a] - ti; x[a] += tr; y[a] += ti
                    val ncr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}

// ---------------------------------------------------------------- MilkDrop and Geiss (WebGL)

/**
 * assets/vis/<kind>.html in a WebView. The page pulls the sound each frame through [Bridge.pcm] (1024 samples per channel as
 * unsigned bytes, like a Web Audio analyser) and reports the preset name. Tap: next preset or look.
 */
@UnstableApi
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class WebVisView(c: Context, kind: String) : FrameLayout(c) {
    private val web = WebView(c)
    private val name = TextView(c).apply {
        setTextColor(Color.WHITE); textSize = 13f; setShadowLayer(4f, 0f, 1f, Color.BLACK); setPadding(c.dp(10), c.dp(6), c.dp(10), c.dp(6)); alpha = 0f
    }
    private val s = Samples(1024)
    private val bytes = ByteArray(2048)

    inner class Bridge {
        @JavascriptInterface fun pcm(): String {
            // paused or stopped: silence, so the picture fades out instead of freezing on the last chunk
            if (!s.read()) { s.l.fill(0f); s.r.fill(0f) }
            for (i in 0 until 1024) {
                bytes[i] = (128 + (s.l[i].coerceIn(-1f, 1f) * 127)).toInt().toByte()
                bytes[1024 + i] = (128 + (s.r[i].coerceIn(-1f, 1f) * 127)).toInt().toByte()
            }
            return Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
        @JavascriptInterface fun preset(n: String) { post { name.text = n; name.animate().cancel(); name.alpha = 1f; name.animate().alpha(0f).setStartDelay(2500).setDuration(600) } }
        @JavascriptInterface fun unsupported(why: String) { post { name.text = tr("This device's WebView cannot draw this visualizer ({0})", why); name.animate().cancel(); name.alpha = 1f } }
    }

    init {
        setBackgroundColor(Color.BLACK)
        web.setBackgroundColor(Color.BLACK)
        web.settings.javaScriptEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = true
        web.addJavascriptInterface(Bridge(), "YT")
        web.isVerticalScrollBarEnabled = false; web.isHorizontalScrollBarEnabled = false
        addView(web, LayoutParams(-1, -1))
        addView(name, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
        web.loadUrl("file:///android_asset/vis/$kind.html")
        // taps go to the page (next preset); WebView consumes them, so ask the page directly
        web.setOnTouchListener { _, e -> if (e.actionMasked == android.view.MotionEvent.ACTION_UP && e.eventTime - e.downTime < 300) web.evaluateJavascript("window.next && next()", null); false }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); AudioTap.listeners++; web.onResume() }
    override fun onDetachedFromWindow() { AudioTap.listeners--; web.onPause(); web.destroy(); super.onDetachedFromWindow() }
}

/** A visualizer filling the screen (long press on it in Now Playing); Back closes it. */
@UnstableApi
class VisualizerActivity : AppCompatActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply { hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val v = Vis.view(this, intent.getStringExtra("kind") ?: "spectrum") ?: return finish()
        setContentView(FrameLayout(this).apply { setBackgroundColor(Color.BLACK); addView(v, FrameLayout.LayoutParams(-1, -1)) })
    }
}
