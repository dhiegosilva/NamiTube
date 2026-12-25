package io.github.dhiegosilva.yourtube.player.av1

import android.os.Handler
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.video.DecoderVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * Plays AV1 with dav1d where no hardware decoder does. It sits before the MediaCodec renderer, so it also wins over Android's
 * slower software AV1 decoder; with a hardware AV1 decoder present it declines and MediaCodec plays.
 * 10-bit AV1 (HDR) is not built in: the planner leaves those streams to hardware decoders.
 */
@UnstableApi
class Dav1dVideoRenderer(joiningMs: Long, handler: Handler?, listener: VideoRendererEventListener?, maxDropped: Int) :
    DecoderVideoRenderer(joiningMs, handler, listener, maxDropped) {

    private var decoder: Dav1dDecoder? = null

    override fun getName() = "Dav1dVideoRenderer"

    override fun supportsFormat(format: Format): Int = when {
        !MimeTypes.VIDEO_AV1.equals(format.sampleMimeType, true) || !Dav1d.inUse -> RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
        format.cryptoType != C.CRYPTO_TYPE_NONE -> RendererCapabilities.create(C.FORMAT_UNSUPPORTED_DRM)
        tenBit(format) -> RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
        else -> RendererCapabilities.create(C.FORMAT_HANDLED, RendererCapabilities.ADAPTIVE_SEAMLESS, RendererCapabilities.TUNNELING_NOT_SUPPORTED)
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): Dav1dDecoder {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val size = if (format.maxInputSize != Format.NO_VALUE) format.maxInputSize else 768 * 1024
        return Dav1dDecoder(threads, size).also { decoder = it }
    }

    // AV1 carries its own sequence header: a resolution switch of the DASH ladder needs no new decoder
    override fun canReuseDecoder(decoderName: String, oldFormat: Format, newFormat: Format) =
        DecoderReuseEvaluation(decoderName, oldFormat, newFormat, DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION, 0)

    override fun renderOutputBufferToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        (decoder ?: throw DecoderException("no dav1d decoder")).renderToSurface(outputBuffer, surface)
    }

    override fun setDecoderOutputMode(outputMode: Int) { decoder?.setOutputMode(outputMode) }

    private fun tenBit(f: Format) = f.codecs?.split('.')?.getOrNull(3)?.toIntOrNull()?.let { it > 8 } == true ||
        (f.colorInfo?.lumaBitdepth ?: 8) > 8
}
