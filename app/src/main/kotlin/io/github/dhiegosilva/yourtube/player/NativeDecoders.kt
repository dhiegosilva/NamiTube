package io.github.dhiegosilva.yourtube.player

import android.media.MediaCodecList
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.decoder.vp9.VpxLibrary

/**
 * The decoders YourTube brings itself (native code in app/src/main/cpp), used where Android's own fall short:
 * VP9 through a current libvpx with row multithreading where no hardware VP9 decoder exists (Android 10's software VP9 decoder
 * is libvpx 1.8 without it), Dolby / DTS / MPEG Layer II / ALAC sound through FFmpeg after Android's audio decoders (local
 * files). AV1 plays only on a hardware decoder.
 */
@UnstableApi
object NativeDecoders {
    /** A hardware decoder for [mime] exists. */
    fun hardware(mime: String): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { i ->
            !i.isEncoder && i.isHardwareAccelerated && i.supportedTypes.any { it.equals(mime, true) }
        }
    }.getOrDefault(false)

    /** libvpx plays VP9: the library loaded and no hardware VP9 decoder takes the job. */
    val vpx: Boolean by lazy { VpxLibrary.isAvailable() && !hardware("video/x-vnd.on2.vp9") }
    /** The tallest VP9 libvpx is offered here (the planner steps down further on dropped frames); weak 32-bit CPUs get 720p30. */
    private val vpxMaxHeight get() = if (android.os.Build.SUPPORTED_64_BIT_ABIS.isEmpty() || Runtime.getRuntime().availableProcessors() <= 4) 720 else 1080
    private val vpxAvailable: Boolean by lazy { VpxLibrary.isAvailable() && !hardware("video/x-vnd.on2.vp9") }
    /** libvpx can play a VP9 video of this size and frame rate (beyond what Android's own software decoder declares). */
    fun vpxCan(codec: io.github.dhiegosilva.yourtube.yt.Codec, width: Int, height: Int, fps: Int) =
        codec == io.github.dhiegosilva.yourtube.yt.Codec.VP9 && vpxAvailable && minOf(width, height) <= vpxMaxHeight && fps <= 30
    val vpxVersion: String get() = if (VpxLibrary.isAvailable()) VpxLibrary.getVersion() ?: "" else ""

    val ffmpeg: Boolean by lazy { FfmpegLibrary.isAvailable() }
    val ffmpegVersion: String get() = if (ffmpeg) FfmpegLibrary.getVersion() ?: "" else ""
}
