package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.tr

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil3.load
import coil3.request.transformations
import io.github.dhiegosilva.namitube.App
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.remote.CarState
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Phone side: what plays in the car, with seek, previous / play-pause / next and the list of what comes next. */
class RemoteActivity : AppCompatActivity() {
    private val app get() = application as App
    private val remote get() = app.remote
    private lateinit var art: ImageView
    private lateinit var title: TextView
    private lateinit var sub: TextView
    private lateinit var seek: SeekBar
    private lateinit var pos: TextView
    private lateinit var dur: TextView
    private lateinit var play: ImageView
    private lateinit var info: TextView
    private lateinit var upNext: LinearLayout
    private lateinit var body: View
    private var dragging = false
    private lateinit var volRow: View
    private lateinit var volBar: SeekBar
    private lateinit var volText: TextView
    private var volDragging = false
    private var volSentAt = 0L
    private var volLevel = -1
    private var shown: CarState? = null
    private val tick = object : Runnable {
        override fun run() { shown?.let { if (!dragging) progress(it) }; seek.postDelayed(this, 500) }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Themes.window(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(4), dp(12), dp(12)) }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = Themes.bar() }
        val ink = Themes.cur.barInk ?: col(R.color.text)
        top.addView(ImageView(this).apply { setImageDrawable(tinted(R.drawable.ic_back, ink)); scaleType = ImageView.ScaleType.CENTER; background = selectable(); contentDescription = tr("Back"); setOnClickListener { finish() } }, LinearLayout.LayoutParams(dp(52), dp(52)))
        top.addView(text(18f, ink, bold = true).apply { text = tr("Playing in {0}", remote.carName) }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(top, LinearLayout.LayoutParams(-1, dp(56)))

        info = text(16f, col(R.color.muted), lines = 6).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(32), dp(16), dp(16)) }
        root.addView(info, LinearLayout.LayoutParams(-1, -2))

        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rounded(col(R.color.card), dp(12)); clipToOutline = true }
        val artBox = FrameLayout(this).apply { setPadding(dp(8), dp(8), dp(8), dp(8)) }
        artBox.addView(RatioBox(this, 9f / 16f, fit = true).apply { addView(art, FrameLayout.LayoutParams(-1, -1)) }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        panel.addView(artBox, LinearLayout.LayoutParams(-1, 0, 1f))
        title = text(21f, bold = true, lines = 2).apply { setPadding(dp(4), dp(8), dp(4), 0) }
        sub = text(15f, col(R.color.muted)).apply { setPadding(dp(4), dp(2), dp(4), dp(8)) }
        panel.addView(title); panel.addView(sub)
        seek = SeekBar(this).apply {
            progressTintList = android.content.res.ColorStateList.valueOf(col(R.color.accent)); thumbTintList = progressTintList
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) pos.text = fmtMs(p.toLong()) }
                override fun onStartTrackingTouch(s: SeekBar) { dragging = true }
                override fun onStopTrackingTouch(s: SeekBar) { dragging = false; command("seek", JSONObject().put("ms", s.progress.toLong())) }
            })
        }
        panel.addView(seek, LinearLayout.LayoutParams(-1, dp(40)))
        val times = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(12), 0) }
        pos = text(13f, col(R.color.text)); dur = text(13f, col(R.color.muted))
        times.addView(pos); times.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)); times.addView(dur)
        panel.addView(times)
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)) }
        fun button(icon: Int, desc: String, size: Int, click: () -> Unit) = ImageView(this).apply {
            setImageDrawable(tinted(icon)); scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(14), dp(14), dp(14), dp(14))
            contentDescription = desc; background = selectable(); isClickable = true; setOnClickListener { click() }
        }.also { controls.addView(it, LinearLayout.LayoutParams(dp(size), dp(size)).apply { setMargins(dp(12), 0, dp(12), 0) }) }
        button(R.drawable.ic_prev, tr("Previous"), 64) { command("prev") }
        play = button(R.drawable.ic_play, tr("Play or pause"), 80) { command("toggle") }
        button(R.drawable.ic_next, tr("Next"), 64) { command("next") }
        panel.addView(controls)
        panel.addView(text(14f, col(R.color.muted), bold = true).apply { text = tr("Up next"); setPadding(dp(4), dp(8), 0, dp(4)) })
        upNext = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(ScrollView(this).apply { addView(upNext) }, LinearLayout.LayoutParams(-1, dp(170)))
        body = panel
        root.addView(panel, LinearLayout.LayoutParams(-1, 0, 1f))

        // the car's volume: buttons, a slider, and this phone's volume keys while this screen is open
        val vol = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, 0); visibility = View.GONE }
        fun volButton(icon: Int, desc: String, d: Int) = ImageView(this).apply {
            setImageDrawable(tinted(icon)); scaleType = ImageView.ScaleType.CENTER; background = selectable(); contentDescription = desc
            isClickable = true; setOnClickListener { stepVolume(d) }
        }.also { vol.addView(it, LinearLayout.LayoutParams(dp(52), dp(52))) }
        volButton(R.drawable.ic_volume_down, tr("Volume down"), -1)
        volBar = SeekBar(this).apply {
            progressTintList = android.content.res.ColorStateList.valueOf(col(R.color.accent)); thumbTintList = progressTintList
            contentDescription = tr("Volume in {0}", remote.carName)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) setVolume(p) }
                override fun onStartTrackingTouch(s: SeekBar) { volDragging = true }
                override fun onStopTrackingTouch(s: SeekBar) { volDragging = false; setVolume(s.progress, force = true) }
            })
        }
        vol.addView(volBar, LinearLayout.LayoutParams(0, dp(48), 1f))
        volButton(R.drawable.ic_volume_up, tr("Volume up"), +1)
        volText = text(14f, col(R.color.muted)).apply { gravity = Gravity.CENTER }
        vol.addView(volText, LinearLayout.LayoutParams(dp(40), -2))
        volRow = vol
        root.addView(vol, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)

        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { remote.state.collect { show(it) } } }
    }

    override fun onStart() { super.onStart(); remote.open(); seek.post(tick) }
    override fun onStop() { seek.removeCallbacks(tick); remote.close(); super.onStop() }

    private fun command(op: String, extra: JSONObject = JSONObject()) = remote.send(op, extra) { err -> err?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() } }

    private fun show(s: CarState?) {
        shown = s
        showVolume(s)
        if (s == null || s.idle) {
            body.visibility = View.GONE; info.visibility = View.VISIBLE
            info.text = when {
                !remote.sending -> tr("Not connected to {0}. Connect again from the remote button on the main screen.", remote.carName)
                s == null -> tr("Looking for {0}…\nBoth devices on the same Wi-Fi or hotspot, NamiTube open on it with “Phone remote” on.", remote.carName)
                else -> tr("Nothing plays in {0} right now.\nPick a video or a song in NamiTube: it starts there.", remote.carName)
            }
            return
        }
        info.visibility = View.GONE; body.visibility = View.VISIBLE
        val it = s.item!!
        title.text = it.title; sub.text = listOf(it.channel, if (s.kind == "music") tr("Music") else tr("Video")).filter { x -> x.isNotEmpty() }.joinToString(" · ")
        if (art.tag != it.id) { art.tag = it.id; art.load(it.thumb ?: "https://i.ytimg.com/vi/${it.id}/hqdefault.jpg") { transformations(Unletterbox) } }
        play.setImageDrawable(tinted(if (s.playing) R.drawable.ic_pause else R.drawable.ic_play))
        seek.max = s.dur.coerceAtLeast(1).toInt(); dur.text = fmtMs(s.dur)
        progress(s)
        upNext.removeAllViews()
        s.queue.drop(1).forEachIndexed { i, v ->
            upNext.addView(text(15f, lines = 1).apply {
                text = listOf(v.title, v.channel).filter { x -> x.isNotEmpty() }.joinToString(" · "); setPadding(dp(8), dp(10), dp(8), dp(10))
                background = selectable(); isClickable = true; setOnClickListener { command("jump", JSONObject().put("offset", i + 1)) }
            })
        }
        if (s.queue.size <= 1) upNext.addView(text(14f, col(R.color.muted)).apply { text = if (s.kind == "music") tr("Radio continues with related songs") else tr("Related videos follow"); setPadding(dp(8), dp(10), dp(8), dp(10)) })
    }

    // ---------------------------------------------------------------- volume

    private fun showVolume(s: CarState?) {
        val known = s != null && s.vol >= 0 && s.volMax > 0
        volRow.visibility = if (known) View.VISIBLE else View.GONE
        if (!known) return
        volBar.max = s!!.volMax
        // right after a change of ours the car may still report the old level: keep what we sent for a moment
        if (!volDragging && SystemClock.elapsedRealtime() - volSentAt > 1500) paintVolume(s.vol)
    }

    private fun paintVolume(v: Int) { volLevel = v; if (!volDragging) volBar.progress = v; volText.text = v.toString() }

    private fun stepVolume(d: Int) {
        val s = shown ?: return
        if (s.vol < 0 || s.volMax <= 0) return
        val base = if (volLevel >= 0) volLevel else s.vol
        setVolume((base + d).coerceIn(0, s.volMax), force = true)
    }

    private var volLastSend = 0L
    private fun setVolume(v: Int, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        paintVolume(v); volSentAt = now
        if (!force && now - volLastSend < 120) return   // while dragging: about 8 updates a second
        volLastSend = now
        command("vol", JSONObject().put("set", v))
    }

    /** The phone's volume keys change the car's volume while this screen shows a car that reports one. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val d = when (keyCode) { KeyEvent.KEYCODE_VOLUME_UP -> 1; KeyEvent.KEYCODE_VOLUME_DOWN -> -1; else -> 0 }
        if (d != 0 && volRow.visibility == View.VISIBLE) { stepVolume(d); return true }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) && volRow.visibility == View.VISIBLE) return true
        return super.onKeyUp(keyCode, event)
    }

    private fun progress(s: CarState) {
        val p = s.position()
        if (!dragging) seek.progress = p.toInt()
        val t = fmtMs(p); if (pos.text.toString() != t) pos.text = t
    }

    private fun fmtMs(ms: Long) = fmtDuration(ms / 1000)

    companion object { fun open(c: Context) = c.startActivity(Intent(c, RemoteActivity::class.java)) }
}
