package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.tr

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
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import io.github.dhiegosilva.namitube.App
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.yt.SbAction
import io.github.dhiegosilva.namitube.yt.Segment
import io.github.dhiegosilva.namitube.player.Plan
import io.github.dhiegosilva.namitube.player.PlayerController
import io.github.dhiegosilva.namitube.remote.RemoteHub
import io.github.dhiegosilva.namitube.remote.VideoTarget
import io.github.dhiegosilva.namitube.yt.VideoItem

@UnstableApi
class PlayerActivity : AppCompatActivity(), FeedHost {
    private val app get() = application as App
    private lateinit var ctl: PlayerController
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var title: TextView
    private lateinit var item: VideoItem
    /** The list the video was opened from (next/previous walk it); related videos continue after its end. */
    private var queue: List<VideoItem> = emptyList()
    private val back = ArrayDeque<VideoItem>()     // videos played before in this player, for "previous"
    private lateinit var playerView: PlayerView
    private lateinit var topBar: View
    private lateinit var seekHint: TextView
    /** Portrait: the video on top, the watch page below (title, channel, more from the channel, up next); landscape: the video alone. */
    private lateinit var stage: FrameLayout
    private lateinit var details: RecyclerView
    private val feed by lazy { FeedAdapter(this) }
    private lateinit var autoBtn: ImageView
    private lateinit var upNext: LinearLayout
    /** The channel's uploads, for "Same channel" autoplay and the "More from" shelf (channel id -> list). */
    private var uploads: Pair<String, List<VideoItem>>? = null
    private var uploadsJob: Job? = null
    private val hide = Runnable { status.visibility = View.GONE }
    private val tick = object : Runnable {
        override fun run() {
            if (app.prefs.showStats && !inPip()) { stats.visibility = View.VISIBLE; stats.text = ctl.stats() } else if (stats.visibility != View.GONE) stats.visibility = View.GONE
            stats.postDelayed(this, 1000)
        }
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
        stage = root
        val pv = (layoutInflater.inflate(Icons.playerLayout(), null) as PlayerView).apply {
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS); controllerShowTimeoutMs = 4000; keepScreenOn = true
            // no seek buttons: double tap on either side does that
            setShowRewindButton(false); setShowFastForwardButton(false)
            setShowNextButton(true); setShowPreviousButton(true); setShowShuffleButton(false); setShowSubtitleButton(false); setShowVrButton(false)
            // phones: the fullscreen button turns the video to landscape (and back), also when auto-rotate is off
            if (resources.configuration.smallestScreenWidthDp < 600) setFullscreenButtonClickListener { full ->
                // Media3 also reports the state applyLayout() sets after a rotation: only a change of it is a tap
                if (full == (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)) return@setFullscreenButtonClickListener
                setFull(full)
            }
        }
        playerView = pv
        // speed, captions and audio live in the menu at the top right; Media3's own gear would only repeat them
        pv.findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.visibility = View.GONE
        Themes.controls(pv, onVideo = true)
        // the player's chrome keeps the system font (a theme's display font often has no digits)
        for (id in listOf(androidx.media3.ui.R.id.exo_position, androidx.media3.ui.R.id.exo_duration)) pv.findViewById<TextView>(id)?.apply { typeface = android.graphics.Typeface.DEFAULT; textSize = 13f; setTextColor(Color.WHITE) }
        pv.findViewById<TextView>(androidx.media3.ui.R.id.exo_position)?.typeface = android.graphics.Typeface.DEFAULT_BOLD
        root.addView(pv, FrameLayout.LayoutParams(-1, -1))

