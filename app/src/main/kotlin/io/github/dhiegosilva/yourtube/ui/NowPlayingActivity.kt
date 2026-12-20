package io.github.dhiegosilva.yourtube.ui

import io.github.dhiegosilva.yourtube.tr

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.RepeatModeUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerControlView
import coil.load
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.R
import io.github.dhiegosilva.yourtube.download.DownloadService
import io.github.dhiegosilva.yourtube.download.DownloadStore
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
    private lateinit var lyricsPanel: LyricsPanel
    private val listener = object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) = update() }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Themes.window(this)
        val landscape = resources.displayMetrics.widthPixels > resources.displayMetrics.heightPixels
        val root = LinearLayout(this).apply { orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; setBackgroundColor(screenBg()); setPadding(dp(16), dp(8), dp(16), dp(16)) }
        art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rounded(col(R.color.card), dp(14)); clipToOutline = true }
        artBox = FrameLayout(this).apply { setPadding(dp(8), dp(8), dp(24), dp(8)) }
        artBox.addView(RatioBox(this, 1f, fit = true).apply { addView(art, FrameLayout.LayoutParams(-1, -1)) }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        lyricsPanel = LyricsPanel(this) { music.controller }.apply { visibility = View.GONE }
        // the same inset as the visualizer, so lines scrolling over it end at its edge
        artBox.addView(lyricsPanel, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) })
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val back = ImageView(this).apply { setImageDrawable(tinted(R.drawable.ic_back)); scaleType = ImageView.ScaleType.CENTER; background = selectable(); contentDescription = tr("Back"); setOnClickListener { finish() } }
        // a phone on its side has ~400 dp of height: one line of title, so the controls keep their full size (see below)
        val short = landscape && resources.configuration.screenHeightDp < 480
        title = text(if (short) 20f else 24f, bold = true, lines = if (short) 1 else 2).apply { setPadding(dp(4), dp(8), 0, 0) }
        artist = text(17f, col(R.color.muted)).apply { setPadding(dp(4), dp(4), 0, 0) }
        if (landscape) {   // back button beside the title instead of above it: the height goes to the controls
            side.addView(LinearLayout(this).apply {
                addView(back, LinearLayout.LayoutParams(dp(52), dp(52)))
                addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(title); addView(artist) }, LinearLayout.LayoutParams(0, -2, 1f))
            })
        } else { side.addView(back, LinearLayout.LayoutParams(dp(52), dp(52))); side.addView(title); side.addView(artist) }
        controls = PlayerControlView(this).apply {
            showTimeoutMs = 0; setShowShuffleButton(true); setShowFastForwardButton(false); setShowRewindButton(false)
            repeatToggleModes = RepeatModeUtil.REPEAT_TOGGLE_MODE_ONE or RepeatModeUtil.REPEAT_TOGGLE_MODE_ALL
            setBackgroundColor(Color.TRANSPARENT)
            findViewById<View>(androidx.media3.ui.R.id.exo_controls_background)?.visibility = View.GONE   // its dark scrim showed as a black bar
        }
        Themes.controls(controls, onVideo = false)
        // the gear (bottom right): our menu with the visualizer and its options and the playback speed, instead of Media3's
        controls.findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.setOnClickListener { playerMenu() }
        // previous / play / next sit in the middle of the view, the seek bar at a fixed height above the bottom row: lift the
        // buttons a little so they do not crowd the bar
        controls.findViewById<View>(androidx.media3.ui.R.id.exo_center_controls)?.translationY = -dp(14).toFloat()
        // Media3 drops to "minimal mode" (play/pause only, no previous/next) when the view is lower than about 175 dp
        side.addView(controls, if (landscape) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(-1, dp(216)))
        val actions = LinearLayout(this).apply { gravity = Gravity.CENTER }
        // icons only where six labelled buttons do not fit: phones, and a phone on its side (the panel there is 58 % of the width)
        val panelDp = resources.configuration.screenWidthDp * (if (landscape) 0.58f else 1f) - 32
        val compact = panelDp < 620
        // compact: a round button of a fixed size with the icon in its middle (a compound drawable sits at the left padding, so
        // the padding must be the same on both sides, and a fixed height keeps it round whatever the theme font's line height is)
        pill = if (compact) dp(22) else dp(18)
        fun action(icon: Int, label: String, click: () -> Unit) = text(14f).apply {
            text = if (compact) "" else label; contentDescription = label; gravity = Gravity.CENTER
            if (compact) setPadding(dp(10), 0, dp(10), 0) else setPadding(dp(14), dp(8), dp(14), dp(8))
            background = rounded(col(R.color.card), pill); foreground = selectable(); isClickable = true
            setCompoundDrawablesRelativeWithIntrinsicBounds(tinted(icon), null, null, null); compoundDrawablePadding = if (compact) 0 else dp(8); setOnClickListener { click() }
        }.also { actions.addView(it, (if (compact) LinearLayout.LayoutParams(dp(44), dp(44)) else LinearLayout.LayoutParams(-2, -2)).apply { setMargins(dp(4), 0, dp(4), 0) }) }
        dlButton = action(R.drawable.ic_download, tr("Download")) { download() }
        saveButton = action(R.drawable.ic_playlist, tr("Save")) { current()?.let { Dialogs.saveToPlaylist(this, MediaCache.videoItem(it)) { app.repo.clear() } } }
        lyricsButton = action(R.drawable.ic_lyrics, tr("Lyrics")) { showLyrics(lyricsPanel.visibility != View.VISIBLE) }
        visButton = action(R.drawable.ic_vis, tr("Visualizer")) { showVis(visView == null) }.apply { visibility = if (Vis.active(this@NowPlayingActivity) != "off") View.VISIBLE else View.GONE }
        action(R.drawable.ic_queue, tr("Queue")) { queue() }
        videoButton = action(R.drawable.ic_video, tr("Video")) { current()?.let { music.controller?.pause(); PlayerActivity.start(this, MediaCache.videoItem(it)) } }
        // scrolls sideways if long labels (German, French) still do not fit
        side.addView(android.widget.HorizontalScrollView(this).apply {
            isFillViewport = true; isHorizontalScrollBarEnabled = false; addView(actions, FrameLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, -2))
        if (landscape) { root.addView(artBox, LinearLayout.LayoutParams(0, -1, 0.42f).apply { gravity = Gravity.CENTER_VERTICAL }); root.addView(side, LinearLayout.LayoutParams(0, -1, 0.58f)) }
        else {   // portrait (phone): back, artwork or lyrics filling the free height, then title, controls and actions
            side.addView(artBox, 1, LinearLayout.LayoutParams(-1, 0, 1f))
            artBox.setPadding(dp(8), dp(4), dp(8), dp(8))
            root.addView(side, LinearLayout.LayoutParams(-1, -1))
        }
        setContentView(root)
        if (app.prefs.lyricsOn) showLyrics(true)
        if (app.prefs.visOn) showVis(true)
    }

    // ---------------------------------------------------------------- visualizer (in place of the artwork; long press: full screen)

    private var visView: View? = null

    private var fullBtn: View? = null
    private var visResume = false

    private fun showVis(on: Boolean, persist: Boolean = true) {
        val kind = Vis.active(this)
        visView?.let { artBox.removeView(it) }; visView = null
        fullBtn?.let { artBox.removeView(it) }; fullBtn = null
        if (on && kind != "off") {
            val v = Vis.view(this, kind) ?: return
            v.setOnLongClickListener { Vis.fullscreen(this, kind); true }
            v.background = rounded(Color.BLACK, dp(14)); v.clipToOutline = true
            // over the artwork, the same square; the lyrics (if on) lie on top of it
            artBox.addView(v, 0, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) })
            visView = v
            // a visible way to full screen (long press works too)
            val fb = floatingButton(R.drawable.ic_fullscreen, tr("Full screen")) { Vis.fullscreen(this, kind) }
            artBox.addView(fb, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(8), dp(8), dp(20), dp(20)) })
            fullBtn = fb
        }
        overVis()
        if (persist) app.prefs.visOn = on
        visButton?.let { active(it, R.drawable.ic_vis, visView != null) }
    }
    private var visButton: TextView? = null
    private var pill = 0

    /** An action button switched on: accent background, icon and label in black or white, whichever reads on the accent. */
    private fun active(b: TextView, icon: Int, on: Boolean) {
        val accent = col(R.color.accent)
        val sunken = on && Themes.cur.bevel   // Windows 95: a pressed-in button, like its other toggles
        val ink = when { !on -> col(R.color.text); sunken -> Themes.selectedInk(this); Themes.luminance(accent) > 0.55 -> android.graphics.Color.BLACK; else -> android.graphics.Color.WHITE }
        b.background = if (sunken) Themes.selected(this, pill) else rounded(col(if (on) R.color.accent else R.color.card), pill)
        b.setTextColor(ink); b.setCompoundDrawablesRelativeWithIntrinsicBounds(tinted(icon, ink), null, null, null)
    }

    // ---------------------------------------------------------------- lyrics

    private fun showLyrics(on: Boolean) {
        app.prefs.lyricsOn = on
        lyricsPanel.visibility = if (on) View.VISIBLE else View.GONE
        overVis()
        active(lyricsButton, R.drawable.ic_lyrics, on)
        if (on) lyricsPanel.load(current())
    }

    /** Artwork, visualizer and lyrics in one box: the artwork hides behind either; lyrics over a running visualizer get a
     *  dimmed picture and white lines (see LyricsPanel). */
    private fun overVis() {
        val lyricsOn = lyricsPanel.visibility == View.VISIBLE
        art.visibility = if (visView != null || lyricsOn) View.INVISIBLE else View.VISIBLE
        visView?.foreground = if (lyricsOn) Vis.scrim() else null
        lyricsPanel.overVis = visView != null
    }

    /** The gear of the controls: which visualizer, its options, and the playback speed. */
    private fun playerMenu() {
        val p = app.prefs
        val kind = Vis.active(this)
        val items = mutableListOf<Pair<String, () -> Unit>>(
            tr("Visualizer: {0}", Vis.kinds().firstOrNull { it.first == p.visualizer }?.second ?: Vis.label("off")) to {
                val all = Vis.kinds()
                ThemedDialog(this).setTitle(tr("Visualizer")).setSingleChoiceItems(all.map { it.second }.toTypedArray(), all.indexOfFirst { it.first == p.visualizer }) { d, i ->
                    d.dismiss(); p.visualizer = all[i].first; p.visOn = true; kindChanged()
                }.show()
            },
        )
        if (kind != "off") items += tr("Visualizer settings") to { VisSettings.show(this, kind) }
        items += tr("Lyrics size: {0}", LyricsPanel.label(p.lyricsSize)) to { LyricsPanel.pickSize(this) { lyricsPanel.applySize() } }
        music.controller?.let { c ->
            val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
            fun label(f: Float) = if (f == 1f) tr("Normal") else "${f.toString().removeSuffix(".0")}×"
            items += tr("Playback speed: {0}", label(c.playbackParameters.speed)) to {
                ThemedDialog(this).setTitle(tr("Playback speed")).setSingleChoiceItems(speeds.map(::label).toTypedArray(), speeds.indexOf(c.playbackParameters.speed)) { d, i ->
                    d.dismiss(); c.setPlaybackSpeed(speeds[i])
                }.show()
            }
        }
        ThemedDialog(this).setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    /** The visualizer was switched (here or in its settings): the button and the picture follow. */
    private val kindChanged: () -> Unit = {
        val on = Vis.active(this) != "off"
        visButton?.visibility = if (on) View.VISIBLE else View.GONE
        if (!on) showVis(false, persist = false) else if (visView != null || app.prefs.visOn) showVis(true)
    }

    override fun onStart() {
        super.onStart()
        Vis.onKindChanged = kindChanged
        if (visResume) { visResume = false; showVis(true, persist = false) }
        music.connect { c -> controls.player = c; controls.show(); c.addListener(listener); update() }
        lyricsPanel.start()
    }

    override fun onStop() {
        if (Vis.onKindChanged === kindChanged) Vis.onKindChanged = null
        // no drawing while another screen (or the full-screen visualizer) is in front, or the screen is off
        if (visView != null) { visResume = true; showVis(false, persist = false) }
        lyricsPanel.stop(); music.controller?.removeListener(listener); controls.player = null; music.release(); super.onStop() }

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
        if (lyricsPanel.visibility == View.VISIBLE) lyricsPanel.load(m)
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
