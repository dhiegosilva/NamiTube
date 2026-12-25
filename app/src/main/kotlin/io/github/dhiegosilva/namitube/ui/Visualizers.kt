package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.yt.VideoItem
import coil3.load
import coil3.request.transformations
import coil3.request.error
import coil3.request.fallback
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import android.widget.ImageView
import io.github.dhiegosilva.namitube.tr

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import io.github.dhiegosilva.namitube.R
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import io.github.dhiegosilva.namitube.App
import io.github.dhiegosilva.namitube.player.AudioTap
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The music visualizers: Winamp's classic spectrum analyser and oscilloscope (drawn here), MilkDrop (projectM) and Geiss in OpenGL (NativeVis.kt). */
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
        "milkdrop" -> tr("MilkDrop (projectM)")
        "geiss" -> tr("Geiss (classic warp and palette)")
        else -> tr("Off")
    }

    /** The visualizer to show: the setting, or the theme's suggestion. */
    fun active(c: Context): String {
        val p = (c.applicationContext as App).prefs.visualizer
        return if (p == "theme") Themes.cur.visualizer ?: "off" else p
    }

    /** Low-performance mode: lower resolution, at most 30 frames a second (Winamp's analyser: half its refresh rate).
     *  Automatic: on for a 32-bit-only system or a low-RAM device, which is what cheap car units are. */
    fun low(c: Context): Boolean = (c.applicationContext as App).prefs.visLow ?: lowDevice(c)
    fun lowDevice(c: Context) = android.os.Build.SUPPORTED_64_BIT_ABIS.isEmpty() ||
        (c.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).isLowRamDevice

    /** Frames a second the running visualizer drew in the last second (0: none running); the settings show it. */
    @Volatile var fps = 0

    /**
     * The dark layer between a visualizer and the lyrics on top of it. A view of its own, covering the whole picture, and not the
     * visualizer's foreground: over a SurfaceView only views that draw in their own right keep the window's pixels there (the rest of
     * the area is reported as see-through), so a foreground dimmed no more than the strip the lyrics panel covered.
     */
    fun shade(c: Context, radius: Int = 0): View = View(c).apply { background = if (radius > 0) rounded(0x8C000000.toInt(), radius) else android.graphics.drawable.ColorDrawable(0x8C000000.toInt()); visibility = View.GONE }

    fun view(c: Context, kind: String): View? = when (kind) {
        "spectrum", "scope" -> ClassicVisView(c, kind == "scope")
        "milkdrop" -> MilkdropView(c)
        "geiss" -> GeissView(c)
        else -> null
    }

    fun fullscreen(c: Context, kind: String) = c.startActivity(Intent(c, VisualizerActivity::class.java).putExtra("kind", kind))

    /** The OpenGL visualizer on screen, for "next preset now" in the settings. */
    @Volatile internal var current: java.lang.ref.WeakReference<GlVisView>? = null
    fun next() { current?.get()?.next() }

    /** Screens showing a visualizer listen here: the kind was changed in the settings, rebuild it. */
    var onKindChanged: (() -> Unit)? = null
    fun changed(c: Context) { onKindChanged?.invoke() }
}

/** The current sound, one float array per channel. */
@UnstableApi
private class Samples(n: Int) {
    val l = FloatArray(n); val r = FloatArray(n)
    fun read() = AudioTap.read(l, r)
}

// ---------------------------------------------------------------- Winamp's classic analyser and oscilloscope

/**
 * Winamp 2's built-in visualisation, rebuilt at today's resolution, with the options of its "Visualization" menu (see [VisConfig]):
 * the analyser in normal, fire or line style, thick (19) or thin (75) bands, peaks and both falloff speeds, the oscilloscope as dots,
 * lines or solid, and the refresh rate (full, half, quarter, eighth: less CPU on a car unit). Colours: Winamp's default skin
 * (viscolor.txt) or another scheme.
 */
@UnstableApi
class ClassicVisView(c: Context, private val scope: Boolean) : View(c) {
    private val n = 1024
    private val s = Samples(n)
    private val re = FloatArray(n); private val im = FloatArray(n)
    private val window = FloatArray(n) { (0.5 - 0.5 * cos(2 * Math.PI * it / (n - 1))).toFloat() }
    private val level = FloatArray(75); private val peak = FloatArray(75); private val peakHold = FloatArray(75)
    private val p = Paint()
    private var cfg = VisConfig.classic(c); private var cfgVersion = VisConfig.version
    private var low = Vis.low(c)
    private var last = 0L
    private var silentSince = 0L
    private var frames = 0; private var second = 0L