        // top bar: back, title and channel, autoplay and the menu button; shown and hidden together with the player controls
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(4), dp(12), dp(16))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xcc000000.toInt(), 0x00000000))
        }
        top.addView(ImageView(this).apply { setImageDrawable(tinted(R.drawable.ic_back, Color.WHITE)); scaleType = ImageView.ScaleType.CENTER; background = selectable(); contentDescription = tr("Back"); setOnClickListener { leave() } }, LinearLayout.LayoutParams(dp(52), dp(52)))
        title = text(17f, Color.WHITE, lines = 2).apply { setPadding(dp(8), 0, dp(12), 0) }
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        // the menu button (quality, speed, captions, audio, stats): just the gear; codec and resolution are in the stats overlay
        val gear = ImageView(this).apply { setImageDrawable(tinted(R.drawable.ic_settings, Color.WHITE)); scaleType = ImageView.ScaleType.CENTER; background = selectable(); contentDescription = tr("Settings"); setOnClickListener { menu() } }
        // autoplay, like YouTube's switch at the top of the player: off, YouTube's suggestions, or the channel's next video
        autoBtn = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER; background = selectable(); setOnClickListener { pickAutoplay() } }
        top.addView(autoBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(4) })
        showAutoplay()
        top.addView(gear, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        topBar = top
        pv.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            top.visibility = if (inPip()) View.GONE else v
        })
        showTitle()

        status = text(14f, Color.WHITE, lines = 3).apply { setPadding(dp(14), dp(8), dp(14), dp(8)); background = rounded(0xcc000000.toInt(), dp(8)); visibility = View.GONE }
        root.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(72) })
        stats = text(12f, Color.parseColor("#9fff9f"), lines = 4).apply { typeface = android.graphics.Typeface.MONOSPACE; setPadding(dp(10), dp(6), dp(10), dp(6)); setBackgroundColor(0x99000000.toInt()); visibility = View.GONE }
        root.addView(stats, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { bottomMargin = dp(84); leftMargin = dp(8) })
        seekHint = text(20f, Color.WHITE).apply { typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(dp(22), dp(14), dp(22), dp(14)); background = rounded(0x88000000.toInt(), dp(30)); visibility = View.GONE }
        root.addView(seekHint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.START).apply { setMargins(dp(48), 0, dp(48), 0) })
        upNext = upNextCard()
        root.addView(upNext, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        // SponsorBlock: "Skip sponsor" while inside a segment that asks, "Skipped sponsor · Undo" after an automatic skip
        sbChip = text(14f, Color.WHITE).apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(dp(14), dp(9), dp(14), dp(9)); background = rounded(0xE6202020.toInt(), dp(20)); foreground = selectable()
            isClickable = true; isFocusable = true; visibility = View.GONE; compoundDrawablePadding = dp(8)
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, tinted(R.drawable.ic_skip, Color.WHITE), null)
            setOnClickListener { sbClick?.invoke() }
        }
        root.addView(sbChip, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { rightMargin = dp(12); bottomMargin = dp(56) })
        details = RecyclerView(this).apply {
            setBackgroundColor(col(R.color.bg)); itemAnimator = null; clipToPadding = false; setPadding(0, 0, 0, dp(24))
            val lm = GridLayoutManager(this@PlayerActivity, span())
            lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() { override fun getSpanSize(p: Int) = if (feed.fullWidth(p)) lm.spanCount else 1 }
            layoutManager = lm; adapter = feed
        }
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }   // see-through: the hint behind it shows while the video is dragged down
        page.addView(root, LinearLayout.LayoutParams(-1, -1))
        page.addView(details, LinearLayout.LayoutParams(-1, 0, 1f))
        // behind the page: what a drag down on the video will do when let go (see drag())
        dragHint = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER; alpha = 0f; compoundDrawablePadding = dp(6)
            setPadding(dp(16), dp(10), dp(16), dp(10)); background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(0x33ffffff) }
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(dragHint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(28) })
            addView(page, FrameLayout.LayoutParams(-1, -1))
        })

        ctl = PlayerController(this, app.resolver, app.prefs, app.caps,
            onStatus = { status.text = it; status.visibility = View.VISIBLE; status.removeCallbacks(hide); status.postDelayed(hide, 4000) },
            onFailed = { status.text = it; status.visibility = View.VISIBLE; status.removeCallbacks(hide); status.postDelayed(hide, 8000); Toast.makeText(this, it, Toast.LENGTH_LONG).show() },
            onResolved = { v ->
                // links, deep links and lists without duration: complete the history entry from the extracted video
                item = item.copy(title = item.title.ifEmpty { v.title }, channel = item.channel.ifEmpty { v.channel }, channelId = item.channelId ?: v.channelId,
                    published = if (item.published > 0) item.published else v.published, thumb = item.thumb ?: v.thumb, durationSec = if (item.durationSec > 0) item.durationSec else v.durationSec)
                if (!v.live) app.prefs.addHistory(item)
                showTitle()
                fillDetails(); loadUploads(); loadReaction()
            })
        ctl.player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) { if (::zoom.isInitialized) zoom.reset() }
            /** A notice (a failed try, "link expired") has done its job once the picture runs: it goes away at once. */
            override fun onIsPlayingChanged(playing: Boolean) { if (playing && status.visibility == View.VISIBLE) { status.removeCallbacks(hide); status.postDelayed(hide, 1500) } }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) { app.prefs.setResume(item.id, 0, 0); ended() } }
            override fun onEvents(player: Player, events: Player.Events) {
                RemoteHub.changed()
                if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) || events.contains(Player.EVENT_VIDEO_SIZE_CHANGED)) updatePip()
                if (events.contains(Player.EVENT_VIDEO_SIZE_CHANGED)) applyLayout()
                if (events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) sbMarks()
            }
        })
        loadSegments()
        playerView.postDelayed(sbTick, 500)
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
        applyLayout(); fillDetails()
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

    /** Double tap on the left / right half seeks back / forward; more taps right after keep seeking; a single tap shows or hides the controls; a drag down minimizes (see drag()), a swipe up on a phone goes full screen. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private lateinit var zoom: VideoZoom

    /** A short word in the middle of the picture. */
    private fun flash(text: String) {
        seekHint.text = text
        seekHint.layoutParams = (seekHint.layoutParams as FrameLayout.LayoutParams).apply { gravity = Gravity.CENTER }
        seekHint.visibility = View.VISIBLE
        seekHint.removeCallbacks(jumpHide); seekHint.postDelayed(jumpHide, 900)
    }

    private fun doubleTap(pv: PlayerView) {
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        val window = android.view.ViewConfiguration.getDoubleTapTimeout().toLong()
        var seekUntil = 0L; var lastUp = 0L; var downX = 0f; var downY = 0f
        var vt: android.view.VelocityTracker? = null
        var pinched = false; var lastX = 0f; var lastY = 0f
        zoom = VideoZoom(this, pv, { !watchPage() && !inPip() }, ::flash) { if (phone()) setFull(true) }
        val single = Runnable { if (pv.isControllerFullyVisible) pv.hideController() else pv.showController() }
        // all events are consumed here, so PlayerView's own tap handling never toggles the controller a second time
        pv.setOnTouchListener { _, e ->
            if (inPip()) return@setOnTouchListener false
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) pinched = false
            // two fingers zoom; the finger left over after them is no tap, drag or pan
            if (zoom.touch(e)) { pinched = true; if (dragging) dragEnd(false); pv.removeCallbacks(single); return@setOnTouchListener true }
            if (pinched) return@setOnTouchListener true
            // raw coordinates: the page (and the video in it) moves under the finger while dragged
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; lastX = e.rawX; lastY = e.rawY; vt?.recycle(); vt = android.view.VelocityTracker.obtain().apply { addMovement(e) } }
                android.view.MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    // a zoomed picture: one finger moves it
                    if (zoom.zoomed) { if (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) { pv.removeCallbacks(single); zoom.pan(e.rawX - lastX, e.rawY - lastY) }; lastX = e.rawX; lastY = e.rawY; return@setOnTouchListener true }
                    // a drag down: the video follows the finger and shrinks, and the hint behind it says what letting go does
                    if (!dragging && dy > slop * 2 && dy > 2 * kotlin.math.abs(dx)) { dragging = true; pv.removeCallbacks(single); pv.hideController(); dragStart() }
                    if (dragging) drag(dy - slop * 2)
                }
                android.view.MotionEvent.ACTION_CANCEL -> { if (dragging) dragEnd(false); vt?.recycle(); vt = null }
                android.view.MotionEvent.ACTION_UP -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    val tap = e.eventTime - e.downTime < 300 && kotlin.math.abs(dx) < slop && kotlin.math.abs(dy) < slop
                    vt?.addMovement(e); vt?.computeCurrentVelocity(1000); val vy = vt?.yVelocity ?: 0f; vt?.recycle(); vt = null
                    if (dragging) dragEnd(dragPast || vy > dp(1200))   // far enough, or flicked down
                    // a quick swipe up on a phone's watch page: full screen (as in YouTube)
                    else if (!tap && dy < -dp(90) && -dy > 2 * kotlin.math.abs(dx) && e.eventTime - e.downTime < 700 && phone() && watchPage()) { pv.removeCallbacks(single); setFull(true) }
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

    // ---------------------------------------------------------------- drag down to minimize (or to leave full screen on a phone)

    private lateinit var page: LinearLayout
    private lateinit var dragHint: TextView
    private var dragging = false
    private var dragPast = false
    private var orient: android.view.OrientationEventListener? = null

    private fun phone() = resources.configuration.smallestScreenWidthDp < 600
    /** On a phone in landscape the drag goes back to the watch page; elsewhere (watch page, car unit, tablet) it minimizes. */
    private fun dragExitsFull() = phone() && !watchPage()

    private fun dragStart() {
        dragPast = false
        val full = dragExitsFull()
        dragHint.text = if (full) tr("Exit full screen") else if (canPip()) tr("Minimize") else tr("Close")
        dragHint.setCompoundDrawablesRelativeWithIntrinsicBounds(tinted(if (full) R.drawable.ic_fullscreen_exit else if (canPip()) R.drawable.ic_expand_more else R.drawable.ic_close, Color.WHITE), null, null, null)
        stage.animate().cancel(); details.animate().cancel()
        // only the video follows the finger (the page below it fades out), on top of the page while it moves; it shrinks towards the
        // middle of the top edge in full screen, towards its bottom edge (where a mini player would be) on the watch page
        stage.translationZ = dp(4).toFloat()
        stage.pivotX = stage.width / 2f; stage.pivotY = if (full) 0f else stage.height.toFloat()
    }

    private fun drag(dy: Float) {
        val h = page.height.coerceAtLeast(1)
        val p = (dy / (h * 0.5f)).coerceIn(0f, 1f)
        stage.translationY = dy.coerceAtLeast(0f) * (if (dragExitsFull()) 0.6f else 0.35f)
        stage.scaleX = 1f - 0.35f * p; stage.scaleY = stage.scaleX
        stage.alpha = 1f - 0.3f * p
        details.alpha = 1f - (p * 3f).coerceAtMost(1f)
        dragHint.alpha = (p * 3f).coerceAtMost(1f)
        val past = dy > minOf(h * 0.22f, dp(160).toFloat())
        if (past != dragPast) {   // a tick when letting go would act, and when it no longer would
            dragPast = past
            page.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            dragHint.setTypeface(null, if (past) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            dragHint.background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(if (past) col(R.color.accent) else 0x33ffffff) }
        }
    }

    private fun dragReset(animate: Boolean) {
        dragging = false
        dragHint.animate().alpha(0f).setDuration(if (animate) 150 else 0).start()
        if (animate) {
            stage.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(200).setInterpolator(android.view.animation.DecelerateInterpolator()).withEndAction { stage.translationZ = 0f }.start()
            details.animate().alpha(1f).setDuration(200).start()
        } else {
            stage.animate().cancel(); details.animate().cancel()
            stage.translationY = 0f; stage.scaleX = 1f; stage.scaleY = 1f; stage.alpha = 1f; stage.translationZ = 0f; details.alpha = 1f
        }
    }

    private fun dragEnd(act: Boolean) {
        if (!act) { dragReset(true); return }
        when {
            dragExitsFull() -> { dragReset(true); setFull(false) }
            // the window takes a picture of the page: back to its full size first
            canPip() -> { dragReset(false); if (!runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)) finish() }
            else -> { dragging = false; stage.animate().translationY(page.height.toFloat()).alpha(0f).setDuration(180).withEndAction { finish() }.start() }
        }
    }

    /**
     * Phones: full screen is landscape and the watch page portrait, also with auto-rotate off. With auto-rotate on the lock lifts
     * once the phone is held that way, so turning it later rotates as usual (as in YouTube) instead of snapping back.
     */
    private fun setFull(full: Boolean) {
        orient?.disable(); orient = null
        requestedOrientation = if (full) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) != 1) return
        orient = object : android.view.OrientationEventListener(this) {
            override fun onOrientationChanged(deg: Int) {
                if (deg == ORIENTATION_UNKNOWN) return
                val held = if (full) deg in 60..120 || deg in 240..300 else deg < 30 || deg > 330
                if (held) { disable(); orient = null; requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            }
        }.also { if (it.canDetectOrientation()) it.enable() else orient = null }
    }

    // ---------------------------------------------------------------- SponsorBlock

    private lateinit var sbChip: TextView
    private var sbSegs: List<Segment> = emptyList()
    private val sbIgnored = HashSet<String>()      // segments the user undid: not skipped again in this video
    private var sbJob: Job? = null
    private var sbClick: (() -> Unit)? = null
    private var sbShown: String? = null            // the segment the "Skip" chip is for; null when it is an "Undo" chip or nothing

    private fun loadSegments() {
        sbJob?.cancel(); sbSegs = emptyList(); sbIgnored.clear(); sbHide()
        sbMarks()
        if (!app.prefs.sponsorBlock || item.isLocal) return
        val id = item.id
        sbJob = lifecycleScope.launch {
            val l = app.sponsor.segments(id)
            if (id != item.id) return@launch
            sbSegs = l.filter { app.prefs.sbAction(it.category) != SbAction.OFF }
            sbMarks()
        }
    }

    /** The segments on the progress bar, once the length is known. */
    private fun sbMarks() {
        val bar = playerView.findViewById<SegmentBar>(R.id.yt_segments) ?: return
        val d = if (::ctl.isInitialized) ctl.player.duration else C.TIME_UNSET
        bar.set(sbSegs, if (d > 0) d else 0)
    }

    private fun sbHide() { sbChip.removeCallbacks(sbHideChip); sbChip.visibility = View.GONE; sbShown = null; sbClick = null }
    private val sbHideChip = Runnable { sbHide() }

    private val sbTick = object : Runnable {
        override fun run() {
            runCatching { sbCheck() }
            playerView.postDelayed(this, 250)
        }
    }

    private fun sbCheck() {
        if (!::ctl.isInitialized || sbSegs.isEmpty()) return
        val p = ctl.player
        if (!p.isPlaying) return
        val pos = p.currentPosition
        val s = sbSegs.firstOrNull { it.covers(pos) && it.uuid !in sbIgnored }
        if (s == null) { if (sbShown != null) sbHide(); return }
        when (app.prefs.sbAction(s.category)) {
            SbAction.SKIP -> {
                val d = p.duration
                android.util.Log.i("NamiTube", "SponsorBlock skip ${s.category.api} ${s.startMs}-${s.endMs} at $pos")
                p.seekTo(if (d > 0) s.endMs.coerceAtMost(d) else s.endMs)
                if (!inPip()) sbOffer(tr("Skipped {0}", s.category.short), null) { sbIgnored += s.uuid; android.util.Log.i("NamiTube", "SponsorBlock undo ${s.category.api}"); p.seekTo(s.startMs); sbHide() }
            }
            SbAction.ASK -> if (!inPip() && sbShown != s.uuid) sbOffer(tr("Skip {0}", s.category.short), s.uuid) {
                val d = p.duration; android.util.Log.i("NamiTube", "SponsorBlock button ${s.category.api} ${s.startMs}-${s.endMs} at ${p.currentPosition}"); p.seekTo(if (d > 0) s.endMs.coerceAtMost(d) else s.endMs); sbHide()
            }
            SbAction.OFF -> {}
        }
    }

    /** [uuid] != null: stays while the segment lasts; null: a message with Undo for 5 s. */
    private fun sbOffer(text: String, uuid: String?, onClick: () -> Unit) {
        sbChip.removeCallbacks(sbHideChip)
        sbChip.text = if (uuid == null) "$text · ${tr("Undo")}" else text
        sbChip.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, if (uuid == null) null else tinted(R.drawable.ic_skip, Color.WHITE), null)
        sbChip.visibility = View.VISIBLE; sbShown = uuid; sbClick = onClick
        if (uuid == null) sbChip.postDelayed(sbHideChip, 5000)
    }

    private fun remember(v: VideoItem) {
        if (v.isLocal) app.prefs.addLocalHistory(v) else if (v.title.isNotEmpty()) app.prefs.addHistory(v)
    }

    private fun playItem(startMs: Long) {
        io.github.dhiegosilva.namitube.music.MusicService.setAsideForVideo()
        if (item.isLocal) { ctl.play(item.id, startMs, Plan.File(item.localUri)); return }
        val dl = app.downloads.done(item.id, true)
        val local = dl?.let { e -> if (e.videoFile != null && e.audioFile != null && java.io.File(e.videoFile!!).exists()) Plan.Local(e.videoFile!!, e.audioFile!!, e.label) else null }
        ctl.play(item.id, startMs, local)
    }

    private fun switchTo(v: VideoItem) {
        cancelUpNext()
        saveResume()
        item = v
        remember(v)
        showTitle()
        playItem(app.prefs.resumeMs(v.id))
        loadSegments()
        fillDetails(); details.scrollToPosition(0)
    }

    /** The next button: next in the list it was opened from, else what autoplay would pick (YouTube's suggestions when autoplay is off). */
    private fun next() {
        lifecycleScope.launch {
            val n = nextItem(manual = true)
            if (n == null) { Toast.makeText(this@PlayerActivity, tr("Nothing to play next yet"), Toast.LENGTH_SHORT).show(); return@launch }
            go(n)
        }
    }

    private fun go(n: VideoItem) {
        val i = queue.indexOfFirst { it.id == item.id }
        if (queue.none { it.id == n.id }) queue = queue.take(i + 1) + n + queue.drop(i + 1)
        back.addLast(item); switchTo(n)
    }

    private suspend fun nextItem(manual: Boolean): VideoItem? {
        val i = queue.indexOfFirst { it.id == item.id }
        queue.getOrNull(i + 1)?.let { return it }
        if (item.isLocal) return null
        val mode = app.prefs.videoAutoplay.let { if (it == "off" && manual) "related" else it }
        if (mode == "off") return null
        val seen = back.map { it.id }.toSet() + item.id
        val related = ctl.video?.related.orEmpty().filter { !it.live && it.id !in seen }
        if (mode != "channel") return related.firstOrNull()
        // same channel: the upload after this one in the channel's list (older), videos not watched yet first; then the channel's
        // videos among YouTube's suggestions
        val ch = item.channelId ?: ctl.video?.channelId ?: return related.firstOrNull()
        val l = channelUploads(ch).filter { !it.live && !it.short && it.id !in seen }
        val all = channelUploads(ch)
        val at = all.indexOfFirst { it.id == item.id }
        val after = if (at >= 0) all.drop(at + 1).filter { x -> l.any { it.id == x.id } } else l
        val watched = app.prefs.history().map { it.id }.toSet()
        return after.firstOrNull { it.id !in watched } ?: after.firstOrNull() ?: l.firstOrNull { it.id !in watched }
            ?: related.firstOrNull { it.channelId == ch } ?: if (manual) related.firstOrNull() else null
    }

    private suspend fun channelUploads(ch: String): List<VideoItem> {
        uploads?.takeIf { it.first == ch }?.let { return it.second }
        val l = runCatching { app.resolver.channel(ch, item.channel).items }.getOrDefault(emptyList())
        if (l.isNotEmpty()) uploads = ch to l
        return l
    }

    /** Loads the channel's uploads in the background (the "More from" shelf, and autoplay that stays in the channel). */
    private fun loadUploads() {
        val ch = item.channelId ?: ctl.video?.channelId ?: return
        if (item.isLocal || uploads?.first == ch || uploadsJob?.isActive == true) return
        uploadsJob = lifecycleScope.launch { channelUploads(ch); fillDetails() }
    }

    // ---------------------------------------------------------------- autoplay: the switch, and "Up next" when a video ends

    private fun autoplayLabel(m: String = app.prefs.videoAutoplay) = when (m) { "off" -> tr("Off"); "related" -> tr("Suggested videos"); else -> tr("Same channel") }

    private fun showAutoplay() {
        val on = app.prefs.videoAutoplay != "off"
        autoBtn.setImageDrawable(tinted(R.drawable.ic_autoplay, Color.WHITE)); autoBtn.imageAlpha = if (on) 255 else 110
        autoBtn.contentDescription = tr("Autoplay: {0}", autoplayLabel())
    }

    private fun pickAutoplay() {
        val modes = listOf("channel", "related", "off")
        Menus.choose(this, tr("Autoplay"), modes, app.prefs.videoAutoplay, { m -> when (m) { "channel" -> tr("Same channel\nThe channel's next video"); "related" -> tr("Suggested videos\nWhat YouTube suggests next"); else -> tr("Off") } }) {
            app.prefs.videoAutoplay = it; showAutoplay(); fillDetails()
        }
    }

    private var countdown = 0
    private var pending: VideoItem? = null
    private lateinit var upTitle: TextView
    private lateinit var upCount: TextView
    private val countTick = object : Runnable {
        override fun run() {
            if (countdown <= 0) { pending?.let { cancelUpNext(); go(it) }; return }
            upCount.text = tr("Up next in {0}", countdown); countdown--; upNext.postDelayed(this, 1000)
        }
    }

    private fun upNextCard() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; visibility = View.GONE
        setPadding(dp(20), dp(14), dp(20), dp(14)); background = rounded(0xdd101010.toInt(), dp(14))
        upCount = text(14f, 0xffcccccc.toInt()).apply { typeface = android.graphics.Typeface.DEFAULT_BOLD }
        upTitle = text(16f, Color.WHITE, lines = 2).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(12)); maxWidth = dp(420) }
        addView(upCount); addView(upTitle)
        val row = LinearLayout(context)
        fun btn(label: String, filled: Boolean, f: () -> Unit) = text(15f, if (filled) Color.BLACK else Color.WHITE).apply {
            text = label; typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setPadding(dp(18), dp(9), dp(18), dp(9))
            background = rounded(if (filled) Color.WHITE else 0x55ffffff, dp(20)); isClickable = true; isFocusable = true; foreground = selectable(); setOnClickListener { f() }
        }.also { row.addView(it, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(6), 0, dp(6), 0) }) }
        btn(tr("Cancel"), false) { cancelUpNext() }
        btn(tr("Play now"), true) { pending?.let { cancelUpNext(); go(it) } }
        addView(row)
    }

    /** A video ended: the next one in the list, or what autoplay picks, after a 5 s countdown (at once in the floating window). */
    private fun ended() {
        lifecycleScope.launch {
            val n = nextItem(manual = false)
            android.util.Log.i("NamiTube", "ended ${item.id}: up next ${n?.id} (autoplay ${app.prefs.videoAutoplay})")
            if (n == null || ctl.player.playbackState != Player.STATE_ENDED) return@launch
            if (inPip()) { go(n); return@launch }
            pending = n; countdown = 5; upTitle.text = n.title; upNext.visibility = View.VISIBLE
            upNext.removeCallbacks(countTick); countTick.run()
        }
    }

    private fun cancelUpNext() { pending = null; upNext.removeCallbacks(countTick); if (::upNext.isInitialized) upNext.visibility = View.GONE }

    // ---------------------------------------------------------------- the watch page (portrait) and full screen (landscape)

    private fun span() = (resources.configuration.screenWidthDp / 300).coerceIn(1, 6)

    private fun watchPage() = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT && !inPip()

    /** Portrait: the video at its own shape (16:9 usually; at most 60 % of the height) and the page below; landscape and the
     *  floating window: the video alone on the whole screen, as before. */
    private fun applyLayout() {
        if (!::details.isInitialized) return
        val watch = watchPage()
        if (::zoom.isInitialized) zoom.reset()
        val ctrl = WindowInsetsControllerCompat(window, window.decorView)
        WindowCompat.setDecorFitsSystemWindows(window, watch)
        if (watch) { ctrl.show(WindowInsetsCompat.Type.systemBars()); @Suppress("DEPRECATION") run { window.statusBarColor = Color.BLACK; window.navigationBarColor = col(R.color.bg) } }
        else ctrl.hide(WindowInsetsCompat.Type.systemBars())
        val lp = stage.layoutParams as LinearLayout.LayoutParams
        if (watch) {
            val w = resources.displayMetrics.widthPixels
            val vs = if (::ctl.isInitialized) ctl.player.videoSize else null
            val ratio = if (vs != null && vs.width > 0 && vs.height > 0) (vs.width * vs.pixelWidthHeightRatio / vs.height).coerceIn(0.56f, 2.4f) else 16 / 9f
            lp.height = minOf((w / ratio).toInt(), (resources.displayMetrics.heightPixels * 0.6f).toInt()); lp.weight = 0f
        } else { lp.height = -1; lp.weight = 1f }
        stage.layoutParams = lp
        details.visibility = if (watch) View.VISIBLE else View.GONE
        title.visibility = if (watch) View.INVISIBLE else View.VISIBLE      // the title is on the page below
        (details.layoutManager as GridLayoutManager).spanCount = span()
        playerView.setFullscreenButtonState(!watch)
        controlsInset(watch)
    }

    /**
     * The time row and the progress bar sit at the bottom edge on the watch page, like YouTube's; in full screen they come up a
     * little (the gesture bar) and in from the sides.
     */
    private fun controlsInset(watch: Boolean) {
        val side = if (watch) 0 else dp(24); val lift = if (watch) 0 else dp(14)
        fun move(id: Int, base: Int, sides: Int = 0, lifted: Int = 0) = playerView.findViewById<View>(id)?.let { v ->
            (v.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.bottomMargin = dp(base) + lifted; lp.leftMargin = sides; lp.rightMargin = sides; v.layoutParams = lp
            }
        }
        move(androidx.media3.ui.R.id.exo_bottom_bar, 4, side, lift)
        move(androidx.media3.ui.R.id.exo_progress, -14, side, lift)
        move(androidx.media3.ui.R.id.exo_minimal_controls, 4, side, lift)
        move(R.id.yt_segments, -14, side, lift)
        (sbChip.layoutParams as FrameLayout.LayoutParams).let { lp -> lp.bottomMargin = dp(if (watch) 56 else 74); lp.rightMargin = dp(12) + side; sbChip.layoutParams = lp }
    }

    /** A dialog or the system took the focus and the status bar came back over the top bar: hide it again in full screen. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::details.isInitialized && !watchPage() && !inPip()) WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyLayout()
    }

    /** The rows under the video: title and info, the channel, actions, more from the channel, and up next. */
    private fun fillDetails() {
        if (!::details.isInitialized) return
        val v = ctl.video?.takeIf { it.id == item.id }
        val rows = mutableListOf<Row>()
        rows += Row.VideoHead(item.title, v?.info?.ifEmpty { null } ?: item.info, v?.description.orEmpty(), item.channel, v?.channelThumb,
            v?.subscribers?.let { app.resolver.subscribersText(it) }.orEmpty(), item.channelId?.takeIf { !item.isLocal }?.let { { openChannel() } },
            item.channelId?.takeIf { !item.isLocal && item.channel.isNotEmpty() }?.let { Dialogs.subscription(this, io.github.dhiegosilva.namitube.yt.Channel(it, item.channel, v?.channelThumb)) { fillDetails() } })
        if (item.isLocal) {
            val i = queue.indexOfFirst { it.id == item.id }
            queue.drop(i + 1).takeIf { it.isNotEmpty() }?.let { rows += Row.Header(tr("Up next")); rows += it.map { x -> Row.Video(x) } }
            feed.set(rows); return
        }
        val acts = mutableListOf<Pair<String, () -> Unit>>()
        acts += tr("Save") to { Dialogs.saveToPlaylist(this, item) {} }
        acts += tr("Download") to { downloadMenu(item) }
        if (v?.live != true) acts += tr("Listen (audio only)") to { audioOnly() }
        acts += tr("Share") to { share() }
        val rx = reaction?.takeIf { it.id == item.id }
        fun n(x: Long?) = if (x == null || x < 0) "" else app.resolver.countText(x)
        rows += Row.Actions(acts, Row.Rate(n(rx?.likes).ifEmpty { tr("Like") }, n(rx?.dislikes), rx?.status ?: 0, { rate(1) }, { rate(2) }))
        val ch = item.channelId
        val more = uploads?.takeIf { it.first == ch }?.second?.filter { it.id != item.id && !it.short }.orEmpty()
        if (more.isNotEmpty()) rows += listOf(Row.Header(tr("More from {0}", item.channel), tr("All"), ::openChannel), Row.Shelf(more.take(20)))
        // the list it was opened from (a playlist, a channel…) comes first, then YouTube's suggestions
        val i = queue.indexOfFirst { it.id == item.id }
        val rest = queue.drop(i + 1)
        rows += Row.Header(tr("Up next"), tr("Autoplay: {0}", autoplayLabel())) { pickAutoplay() }
        when {
            rest.isNotEmpty() -> rows += rest.take(50).map { Row.Video(it) }
            v == null -> rows += Row.Loading
        }
        v?.related?.filter { r -> rest.none { it.id == r.id } }?.let { rows += it.map { r -> Row.Video(r) } }
        feed.set(rows)
    }

    private class Reaction(val id: String, val likes: Long, val dislikes: Long, val status: Int)
    private var reaction: Reaction? = null
    private var reactionJob: Job? = null

    /** Like and dislike counts (YouTube's own likes, dislikes from Return YouTube Dislike) and what the account rated the video. */
    private fun loadReaction() {
        val id = item.id
        if (item.isLocal || reaction?.id == id) return
        reactionJob?.cancel()
        reactionJob = lifecycleScope.launch {
            val votes = if (app.prefs.dislikeCount) app.resolver.votes(id) else null
            val status = if (app.auth.signedIn) runCatching { app.api.rating(id) }.getOrDefault(0) else 0
            val own = ctl.video?.takeIf { it.id == id }?.likes?.takeIf { it >= 0 }
            if (item.id == id) { reaction = Reaction(id, own ?: votes?.first ?: -1, votes?.second ?: -1, status); fillDetails() }
        }
    }

    /** Like (1) or dislike (2) tapped; tapping the active one takes the rating back. The counts follow at once, undone when saving fails. */
    private fun rate(kind: Int) {
        if (!app.auth.signedIn) { Toast.makeText(this, tr("Sign in (You tab) to like or dislike videos"), Toast.LENGTH_SHORT).show(); return }
        val id = item.id
        val cur = reaction?.takeIf { it.id == id } ?: Reaction(id, -1, -1, 0)
        val next = if (cur.status == kind) 0 else kind
        var l = cur.likes; var d = cur.dislikes
        if (cur.status == 1 && l > 0) l--; if (cur.status == 2 && d > 0) d--
        if (next == 1 && l >= 0) l++; if (next == 2 && d >= 0) d++
        reaction = Reaction(id, l, d, next); fillDetails()
        lifecycleScope.launch {
            runCatching { app.api.rate(id, next) }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (item.id == id) { reaction = cur; fillDetails() }
                Toast.makeText(this@PlayerActivity, tr("Could not save: {0}", e.message?.take(120)), Toast.LENGTH_LONG).show()
            }
        }
    }

    private var mainAfterPip = false

    /** The channel page in the main screen; the video keeps playing in the floating window (or its sound in the background). */
    private fun openChannel() {
        val ch = item.channelId ?: return
        MainActivity.pendingChannel = io.github.dhiegosilva.namitube.yt.Channel(ch, item.channel)
        if (canPip() && runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)) { mainAfterPip = true; return }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    /** In the floating window the player has a task of its own: the main screen's task is brought back to the front (an
     *  intent from here would start a second main screen inside the floating window). */
    private fun bringMain() {
        val am = getSystemService(android.app.ActivityManager::class.java)
        val main = am.appTasks.firstOrNull { t -> runCatching { t.taskInfo?.let {
            @Suppress("DEPRECATION") val id = if (android.os.Build.VERSION.SDK_INT >= 29) it.taskId else it.id
            it.baseActivity?.className == MainActivity::class.java.name && id != taskId
        } == true }.getOrDefault(false) }
        if (main != null) main.moveToFront() else startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun share() = runCatching {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, item.title)
            .putExtra(Intent.EXTRA_TEXT, "https://youtu.be/${item.id}"), tr("Share")))
    }

    private fun downloadMenu(v: VideoItem) {
        val p = app.prefs
        val opts = listOf(tr("Video ({0}p)", p.dlVideoHeight) to true, tr("Audio only") to false)
        Menus.show(this, tr("Download"), opts.map { (label, video) -> MenuItem(if (video) R.drawable.ic_video else R.drawable.ic_headphones, label) {
            app.downloads.enqueue(listOf(v), video, "manual"); io.github.dhiegosilva.namitube.download.DownloadService.kick(this)
            Toast.makeText(this, if (video) tr("Downloading the video ({0}p)", p.dlVideoHeight) else tr("Downloading the song"), Toast.LENGTH_SHORT).show()
        } }, v.title)
    }

    // FeedHost: the rows on the watch page
    override fun open(v: VideoItem, list: List<VideoItem>, song: Boolean) {
        // a video from the page: it plays here, and the page follows it (like YouTube); Back / previous returns to this one
        queue = listOf(v)
        back.addLast(item); switchTo(v)
    }
    override fun downloaded(id: String) = app.downloads.done(id, false) != null || app.downloads.done(id, true) != null
    override fun progress(id: String) = app.prefs.progress(id)
    override fun actions(v: VideoItem) {
        Menus.show(this, v.title, listOf(
            MenuItem(R.drawable.ic_play_next, tr("Play next")) { val i = queue.indexOfFirst { it.id == item.id }; queue = queue.take(i + 1) + v + queue.drop(i + 1).filter { it.id != v.id }; fillDetails() },
            MenuItem(R.drawable.ic_playlist, tr("Save to playlist")) { Dialogs.saveToPlaylist(this, v) {} },
            MenuItem(R.drawable.ic_download, tr("Download")) { downloadMenu(v) },
        ), v.channel, v.thumb)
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
        val acts = mutableListOf<MenuItem>()
        fun act(icon: Int, label: String, run: () -> Unit) { acts += MenuItem(icon, label, run = run) }
        if (!item.isLocal) {
            act(R.drawable.ic_tune, tr("Prefer: {0}", qualityName(p.dataSaver))) { pickQuality() }
            act(if (ctl.mobile) R.drawable.ic_cellular else R.drawable.ic_wifi, tr("Resolution: up to {0}p on {1}", p.maxHeight(ctl.mobile), if (ctl.mobile) tr("mobile data") else "Wi-Fi")) { pickHeight() }
        }
        act(R.drawable.ic_speed, tr("Playback speed: {0}", speedText(ctl.player.playbackParameters.speed))) { pickSpeed() }
        if (!item.isLocal) act(R.drawable.ic_autoplay, tr("Autoplay: {0}", autoplayLabel())) { pickAutoplay() }
        captionChoices().takeIf { it.size > 1 }?.let { cs -> act(R.drawable.ic_captions, tr("Captions: {0}", cs.firstOrNull { it.on }?.name ?: tr("off"))) { pick(tr("Captions"), cs) } }
        audioChoices().takeIf { it.size > 1 }?.let { cs -> act(R.drawable.ic_language, tr("Audio: {0}", cs.firstOrNull { it.on }?.name ?: "")) { pick(tr("Audio"), cs) } }
        act(R.drawable.ic_stats, tr("Stats overlay: {0}", onOff(p.showStats))) { p.showStats = !p.showStats }
        val head = if (item.isLocal) item.info.ifEmpty { tr("Local file") } else tr("Settings")
        Menus.show(this, head, acts)
    }

    private class Choice(val name: String, val on: Boolean, val apply: () -> Unit)

    private fun pick(title: String, cs: List<Choice>) {
        Menus.choose(this, title, cs, cs.firstOrNull { it.on }, { it.name }) { it.apply() }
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
        Menus.choose(this, if (mob) tr("Maximum resolution on mobile data") else tr("Maximum resolution on Wi-Fi"), hs, app.prefs.maxHeight(mob), { "$it${fps(it)}" }) {
            if (mob) app.prefs.maxHeightMobile = it else app.prefs.maxHeight = it; ctl.replan()
        }
    }

    private fun pickQuality() = pick(tr("Quality or data saving"), listOf(false, true).map { saver ->
        Choice(qualityName(saver) + "\n" + qualityDetail(saver), saver == app.prefs.dataSaver) { app.prefs.dataSaver = saver; ctl.replan() } })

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
        fun action(op: String, icon: Int, title: String, code: Int) = android.app.RemoteAction(android.graphics.drawable.Icon.createWithResource(this, Icons.res(icon)), title, title,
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
        applyLayout()
        if (pip && mainAfterPip) { mainAfterPip = false; bringMain() }
        if (pip) { topBar.visibility = View.GONE; status.visibility = View.GONE; stats.visibility = View.GONE; seekHint.visibility = View.GONE; upNext.visibility = View.GONE }
        else if (!audioOnly && lifecycle.currentState == androidx.lifecycle.Lifecycle.State.CREATED) {   // the floating window was closed (not opened back up)
            pipClosed = true
            if (handedOff) bgMusic.connect { c -> if (c.currentMediaItem?.mediaId == item.id) { c.stop(); c.clearMediaItems() } }
            ctl.player.pause(); finish()
        }
    }

    // ---------------------------------------------------------------- background play: the sound moves to the music service and back

    private val bgMusic by lazy { io.github.dhiegosilva.namitube.music.MusicClient(this) }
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
        bgMusic.play(listOf(item), 0, startMs = pos, background = true, track = ctl.audioTrack.orEmpty())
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
        if (::playerView.isInitialized) playerView.removeCallbacks(sbTick)
        orient?.disable()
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
        private const val PIP_ACTION = "io.github.dhiegosilva.namitube.PIP"

        fun start(c: Context, v: VideoItem, list: List<VideoItem> = emptyList()) = c.startActivity(intent(c, v, list))

        /** Music started playing: a video in its floating window closes (where it stood is kept for "Continue watching"). */
        fun closeFloating() {
            val a = current?.get()?.takeIf { !it.isFinishing && it.inPip() } ?: return
            a.handedOff = false; a.saveResume(); a.ctlStop(); a.finish()
        }

        fun intent(c: Context, v: VideoItem, list: List<VideoItem> = emptyList()): Intent { pendingQueue = list
            return Intent(c, PlayerActivity::class.java)
                .putExtra("id", v.id).putExtra("t", v.title).putExtra("c", v.channel).putExtra("ci", v.channelId).putExtra("th", v.thumb).putExtra("d", v.durationSec) }
    }
}
