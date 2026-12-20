package io.github.dhiegosilva.yourtube.ui

import io.github.dhiegosilva.yourtube.tr

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.app.PictureInPictureParams
import android.os.Build
import android.util.Rational
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.R
import io.github.dhiegosilva.yourtube.player.Plan
import io.github.dhiegosilva.yourtube.player.PlayerController
import io.github.dhiegosilva.yourtube.remote.RemoteHub
import io.github.dhiegosilva.yourtube.remote.VideoTarget
import io.github.dhiegosilva.yourtube.yt.VideoItem

@UnstableApi
class PlayerActivity : AppCompatActivity() {
    private val app get() = application as App
    private lateinit var ctl: PlayerController
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var title: TextView
    private lateinit var quality: TextView
    private lateinit var item: VideoItem
    /** The list the video was opened from (next/previous walk it); related videos continue after its end. */
    private var queue: List<VideoItem> = emptyList()
    private val back = ArrayDeque<VideoItem>()     // videos played before in this player, for "previous"
    private lateinit var playerView: PlayerView
    private lateinit var topBar: View
    private lateinit var seekHint: TextView
    private val hide = Runnable { status.visibility = View.GONE }
    private val tick = object : Runnable {
        override fun run() {
            if (app.prefs.showStats && !inPip()) { stats.visibility = View.VISIBLE; stats.text = ctl.stats() } else if (stats.visibility != View.GONE) stats.visibility = View.GONE
            // the chip only while the controls show it, and setText only on a change (every setText re-measures the bar)
            if (topBar.visibility == View.VISIBLE) chipText().let { if (it != quality.text.toString()) quality.text = it }
            stats.postDelayed(this, 1000)
        }
    }

