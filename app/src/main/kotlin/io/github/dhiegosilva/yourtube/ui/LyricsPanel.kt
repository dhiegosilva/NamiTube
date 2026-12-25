package io.github.dhiegosilva.yourtube.ui

import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.R
import io.github.dhiegosilva.yourtube.music.Lyrics
import io.github.dhiegosilva.yourtube.music.LyricsRepo
import io.github.dhiegosilva.yourtube.tr
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The playing song's lyrics (Now Playing and the full-screen visualizer): synced lines light up and scroll with the song,
 * a tap on one seeks there. [overVis]: lying on a visualizer, the lines are white with a shadow, since the theme's text
 * colour (black in Windows 95) would vanish in the picture. The owner calls [load] when the song changes, [start] / [stop]
 * with its own onStart / onStop.
 */
class LyricsPanel(private val a: AppCompatActivity, private val player: () -> Player?) : ScrollView(a) {
    private val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(20), a.dp(120), a.dp(20), a.dp(160)) }
    private var lyrics: Lyrics? = null
    private var lyricsFor: String? = null
    private var job: Job? = null
    private var currentLine = -2

    var overVis = false
        set(v) { if (field != v) { field = v; repaint() } }

    init {
        isVerticalScrollBarEnabled = false; isFillViewport = true; addView(box)
        // clipped by itself: Now Playing lets its children draw outside their bounds (the artwork's shadow), and the
        // scrolled lines would cover the whole screen
        outlineProvider = android.view.ViewOutlineProvider.BOUNDS; clipToOutline = true
    }

    private val follow = object : Runnable {
        override fun run() {
            val c = player()
            if (c != null && isShown) highlight(c.currentPosition + 300)   // a little ahead, like YouTube Music
            postDelayed(this, 200)
        }
    }
    fun start() { removeCallbacks(follow); post(follow) }
    fun stop() = removeCallbacks(follow)

    /** Fetches the lyrics of [m] unless they are the ones shown already. */
    fun load(m: MediaItem?) {
        m ?: return
        if (lyricsFor == m.mediaId) return
        lyricsFor = m.mediaId; lyrics = null; currentLine = -2
        clear()   // nothing while loading, and nothing when a song has no lyrics: the artwork (or visualizer) stays in view
        val dur = m.mediaMetadata.extras?.getLong("d")?.takeIf { it > 0 } ?: (player()?.duration ?: 0).let { if (it > 0) it / 1000 else 0 }
        job?.cancel()
        job = a.lifecycleScope.launch {
            val app = a.application as App
            val l = runCatching { LyricsRepo.get(app, m.mediaId, m.mediaMetadata.title?.toString().orEmpty(), m.mediaMetadata.artist?.toString().orEmpty(), dur) }.getOrNull()
            if (lyricsFor != m.mediaId) return@launch
            lyrics = l
            if (l == null) return@launch
            box.removeAllViews()
            l.lines.forEach { line ->
                box.addView(a.text(19f, lines = 4).apply {
                    text = line.text.ifBlank { "♪" }; setLineSpacing(0f, 1.1f)
                    if (l.synced) { background = a.selectable(); setOnClickListener { player()?.seekTo(line.ms) } }
                    tag = LINE
                })
            }
            box.addView(a.text(12f).apply { text = l.source; setPadding(0, a.dp(24), 0, 0) })
            applySize()
            repaint()
            scrollTo(0, 0)
            player()?.let { highlight(it.currentPosition + 300) }
            onLyrics?.invoke(true)
        }
    }

    /** Whether lyrics of the current song are shown (false while loading and when there are none). */
    val hasLyrics get() = lyrics != null

    /** Called when the lyrics of a song appear (true) or are cleared for the next song (false). */
    var onLyrics: ((Boolean) -> Unit)? = null

    private fun clear() {
        box.removeAllViews()
        onLyrics?.invoke(false)
    }

    /** Text sizes from the "Lyrics size" setting; called again when it changes while the lyrics are shown. */
    fun applySize() {
        val s = (a.application as App).prefs.lyricsSize / 100f
        val line = (if (lyrics?.synced == false) 19f else 21f) * s
        val gap = a.dp(Math.round(7 * s))
        for (i in 0 until box.childCount) (box.getChildAt(i) as? TextView)?.let { v ->
            when (v.tag) {
                LINE -> { v.textSize = line; v.setPadding(0, gap, 0, gap) }
                else -> v.textSize = 12f * (1 + (s - 1) / 2)   // the source line grows a little
            }
        }
        if (currentLine >= 0) (box.getChildAt(currentLine) as? TextView)?.let { v -> post { scrollTo(0, (v.top - height / 3).coerceAtLeast(0)) } }
    }

    private fun repaint() { for (i in 0 until box.childCount) (box.getChildAt(i) as? TextView)?.let { paint(it, i) } }

    /** The current line (every line when not synced) in the text colour, the rest muted. */
    private fun paint(v: TextView, i: Int) {
        val lit = v.tag === LINE && (i == currentLine || lyrics?.synced == false)
        if (overVis) { v.setTextColor(if (lit) Color.WHITE else 0xB3FFFFFF.toInt()); v.setShadowLayer(a.dp(4).toFloat(), 0f, 0f, Color.BLACK) }
        else { v.setTextColor(a.col(if (lit) R.color.text else R.color.muted)); v.setShadowLayer(0f, 0f, 0f, 0) }
    }

    /** Current line bold and lit, kept in the upper third. */
    private fun highlight(posMs: Long) {
        val l = lyrics ?: return
        val i = l.lineAt(posMs)
        if (i == currentLine || !l.synced) return
        val was = currentLine
        currentLine = i
        (box.getChildAt(was) as? TextView)?.let { it.typeface = Themes.regular; paint(it, was) }
        val v = box.getChildAt(i) as? TextView ?: return
        v.typeface = Themes.bold; paint(v, i)
        post { smoothScrollTo(0, (v.top - height / 3).coerceAtLeast(0)) }
    }

    companion object {
        private val LINE = Any()
        /** Choices of the "Lyrics size" setting, in percent. */
        val SIZES = listOf(80, 100, 125, 150, 175, 200)
        fun label(p: Int) = if (p == 100) tr("Normal") else "$p %"

        /** The size picker (Settings and the Now Playing gear); [done] runs after a choice. */
        fun pickSize(a: Activity, done: () -> Unit) {
            val prefs = (a.application as App).prefs
            Menus.choose(a, tr("Lyrics size"), SIZES, prefs.lyricsSize, ::label) { prefs.lyricsSize = it; done() }
        }
    }
}
