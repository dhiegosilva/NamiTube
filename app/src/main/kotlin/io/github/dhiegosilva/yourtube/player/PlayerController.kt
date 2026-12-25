package io.github.dhiegosilva.yourtube.player

import io.github.dhiegosilva.yourtube.tr

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.DefaultDashChunkSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import io.github.dhiegosilva.yourtube.BufferPreset
import io.github.dhiegosilva.yourtube.Prefs
import io.github.dhiegosilva.yourtube.net.YtDownloader
import io.github.dhiegosilva.yourtube.yt.Codec
import io.github.dhiegosilva.yourtube.yt.ResolvedVideo
import io.github.dhiegosilva.yourtube.yt.Resolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Owns the ExoPlayer for one video: resolves the streams, builds a plan (codec, resolution, buffer), plays it and, when something
 * goes wrong, moves to the next plan at the same position:
 *   decoder/format/HTTP error -> another codec, lower resolution, HLS, combined stream
 *   many dropped frames        -> one resolution step down (weak GPU/CPU)
 *   buffer running out         -> lower resolution while it still plays, back up when the network recovers ([BufferGuard])
 * Expired links (HTTP 403/410) re-resolve the video first and retry the same plan once.
 * Resolution follows the network: the limit for Wi-Fi or for mobile data applies from the next segment on, without a restart and
 * without dropping the buffer (DASH ladder + [CapSelection]); slow network and dropped frames lower that limit the same way.
 */
