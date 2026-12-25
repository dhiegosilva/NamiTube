package io.github.dhiegosilva.namitube.player.av1

import io.github.dhiegosilva.namitube.player.isHardware
import android.media.MediaCodecList
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer

/**
 * AV1 in software with dav1d (VideoLAN), for devices without a hardware AV1 decoder (the car unit: 32-bit, 4 cores).
 * dav1d is the fastest AV1 decoder there is and has hand-written NEON code for 32-bit ARM; Android's own software AV1 decoder
 * (where it exists at all) is slower.
 * With a hardware AV1 decoder, that one is used and dav1d stays idle. Native code: app/src/main/cpp (dav1d built by tools/build-dav1d.sh), 8-bit video only.
 */
object Dav1d {
    /** The native library loaded. */
    val available: Boolean by lazy {
        runCatching { System.loadLibrary("namitube_av1"); true }.getOrElse { Log.w("Dav1d", "no native AV1 decoder: $it"); false }
    }

    val version: String get() = if (available) Dav1dNative.version() else ""

    /** A hardware AV1 decoder exists: it plays AV1, dav1d stays out of the way. */
    val hardwareAv1: Boolean by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { i ->
                !i.isEncoder && i.supportedTypes.any { it.equals("video/av01", true) } && i.isHardware()
            }
        }.getOrDefault(false)
    }

    /** dav1d decodes AV1 here: the library loaded and no hardware decoder takes the job. */
    val inUse: Boolean get() = available && !hardwareAv1

    /** A 32-bit or quad-core device (the car unit): it gets lower sizes, and no film grain (added noise that costs a lot of CPU). */
    val weak: Boolean get() = android.os.Build.SUPPORTED_64_BIT_ABIS.isEmpty() || Runtime.getRuntime().availableProcessors() <= 4

    /** The tallest AV1 video it is offered (the planner steps down further on dropped frames). */
    val maxHeight: Int get() = if (weak) 720 else 1080
}

/** The JNI functions (dav1d_jni.cc). Handles are native pointers; 0 = none. */
internal object Dav1dNative {
    external fun version(): String
    external fun open(threads: Int, maxFrameDelay: Int, applyGrain: Boolean): Long
    external fun close(ctx: Long)
    external fun flush(ctx: Long)
    external fun send(ctx: Long, data: ByteBuffer, size: Int, timeUs: Long): Int
    external fun next(ctx: Long, meta: LongArray): Long
    external fun releasePicture(picture: Long)
    external fun render(ctx: Long, picture: Long, surface: Surface): Int
}
