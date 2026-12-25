package io.github.dhiegosilva.namitube.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * The music player's sound for the visualizers, taken from our own audio sink: no microphone permission (Android's
 * Visualizer API needs one), and in step with what is heard. Decoded PCM is written seconds ahead of the speaker, so every
 * buffer is kept with its timestamp and [read] picks the samples at the sink's current playback position.
 * Copies only while a visualizer is on screen ([listeners] > 0).
 */
@UnstableApi
object AudioTap {
    private const val RING = 1 shl 18          // ~5 s of 48 kHz stereo frames
    private const val CHUNKS = 2048
    private val left = FloatArray(RING)
    private val right = FloatArray(RING)
    private var written = 0L                    // frames ever written into the ring
    private val chunkPts = LongArray(CHUNKS)
    private val chunkStart = LongArray(CHUNKS)
    private var chunks = 0L
    @Volatile private var rate = 48_000
    @Volatile private var channels = 2
    @Volatile private var encoding = C.ENCODING_PCM_16BIT
    @Volatile private var posUs = C.TIME_UNSET   // last playback position the renderer asked the sink for
    @Volatile private var posAtNs = 0L
    @Volatile var playing = false; private set
    @Volatile var listeners = 0
    /** Sample rate of what plays now (frames a second): the native visualizers take only the samples new since their last frame. */
    val sampleRate: Int get() = rate

    private val lock = Any()

    fun wrap(sink: AudioSink): AudioSink = object : ForwardingAudioSink(sink) {
        private var lastPts = Long.MIN_VALUE
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            rate = inputFormat.sampleRate.takeIf { it > 0 } ?: 48_000
            channels = inputFormat.channelCount.takeIf { it > 0 } ?: 2
            encoding = inputFormat.pcmEncoding
            super.configure(inputFormat, specifiedBufferSize, outputChannels)
        }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            // the same buffer comes back until the sink has taken all of it: copy it once
            if (listeners > 0 && presentationTimeUs != lastPts) { lastPts = presentationTimeUs; copy(buffer, presentationTimeUs) }
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long =
            super.getCurrentPositionUs(sourceEnded).also { if (it != AudioSink.CURRENT_POSITION_NOT_SET) { posUs = it; posAtNs = System.nanoTime() } }
        override fun play() { playing = true; super.play() }
        override fun pause() { playing = false; super.pause() }
        override fun flush() { synchronized(lock) { chunks = 0; written = 0 }; lastPts = Long.MIN_VALUE; super.flush() }
        override fun reset() { playing = false; super.reset() }
    }

    private fun copy(src: ByteBuffer, pts: Long) {
        val b = src.duplicate().order(ByteOrder.nativeOrder())
        val ch = channels
        val bytes = when (encoding) { C.ENCODING_PCM_16BIT -> 2; C.ENCODING_PCM_FLOAT -> 4; else -> return }
        val frames = b.remaining() / (bytes * ch)
        if (frames <= 0) return
        synchronized(lock) {
            chunkPts[(chunks % CHUNKS).toInt()] = pts
            chunkStart[(chunks % CHUNKS).toInt()] = written
            chunks++
            var p = b.position()
            for (f in 0 until frames) {
                val i = ((written + f) and (RING - 1).toLong()).toInt()
                if (bytes == 2) {
                    left[i] = b.getShort(p) / 32768f
                    right[i] = if (ch > 1) b.getShort(p + 2) / 32768f else left[i]
                } else {
                    left[i] = b.getFloat(p)
                    right[i] = if (ch > 1) b.getFloat(p + 4) else left[i]
                }
                p += bytes * ch
            }
            written += frames
        }
    }

    /** Fills [l] and [r] with the samples that play right now (silence when nothing plays). Returns false on silence. */
    fun read(l: FloatArray, r: FloatArray): Boolean {
        val n = l.size
        val pos = posUs
        if (pos == C.TIME_UNSET || listeners == 0) { l.fill(0f); r.fill(0f); return false }
        val now = if (playing) pos + (System.nanoTime() - posAtNs) / 1000 else pos
        synchronized(lock) {
            if (chunks == 0L) { l.fill(0f); r.fill(0f); return false }
            // the newest chunk that starts at or before "now"
            var k = chunks - 1
            val oldest = max(0, chunks - CHUNKS)
            while (k > oldest && chunkPts[(k % CHUNKS).toInt()] > now) k--
            val c = (k % CHUNKS).toInt()
            val at = chunkStart[c] + (now - chunkPts[c]) * rate / 1_000_000
            val end = min(at, written)
            val start = end - n
            if (start < written - RING + n || end <= 0) { l.fill(0f); r.fill(0f); return false }
            for (j in 0 until n) {
                val f = start + j
                if (f < 0) { l[j] = 0f; r[j] = 0f; continue }
                val i = (f and (RING - 1).toLong()).toInt()
                l[j] = left[i]; r[j] = right[i]
            }
        }
        return playing
    }
}
