package io.github.dhiegosilva.yourtube.player

import android.content.Context
import android.os.Build
import io.github.dhiegosilva.yourtube.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A plain text log of how videos played: what was chosen (codec, resolution, audio track), what failed, what the player fell back
 * to. It is kept on the device only (app folder, Android/data/<app>/files/logs) and never sent anywhere; the user can share or clear it
 * in the settings. Two files of at most [MAX] bytes each, the older one is replaced when the newer one is full, so it never grows
 * beyond about 2 x [MAX].
 */
object PlayLog {
    const val MAX = 192 * 1024
    private var dir: File? = null
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

    fun init(ctx: Context) {
        if (dir != null) return
        dir = runCatching { (ctx.getExternalFilesDir("logs") ?: File(ctx.filesDir, "logs")).also { it.mkdirs() } }.getOrNull()
    }

    internal fun useDir(d: File) { d.mkdirs(); dir = d }

    private fun current() = dir?.let { File(it, "playback.log") }
    private fun old() = dir?.let { File(it, "playback.1.log") }

    /** One line: [kind] is OPEN, PLAY, READY, FALLBACK, ERROR or FAIL; [id] the video. */
    @Synchronized fun add(kind: String, id: String, text: String) {
        val f = current() ?: return
        runCatching {
            if (f.length() > MAX) { old()?.delete(); f.renameTo(old()!!) }
            val fresh = !f.exists() || f.length() == 0L
            f.appendText((if (fresh) "# YourTube ${BuildConfig.VERSION_NAME} on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n" else "") +
                "${stamp.format(Date())} $kind ${id.ifEmpty { "-" }} ${text.replace('\n', ' ').take(400)}\n")
        }
    }

    /** The newest lines (about [bytes] of them), oldest first. */
    @Synchronized fun text(bytes: Int = 80_000): String {
        val all = (listOfNotNull(old(), current()).filter { it.exists() }.joinToString("") { it.readText() })
        return if (all.length <= bytes) all else all.takeLast(bytes).substringAfter('\n')
    }

    @Synchronized fun clear() { old()?.delete(); current()?.delete() }
    fun isEmpty() = current()?.takeIf { it.exists() }?.length().let { it == null || it == 0L } && old()?.exists() != true
}
