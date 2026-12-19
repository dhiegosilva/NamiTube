package io.github.dhiegosilva.yourtube.ui

import io.github.dhiegosilva.yourtube.tr

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.widget.ScrollView
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.RepeatModeUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerControlView
import androidx.lifecycle.lifecycleScope
import coil.load
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.R
import io.github.dhiegosilva.yourtube.download.DownloadService
import io.github.dhiegosilva.yourtube.download.DownloadStore
import io.github.dhiegosilva.yourtube.music.Lyrics
import io.github.dhiegosilva.yourtube.music.LyricsRepo
import io.github.dhiegosilva.yourtube.music.MediaCache
import io.github.dhiegosilva.yourtube.music.MusicClient

/** Full-screen "now playing" of music mode: artwork or lyrics, title, seek bar and controls, download, playlist, queue. */
@UnstableApi
class NowPlayingActivity : AppCompatActivity() {
    private val app get() = application as App
    private val music by lazy { MusicClient(this) }
    private lateinit var art: ImageView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var controls: PlayerControlView
    private lateinit var dlButton: TextView
    private lateinit var lyricsButton: TextView
    private lateinit var saveButton: TextView
    private lateinit var videoButton: TextView
    private lateinit var artBox: FrameLayout
    private lateinit var lyricsScroll: ScrollView
    private lateinit var lyricsBox: LinearLayout
    private var lyrics: Lyrics? = null
    private var lyricsFor: String? = null
    private var lyricsJob: Job? = null
    private var currentLine = -2
    private val follow = object : Runnable {
        override fun run() {
            val c = music.controller
            if (c != null && lyricsScroll.visibility == View.VISIBLE) highlight(c.currentPosition + 300)   // a little ahead, like YouTube Music
            lyricsScroll.postDelayed(this, 200)
        }
    }
    private val listener = object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) = update() }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Themes.window(this)
        val landscape = resources.displayMetrics.widthPixels > resources.displayMetrics.heightPixels
        val root = LinearLayout(this).apply { orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; setBackgroundColor(screenBg()); setPadding(dp(16), dp(8), dp(16), dp(16)) }
        art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rounded(col(R.color.card), dp(14)); clipToOutline = true }
        artBox = FrameLayout(this).apply { setPadding(dp(8), dp(8), dp(24), dp(8)) }
        artBox.addView(RatioBox(this, 1f, fit = true).apply { addView(art, FrameLayout.LayoutParams(-1, -1)) }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        lyricsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(120), dp(12), dp(160)) }
        lyricsScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true; addView(lyricsBox); visibility = View.GONE }
        artBox.addView(lyricsScroll, FrameLayout.LayoutParams(-1, -1))
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        side.addView(ImageView(this).apply { setImageDrawable(tinted(R.drawable.ic_back)); scaleType = ImageView.ScaleType.CENTER; background = selectable(); contentDescription = tr("Back"); setOnClickListener { finish() } }, LinearLayout.LayoutParams(dp(52), dp(52)))
        title = text(24f, bold = true, lines = 2).apply { setPadding(dp(4), dp(8), 0, 0) }
        artist = text(17f, col(R.color.muted)).apply { setPadding(dp(4), dp(4), 0, 0) }
        side.addView(title); side.addView(artist)
        controls = PlayerControlView(this).apply {
            showTimeoutMs = 0; setShowShuffleButton(true); setShowFastForwardButton(false); setShowRewindButton(false)
            repeatToggleModes = RepeatModeUtil.REPEAT_TOGGLE_MODE_ONE or RepeatModeUtil.REPEAT_TOGGLE_MODE_ALL
            setBackgroundColor(Color.TRANSPARENT)
            findViewById<View>(androidx.media3.ui.R.id.exo_controls_background)?.visibility = View.GONE   // its dark scrim showed as a black bar
        }
        Themes.controls(controls, onVideo = false)
        // Media3 drops to "minimal mode" (play/pause only, no previous/next) when the view is lower than about 175 dp
        side.addView(controls, if (landscape) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(-1, dp(200)))
        val actions = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val compact = resources.configuration.screenWidthDp < 560    // phones: icons only, so all five fit
        fun action(icon: Int, label: String, click: () -> Unit) = text(14f).apply {
            text = if (compact) "" else label; contentDescription = label; gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), if (compact) dp(6) else dp(14), dp(8)); background = rounded(col(R.color.card), dp(18)); foreground = selectable(); isClickable = true
            setCompoundDrawablesRelativeWithIntrinsicBounds(tinted(icon), null, null, null); compoundDrawablePadding = if (compact) 0 else dp(8); setOnClickListener { click() }
        }.also { actions.addView(it, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(if (compact) 6 else 4), 0, dp(if (compact) 6 else 4), 0) }) }
        dlButton = action(R.drawable.ic_download, tr("Download")) { download() }
        saveButton = action(R.drawable.ic_playlist, tr("Save")) { current()?.let { Dialogs.saveToPlaylist(this, MediaCache.videoItem(it)) { app.repo.clear() } } }
        lyricsButton = action(R.drawable.ic_lyrics, tr("Lyrics")) { showLyrics(lyricsScroll.visibility != View.VISIBLE) }
        if (Vis.active(this) != "off") visButton = action(R.drawable.ic_vis, tr("Visualizer")) { showVis(visView == null) }
        action(R.drawable.ic_queue, tr("Queue")) { queue() }
        videoButton = action(R.drawable.ic_video, tr("Video")) { current()?.let { music.controller?.pause(); PlayerActivity.start(this, MediaCache.videoItem(it)) } }
        side.addView(actions, LinearLayout.LayoutParams(-1, -2))
        if (landscape) { root.addView(artBox, LinearLayout.LayoutParams(0, -1, 0.42f).apply { gravity = Gravity.CENTER_VERTICAL }); root.addView(side, LinearLayout.LayoutParams(0, -1, 0.58f)) }
        else {   // portrait (phone): back, artwork or lyrics filling the free height, then title, controls and actions
            side.addView(artBox, 1, LinearLayout.LayoutParams(-1, 0, 1f))
            artBox.setPadding(dp(8), dp(4), dp(8), dp(8))
            root.addView(side, LinearLayout.LayoutParams(-1, -1))
        }
        setContentView(root)
        if (app.prefs.lyricsOn) showLyrics(true) else if (app.prefs.visOn) showVis(true)
    }

    // ---------------------------------------------------------------- visualizer (in place of the artwork; long press: full screen)

    private var visView: View? = null

    private fun showVis(on: Boolean) {
        val kind = Vis.active(this)
        visView?.let { artBox.removeView(it) }; visView = null
        if (on && kind != "off") {
            if (lyricsScroll.visibility == View.VISIBLE) showLyrics(false)
            val v = Vis.view(this, kind) ?: return
            v.setOnLongClickListener { Vis.fullscreen(this, kind); true }
            v.background = rounded(Color.BLACK, dp(14)); v.clipToOutline = true
            // over the artwork, the same square
            artBox.addView(v, 0, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) })
            visView = v
        }
        art.visibility = if (visView != null || lyricsScroll.visibility == View.VISIBLE) View.INVISIBLE else View.VISIBLE
        app.prefs.visOn = on
        visButton?.background = rounded(col(if (visView != null) R.color.accent else R.color.card), dp(18))
    }
    private var visButton: TextView? = null

    // ---------------------------------------------------------------- lyrics

    private fun showLyrics(on: Boolean) {
        app.prefs.lyricsOn = on
        if (on && visView != null) showVis(false)
        lyricsScroll.visibility = if (on) View.VISIBLE else View.GONE
        art.visibility = if (on) View.INVISIBLE else View.VISIBLE
        lyricsButton.background = rounded(col(if (on) R.color.accent else R.color.card), dp(18))
        if (on) loadLyrics()
    }

    private fun loadLyrics() {
        val m = current() ?: return
        if (lyricsFor == m.mediaId) return
        lyricsFor = m.mediaId; lyrics = null; currentLine = -2
        message(tr("Loading lyrics…"))
        val dur = m.mediaMetadata.extras?.getLong("d")?.takeIf { it > 0 } ?: (music.controller?.duration ?: 0).let { if (it > 0) it / 1000 else 0 }
        lyricsJob?.cancel()
        lyricsJob = lifecycleScope.launch {
            val l = runCatching { LyricsRepo.get(app, m.mediaId, m.mediaMetadata.title?.toString().orEmpty(), m.mediaMetadata.artist?.toString().orEmpty(), dur) }.getOrNull()
            if (lyricsFor != m.mediaId) return@launch
            lyrics = l
            if (l == null) { message(tr("No lyrics found for this song")); return@launch }
            lyricsBox.removeAllViews()
            l.lines.forEach { line ->
                lyricsBox.addView(text(if (l.synced) 21f else 19f, col(if (l.synced) R.color.muted else R.color.text), lines = 4).apply {
                    text = line.text.ifBlank { "♪" }; setPadding(0, dp(7), 0, dp(7)); setLineSpacing(0f, 1.1f)
                    if (l.synced) { background = selectable(); setOnClickListener { music.controller?.seekTo(line.ms) } }
                })
            }
            lyricsBox.addView(text(12f, col(R.color.muted)).apply { text = l.source; setPadding(0, dp(24), 0, 0) })
            lyricsScroll.scrollTo(0, 0)
            music.controller?.let { highlight(it.currentPosition + 300) }
        }
    }

    private fun message(t: String) {
        lyricsBox.removeAllViews()
        lyricsBox.addView(text(17f, col(R.color.muted), lines = 3).apply { text = t; gravity = Gravity.CENTER })
    }

    /** Current line white and bold, kept in the upper third of the panel. */
    private fun highlight(posMs: Long) {
        val l = lyrics ?: return
        val i = l.lineAt(posMs)
        if (i == currentLine || !l.synced) return
        (lyricsBox.getChildAt(currentLine) as? TextView)?.apply { setTextColor(col(R.color.muted)); typeface = Themes.regular }
        currentLine = i
        val v = lyricsBox.getChildAt(i) as? TextView ?: return
        v.setTextColor(col(R.color.text)); v.typeface = Themes.bold
        lyricsScroll.post { lyricsScroll.smoothScrollTo(0, (v.top - lyricsScroll.height / 3).coerceAtLeast(0)) }
    }

    override fun onStart() {
        super.onStart()
        music.connect { c -> controls.player = c; controls.show(); c.addListener(listener); update() }
        lyricsScroll.post(follow)
    }

    override fun onStop() { lyricsScroll.removeCallbacks(follow); music.controller?.removeListener(listener); controls.player = null; music.release(); super.onStop() }

    private fun current(): MediaItem? = music.controller?.currentMediaItem

    private fun update() {
        val m = current() ?: return
        title.text = m.mediaMetadata.title; artist.text = m.mediaMetadata.artist
        val local = m.mediaId.startsWith(io.github.dhiegosilva.yourtube.yt.VideoItem.LOCAL)
        if (art.tag != m.mediaId) {
            art.tag = m.mediaId
            if (local) art.load(m.mediaMetadata.artworkUri) { error(tinted(R.drawable.ic_music, col(R.color.muted))); fallback(tinted(R.drawable.ic_music, col(R.color.muted))) }
            else art.load(app.downloads.done(m.mediaId, false)?.thumbFile?.let { java.io.File(it) } ?: "https://i.ytimg.com/vi/${m.mediaId}/hqdefault.jpg")
        }
        // YouTube-only actions make no sense for a file from the phone or a USB stick
        for (b in listOf(dlButton, saveButton, videoButton)) b.visibility = if (local) View.GONE else View.VISIBLE
        if (lyricsScroll.visibility == View.VISIBLE) loadLyrics()
        val e = app.downloads.get(DownloadStore.key(m.mediaId, false))
        val label = when (e?.state) { null -> tr("Download"); DownloadStore.State.DONE -> tr("Downloaded"); DownloadStore.State.FAILED -> tr("Retry"); else -> tr("Downloading") }
        dlButton.contentDescription = label
        if (dlButton.text.isNullOrEmpty()) dlButton.setCompoundDrawablesRelativeWithIntrinsicBounds(tinted(if (e?.state == DownloadStore.State.DONE) R.drawable.ic_download_done else R.drawable.ic_download), null, null, null)
        else dlButton.text = label
    }

    private fun download() {
        val m = current() ?: return
        val e = app.downloads.get(DownloadStore.key(m.mediaId, false))
        if (e?.state == DownloadStore.State.DONE) {
            ThemedDialog(this).setMessage(tr("Remove the download of “{0}”?", m.mediaMetadata.title)).setPositiveButton(tr("Remove")) { _, _ -> app.downloads.remove(e.key); update() }.setNegativeButton(tr("Cancel"), null).show()
            return
        }
        app.downloads.enqueue(listOf(MediaCache.videoItem(m)), false, "manual"); DownloadService.kick(this)
        Toast.makeText(this, tr("Downloading"), Toast.LENGTH_SHORT).show(); update()
    }

    private fun queue() {
        val c = music.controller ?: return
        val items = (0 until c.mediaItemCount).map { c.getMediaItemAt(it) }
        val names = items.mapIndexed { i, m -> (if (i == c.currentMediaItemIndex) "▶  " else "") + "${m.mediaMetadata.title} · ${m.mediaMetadata.artist}" }
        ThemedDialog(this).setTitle(tr("Up next ({0})", items.size)).setItems(names.toTypedArray()) { _, i -> c.seekToDefaultPosition(i); c.play() }.show()
    }
}