@UnstableApi
class PlayerController(
    private val ctx: Context,
    private val resolver: Resolver,
    private val prefs: Prefs,
    private val caps: Caps,
    private val onStatus: (String) -> Unit,
    private val onFailed: (String) -> Unit,
    private val onResolved: (ResolvedVideo) -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    val buffer: BufferPreset get() = prefs.buffer

    val player: ExoPlayer by lazy { build() }   // lazy: the listeners below must exist before build() registers them

    var video: ResolvedVideo? = null; private set
    var plan: Plan? = null; private set
    var decoderName: String = ""; private set
    var dropped = 0; private set
    var bandwidthMbit = 0.0; private set
    private var planner: Planner? = null
    private var refreshed = false
    private var refreshedAt = 0L   // where the video stood when its links were last refreshed
    private var droppedWindow = ArrayDeque<Pair<Long, Int>>()

    // --- network-dependent resolution ---
    val cap = VideoCap()
    private val guard = BufferGuard(prefs.buffer.minSec)
    var mobile = false; private set
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    /** Mobile data = a cellular network or any metered one (e.g. a phone's hotspot); Wi-Fi/Ethernet without metering = Wi-Fi limit. */
    private fun isMobile(c: NetworkCapabilities?) = c != null && (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    private fun playPrefs() = prefs.playPrefs(mobile).copy(audioTrack = audioTrack)
    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) { val m = isMobile(c); main.post { networkChanged(m) } }
    }

    init {
        PlayLog.init(ctx)
        mobile = runCatching { isMobile(cm.getNetworkCapabilities(cm.activeNetwork)) }.getOrDefault(false)
        cap.network = prefs.maxHeight(mobile)
        runCatching { cm.registerDefaultNetworkCallback(netCallback) }
    }

    private fun networkChanged(m: Boolean) {
        if (m == mobile) return
        mobile = m; liftLimits()
        val limit = prefs.maxHeight(m); cap.network = limit
        val p = plan as? Plan.Adaptive ?: return
        val where = if (m) tr("Mobile data") else "Wi-Fi"
        if (p.ladder.size > 1) { onStatus(tr("{0}: up to {1}p", where, limit)); return }    // the DASH ladder switches by itself from the next segment
        // a single stream cannot switch: on mobile data rebuild lower (costs the buffer), on Wi-Fi keep playing what plays
        if (m && p.video.height > limit) { planner = video?.let { Planner(it, playPrefs(), caps) }; planner?.first()?.let { onStatus(tr("{0}: up to {1}p", where, limit)); start(it, player.currentPosition) } }
    }

    private fun build(): ExoPlayer {
        val b = prefs.buffer
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(b.minSec * 1000, b.maxSec * 1000, (b.startSec * 1000).toInt(), (b.startSec * 2000).toInt())
            .setBackBuffer(10_000, true)
            .setTargetBufferBytes(b.maxMb * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val rf = renderers(ctx, deepAudio = false)
        // the screen size does not limit the resolution (the user's maximum does), and resolutions switch only through VideoCap
        val selector = DefaultTrackSelector(ctx, CapSelection.Factory(cap)).apply { setParameters(buildUponParameters().clearViewportSizeConstraints()) }
        return ExoPlayer.Builder(ctx, rf).setLoadControl(load).experimentalSetDynamicSchedulingEnabled(true).setTrackSelector(selector).setHandleAudioBecomingNoisy(true)
            // audio focus: a video pauses the music and the music pauses a video (also one in the floating window)
            .setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .build().also { p ->
            p.addListener(listener); p.addAnalyticsListener(analytics)
            p.setWakeMode(C.WAKE_MODE_NETWORK)
        }
    }

    private fun dataFactory(): DataSource.Factory {
        val http = OkHttpDataSource.Factory(resolver.downloader.client).setUserAgent(YtDownloader.USER_AGENT)
        val chunk = prefs.buffer.chunkMb * 1024L * 1024L
        return DataSource.Factory { ChunkedDataSource(http.createDataSource(), chunk) }
    }

    /** Which sound a plan plays: the track (language) and whether it is a dub; HLS and combined streams carry YouTube's default language. */
    private fun audioNote(p: Plan) = when (p) {
        is Plan.Adaptive -> " audio=${p.audio.track.ifEmpty { "single" }} itag${p.audio.itag}${if (p.audio.dubbed) " DUBBED" else ""}"
        is Plan.Hls, is Plan.Muxed -> " audio=default-language"
        else -> ""
    }

    private fun failed(msg: String) { PlayLog.add("FAIL", currentId, msg); onFailed(msg) }

    private var startedAt = 0L
    private var readyLogged = true

    private var currentId = ""

    /** The captions shown with the video (null = off), and the audio language chosen in the player (null = the original). */
    var caption: io.github.dhiegosilva.yourtube.yt.Caption? = null; private set
    var audioTrack: String? = null; private set

    /** Captions on or off at the same spot; the choice of language is remembered for the next videos. */
    fun setCaption(c: io.github.dhiegosilva.yourtube.yt.Caption?) {
        caption = c; prefs.captionLang = c?.lang
        textTracks()
        plan?.takeIf { it !is Plan.File && it !is Plan.Hls }?.let { start(it, player.currentPosition) }
    }

    fun setAudioTrack(id: String?) {
        audioTrack = id
        PlayLog.add("AUDIO", currentId, "chosen in the player: ${id ?: "original"}")
        val v = video ?: return
        val pos = player.currentPosition
        planner = Planner(v, playPrefs(), caps)
        planner?.first()?.let { start(it, pos) }
    }

    private fun textTracks() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverrides().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, caption == null)
            .setPreferredTextLanguage(caption?.lang).build()
    }

    /** The remembered caption language for a new video: its uploaded captions first, else the automatic ones. */
    private fun pickCaption(v: ResolvedVideo) {
        val want = prefs.captionLang ?: run { caption = null; textTracks(); return }
        fun base(t: String) = t.substringBefore('-').lowercase()
        caption = v.captions.firstOrNull { !it.auto && it.lang.equals(want, true) } ?: v.captions.firstOrNull { !it.auto && base(it.lang) == base(want) }
            ?: v.captions.firstOrNull { base(it.lang) == base(want) }
        textTracks()
    }

    /** YouTube's captions next to the picture and sound (WebVTT, fetched once when the track is chosen). */
    private fun withCaption(src: MediaSource, p: Plan): MediaSource {
        val c = caption ?: return src
        if (p is Plan.File || p is Plan.Hls) return src
        val f = OkHttpDataSource.Factory(resolver.downloader.client).setUserAgent(YtDownloader.USER_AGENT)
        val conf = MediaItem.SubtitleConfiguration.Builder(Uri.parse(c.url)).setMimeType(androidx.media3.common.MimeTypes.TEXT_VTT)
            .setLanguage(c.lang).setLabel(c.name).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val sub = androidx.media3.exoplayer.source.SingleSampleMediaSource.Factory(f).setTreatLoadErrorsAsEndOfStream(true).createMediaSource(conf, C.TIME_UNSET)
        return MergingMediaSource(true, src, sub)
    }

    /**
     * Play [id]: [local] = downloaded files (falls back to streaming if they fail) or a Local Media file; otherwise resolve and stream.
     */
    fun play(id: String, startMs: Long = 0, local: Plan? = null) {
        currentId = id; liftLimits()
        PlayLog.add("OPEN", id, if (local != null) "local ${local.label}" else (if (mobile) "mobile data" else "Wi-Fi") + ", max ${prefs.maxHeight(mobile)}p")
        if (local != null) { job?.cancel(); video = null; planner = null; caption = null; audioTrack = null
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverrides().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, local !is Plan.File).build()
            start(local, startMs); return }
        job?.cancel()
        job = scope.launch {
            val v = try { resolver.resolve(id) } catch (e: Exception) { PlayLog.add("FAIL", id, "resolve ${e.javaClass.simpleName}: ${e.message?.take(160)}"); failed(failText(e)); return@launch }
            video = v; refreshed = false; audioTrack = null; pickCaption(v); onResolved(v)
            planner = Planner(v, playPrefs(), caps)
            val first = planner!!.first() ?: run { failed(tr("No playable stream found")); return@launch }
            start(first, startMs)
        }
    }

    /** A readable reason: YouTube's "not available" / age / login refusals say why, anything else shows the error. */
    private fun failText(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            e is org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException || m.contains("age", true) && m.contains("restrict", true) ->
                tr("This video is age-restricted. YouTube only plays it signed in on its own apps.")
            m.contains("country", true) -> tr("This video is not available in your country.")
            e is org.schabi.newpipe.extractor.exceptions.PrivateContentException -> tr("This video is private.")
            m.contains("UNPLAYABLE") || m.contains("not available", true) || e is org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException ->
                tr("YouTube does not let this app play this video (it says “This video is not available”). Some videos, for example many made for kids, only play in YouTube's own apps.")
            else -> tr("Could not load the video: {0}", m.take(120))
        }
    }

    /** After the in-player menu changed quality or data saving, or the resolution limit of the current network: replan at the same spot. */
    fun replan() {
        val v = video ?: return
        val pos = player.currentPosition
        planner = Planner(v, playPrefs(), caps)
        liftLimits()
        val p = planner!!.first() ?: return failed(tr("No stream for that choice"))
        start(p, pos)
    }

    private fun start(p: Plan, startMs: Long) {
        plan = p; decoderName = ""; droppedWindow.clear(); dropped = 0; stalls = 0; main.removeCallbacks(stall)
        startedAt = System.currentTimeMillis(); readyLogged = false
        PlayLog.add("PLAY", currentId, "'${video?.title?.take(60).orEmpty()}' ${p.label}${audioNote(p)}")
        cap.network = prefs.maxHeight(mobile)
        // only HLS carries several audio languages in one address
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setPreferredAudioLanguage((p as? Plan.Hls)?.language).build()
        main.removeCallbacks(watch); main.postDelayed(watch, 1_000)
        val src = try { source(p) } catch (e: Exception) { failed(tr("Cannot build {0}: {1}", p.label, e.message)); return }
        player.setMediaSource(src, if (startMs > 0) startMs else C.TIME_UNSET)
        player.prepare(); player.playWhenReady = true
    }

    private fun source(p: Plan): MediaSource = withCaption(mainSource(p), p)

    private fun mainSource(p: Plan): MediaSource {
        val data = dataFactory()
        fun prog(url: String, mime: String) = ProgressiveMediaSource.Factory(data).setContinueLoadingCheckIntervalBytes(256 * 1024).createMediaSource(MediaItem.Builder().setUri(url).setMimeType(mime).build())
        return when (p) {
            is Plan.Adaptive -> if (p.ladder.size > 1) dash(p, data) else MergingMediaSource(true, prog(p.video.url, p.video.mime), prog(p.audio.url, p.audio.mime))
            is Plan.Muxed -> prog(p.stream.url, p.stream.mime)
            is Plan.File -> ProgressiveMediaSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(ctx)).createMediaSource(MediaItem.fromUri(p.uri))
            is Plan.Local -> {
                val files = androidx.media3.datasource.DefaultDataSource.Factory(ctx)
                fun local(path: String) = ProgressiveMediaSource.Factory(files).createMediaSource(MediaItem.fromUri(android.net.Uri.fromFile(java.io.File(path))))
                MergingMediaSource(true, local(p.videoFile), local(p.audioFile))
            }
            is Plan.Hls -> HlsMediaSource.Factory(DataSource.Factory { OkHttpDataSource.Factory(resolver.downloader.client).setUserAgent(YtDownloader.USER_AGENT).createDataSource() })
                .setAllowChunklessPreparation(true).createMediaSource(MediaItem.fromUri(p.url))
        }
    }

    /** All resolutions in one DASH manifest; the audio joins it when it has index ranges, else plays as a file next to it. */
    private fun dash(p: Plan.Adaptive, data: DataSource.Factory): MediaSource {
        val v = video
        val xml = DashManifest.build(p.ladder, p.audio, (v?.durationSec ?: 0) * 1000)
        val manifest = DashManifestParser().parse(Uri.parse("https://www.youtube.com/"), xml.byteInputStream())
        val item = MediaItem.fromUri("https://www.youtube.com/watch?v=${v?.id ?: currentId}")
        val src = DashMediaSource.Factory(DefaultDashChunkSource.Factory(data), data).createMediaSource(manifest, item)
        if (p.audio.ranges != null) return src
        return MergingMediaSource(true, src, ProgressiveMediaSource.Factory(data).createMediaSource(MediaItem.Builder().setUri(p.audio.url).setMimeType(p.audio.mime).build()))
    }

    /** The resolutions the running stream can switch between (DASH ladder or HLS variants). */
    private fun rungs(): List<Rung> = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { g ->
        (0 until g.length).filter { g.isTrackSupported(it) }.map { g.getTrackFormat(it) }.map { Rung(it.height, maxOf(it.bitrate, 0)) }
    }
    private fun playingHeight() = minOf(player.videoFormat?.height ?: cap.height, cap.height)

    private fun liftLimits() { cap.stepDown = Int.MAX_VALUE; cap.slow = Int.MAX_VALUE; guard.reset() }

    /** Sets a new slow-network limit and says so. */
    private fun limitForNetwork(limit: Int) {
        if (limit == cap.slow) return
        val up = limit > cap.slow
        cap.slow = limit
        val shown = minOf(limit, cap.network, rungs().maxOfOrNull { it.height } ?: limit)
        PlayLog.add(if (up) "RESTORE" else "LOWER", currentId, "network limit ${shown}p, buffer ${player.totalBufferedDuration / 1000}s, ${"%.1f".format(bandwidthMbit)} Mbit/s")
        onStatus((if (up) tr("network is better") else tr("network too slow")) + " → ${shown}p")
    }

    private val watch = object : Runnable {
        override fun run() {
            main.postDelayed(this, 1_000)
            if (!player.playWhenReady || player.playbackState != Player.STATE_READY) return
            val rungs = rungs()
            if (rungs.size < 2) return
            // the last seconds of a video drain the buffer whatever the network does
            if (player.duration != C.TIME_UNSET && player.duration - player.bufferedPosition < 1_000) return
            guard.tick(android.os.SystemClock.elapsedRealtime(), player.totalBufferedDuration, player.isLoading, playingHeight(), cap.slow, rungs, (bandwidthMbit * 1e6).toLong())
                ?.let { limitForNetwork(it) }
        }
    }

    /** Dropped frames: one resolution down for the rest of this video; false when there is nothing lower to switch to. */
    private fun stepDownDecoder(): Boolean {
        val now = playingHeight()
        val lower = rungs().map { it.height }.filter { it < now }.maxOrNull() ?: return false
        (plan as? Plan.Adaptive)?.let { learnSlow(it, lower) }
        cap.stepDown = lower
        onStatus(tr("decoder too slow") + " → ${lower}p")
        return true
    }

    /** Software decoder too slow at 30 fps or less: remember the limit, so the next videos start below it (see Prefs.learnedHeight). */
    private fun learnSlow(p: Plan.Adaptive, limit: Int) {
        if (p.video.fps <= 30 && softwareDecoder()) prefs.learnHeight(p.video.codec, limit)
    }
    private fun softwareDecoder() = decoderName.isNotEmpty() &&
        (decoderName.startsWith("dav1d") || decoderName.startsWith("libvpx") || decoderName.startsWith("OMX.google") || decoderName.startsWith("c2.android"))

    private fun fallback(reason: Reason, why: String) {
        val cur = plan ?: return; val pl = planner ?: return
        if (reason == Reason.HEAVY && cur is Plan.Adaptive) learnSlow(cur, cur.video.height - 1)   // nothing lower in this codec: all of this height is too heavy here
        val next = pl.next(cur, reason)
        if (next == null) { failed(tr("Playback failed: {0}", why)); return }
        android.util.Log.i("NamiTube", "playback: $why -> ${next.label}")
        PlayLog.add("FALLBACK", currentId, "${reason.name.lowercase()}: $why; decoder ${decoderName.ifEmpty { "-" }}; was ${cur.label} -> ${next.label}")
        onStatus("$why → ${next.label}")
        start(next, player.currentPosition.coerceAtLeast(0))
    }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = NowPlaying.report(NowPlaying.Source.VIDEO, isPlaying, currentId)

        /** HLS may not offer the language that was playing: then it is not played at all. */
        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            val want = (plan as? Plan.Hls)?.language ?: return
            val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            if (audio.isEmpty()) return
            val base = { l: String? -> l?.let { androidx.media3.common.util.Util.normalizeLanguageCode(it).substringBefore('-') } }
            if (audio.none { g -> (0 until g.length).any { g.isTrackSelected(it) && base(g.getTrackFormat(it).language) == base(want) } })
                main.post { fallback(Reason.FATAL, tr("audio language not offered")) }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (plan is Plan.File) { failed(tr("Cannot play this file ({0}). Its video or audio format may not be supported on this device.", error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' '))); return }
            if (plan is Plan.Local) { onStatus(tr("Downloaded file failed, streaming instead")); play(currentId, player.currentPosition.coerceAtLeast(0)); return }
            PlayLog.add("ERROR", currentId, "${error.errorCodeName} ${generateSequence<Throwable>(error) { it.cause }.drop(1).joinToString(" < ") { it.javaClass.simpleName + ":" + it.message?.take(80) }}; decoder ${decoderName.ifEmpty { "-" }}; ${plan?.label}")
            val http = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()
            // links expire (or YouTube stops honouring them after a while): extract again and retry the same plan; once, or again when the
            // fresh links have carried the video for another half minute (the log shows 403s about every minute on some videos)
            if (http != null && (http.responseCode == 403 || http.responseCode == 410) && (!refreshed || player.currentPosition > refreshedAt + 30_000)) {
                refreshed = true
                val id = video?.id ?: return; val pos = player.currentPosition; refreshedAt = pos
                job?.cancel(); job = scope.launch {
                    onStatus(tr("Link expired, refreshing…"))
                    val playing = (plan as? Plan.Adaptive)?.audio?.track?.takeIf { it.isNotEmpty() }
                    try {
                        val v = resolver.resolve(id, fresh = true); video = v
                        // the fresh lookup must not move to another language
                        if (audioTrack == null && playing != null && v.audioTracks.any { it.id == playing && !it.original }) audioTrack = playing
                        planner = Planner(v, playPrefs(), caps)
                        (planner!!.first())?.let { start(it, pos) } ?: failed(tr("No playable stream found"))
                    } catch (e: Exception) { fallback(Reason.FATAL, tr("refresh failed")) }
                }
                return
            }
            if (http != null && (http.responseCode == 403 || http.responseCode == 410)) { fallback(Reason.DENIED, tr("link refused ({0})", http.responseCode)); return }
            if (isNetworkError(error) && retryAfterNetworkError()) return
            fallback(Reason.FATAL, "error ${error.errorCodeName}")
        }

        override fun onPlaybackStateChanged(state: Int) {
            main.removeCallbacks(stall)
            if (state == Player.STATE_BUFFERING) main.postDelayed(stall, if (player.currentPosition > 0) 6_000 else 12_000)   // longer at the very start
            else if (state == Player.STATE_READY) {
                stalls = 0; netRetries = 0
                if (!readyLogged) { readyLogged = true; PlayLog.add("READY", currentId, "${System.currentTimeMillis() - startedAt} ms, decoder ${decoderName.ifEmpty { "-" }}") }
            }
        }
    }

    private fun isNetworkError(e: PlaybackException) = e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT

    /** No connection (tunnel, dead spot, hotspot gone): keep the picture and try again from the same spot, a little later each time, before giving up. */
    private var netRetries = 0
    private fun retryAfterNetworkError(): Boolean {
        if (netRetries >= 8) return false
        val wait = minOf(3_000L * (netRetries + 1), 15_000L); netRetries++
        PlayLog.add("RETRY", currentId, "no connection, try $netRetries of 8 in ${wait / 1000} s")
        onStatus(tr("No connection, trying again…"))
        main.postDelayed({ if (player.playerError != null) { player.prepare() } }, wait)
        return true
    }

    // Buffering that does not end is the clearest sign that the network cannot carry this resolution: step down, look again in 6 s.
    private var stalls = 0
    private val stall = object : Runnable {
        override fun run() {
            if (player.playbackState != Player.STATE_BUFFERING || !player.playWhenReady) return
            stalls++
            PlayLog.add("STALL", currentId, "buffering #$stalls at ${player.currentPosition / 1000}s, ${"%.1f".format(bandwidthMbit)} Mbit/s, ${plan?.label}")
            val ladder = rungs().size > 1
            val lower = if (ladder) guard.lower(android.os.SystemClock.elapsedRealtime(), playingHeight(), rungs(), (bandwidthMbit * 1e6).toLong()) else null
            when {
                lower != null -> limitForNetwork(lower)
                !ladder && plan is Plan.Adaptive -> fallback(Reason.SLOW, tr("network too slow"))   // a single stream: rebuild lower
                stalls == 2 -> onStatus(tr("Buffering… the network is slow"))
            }
            main.postDelayed(this, 6_000)
        }
    }

    private val analytics = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { this@PlayerController.decoderName = decoderName; PlayLog.add("DECODER", currentId, "$decoderName (${initializationDurationMs} ms)") }
        override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) { bandwidthMbit = bitrateEstimate / 1e6 }
        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
            dropped += droppedFrames
            val now = System.currentTimeMillis(); droppedWindow.addLast(now to droppedFrames)
            while (droppedWindow.isNotEmpty() && now - droppedWindow.first().first > 10_000) droppedWindow.removeFirst()
            // more than ~25% of the frames of the last 10 s dropped (about 8 per second at 30 fps)
            if (droppedWindow.sumOf { it.second } > 80 && plan is Plan.Adaptive) { droppedWindow.clear(); main.post { if (!stepDownDecoder()) fallback(Reason.HEAVY, tr("decoder too slow")) } }
        }
    }

    /** One line for the stats overlay. */
    fun stats(): String {
        val f = player.videoFormat; val p = plan
        val hw = decoderName.isNotEmpty() && !softwareDecoder()
        return buildString {
            append(p?.label ?: "-")
            if (p is Plan.Adaptive && p.ladder.size > 1) append(tr("  {0} sizes, up to {1}p ({2})", p.ladder.size, cap.height.takeIf { it < Int.MAX_VALUE } ?: "-", if (mobile) "mobile" else "Wi-Fi"))
            if (f != null) append("  ${f.width}x${f.height}${if (f.frameRate > 0) " @${f.frameRate.toInt()}" else ""}")
            append("\ndecoder ").append(decoderName.ifEmpty { "-" }).append(if (decoderName.isEmpty()) "" else if (hw) " (hardware)" else " (software)")
            append("\nbuffer ${player.totalBufferedDuration / 1000}s of ${buffer.maxSec}s   net %.1f Mbit/s   dropped $dropped".format(bandwidthMbit))
        }
    }

    fun release() { runCatching { cm.unregisterNetworkCallback(netCallback) }; main.removeCallbacks(stall); main.removeCallbacks(watch); job?.cancel(); scope.cancel(); player.release(); NowPlaying.report(NowPlaying.Source.VIDEO, false, null) }
}
