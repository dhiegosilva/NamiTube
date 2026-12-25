package io.github.dhiegosilva.namitube.player.av1

import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.DecoderOutputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.VideoDecoderOutputBuffer

/**
 * Media3 decoder around dav1d. dav1d decodes several frames at once on its own threads, so a picture can come out a few samples
 * after its data: an output buffer without a picture is skipped, and each picture carries its own timestamp. The picture stays
 * native (decoderPrivate = Dav1dPicture*) until it is drawn into the Surface; releasing the output buffer frees it.
 */
@UnstableApi
class Dav1dDecoder(threads: Int, inputSize: Int) :
    SimpleDecoder<DecoderInputBuffer, VideoDecoderOutputBuffer, DecoderException>(arrayOfNulls(BUFFERS), arrayOfNulls(BUFFERS)) {

    private val ctx: Long = Dav1dNative.open(threads, FRAMES_IN_FLIGHT, !Dav1d.weak).also { if (it == 0L) throw DecoderException("dav1d did not start") }
    private val meta = LongArray(3)
    @Volatile private var outputMode = C.VIDEO_OUTPUT_MODE_NONE

    init { setInitialInputBufferSize(inputSize) }

    override fun getName() = "dav1d-${Dav1d.version}"

    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)

    override fun createOutputBuffer() = VideoDecoderOutputBuffer(DecoderOutputBuffer.Owner { releaseOutputBuffer(it) })

    override fun createUnexpectedDecodeException(error: Throwable) = DecoderException("dav1d: unexpected error", error)

    override fun decode(input: DecoderInputBuffer, output: VideoDecoderOutputBuffer, reset: Boolean): DecoderException? {
        if (reset) Dav1dNative.flush(ctx)
        val data = input.data ?: return null
        val sent = Dav1dNative.send(ctx, data, data.limit(), input.timeUs)
        if (sent < 0) return DecoderException("dav1d could not decode a sample ($sent)")
        val pic = Dav1dNative.next(ctx, meta)
        if (pic < 0) return DecoderException("dav1d decoding error ($pic)")
        if (pic == 0L) { output.timeUs = input.timeUs; output.shouldBeSkipped = true; return null }   // still decoding
        output.init(meta[0], outputMode, null)
        if (!isAtLeastOutputStartTimeUs(meta[0])) {   // before the seek target: decoded only for the frames after it
            Dav1dNative.releasePicture(pic); output.shouldBeSkipped = true; return null
        }
        output.initForPrivateFrame(meta[1].toInt(), meta[2].toInt())
        output.format = input.format
        output.decoderPrivate = pic
        return null
    }

    override fun releaseOutputBuffer(buffer: VideoDecoderOutputBuffer) {
        if (buffer.decoderPrivate != 0L) { Dav1dNative.releasePicture(buffer.decoderPrivate); buffer.decoderPrivate = 0L }
        super.releaseOutputBuffer(buffer)
    }

    override fun release() { super.release(); Dav1dNative.close(ctx) }

    fun setOutputMode(mode: Int) { outputMode = mode }

    /** Draws the picture and gives the buffer back (Media3 hands its ownership over with renderOutputBufferToSurface). */
    fun renderToSurface(buffer: VideoDecoderOutputBuffer, surface: Surface) {
        try {
            if (buffer.decoderPrivate != 0L && Dav1dNative.render(ctx, buffer.decoderPrivate, surface) != 0)
                throw DecoderException("dav1d: the surface refused the picture")
        } finally {
            buffer.release()
        }
    }

    private companion object {
        const val BUFFERS = 8
        /** Frames dav1d works on at once. Its own choice for 4 threads is 2; 4 decodes 11-26 % faster at 360p-480p (measured). */
        const val FRAMES_IN_FLIGHT = 4
    }
}