    override fun onAttachedToWindow() { super.onAttachedToWindow(); AudioTap.listeners++ }
    override fun onDetachedFromWindow() { AudioTap.listeners--; Vis.fps = 0; super.onDetachedFromWindow() }

    override fun onDraw(cv: Canvas) {
        if (cfgVersion != VisConfig.version) { cfg = VisConfig.classic(context); cfgVersion = VisConfig.version; low = Vis.low(context) }
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceIn(0f, 0.25f); last = now
        frames++; if (now - second >= 1000) { Vis.fps = if (second == 0L) 0 else frames; frames = 0; second = now }
        cv.drawColor(Color.BLACK)
        val sound = s.read()
        if (!sound) { s.l.fill(0f); s.r.fill(0f) } // paused: the bars fall, as in Winamp
        silentSince = if (sound) 0L else if (silentSince == 0L) now else silentSince
        if (scope) drawScope(cv) else drawBars(cv, dt)
        if (!isShown) return
        // Winamp's refresh rate: full draws every frame, half / quarter / eighth skip frames (and the CPU they cost);
        // low-performance mode at most half; paused for a few seconds (the bars are down by then): 5 frames a second
        val refresh = if (low) maxOf(cfg.refresh, 2) else cfg.refresh
        when {
            silentSince != 0L && now - silentSince > 3000 -> postInvalidateDelayed(200)
            refresh <= 1 -> postInvalidateOnAnimation()
            else -> postInvalidateDelayed(1000L * refresh / 70)
        }
    }

    private fun drawBars(cv: Canvas, dt: Float) {
        for (i in 0 until n) { re[i] = (s.l[i] + s.r[i]) * 0.5f * window[i]; im[i] = 0f }
        fft(re, im)
        val bars = if (cfg.thick) 19 else 75
        val col = cfg.colors
        val w = width.toFloat(); val h = height.toFloat()
        val rows = 16
        val cell = h / rows
        val colW = w / bars
        val gap = if (cfg.thick) colW * 0.2f else max(1f, colW * 0.12f)
        // the dotted field
        p.color = col.dots
        for (x in 0 until bars) for (y in 0 until rows) if ((x + y) % 2 == 0) cv.drawRect(x * colW + colW * 0.45f, y * cell + cell * 0.45f, x * colW + colW * 0.55f, y * cell + cell * 0.55f, p)
        val fall = VisConfig.FALLOFF[cfg.falloff] * dt
        val peakFall = VisConfig.PEAK_FALLOFF[cfg.peakFalloff] * dt
        for (b in 0 until bars) {
            // log-spaced bands from 60 Hz to 16 kHz; bins are 46.9 Hz wide (48 kHz / 1024), the lowest bands get one bin each
            val lo = max(b * 19 / bars + 1, (60.0 * Math.pow(266.0, b / bars.toDouble()) / 46.875).toInt()).coerceIn(1, n / 2 - 1)
            val hi = max(lo + 1, (60.0 * Math.pow(266.0, (b + 1) / bars.toDouble()) / 46.875).toInt()).coerceIn(lo + 1, n / 2)
            var m = 0f
            for (k in lo until hi) m = max(m, hypot(re[k], im[k]))
            val db = 20 * ln(max(m, 1e-6f).toDouble()) / ln(10.0)
            val v = ((db - 4) / 40).toFloat().coerceIn(0f, 1f)      // 4..44 dB; a full-scale sine peaks near 48 dB in a windowed 1024-point FFT
            level[b] = if (v > level[b]) v else max(v, level[b] - fall)   // Winamp's "analyzer falloff"
            if (level[b] >= peak[b]) { peak[b] = level[b]; peakHold[b] = 0.3f } else if (peakHold[b] > 0) peakHold[b] -= dt else peak[b] = max(0f, peak[b] - peakFall)
            val lit = (level[b] * rows).toInt()
            val l = b * colW + gap / 2; val r = (b + 1) * colW - gap / 2
            for (y in 0 until lit) {
                val row = rows - 1 - y
                p.color = when (cfg.style) {
                    VisConfig.FIRE -> col.spec[lit - 1 - y]       // the tip of every bar is the hottest colour, whatever its height
                    VisConfig.LINE -> col.spec[rows - lit]        // the whole bar in the colour of its top
                    else -> col.spec[row]                         // each height has its colour
                }
                cv.drawRect(l, row * cell + 1, r, (row + 1) * cell - 1, p)
            }
            if (cfg.peaks && peak[b] > 0.02f) {
                val row = (rows - 1 - (peak[b] * rows).toInt()).coerceAtLeast(0)
                p.color = col.peak
                cv.drawRect(l, row * cell + cell * 0.6f, r, (row + 1) * cell - 1, p)
            }
        }
    }

