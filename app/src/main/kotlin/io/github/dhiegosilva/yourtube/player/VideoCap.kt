package io.github.dhiegosilva.yourtube.player

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.chunk.Chunk
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.source.chunk.MediaChunkIterator
import androidx.media3.exoplayer.trackselection.BaseTrackSelection
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.FixedTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter

/**
 * The highest resolution the player may load now: the limit of the network in use (Wi-Fi or mobile data), a limit while the
 * network is too slow ([BufferGuard], lifted again when it recovers) and one for a decoder that drops frames. Read by
 * [CapSelection] before every segment, so a change applies from the next segment on.
 */
class VideoCap {
    @Volatile var network = Int.MAX_VALUE
    @Volatile var stepDown = Int.MAX_VALUE
    @Volatile var slow = Int.MAX_VALUE
    val height get() = minOf(network, stepDown, slow)
}

/**
 * Track selection over the resolutions of one codec: always the highest one within [VideoCap]. Unlike ExoPlayer's bandwidth-driven
 * AdaptiveTrackSelection it never guesses; and it keeps every segment already buffered (evaluateQueueSize keeps the queue), so
 * switching from Wi-Fi to mobile data plays out the buffered high resolution and continues lower, with no stop.
 */
@UnstableApi
class CapSelection(group: TrackGroup, tracks: IntArray, type: Int, private val cap: VideoCap) : BaseTrackSelection(group, tracks, type) {
    private var selected = pick()

    private fun pick(): Int {
        val lim = cap.height
        var best = -1; var lowest = 0
        for (i in 0 until length()) {
            val h = getFormat(i).height
            if (h <= lim && (best < 0 || h > getFormat(best).height)) best = i
            if (h < getFormat(lowest).height) lowest = i
        }
        return if (best >= 0) best else lowest
    }

    /** A segment above the slow-network limit that is needed soon is given up and loaded smaller, before the buffer runs dry. */
    override fun shouldCancelChunkLoad(playbackPositionUs: Long, loadingChunk: Chunk, loadingQueue: List<MediaChunk>): Boolean =
        loadingChunk is MediaChunk && loadingChunk.trackFormat.height > cap.slow && cap.slow >= getFormat(length() - 1).height &&
            loadingChunk.startTimeUs - playbackPositionUs < 10_000_000

    override fun updateSelectedTrack(playbackPositionUs: Long, bufferedDurationUs: Long, availableDurationUs: Long,
                                     queue: List<MediaChunk>, mediaChunkIterators: Array<MediaChunkIterator>) { selected = pick() }
    override fun getSelectedIndex() = selected
    override fun getSelectionReason() = C.SELECTION_REASON_ADAPTIVE
    override fun getSelectionData(): Any? = null

    class Factory(private val cap: VideoCap) : ExoTrackSelection.Factory {
        override fun createTrackSelections(definitions: Array<out ExoTrackSelection.Definition?>, bandwidthMeter: BandwidthMeter,
                                           mediaPeriodId: MediaSource.MediaPeriodId, timeline: Timeline): Array<ExoTrackSelection?> =
            Array(definitions.size) { i ->
                val d = definitions[i] ?: return@Array null
                when {
                    d.tracks.isEmpty() -> null
                    d.tracks.size == 1 -> FixedTrackSelection(d.group, d.tracks[0], d.type)
                    else -> CapSelection(d.group, d.tracks, d.type, cap)
                }
            }
    }
}
