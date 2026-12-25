package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.tr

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
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerControlView
import coil3.load
import coil3.request.transformations
import coil3.request.allowHardware
import io.github.dhiegosilva.namitube.App
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.download.DownloadService
import io.github.dhiegosilva.namitube.download.DownloadStore
import io.github.dhiegosilva.namitube.music.MediaCache
import io.github.dhiegosilva.namitube.music.MusicClient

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
    /** Landscape: the artwork again, above the controls, while the big box shows the visualizer or lyrics. */
    private var sideArt: View? = null
    private var sideArtImg: ImageView? = null
    /** The artwork, blurred, behind the whole screen. */
    private var backdrop: ImageView? = null
    private val listener = object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) = update() }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Themes.window(this)
        val landscape = resources.displayMetrics.widthPixels > resources.displayMetrics.heightPixels
        val root = LinearLayout(this).apply { orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(16)); clipChildren = false; clipToPadding = false }
        art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rounded(col(R.color.card), dp(24)); clipToOutline = true; elevation = dp(12).toFloat() }
        artBox = FrameLayout(this).apply { setPadding(dp(8), dp(8), dp(24), dp(8)); clipChildren = false; clipToPadding = false }
        artBox.addView(RatioBox(this, 1f, fit = true).apply { clipChildren = false; addView(art, FrameLayout.LayoutParams(-1, -1)) }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        lyricsPanel = LyricsPanel(this) { music.controller }.apply { visibility = View.GONE; onLyrics = { overVis() } }
        // the same inset as the visualizer, so lines scrolling over it end at its edge
        artBox.addView(lyricsPanel, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) })
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
        val back = ImageView(this).apply { setImageDrawable(tinted(R.drawable.ic_back)); scaleType = ImageView.ScaleType.CENTER; background = selectable(); contentDescription = tr("Back"); setOnClickListener { finish() } }
        // a phone on its side has ~400 dp of height: one line of title, so the controls keep their full size (see below)
        val short = landscape && resources.configuration.screenHeightDp < 480
        // a car unit or tablet on its side has the height: the artwork goes above the controls, and the big box gets half the width
        val tall = landscape && !short
        // half screen (split view) is a narrow, tall window: back button beside the title there too, to leave the height to the box
        val compactHead = !landscape && (isInMultiWindowMode || resources.configuration.screenWidthDp >= 500)
        title = text(if (short || compactHead) 20f else 24f, bold = true, lines = if (short || compactHead) 1 else 2).apply { setPadding(dp(4), dp(if (compactHead) 4 else 8), 0, 0) }
        artist = text(if (compactHead) 15f else 17f, col(R.color.muted)).apply { setPadding(dp(4), dp(if (compactHead) 0 else 4), 0, 0) }
        if (landscape || compactHead) {   // back button beside the title instead of above it: the height goes to the controls
            side.addView(LinearLayout(this).apply {
                addView(back, LinearLayout.LayoutParams(dp(52), dp(52)))
                addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(title); addView(artist) }, LinearLayout.LayoutParams(0, -2, 1f))
            })
        } else { side.addView(back, LinearLayout.LayoutParams(dp(52), dp(52))); side.addView(title); side.addView(artist) }
        controls = (layoutInflater.inflate(Icons.controlsLayout(), null) as PlayerControlView).apply {
            setBackgroundColor(Color.TRANSPARENT)
            findViewById<View>(androidx.media3.ui.R.id.exo_controls_background)?.visibility = View.GONE   // its dark scrim showed as a black bar
        }
        Themes.controls(controls, onVideo = false)
        // the gear (bottom right): our menu with the visualizer and its options and the playback speed, instead of Media3's
        controls.findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.setOnClickListener { playerMenu() }
        // previous / play / next sit in the middle of the view, the seek bar at a fixed height above the bottom row: lift the
        // buttons a little so they do not crowd the bar
        controls.findViewById<View>(androidx.media3.ui.R.id.exo_center_controls)?.translationY = -dp(if (compactHead) 8 else 14).toFloat()
        controls.findViewById<ImageView>(androidx.media3.ui.R.id.exo_settings)?.apply { setImageDrawable(tinted(R.drawable.ic_settings, col(R.color.text))) }
        // play / pause: a glowing disc of the accent colour
        if (!Themes.cur.bevel) controls.findViewById<ImageView>(androidx.media3.ui.R.id.exo_play_pause)?.apply {
            val accent = col(R.color.accent)
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x40808080),
                android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(accent) }, null)
            imageTintList = android.content.res.ColorStateList.valueOf(Themes.selectedInk(context))
            scaleType = ImageView.ScaleType.CENTER_INSIDE; setPadding(dp(14), dp(14), dp(14), dp(14))
            elevation = dp(8).toFloat()
            if (android.os.Build.VERSION.SDK_INT >= 28) { outlineAmbientShadowColor = accent; outlineSpotShadowColor = accent }
        }
        if (landscape) {
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rounded(col(R.color.card), dp(12)); clipToOutline = true; elevation = dp(6).toFloat() }
            val box = FrameLayout(this).apply { visibility = View.GONE; setPadding(dp(4), dp(12), dp(8), dp(12))
                clipChildren = false; clipToPadding = false
                addView(RatioBox(context, 1f, fit = true).apply { clipChildren = false; addView(img, FrameLayout.LayoutParams(-1, -1)) }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) }
            if (tall) {
                // above the controls, a square as large as the free height allows (always there, so the controls stay at the bottom)
                side.addView(FrameLayout(this).apply { addView(box) }, LinearLayout.LayoutParams(-1, 0, 1f))
                side.addView(controls, LinearLayout.LayoutParams(-1, dp(216)))
                sideArt = box; sideArtImg = img
            } else {
                // the artwork beside the controls (not above: a phone on its side has no height to spare), a square as tall as they are.
                // The controls keep ~390 dp: narrower, Media3 folds shuffle, repeat and the gear (the visualizer menu) into a "…" button
                val artDp = (resources.configuration.screenWidthDp * 0.58f - 32 - 390).coerceAtMost(320f)
                side.addView(LinearLayout(this).apply {
                    if (artDp >= 90) addView(box, LinearLayout.LayoutParams(dp(artDp.toInt()), -1))
                    addView(controls, LinearLayout.LayoutParams(0, -1, 1f))
                }, LinearLayout.LayoutParams(-1, 0, 1f))
                if (artDp >= 90) { sideArt = box; sideArtImg = img }
            }
        }
        // Media3 drops to "minimal mode" (play/pause only, no previous/next) when the view is lower than about 175 dp
        else side.addView(controls, LinearLayout.LayoutParams(-1, dp(if (compactHead) 196 else 216)))
        val actions = LinearLayout(this).apply { gravity = Gravity.CENTER }
        // icons only where six labelled buttons do not fit: phones, and a phone on its side (the panel there is 58 % of the width)
        val panelDp = resources.configuration.screenWidthDp * (if (landscape) (if (tall) 0.5f else 0.58f) else 1f) - 32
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
        if (landscape) { val half = if (tall) 0.5f else 0.42f
            root.addView(artBox, LinearLayout.LayoutParams(0, -1, half).apply { gravity = Gravity.CENTER_VERTICAL }); root.addView(side, LinearLayout.LayoutParams(0, -1, 1f - half)) }
        else {   // portrait (phone): back, artwork or lyrics filling the free height, then title, controls and actions
            side.addView(artBox, 1, LinearLayout.LayoutParams(-1, 0, 1f))
            artBox.setPadding(dp(8), dp(4), dp(8), dp(8))
            root.addView(side, LinearLayout.LayoutParams(-1, -1))
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(screenBg())
            // Windows 95 and themes with a picture of their own keep theirs
            if (!Themes.cur.bevel && !Themes.showsPicture) {
                backdrop = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0.55f }
                addView(backdrop, FrameLayout.LayoutParams(-1, -1))
                val bg = col(R.color.bg)
                fun at(a: Int) = bg and 0x00ffffff or (a shl 24)
                addView(View(context).apply { background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(at(0x40), at(0xa8), at(0xf4))) }, FrameLayout.LayoutParams(-1, -1))
            }
            addView(root, FrameLayout.LayoutParams(-1, -1))
        })
        if (app.prefs.lyricsOn) showLyrics(true)
        if (app.prefs.visOn) showVis(true)
    }

    // ---------------------------------------------------------------- visualizer (in place of the artwork; long press: full screen)

    private var visView: View? = null

    private var fullBtn: View? = null
    /** Dims the visualizer under the lyrics (see Vis.shade). */
    private var shade: View? = null
    private var visResume = false

    private fun showVis(on: Boolean, persist: Boolean = true) {
        val kind = Vis.active(this)
        visView?.let { artBox.removeView(it) }; visView = null
        fullBtn?.let { artBox.removeView(it) }; fullBtn = null
        shade?.let { artBox.removeView(it) }; shade = null
        if (on && kind != "off") {
            val v = Vis.view(this, kind) ?: return
            v.setOnLongClickListener { Vis.fullscreen(this, kind); true }
            v.background = rounded(Color.BLACK, dp(14)); v.clipToOutline = true
            // over the artwork, the same square; the lyrics (if on) lie on top of it
            artBox.addView(v, 0, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) })
            visView = v
            shade = Vis.shade(this, dp(14)).also { artBox.addView(it, 1, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }) }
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
        val sunken = on && Themes.cur.bevel   // Windows 95: a pressed-in button, like its other toggles
        val ink = if (!on) col(R.color.text) else Themes.selectedInk(this)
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
        // nothing playing: the artwork instead of a visualizer that has nothing to move to
        val vis = visView != null && music.controller?.sounding() == true
        visView?.visibility = if (vis) View.VISIBLE else View.GONE
        fullBtn?.visibility = if (vis) View.VISIBLE else View.GONE
        // lyrics switched on but none for this song (or still loading): the artwork stays, with no text over it
        val lyricsOn = lyricsPanel.visibility == View.VISIBLE && lyricsPanel.hasLyrics
        art.visibility = if (vis || lyricsOn) View.INVISIBLE else View.VISIBLE
        // landscape: with the artwork covered on the left, it moves beside the controls
        sideArt?.visibility = if (art.visibility != View.VISIBLE) View.VISIBLE else View.GONE
        shade?.visibility = if (lyricsOn && vis) View.VISIBLE else View.GONE
        lyricsPanel.overVis = vis
    }

    /** The gear of the controls: which visualizer, its options, and the playback speed. */
    private fun playerMenu() {
        val p = app.prefs
        val kind = Vis.active(this)
        val items = mutableListOf<MenuItem>()
        fun act(icon: Int, label: String, run: () -> Unit) { items += MenuItem(icon, label, run = run) }
        act(R.drawable.ic_vis, tr("Visualizer: {0}", Vis.kinds().firstOrNull { it.first == p.visualizer }?.second ?: Vis.label("off"))) {
            val all = Vis.kinds()
            Menus.choose(this, tr("Visualizer"), all, all.firstOrNull { it.first == p.visualizer }, { it.second }) { p.visualizer = it.first; p.visOn = true; kindChanged() }
        }
        if (kind != "off") act(R.drawable.ic_tune, tr("Visualizer settings")) { VisSettings.show(this, kind) }
        act(R.drawable.ic_font, tr("Lyrics size: {0}", LyricsPanel.label(p.lyricsSize))) { LyricsPanel.pickSize(this) { lyricsPanel.applySize() } }
        music.controller?.let { c ->
            val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
            fun label(f: Float) = if (f == 1f) tr("Normal") else "${f.toString().removeSuffix(".0")}×"
            act(R.drawable.ic_speed, tr("Playback speed: {0}", label(c.playbackParameters.speed))) {
                Menus.choose(this, tr("Playback speed"), speeds, c.playbackParameters.speed, ::label) { c.setPlaybackSpeed(it) }
            }
        }
        Menus.show(this, null, items)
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
        overVis()
        val m = current() ?: return
        title.text = m.mediaMetadata.title; artist.text = m.mediaMetadata.artist
        val local = m.mediaId.startsWith(io.github.dhiegosilva.namitube.yt.VideoItem.LOCAL)
        if (art.tag != m.mediaId) {
            art.tag = m.mediaId
            backdrop?.let { b ->
                val data: Any? = if (local) m.mediaMetadata.artworkUri else app.downloads.done(m.mediaId, false)?.thumbFile?.let { java.io.File(it) } ?: "https://i.ytimg.com/vi/${m.mediaId}/mqdefault.jpg"
                if (data == null) b.setImageDrawable(null) else b.load(data) { allowHardware(false); size(96); transformations(Soften) }
            }
            for (v in listOfNotNull(art, sideArtImg)) v.cover(m)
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
        Menus.show(this, tr("Up next ({0})", items.size), items.mapIndexed { i, m ->
            MenuItem(R.drawable.ic_music, "${m.mediaMetadata.title} · ${m.mediaMetadata.artist}", checked = i == c.currentMediaItemIndex) { c.seekToDefaultPosition(i); c.play() }
        })
    }
}