    private fun drawScope(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val mid = h / 2
        val col = cfg.colors
        p.strokeWidth = max(2f, h / 60)
        val step = max(1, n / 288)
        var px = 0f; var py = mid
        var i = 0
        while (i < n) {
            val v = ((s.l[i] + s.r[i]) * 0.5f).coerceIn(-1f, 1f)
            val x = w * i / n; val y = mid - v * mid * 0.9f
            p.color = col.osc[min(4, (kotlin.math.abs(v) * 8).toInt())]
            when (cfg.scope) {
                VisConfig.DOTS -> cv.drawRect(x, y - p.strokeWidth / 2, x + p.strokeWidth, y + p.strokeWidth / 2, p)
                VisConfig.SOLID -> cv.drawRect(x, min(mid, y), x + w * step / n + 0.5f, max(mid, y), p)   // filled from the centre line
                else -> if (i > 0) cv.drawLine(px, py, x, y, p)
            }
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

/** Music is playing, or about to (buffering between songs). Otherwise the visualizers give way to the artwork. */
fun Player.sounding() = playWhenReady && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED

/** A song's artwork. YouTube's without black bars: the large 16:9 picture, which not every video has, else the 4:3 one with its bars cut off. */
@UnstableApi
fun ImageView.cover(m: MediaItem) {
    val id = m.mediaId
    if (id.startsWith(VideoItem.LOCAL)) {
        val none = context.tinted(R.drawable.ic_music, context.col(R.color.muted))
        load(m.mediaMetadata.artworkUri) { error(none); fallback(none) }
        return
    }
    val saved = (context.applicationContext as App).downloads.done(id, false)?.thumbFile?.let { java.io.File(it) }
    if (saved != null) load(saved) { transformations(Unletterbox) }
    else load("https://i.ytimg.com/vi/$id/maxresdefault.jpg") {
        listener(onError = { _, _ -> load("https://i.ytimg.com/vi/$id/hqdefault.jpg") { transformations(Unletterbox) } })
    }
}

/** A small round button that floats over a visualizer. */
fun Context.floatingButton(icon: Int, label: String, click: () -> Unit) = android.widget.ImageView(this).apply {
    setImageResource(icon); contentDescription = label; scaleType = android.widget.ImageView.ScaleType.CENTER
    setPadding(dp(8), dp(8), dp(8), dp(8)); isClickable = true
    background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x99000000.toInt()) }
    setOnClickListener { click() }
}

/**
 * A visualizer filling the screen (fullscreen button or long press in Now Playing); Back closes it. The exit button stays hidden
 * until the screen is touched: the first touch only shows it, it fades out again after a few seconds without a touch.
 */
@UnstableApi
class VisualizerActivity : AppCompatActivity() {
    private lateinit var close: View
    private lateinit var gear: View
    private lateinit var lyricsBtn: View
    private lateinit var root: FrameLayout
    private lateinit var vis: View
    /** The artwork, in place of the picture while nothing is playing. */
    private lateinit var art: ImageView
    private val shade by lazy { Vis.shade(this) }
    private val buttons get() = listOf(close, gear, lyricsBtn)
    private val hide = Runnable { for (b in buttons) b.animate().alpha(0f).setDuration(300).withEndAction { b.visibility = View.GONE } }
    private val app get() = application as App
    private val music by lazy { io.github.dhiegosilva.namitube.music.MusicClient(this) }
    /** The lyrics on top of the picture, as in Now Playing (one switch for both screens). */
    private var lyrics: LyricsPanel? = null
    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(m: MediaItem?, reason: Int) { lyrics?.load(m) }
        override fun onEvents(player: Player, events: Player.Events) = showSounding()
    }

