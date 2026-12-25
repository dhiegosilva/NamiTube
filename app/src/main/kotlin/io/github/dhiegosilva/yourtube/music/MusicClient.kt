package io.github.dhiegosilva.yourtube.music

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.yt.VideoItem

/** A screen's connection to MusicService. connect() in onStart, release() in onStop. */
@UnstableApi
class MusicClient(private val ctx: Context) {
    private val app = ctx.applicationContext as App
    var controller: MediaController? = null; private set
    private var future: ListenableFuture<MediaController>? = null
    private val waiting = ArrayList<(MediaController) -> Unit>()

    fun connect(ready: (MediaController) -> Unit = {}) {
        controller?.let { ready(it); return }
        waiting += ready
        if (future != null) return
        val f = MediaController.Builder(ctx, SessionToken(ctx, ComponentName(ctx, MusicService::class.java))).buildAsync()
        future = f
        f.addListener({
            val c = runCatching { f.get() }.getOrNull() ?: return@addListener
            controller = c
            waiting.toList().forEach { it(c) }; waiting.clear()
        }, ContextCompat.getMainExecutor(ctx))
    }

    fun release() { future?.let { MediaController.releaseFuture(it) }; future = null; controller = null; waiting.clear() }

    /** Plays [list] from [index]; the radio continues after its end. [track] = the video player's chosen audio language. */
    fun play(list: List<VideoItem>, index: Int = 0, shuffle: Boolean = false, startMs: Long = C.TIME_UNSET, background: Boolean = false, track: String = "") = connect { c ->
        c.shuffleModeEnabled = shuffle
        val items = list.map { v -> MediaCache.item(app, v).let { m -> if (!background) m else   // a video's sound: no song radio after it
            m.buildUpon().setMediaMetadata(m.mediaMetadata.buildUpon().setExtras(android.os.Bundle(m.mediaMetadata.extras ?: android.os.Bundle()).apply { putBoolean("bg", true); putString("al", track) }).build()).build() } }
        c.setMediaItems(items, index.coerceIn(0, (list.size - 1).coerceAtLeast(0)), startMs)
        c.prepare(); c.play()
    }

    fun playNext(v: VideoItem) = connect { c ->
        if (c.mediaItemCount == 0) return@connect play(listOf(v))
        c.addMediaItem(c.currentMediaItemIndex + 1, MediaCache.item(app, v))
    }

    fun addToQueue(v: VideoItem) = connect { c ->
        if (c.mediaItemCount == 0) return@connect play(listOf(v))
        c.addMediaItem(MediaCache.item(app, v))
    }
}
