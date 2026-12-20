package io.github.dhiegosilva.yourtube.player

import android.media.MediaCodecList
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.decoder.vp9.VpxLibrary

/**
 * The decoders YourTube brings itself (native code in app/src/main/cpp), used where Android's own fall short:
 * VP9 through a current libvpx with row multithreading where no hardware VP9 decoder exists (Android 10's software VP9 decoder
 * is libvpx 1.8 without it), Dolby / DTS / MPEG Layer II / ALAC sound through FFmpeg after Android's audio decoders (local
 * files). AV1 through dav1d: player/av1.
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
    val vpxVersion: String get() = if (VpxLibrary.isAvailable()) VpxLibrary.getVersion() ?: "" else ""

    val ffmpeg: Boolean by lazy { FfmpegLibrary.isAvailable() }
    val ffmpegVersion: String get() = if (ffmpeg) FfmpegLibrary.getVersion() ?: "" else ""
}