    private fun showSounding() {
        val c = music.controller
        val on = c?.sounding() == true
        vis.visibility = if (on) View.VISIBLE else View.GONE
        art.visibility = if (on) View.GONE else View.VISIBLE
        val m = c?.currentMediaItem ?: return
        if (!on && art.tag != m.mediaId) { art.tag = m.mediaId; art.cover(m) }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply { hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val kind = intent.getStringExtra("kind") ?: "spectrum"
        val v = Vis.view(this, kind) ?: return finish()
        vis = v
        art = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE }
        close = floatingButton(R.drawable.ic_fullscreen_exit, tr("Exit full screen")) { finish() }.apply { visibility = View.GONE; alpha = 0f }
        gear = floatingButton(R.drawable.ic_settings, tr("Visualizer settings")) { VisSettings.show(this, kind) }.apply { visibility = View.GONE; alpha = 0f }
        lyricsBtn = floatingButton(R.drawable.ic_lyrics, tr("Lyrics")) { showLyrics(lyrics == null); reveal() }.apply { visibility = View.GONE; alpha = 0f }
        root = object : FrameLayout(this) {
            override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
                if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN && close.visibility != View.VISIBLE) { reveal(); swallow = true }
                if (swallow) { if (e.actionMasked == android.view.MotionEvent.ACTION_UP || e.actionMasked == android.view.MotionEvent.ACTION_CANCEL) swallow = false; return true }
                if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) reveal()
                return super.dispatchTouchEvent(e)
            }
            private var swallow = false
        }
        setContentView(root.apply {
            setBackgroundColor(Color.BLACK); addView(v, FrameLayout.LayoutParams(-1, -1)); addView(art, FrameLayout.LayoutParams(-1, -1)); addView(shade, FrameLayout.LayoutParams(-1, -1))
            addView(close, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { setMargins(dp(12), dp(24), dp(12), dp(12)) })
            addView(gear, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { setMargins(dp(12), dp(24), dp(68), dp(12)) })
            addView(lyricsBtn, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { setMargins(dp(12), dp(24), dp(124), dp(12)) })
        })
        if (app.prefs.lyricsOn) showLyrics(true)
        // Winamp's analyser and scope switch in the settings: show the other one
        Vis.onKindChanged = kindListener
    }
    private val kindListener: () -> Unit = { val k = Vis.active(this); if (k != intent.getStringExtra("kind") && k != "off") { intent.putExtra("kind", k); recreate() } }

    private fun showLyrics(on: Boolean) {
        app.prefs.lyricsOn = on
        lyrics?.let { it.stop(); root.removeView(it) }; lyrics = null
        if (on) {
            // a readable column in the middle rather than lines across a wide screen
            val w = minOf(resources.displayMetrics.widthPixels, dp(720))
            val l = LyricsPanel(this) { music.controller }.apply { overVis = true }
            // the picture is dimmed only while there are lyrics to read over it
            l.onLyrics = { has -> shade.visibility = if (has) View.VISIBLE else View.GONE }
            root.addView(l, root.indexOfChild(shade) + 1, FrameLayout.LayoutParams(w, -1, Gravity.CENTER_HORIZONTAL))
            lyrics = l
            music.controller?.let { l.load(it.currentMediaItem) }
            l.start()
        }
        shade.visibility = if (on && lyrics?.hasLyrics == true) View.VISIBLE else View.GONE
        (lyricsBtn as android.widget.ImageView).imageAlpha = if (on) 255 else 140
    }

    /** A dialog (the settings) took the focus and the status bar came back over the buttons: hide it again. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onStart() {
        super.onStart()
        music.connect { c -> c.addListener(listener); lyrics?.load(c.currentMediaItem); showSounding() }
        lyrics?.start()
    }

    override fun onStop() {
        lyrics?.stop(); music.controller?.removeListener(listener); music.release()
        super.onStop()
    }

    /** Shows the buttons for three seconds (again from now on every touch or key). */
    private fun reveal() {
        close.removeCallbacks(hide)
        for (b in buttons) { b.animate().cancel(); b.visibility = View.VISIBLE; b.animate().alpha(1f).setDuration(150) }
        close.postDelayed(hide, 3000)
    }

    private companion object {
        /** Headset, play / pause, play, pause, stop, next, previous, volume. */
        val MEDIA_KEYS = setOf(android.view.KeyEvent.KEYCODE_HEADSETHOOK, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_STOP,
            android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS, android.view.KeyEvent.KEYCODE_VOLUME_UP,
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_MUTE)
    }

    override fun onKeyDown(code: Int, e: android.view.KeyEvent): Boolean {
        // play / pause, next and volume (steering wheel) act at once
        if (code in MEDIA_KEYS) return super.onKeyDown(code, e)
        if (code != android.view.KeyEvent.KEYCODE_BACK && close.visibility != View.VISIBLE) { reveal(); close.requestFocus(); return true }
        if (code != android.view.KeyEvent.KEYCODE_BACK) reveal()
        return super.onKeyDown(code, e)
    }

    override fun onDestroy() { if (::close.isInitialized) close.removeCallbacks(hide); if (Vis.onKindChanged === kindListener) Vis.onKindChanged = null; super.onDestroy() }
}