    private fun chipText(): String = when (val p = ctl.plan) {
        is Plan.Adaptive -> { val f = ctl.player.videoFormat; val h = f?.height?.takeIf { it > 0 } ?: p.video.height
            val fps = f?.frameRate?.takeIf { it > 0 }?.toInt() ?: p.video.fps
            "${p.video.codec.label} · ${h}p${if (fps > 30) fps else ""}" }
        is Plan.Hls -> ctl.player.videoFormat?.let { tr("HLS · {0}p", it.height) } ?: "HLS"
        is Plan.Muxed -> "${p.stream.height}p"
        is Plan.Local -> tr("Downloaded · {0}p", ctl.player.videoFormat?.height ?: "")
        is Plan.File -> tr("Local · {0}p", ctl.player.videoFormat?.height ?: "")
        null -> tr("Quality")
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // phones with a notch or camera hole: the video may use that strip too (black bars otherwise)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        WindowInsetsControllerCompat(window, window.decorView).apply { hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }

        // one video at a time: a player still open (e.g. in the floating window) closes when another video starts
        current?.get()?.takeIf { it !== this && !it.isFinishing }?.let { it.saveResume(); it.ctlStop(); it.finish() }
        current = java.lang.ref.WeakReference(this)
        val id = intent.getStringExtra("id") ?: return finish()
        item = VideoItem(id, intent.getStringExtra("t").orEmpty(), intent.getStringExtra("c").orEmpty(), intent.getStringExtra("ci"), intent.getStringExtra("th"), intent.getLongExtra("d", 0))
        remember(item)
        queue = pendingQueue.takeIf { l -> l.any { it.id == id } } ?: listOf(item)
        pendingQueue = emptyList()

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val pv = PlayerView(this).apply {
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS); controllerShowTimeoutMs = 4000; keepScreenOn = true
            setShowNextButton(true); setShowPreviousButton(true); setShowShuffleButton(false); setShowSubtitleButton(false); setShowVrButton(false)
            // phones: the fullscreen button turns the video to landscape (and back), also when auto-rotate is off
            if (resources.configuration.smallestScreenWidthDp < 600) setFullscreenButtonClickListener { full ->
                requestedOrientation = if (full) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        playerView = pv
        // speed, captions and audio live in the menu at the top right; Media3's own gear would only repeat them
        pv.findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.visibility = View.GONE
        Themes.controls(pv, onVideo = true)
        root.addView(pv, FrameLayout.LayoutParams(-1, -1))

        // top bar: back, title and channel, quality chip; shown and hidden together with the player controls
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(4), dp(12), dp(16))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xcc000000.toInt(), 0x00000000))
        }
        top.addView(ImageView(this).apply { setImageDrawable(tinted(R.drawable.ic_back, Color.WHITE)); scaleType = ImageView.ScaleType.CENTER; background = selectable(); contentDescription = tr("Back"); setOnClickListener { leave() } }, LinearLayout.LayoutParams(dp(52), dp(52)))
        title = text(17f, Color.WHITE, lines = 2).apply { setPadding(dp(8), 0, dp(12), 0) }
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        // the player's chrome keeps the system font: a theme's display font (Saiyan Sans, Exocet…) often has no digits, and
        // "H.264 · 720p" or "+15 s" then mixed two fonts on one line
        quality = text(14f, Color.WHITE).apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(dp(14), dp(8), dp(14), dp(8)); background = rounded(0x99303030.toInt(), dp(18)); foreground = selectable(); isClickable = true; isFocusable = true
            setCompoundDrawablesRelativeWithIntrinsicBounds(tinted(R.drawable.ic_settings, Color.WHITE), null, null, null); compoundDrawablePadding = dp(8)
            setOnClickListener { menu() }
        }
        top.addView(quality)
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        topBar = top
        pv.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            top.visibility = if (inPip()) View.GONE else v
            if (v == View.VISIBLE && ::ctl.isInitialized) quality.text = chipText()
        })
        showTitle()

        status = text(14f, Color.WHITE, lines = 3).apply { setPadding(dp(14), dp(8), dp(14), dp(8)); background = rounded(0xcc000000.toInt(), dp(8)); visibility = View.GONE }
        root.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(72) })
        stats = text(12f, Color.parseColor("#9fff9f"), lines = 4).apply { typeface = android.graphics.Typeface.MONOSPACE; setPadding(dp(10), dp(6), dp(10), dp(6)); setBackgroundColor(0x99000000.toInt()); visibility = View.GONE }
        root.addView(stats, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { bottomMargin = dp(84); leftMargin = dp(8) })
        seekHint = text(20f, Color.WHITE).apply { typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(dp(22), dp(14), dp(22), dp(14)); background = rounded(0x88000000.toInt(), dp(30)); visibility = View.GONE }
        root.addView(seekHint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.START).apply { setMargins(dp(48), 0, dp(48), 0) })
        setContentView(root)

        ctl = PlayerController(this, app.resolver, app.prefs, app.caps,
            onStatus = { status.text = it; status.visibility = View.VISIBLE; status.removeCallbacks(hide); status.postDelayed(hide, 4000) },
            onFailed = { status.text = it; status.visibility = View.VISIBLE; status.removeCallbacks(hide); Toast.makeText(this, it, Toast.LENGTH_LONG).show() },
            onResolved = { v ->
                // links, deep links and lists without duration: complete the history entry from the extracted video
                item = item.copy(title = item.title.ifEmpty { v.title }, channel = item.channel.ifEmpty { v.channel }, channelId = item.channelId ?: v.channelId,
                    thumb = item.thumb ?: v.thumb, durationSec = if (item.durationSec > 0) item.durationSec else v.durationSec)
                if (!v.live) app.prefs.addHistory(item)
                showTitle()
            })
        ctl.player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) app.prefs.setResume(item.id, 0, 0) }
            override fun onEvents(player: Player, events: Player.Events) {
                RemoteHub.changed()
                if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) || events.contains(Player.EVENT_VIDEO_SIZE_CHANGED)) updatePip()
            }
        })
        pv.player = object : ForwardingPlayer(ctl.player) {
            // one video per ExoPlayer: the previous/next buttons (and steering-wheel keys) walk our own list instead of a playlist
            private val nav = listOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD)
            override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon().addAll(*nav.toIntArray()).build()
            override fun isCommandAvailable(command: Int) = command in nav || super.isCommandAvailable(command)
            override fun hasNextMediaItem() = true
            override fun hasPreviousMediaItem() = true
            override fun seekToNext() = next()
            override fun seekToNextMediaItem() = next()
            override fun seekToPrevious() = previous()
            override fun seekToPreviousMediaItem() = previous()
            // rewind / fast-forward buttons: 5 s steps, 15 s for videos of 10 minutes and more
            override fun getSeekBackIncrement() = seekStep()
            override fun getSeekForwardIncrement() = seekStep()
            override fun seekBack() = jump(-1)
            override fun seekForward() = jump(1)
        }
        doubleTap(pv)
        androidx.core.content.ContextCompat.registerReceiver(this, pipReceiver, android.content.IntentFilter(PIP_ACTION), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) { override fun handleOnBackPressed() = leave() })
        val start = intent.getLongExtra("pos", -1).takeIf { it >= 0 } ?: app.prefs.resumeMs(id)
        playItem(start)
        tick.run()
    }

    // ---------------------------------------------------------------- seeking: buttons and double tap

    private fun seekStep(): Long {
        val d = ctl.player.duration.takeIf { it > 0 } ?: (item.durationSec * 1000)
        return if (d >= 10 * 60_000L) 15_000 else 5_000
    }

    private var jumpSum = 0L
    private val jumpHide = Runnable { seekHint.visibility = View.GONE; jumpSum = 0 }

    /** Seeks one step back (-1) or forward (1) and shows "« 15 s" / "15 s »", adding up quick repeats like YouTube. */
    private fun jump(dir: Int) {
        val p = ctl.player; val step = seekStep() * dir
        val d = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        p.seekTo((p.currentPosition + step).coerceIn(0, d))
        if (jumpSum != 0L && (jumpSum > 0) != (dir > 0)) jumpSum = 0
        jumpSum += step
        val sec = kotlin.math.abs(jumpSum) / 1000
        seekHint.text = if (dir < 0) "«  $sec s" else "$sec s  »"
        seekHint.layoutParams = (seekHint.layoutParams as FrameLayout.LayoutParams).apply { gravity = Gravity.CENTER_VERTICAL or if (dir < 0) Gravity.START else Gravity.END }
        seekHint.visibility = View.VISIBLE
        seekHint.removeCallbacks(jumpHide); seekHint.postDelayed(jumpHide, 800)
    }

    /** Double tap on the left / right half seeks back / forward; more taps right after keep seeking; a single tap shows or hides the controls; a swipe down is Back. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun doubleTap(pv: PlayerView) {
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        val window = android.view.ViewConfiguration.getDoubleTapTimeout().toLong()
        var seekUntil = 0L; var lastUp = 0L; var downX = 0f; var downY = 0f
        val single = Runnable { if (pv.isControllerFullyVisible) pv.hideController() else pv.showController() }
        // all events are consumed here, so PlayerView's own tap handling never toggles the controller a second time
        pv.setOnTouchListener { _, e ->
            if (inPip()) return@setOnTouchListener false
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y }
                android.view.MotionEvent.ACTION_UP -> {
                    val dx = e.x - downX; val dy = e.y - downY
                    val tap = e.eventTime - e.downTime < 300 && kotlin.math.abs(dx) < slop && kotlin.math.abs(dy) < slop
                    // a quick swipe down closes the video like Back (YouTube does the same)
                    if (!tap && dy > dp(90) && dy > 2 * kotlin.math.abs(dx) && e.eventTime - e.downTime < 700) { pv.removeCallbacks(single); onBackPressedDispatcher.onBackPressed() }
                    if (tap) {
                        val now = e.eventTime; val dir = if (e.x < pv.width / 2f) -1 else 1
                        when {
                            now < seekUntil -> { jump(dir); seekUntil = now + 700 }                                 // more taps keep seeking
                            now - lastUp < window -> { pv.removeCallbacks(single); jump(dir); seekUntil = now + 700 } // the double tap
                            else -> pv.postDelayed(single, window)                                                   // maybe a single tap
                        }
                        lastUp = now
                    }
                }
            }
            true
        }
    }

    private fun remember(v: VideoItem) {
        if (v.isLocal) app.prefs.addLocalHistory(v) else if (v.title.isNotEmpty()) app.prefs.addHistory(v)
    }

    private fun playItem(startMs: Long) {
        if (item.isLocal) { ctl.play(item.id, startMs, Plan.File(item.localUri)); return }
        val dl = app.downloads.done(item.id, true)
        val local = dl?.let { e -> if (e.videoFile != null && e.audioFile != null && java.io.File(e.videoFile!!).exists()) Plan.Local(e.videoFile!!, e.audioFile!!, e.label) else null }
        ctl.play(item.id, startMs, local)
    }

    private fun switchTo(v: VideoItem) {
        saveResume()
        item = v
        remember(v)
        showTitle()
        playItem(app.prefs.resumeMs(v.id))
    }

    /** Next in the list it was opened from, else the first related video not played here yet. */
    private fun next() {
        val i = queue.indexOfFirst { it.id == item.id }
        val seen = back.map { it.id }.toSet() + item.id
        val n = queue.getOrNull(i + 1) ?: ctl.video?.takeIf { !item.isLocal }?.related?.firstOrNull { !it.live && it.id !in seen }?.also { r -> queue = queue.take(i + 1) + r + queue.drop(i + 1) }
        if (n == null) { Toast.makeText(this, tr("Nothing to play next yet"), Toast.LENGTH_SHORT).show(); return }
        back.addLast(item); switchTo(n)
    }

    /** Like YouTube: back to the start when more than 5 s in, else the video before. */
    private fun previous() {
        if (ctl.player.currentPosition > 5_000) { ctl.player.seekTo(0); return }
        val p = back.removeLastOrNull() ?: queue.getOrNull(queue.indexOfFirst { it.id == item.id } - 1)
        if (p == null) ctl.player.seekTo(0) else switchTo(p)
    }

    private fun showTitle() {
        val t = item.title; val c = item.channel
        title.text = if (c.isEmpty()) t else SpannableString("$t\n$c").apply {
            setSpan(RelativeSizeSpan(0.8f), t.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(0xffcccccc.toInt()), t.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun saveResume() {
        if (!::ctl.isInitialized || ctl.video?.live == true) return
        val d = ctl.player.duration
        if (d > 0) app.prefs.setResume(item.id, ctl.player.currentPosition, d)
    }

    // ---------------------------------------------------------------- the menu at the top right: quality, speed, captions, audio, stats

    private fun onOff(b: Boolean) = if (b) tr("on") else tr("off")

    private fun speedText(sp: Float) = if (sp == 1f) tr("Normal") else "${sp.toString().removeSuffix(".0")}×"

    private fun menu() {
        val p = app.prefs
        val acts = mutableListOf<Pair<String, () -> Unit>>()
        if (!item.isLocal) acts += tr("Quality: up to {0}p on {1}", p.maxHeight(ctl.mobile), if (ctl.mobile) tr("mobile data") else "Wi-Fi") to { pickHeight() }
        acts += tr("Playback speed: {0}", speedText(ctl.player.playbackParameters.speed)) to { pickSpeed() }
        captionChoices().takeIf { it.size > 1 }?.let { cs -> acts += tr("Captions: {0}", cs.firstOrNull { it.on }?.name ?: tr("off")) to { pick(tr("Captions"), cs) } }
        audioChoices().takeIf { it.size > 1 }?.let { cs -> acts += tr("Audio: {0}", cs.firstOrNull { it.on }?.name ?: "") to { pick(tr("Audio"), cs) } }
        acts += tr("Stats overlay: {0}", onOff(p.showStats)) to { p.showStats = !p.showStats }
        val head = if (item.isLocal) item.info.ifEmpty { tr("Local file") } else ctl.plan?.label ?: tr("Quality")
        ThemedDialog(this).setTitle(head).setItems(acts.map { it.first }.toTypedArray()) { _, i -> acts[i].second() }.show()
    }

    private class Choice(val name: String, val on: Boolean, val apply: () -> Unit)

    private fun pick(title: String, cs: List<Choice>) {
        ThemedDialog(this).setTitle(title).setSingleChoiceItems(cs.map { it.name }.toTypedArray(), cs.indexOfFirst { it.on }) { d, i -> d.dismiss(); cs[i].apply() }.show()
    }

    /** YouTube's captions (uploaded ones and the automatic ones), or the subtitle tracks inside a local file. */
    private fun captionChoices(): List<Choice> {
        val v = ctl.video
        if (v != null && !item.isLocal) {
            val cur = ctl.caption
            return listOf(Choice(tr("Off"), cur == null) { ctl.setCaption(null) }) +
                v.captions.map { c -> Choice(if (c.auto) tr("{0} (auto-generated)", c.name) else c.name, c == cur) { ctl.setCaption(c) } }
        }
        return trackChoices(androidx.media3.common.C.TRACK_TYPE_TEXT, off = true)
    }

    /** The dubbed audio languages YouTube offers for a video, or the audio tracks inside a local file. */
    private fun audioChoices(): List<Choice> {
        val v = ctl.video
        if (v != null && !item.isLocal) {
            val cur = ctl.audioTrack ?: v.audioTracks.firstOrNull { it.original }?.id
            return v.audioTracks.map { t -> Choice(if (t.original) tr("{0} (original)", t.name) else t.name, t.id == cur) { ctl.setAudioTrack(if (t.original) null else t.id) } }
        }
        return trackChoices(androidx.media3.common.C.TRACK_TYPE_AUDIO, off = false)
    }

    private fun trackChoices(type: Int, off: Boolean): List<Choice> {
        val pl = ctl.player
        val disabled = type in pl.trackSelectionParameters.disabledTrackTypes
        val out = mutableListOf<Choice>()
        if (off) out += Choice(tr("Off"), disabled || pl.currentTracks.groups.none { it.type == type && it.isSelected }) {
            pl.trackSelectionParameters = pl.trackSelectionParameters.buildUpon().setTrackTypeDisabled(type, true).build() }
        for (g in pl.currentTracks.groups) {
            if (g.type != type) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val name = f.label ?: f.language?.let { java.util.Locale.forLanguageTag(it).displayName } ?: tr("Track {0}", out.size + if (off) 0 else 1)
                out += Choice(name, !disabled && g.isTrackSelected(i)) {
                    pl.trackSelectionParameters = pl.trackSelectionParameters.buildUpon().setTrackTypeDisabled(type, false)
                        .setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                }
            }
        }
        return out
    }

    private fun pickSpeed() {
        val all = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        val cur = ctl.player.playbackParameters.speed
        pick(tr("Playback speed"), all.map { sp -> Choice(speedText(sp), sp == cur) { ctl.player.setPlaybackSpeed(sp) } })
    }

    private fun pickHeight() {
        val avail = ctl.video?.video?.map { it.height }?.distinct()?.sortedDescending().orEmpty()
        val hs = avail.ifEmpty { listOf(1080, 720, 480, 360, 240, 144) }
        val fps = { h: Int -> if (ctl.video?.video?.any { it.height == h && it.fps > 30 } == true) "p60" else "p" }
        val mob = ctl.mobile
        ThemedDialog(this).setTitle(if (mob) tr("Maximum resolution on mobile data") else tr("Maximum resolution on Wi-Fi"))
            .setSingleChoiceItems(hs.map { "$it${fps(it)}" }.toTypedArray(), hs.indexOf(app.prefs.maxHeight(mob))) { d, i ->
            d.dismiss(); if (mob) app.prefs.maxHeightMobile = hs[i] else app.prefs.maxHeight = hs[i]; ctl.choose(app.prefs.codec)
        }.show()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) { menu(); return true }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) { next(); return true }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) { previous(); return true }
        return super.onKeyDown(keyCode, event)
    }

    // ---------------------------------------------------------------- picture-in-picture (phones; a setting elsewhere)

    private fun inPip() = Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode

    private fun canPip() = Build.VERSION.SDK_INT >= 26 && app.prefs.pip && ::ctl.isInitialized && ctl.player.playWhenReady &&
        packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)

    /** Back (and the back arrow): a playing video shrinks to a floating window over the app, like YouTube; otherwise the player closes. */
    private fun leave() { if (canPip() && runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)) return; finish() }

    private fun pipParams(): PictureInPictureParams {
        val f = ctl.player.videoSize
        val ratio = if (f.width > 0 && f.height > 0) (f.width.toFloat() / f.height).coerceIn(0.42f, 2.39f) else 16 / 9f
        val playing = ctl.player.playWhenReady
        fun action(op: String, icon: Int, title: String, code: Int) = android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this, icon), title, title,
            android.app.PendingIntent.getBroadcast(this, code, Intent(PIP_ACTION).setPackage(packageName).putExtra("op", op),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT))
        return PictureInPictureParams.Builder().setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
            // Android shows at most three buttons: sound only (closes the window, the sound goes on in the background), play/pause, next
            .setActions(listOf(action("audio", R.drawable.ic_headphones, tr("Sound only"), 1),
                if (playing) action("pause", R.drawable.ic_pause, tr("Pause"), 2) else action("play", R.drawable.ic_play, tr("Play"), 2),
                action("next", R.drawable.ic_next, tr("Next"), 3)))
            .apply { if (Build.VERSION.SDK_INT >= 31) { setAutoEnterEnabled(app.prefs.pip && playing); setSeamlessResizeEnabled(true) } }
            .build()
    }

    /** Keeps the floating window's play/pause button (and Android 12+ auto-enter on Home) in step with the player. */
    private fun updatePip() {
        if (Build.VERSION.SDK_INT < 26 || !::ctl.isInitialized) return
        if (inPip() || Build.VERSION.SDK_INT >= 31) runCatching { setPictureInPictureParams(pipParams()) }
    }

    private val pipReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!::ctl.isInitialized) return
            when (i.getStringExtra("op")) { "audio" -> audioOnly(); "prev" -> previous(); "next" -> next(); "play" -> ctl.player.play(); "pause" -> ctl.player.pause() }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && canPip()) runCatching { enterPictureInPictureMode(pipParams()) }   // 12+: auto-enter from the params
    }

    override fun onPictureInPictureModeChanged(pip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(pip, newConfig)
        playerView.useController = !pip
        if (pip) { topBar.visibility = View.GONE; status.visibility = View.GONE; stats.visibility = View.GONE; seekHint.visibility = View.GONE }
        else if (!audioOnly && lifecycle.currentState == androidx.lifecycle.Lifecycle.State.CREATED) {   // the floating window was closed (not opened back up)
            pipClosed = true
            if (handedOff) bgMusic.connect { c -> if (c.currentMediaItem?.mediaId == item.id) { c.stop(); c.clearMediaItems() } }
            ctl.player.pause(); finish()
        }
    }

    // ---------------------------------------------------------------- background play: the sound moves to the music service and back

    private val bgMusic by lazy { io.github.dhiegosilva.yourtube.music.MusicClient(this) }
    private var handedOff = false
    private var pipClosed = false

    private var audioOnly = false

    /** The floating window's "sound only": the video closes and its sound goes on in the music service (notification, lock screen, car). */
    private fun audioOnly() {
        if (item.isLocal || ctl.video?.live == true) { Toast.makeText(this, tr("Not for live streams and local files"), Toast.LENGTH_SHORT).show(); return }
        audioOnly = true
        handOff()
        // close only once the music service plays: until then this screen's connection is what keeps the service alive
        bgMusic.connect { c ->
            if (c.isPlaying) { finish(); return@connect }
            val giveUp = Runnable { if (!isFinishing) finish() }
            c.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) { if (playing) { c.removeListener(this); playerView.removeCallbacks(giveUp); if (!isFinishing) finish() } }
            })
            playerView.postDelayed(giveUp, 10_000)
        }
    }

    private fun ctlStop() { if (::ctl.isInitialized) ctl.player.pause() }

    private fun handOff() {
        val p = ctl.player
        val pos = p.currentPosition
        p.pause(); handedOff = true
        bgMusic.play(listOf(item), 0, startMs = pos, background = true)
    }

    /** Back in the player: the video continues where the sound got to. */
    private fun takeBack() {
        handedOff = false
        bgMusic.connect { c ->
            if (c.currentMediaItem?.mediaId != item.id) return@connect
            val pos = c.currentPosition; val playing = c.playWhenReady
            c.stop(); c.clearMediaItems()
            ctl.player.seekTo(pos); ctl.player.playWhenReady = playing
        }
    }

    /** What a phone remote controls while this player is on screen (car side). */
    private val target = object : VideoTarget {
        override val item get() = this@PlayerActivity.item
        override val queue get() = this@PlayerActivity.queue
        override val player: Player get() = ctl.player
        override fun next() = this@PlayerActivity.next()
        override fun previous() = this@PlayerActivity.previous()
        override fun open(v: VideoItem, list: List<VideoItem>) { this@PlayerActivity.queue = list.takeIf { l -> l.any { it.id == v.id } } ?: listOf(v); back.clear(); switchTo(v) }
        override fun close() = finish()
    }

    /** singleTop: a video sent while this player is already on top (a phone remote, a link) replaces the current one. */
    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        val id = i.getStringExtra("id") ?: return
        if (!::ctl.isInitialized) return
        val v = VideoItem(id, i.getStringExtra("t").orEmpty(), i.getStringExtra("c").orEmpty(), i.getStringExtra("ci"), i.getStringExtra("th"), i.getLongExtra("d", 0))
        queue = pendingQueue.takeIf { l -> l.any { it.id == id } } ?: listOf(v); pendingQueue = emptyList()
        back.clear(); switchTo(v)
    }

    override fun onStart() { super.onStart(); if (::ctl.isInitialized) { RemoteHub.video = target; if (handedOff) takeBack() } }
    override fun onPause() { super.onPause(); saveResume() }
    override fun onStop() {
        super.onStop()
        if (RemoteHub.video === target) RemoteHub.video = null
        if (!::ctl.isInitialized) return
        val p = ctl.player
        // Home, another app, screen off (also with the floating window): keep the sound, unless the player is closing
        if (!isFinishing && !pipClosed && app.prefs.backgroundPlay && p.playWhenReady && !item.isLocal && ctl.video?.live != true) handOff()
        else p.playWhenReady = false
    }
    override fun onDestroy() {
        if (current?.get() === this) current = null
        runCatching { unregisterReceiver(pipReceiver) }
        if (::ctl.isInitialized) { stats.removeCallbacks(tick); ctl.release() }
        bgMusic.release()
        super.onDestroy()
    }

    companion object {
        /** Handed over in memory (lists like the liked videos are too big for an Intent); lost only if the process dies. */
        private var pendingQueue: List<VideoItem> = emptyList()
        private var current: java.lang.ref.WeakReference<PlayerActivity>? = null
        private const val PIP_ACTION = "io.github.dhiegosilva.yourtube.PIP"

        fun start(c: Context, v: VideoItem, list: List<VideoItem> = emptyList()) = c.startActivity(intent(c, v, list))

        fun intent(c: Context, v: VideoItem, list: List<VideoItem> = emptyList()): Intent { pendingQueue = list
            return Intent(c, PlayerActivity::class.java)
                .putExtra("id", v.id).putExtra("t", v.title).putExtra("c", v.channel).putExtra("ci", v.channelId).putExtra("th", v.thumb).putExtra("d", v.durationSec) }
    }
}
