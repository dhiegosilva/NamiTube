package io.github.dhiegosilva.yourtube.music

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import io.github.dhiegosilva.yourtube.player.renderers
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.yt.VideoItem
import io.github.dhiegosilva.yourtube.ui.NowPlayingActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Music mode playback: audio only, in the background, with the system media notification, steering-wheel / headset buttons and
 * lock-screen controls (MediaSession). Endless "radio": when the queue runs out, related songs of the current one are appended.
 * The next song is preloaded and everything played stays in the LRU cache (MediaCache).
 */
@UnstableApi
class MusicService : MediaSessionService() {
    private val app get() = application as App
    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var radio: Job? = null
    private var retried: String? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        // songs are small: buffer up to 10 minutes (= the whole song) so a tunnel or a dead spot does not stop the music
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 600_000, 1_500, 3_000)
            .setTargetBufferBytes(24 * 1024 * 1024).setPrioritizeTimeOverSizeThresholds(true).build()
        val player = ExoPlayer.Builder(this, renderers(this, deepAudio = true))
            // sleep between the moments the audio buffer needs data instead of polling every 10 ms (most of the CPU of audio playback)
            .experimentalSetDynamicSchedulingEnabled(true)
            .setMediaSourceFactory(DefaultMediaSourceFactory(MediaCache.dataSource(app)))
            .setLoadControl(load)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK).build()
        player.preloadConfiguration = ExoPlayer.PreloadConfiguration(120_000_000L)   // start loading the next song 2 min ahead
        player.addListener(listener)
        Companion.player = player
        val open = PendingIntent.getActivity(this, 0, Intent(this, NowPlayingActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player).setSessionActivity(open).setCallback(object : MediaSession.Callback {
            override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
                Futures.immediateFuture(items.map { MediaCache.playable(app, it) }.toMutableList())
        }).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    private val player get() = session!!.player

    private val listener = object : Player.Listener {
        override fun onEvents(p: Player, events: Player.Events) = io.github.dhiegosilva.yourtube.remote.RemoteHub.changed()

        override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
            item?.takeIf { !it.mediaId.startsWith(VideoItem.LOCAL) && it.mediaMetadata.extras?.getBoolean("bg") != true }?.let { app.prefs.addMusicHistory(MediaCache.videoItem(it)) }   // local files stay out of YouTube taste
            extendRadio()
        }

        override fun onPlayerError(error: PlaybackException) {
            // expired link: look the song up again once and continue at the same spot; a second failure skips the song
            val item = player.currentMediaItem ?: return
            val id = item.mediaId
            if (id.startsWith(VideoItem.LOCAL)) { if (player.hasNextMediaItem()) { player.seekToNextMediaItem(); player.prepare(); player.play() }; return }   // unplayable file: skip it
            if (retried == id && item.localConfiguration?.uri?.getQueryParameter("q") == "opus") {   // still failing: try the AAC stream once
                val pos = player.currentPosition
                player.replaceMediaItem(player.currentMediaItemIndex, item.buildUpon().setUri(MediaCache.uri(app, id, item.mediaMetadata.title?.toString().orEmpty(), item.mediaMetadata.artist?.toString().orEmpty(), aac = true)).build())
                player.prepare(); player.seekTo(pos); player.play(); return
            }
            if (retried == id) { if (player.hasNextMediaItem()) { player.seekToNextMediaItem(); player.prepare(); player.play() }; return }
            retried = id
            val pos = player.currentPosition
            scope.launch {
                runCatching { app.resolver.resolveSong(id, item.mediaMetadata.title?.toString().orEmpty(), item.mediaMetadata.artist?.toString().orEmpty(), fresh = true) }
                player.prepare(); player.seekTo(pos); player.play()
            }
        }
    }

    /** Endless playback: when at most 2 songs are left, append up to 10 related ones. */
    private fun extendRadio() {
        val p = player
        if (!app.prefs.autoplay || radio?.isActive == true) return
        if (p.mediaItemCount - p.currentMediaItemIndex > 2) return
        val cur = p.currentMediaItem?.takeIf { !it.mediaId.startsWith(VideoItem.LOCAL) && it.mediaMetadata.extras?.getBoolean("bg") != true } ?: return   // no YouTube radio after local files or a video's background sound
        radio = scope.launch {
            val inQueue = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }.toSet()
            val rel = runCatching { app.resolver.radio(cur.mediaId) }.getOrDefault(emptyList())
                .filter { !it.live && it.durationSec in 1..900 && it.id !in inQueue }.take(10)
            if (rel.isNotEmpty()) p.addMediaItems(rel.map { MediaCache.item(app, it) })
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        session?.run { player.release(); release() }
        session = null
        running = false
        Companion.player = null; io.github.dhiegosilva.yourtube.remote.RemoteHub.changed()
        super.onDestroy()
    }

    companion object {
        @Volatile var running = false; private set
        /** The music player, for the car remote's status (main thread only). */
        var player: Player? = null; private set
    }
}
