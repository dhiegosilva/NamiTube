package io.github.dhiegosilva.namitube.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/**
 * The volume the phone remote changes: the volume you hear in the car.
 *
 * NWD/Allwinner head units keep Android's music volume at its top and play the real volume on the MCU amplifier
 * (Settings.System "mcu_system_volume", 0..mcu_max_volume). Android's volume API and even injected volume keys only move the
 * internal stream there, nothing you hear. The firmware's com.nwd.kernel.setting takes requests as the broadcast
 * [NWD_SET] with an absolute level in [NWD_EXTRA] (no permission needed) and shows its own volume bar.
 * Everything else: Android's music stream.
 */
class CarVolume(private val c: Context, private val changed: () -> Unit) {
    private val audio = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val cr get() = c.contentResolver
    private var observer: ContentObserver? = null
    private var receiver: BroadcastReceiver? = null

    /** An NWD unit: the MCU volume settings exist. */
    val nwd: Boolean get() = sys(NWD_MAX) > 0

    val max: Int get() = if (nwd) sys(NWD_MAX) else audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    val level: Int get() = if (nwd) sys(NWD_LEVEL).coerceAtLeast(0) else audio.getStreamVolume(AudioManager.STREAM_MUSIC)

    fun set(v: Int) {
        val to = v.coerceIn(0, max)
        if (nwd) c.sendBroadcast(Intent(NWD_SET).putExtra(NWD_EXTRA, to))
        else audio.setStreamVolume(AudioManager.STREAM_MUSIC, to, AudioManager.FLAG_SHOW_UI)
    }

    fun step(d: Int) = set(level + d)

    /** Calls [changed] whenever the volume moves, also from the car's own knob or wheel buttons. */
    fun watch() {
        if (observer != null) return
        val main = Handler(Looper.getMainLooper())
        observer = object : ContentObserver(main) { override fun onChange(self: Boolean) { changed() } }.also {
            runCatching { cr.registerContentObserver(Settings.System.getUriFor(NWD_LEVEL), false, it) }
        }
        receiver = object : BroadcastReceiver() { override fun onReceive(x: Context, i: Intent) { changed() } }.also {
            val f = IntentFilter(VOLUME_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(it, f, Context.RECEIVER_NOT_EXPORTED) else c.registerReceiver(it, f)
        }
    }

    fun unwatch() {
        observer?.let { runCatching { cr.unregisterContentObserver(it) } }; observer = null
        receiver?.let { runCatching { c.unregisterReceiver(it) } }; receiver = null
    }

    private fun sys(k: String) = runCatching { Settings.System.getInt(cr, k, -1) }.getOrDefault(-1)

    companion object {
        const val NWD_SET = "com.nwd.action.ACTION_REQUEST_SET_SYSTEM_VOLUME"
        const val NWD_EXTRA = "extra_volume"
        const val NWD_LEVEL = "mcu_system_volume"
        const val NWD_MAX = "mcu_max_volume"
        private const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    }
}
