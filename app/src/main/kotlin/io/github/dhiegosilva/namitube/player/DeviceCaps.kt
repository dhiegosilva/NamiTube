package io.github.dhiegosilva.namitube.player

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import io.github.dhiegosilva.namitube.player.av1.Dav1d
import io.github.dhiegosilva.namitube.yt.Codec

/** A hardware decoder. Android says so from version 10 on; before, the software ones are known by their names. */
internal fun MediaCodecInfo.isHardware(): Boolean = if (Build.VERSION.SDK_INT >= 29) isHardwareAccelerated else {
    val n = name.lowercase(); !(n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains(".sw."))
}

/** Asks Android which decoders exist and whether they are hardware or software; our own dav1d (AV1) and libvpx (VP9) count as software. */
class DeviceCaps : Caps {
    private val infos: List<MediaCodecInfo> by lazy { MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { !it.isEncoder } }

    private fun handles(i: MediaCodecInfo, codec: Codec, width: Int, height: Int, fps: Int): Boolean {
        if (i.supportedTypes.none { it.equals(codec.mime, true) }) return false
        val vc = try { i.getCapabilitiesForType(codec.mime).videoCapabilities } catch (_: Exception) { null } ?: return false
        val w = maxOf(width, height); val h = minOf(width, height)   // decoders list landscape limits; accept either orientation
        return try { vc.areSizeAndRateSupported(w, h, fps.toDouble()) } catch (_: Exception) { false }
    }

    override fun support(codec: Codec, width: Int, height: Int, fps: Int): Support = when {
        infos.any { it.isHardware() && handles(it, codec, width, height, fps) } -> Support.HARDWARE
        infos.any { !it.isHardware() && handles(it, codec, width, height, fps) } -> Support.SOFTWARE
        ours(codec, width, height, fps) -> Support.SOFTWARE
        else -> Support.NONE
    }

    private fun ours(codec: Codec, width: Int, height: Int, fps: Int) = NativeDecoders.vpxCan(codec, width, height, fps) ||
        (codec == Codec.AV1 && Dav1d.inUse && minOf(width, height) <= Dav1d.maxHeight && fps <= 60)

    override val softwareAv1Max: Int get() = if (Dav1d.inUse) Dav1d.maxHeight else SOFTWARE_AV1_MAX

    /** What the hardware and the software decoders of one codec manage: highest height and frame rate, 0 = none. */
    class CodecInfo(val codec: Codec, val hwHeight: Int, val hwFps: Int, val swHeight: Int, val swFps: Int) {
        val level get() = if (hwHeight > 0) Support.HARDWARE else if (swHeight > 0) Support.SOFTWARE else Support.NONE
        val short get() = when (level) { Support.HARDWARE -> "hardware"; Support.SOFTWARE -> "software"; Support.NONE -> "not supported" }
        val text get() = when (level) {
            Support.HARDWARE -> "Hardware accelerated up to ${hwHeight}p$hwFps" + if (swHeight > hwHeight) ", above that software" else ""
            Support.SOFTWARE -> "Software only (CPU) up to ${swHeight}p$swFps"
            Support.NONE -> "Not supported on this device"
        }
    }

    private val infoCache = HashMap<Codec, CodecInfo>()
    fun info(c: Codec): CodecInfo = infoCache.getOrPut(c) {
        fun top(hw: Boolean): Pair<Int, Int> {
            val list = infos.filter { it.isHardware() == hw }
            fun ok(h: Int, fps: Int) = list.any { handles(it, c, h * 16 / 9, h, fps) } || (!hw && ours(c, h * 16 / 9, h, fps))
            val h = listOf(2160, 1440, 1080, 720, 480, 360).firstOrNull { ok(it, 30) } ?: return 0 to 0
            return h to if (ok(h, 60)) 60 else 30
        }
        val (hh, hf) = top(true); val (sh, sf) = top(false)
        CodecInfo(c, hh, hf, sh, sf)
    }
}
