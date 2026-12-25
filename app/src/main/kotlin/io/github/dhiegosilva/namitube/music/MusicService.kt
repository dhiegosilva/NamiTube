package io.github.dhiegosilva.namitube.music

import io.github.dhiegosilva.namitube.player.NowPlaying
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
import io.github.dhiegosilva.namitube.player.renderers
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.dhiegosilva.namitube.App
import io.github.dhiegosilva.namitube.tr
import io.github.dhiegosilva.namitube.yt.VideoItem
import io.github.dhiegosilva.namitube.ui.NowPlayingActivity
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
    /** The song that failed last, how often in a row, and where it stood then (a song that got further since starts over). */
    private var failId: String? = null
    private var fails = 0
    private var failPos = 0L

    override fun onCreate() {
        super.onCreate()
        running = true
        service = this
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
        override fun onEvents(p: Player, events: Player.Events) = io.github.dhiegosilva.namitube.remote.RemoteHub.changed()

        // playing again after setAsideForVideo: the media controls come back, and stay through stops and errors as usual
        override fun onPlaybackStateChanged(state: Int) { if (state != Player.STATE_IDLE) setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_AFTER_STOP_OR_ERROR) }

        // music starting closes a video's floating window (not the video's own sound moving here: background play, Sound only)
        override fun onIsPlayingChanged(playing: Boolean) {
            NowPlaying.report(NowPlaying.Source.MUSIC, playing, player.currentMediaItem?.mediaId)
            if (playing && player.currentMediaItem?.mediaMetadata?.extras?.getBoolean("bg") != true) io.github.dhiegosilva.namitube.ui.PlayerActivity.closeFloating()
            if (playing && sbSegs.isNotEmpty()) { sbHandler.removeCallbacks(sbTick); sbHandler.post(sbTick) }
        }

        override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
            NowPlaying.report(NowPlaying.Source.MUSIC, player.isPlaying, item?.mediaId)
            item?.takeIf { !it.mediaId.startsWith(VideoItem.LOCAL) && it.mediaMetadata.extras?.getBoolean("bg") != true }?.let { app.prefs.addMusicHistory(MediaCache.videoItem(it)) }   // local files stay out of YouTube taste
            extendRadio()
            loadNonMusic(item)
        }

        override fun onPlayerError(error: PlaybackException) {
            val item = player.currentMediaItem ?: return
            val id = item.mediaId
            // no network at all (tunnel, car park, hotspot gone): wait for it and go on, instead of skipping song after song
            if (!id.startsWith(VideoItem.LOCAL) && !online()) { resumeWhenOnline(player.currentPosition); return }
            if (id.startsWith(VideoItem.LOCAL)) { skip(item, error); return }   // unplayable file
            val pos = player.currentPosition
            if (id != failId || pos > failPos + 20_000) { failId = id; fails = 0 }
            fails++; failPos = pos
            val title = item.mediaMetadata.title?.toString().orEmpty(); val artist = item.mediaMetadata.artist?.toString().orEmpty()
            when {
                // an expired or refused address, or YouTube's bot check: look the song up again (fresh) and go on at the same spot;
                // three times, waiting a little longer each time, since the check passes again after a moment
                fails <= 3 -> scope.launch {
                    if (fails > 1) kotlinx.coroutines.delay(if (fails == 2) 2_000L else 6_000L)
                    if (player.currentMediaItem?.mediaId != id) return@launch
                    runCatching { app.resolver.resolveSong(id, title, artist, fresh = true) }
                    player.prepare(); player.seekTo(pos); player.play()
                }
                // the chosen stream (usually Opus) does not play on this device: try the AAC one once
                fails == 4 && item.localConfiguration?.uri?.getQueryParameter("q") == "opus" -> {
                    player.replaceMediaItem(player.currentMediaItemIndex, item.buildUpon().setUri(MediaCache.uri(app, id, title, artist, aac = true, track = item.mediaMetadata.extras?.getString("al").orEmpty())).build())
                    player.prepare(); player.seekTo(pos); player.play()
                }
                else -> skip(item, error)
            }
        }
    }

    /** Gives up on a song: says so (with the reason) and goes on with the next one. */
    private fun skip(item: MediaItem, error: PlaybackException) {
        failId = null; fails = 0
        val causes = generateSequence<Throwable>(error) { it.cause }.toList()
        val why = when {
            causes.any { it is org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException || it is org.schabi.newpipe.extractor.exceptions.ReCaptchaException } ->
                tr("YouTube asks this connection to confirm it is not a bot; try again in a while")
            causes.any { it is org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException } -> tr("not available on YouTube")
            causes.any { it is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException } -> tr("YouTube refused the stream")
            causes.any { it is androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException || it is androidx.media3.exoplayer.audio.AudioSink.InitializationException } -> tr("this device cannot decode it")
            else -> error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')
        }
        android.util.Log.w("NamiTube", "skipped ${item.mediaId}: $why", error)
        android.widget.Toast.makeText(this, tr("Skipped “{0}”: {1}", item.mediaMetadata.title ?: "", why), android.widget.Toast.LENGTH_LONG).show()
        if (player.hasNextMediaItem()) { player.seekToNextMediaItem(); player.prepare(); player.play() }
    }

    private val connectivity by lazy { getSystemService(android.net.ConnectivityManager::class.java) }
    private var netWait: android.net.ConnectivityManager.NetworkCallback? = null

    private fun online(): Boolean = runCatching {
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    /** Prepares and plays again at [pos] as soon as a network is back (once; a newer error replaces the wait). */
    private fun resumeWhenOnline(pos: Long) {
        if (netWait != null) return
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: android.net.Network) {
                val self = this
                scope.launch {   // callbacks come on a binder thread; the player wants the main thread
                    if (netWait !== self) return@launch
                    stopWaiting(); failId = null; fails = 0
                    if (session != null) { player.prepare(); player.seekTo(pos); player.play() }
                }
            }
        }
        netWait = cb
        runCatching { connectivity.registerDefaultNetworkCallback(cb) }.onFailure { netWait = null }
    }

    private fun stopWaiting() { netWait?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }; netWait = null }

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

    // SponsorBlock in music mode: the "non-music" parts of music videos (talking, intros) are skipped unless that is set to Off
    private var sbSegs: List<io.github.dhiegosilva.namitube.yt.Segment> = emptyList()
    private val sbHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var sbJob: Job? = null
    private val sbTick = object : Runnable {
        override fun run() {
            val p = session?.player ?: return
            if (!p.isPlaying || sbSegs.isEmpty()) return
            val pos = p.currentPosition
            sbSegs.firstOrNull { it.covers(pos) }?.let { s -> val d = p.duration; android.util.Log.i("NamiTube", "SponsorBlock music skip ${s.startMs}-${s.endMs}"); p.seekTo(if (d > 0) s.endMs.coerceAtMost(d) else s.endMs) }
            sbHandler.postDelayed(this, 400)
        }
    }

    private fun loadNonMusic(item: MediaItem?) {
        sbJob?.cancel(); sbSegs = emptyList()
        val id = item?.mediaId ?: return
        if (id.startsWith(VideoItem.LOCAL) || item.mediaMetadata.extras?.getBoolean("bg") == true) return
        if (!app.prefs.sponsorBlock || app.prefs.sbAction(io.github.dhiegosilva.namitube.yt.SbCategory.MUSIC) == io.github.dhiegosilva.namitube.yt.SbAction.OFF) return
        sbJob = scope.launch {
            val l = app.sponsor.segments(id).filter { it.category == io.github.dhiegosilva.namitube.yt.SbCategory.MUSIC }
            if (session?.player?.currentMediaItem?.mediaId != id) return@launch
            sbSegs = l
            if (l.isNotEmpty() && session?.player?.isPlaying == true) { sbHandler.removeCallbacks(sbTick); sbHandler.post(sbTick) }
        }
    }

    override fun onDestroy() {
        sbHandler.removeCallbacks(sbTick)
        stopWaiting()
        scope.cancel()
        session?.run { player.release(); release() }
        session = null
        NowPlaying.report(NowPlaying.Source.MUSIC, false, null)
        running = false
        service = null
        Companion.player = null; io.github.dhiegosilva.namitube.remote.RemoteHub.changed()
        super.onDestroy()
    }

    companion object {
        @Volatile var running = false; private set
        /** The music player, for the car remote's status (main thread only). */
        var player: Player? = null; private set
        private var service: MusicService? = null

        /**
         * A video starts: the song stops and leaves the system's media controls (and, outside Music mode, the app's bar at the
         * bottom). The queue and the position stay, so play in Music mode goes on where it was.
         */
        fun setAsideForVideo() {
            val s = service ?: return
            val p = player?.takeIf { it.mediaItemCount > 0 } ?: return
            s.stopWaiting()   // a song waiting for the network must not start over the video
            s.setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER)
            p.pause(); p.stop()
        }
    }
}
