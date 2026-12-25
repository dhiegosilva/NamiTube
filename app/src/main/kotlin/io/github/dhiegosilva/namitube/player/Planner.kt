package io.github.dhiegosilva.namitube.player

import io.github.dhiegosilva.namitube.tr

import io.github.dhiegosilva.namitube.music.AudioPick
import io.github.dhiegosilva.namitube.yt.AStream
import io.github.dhiegosilva.namitube.yt.Codec
import io.github.dhiegosilva.namitube.yt.MStream
import io.github.dhiegosilva.namitube.yt.ResolvedVideo
import io.github.dhiegosilva.namitube.yt.VStream

enum class Support { NONE, SOFTWARE, HARDWARE }

/** Up to this height AV1 also plays on Android's own software decoder; above it that is too slow. */
const val SOFTWARE_AV1_MAX = 480

/** What this device can decode. */
interface Caps {
    fun support(codec: Codec, width: Int, height: Int, fps: Int): Support
    /** The tallest AV1 worth decoding on the CPU (more with dav1d than with Android's decoder). */
    val softwareAv1Max: Int get() = SOFTWARE_AV1_MAX
}

/** Saving data does not take the picture below this height while another codec reaches higher. */
const val SAVER_FLOOR = 360

/**
 * User choices that steer the plan. [dataSaver] = the codec that needs the least data wins, even at a lower resolution; else
 * (quality) the wanted resolution wins, in whichever codec offers it. [maxHeight] = the limit of the network in use now;
 * [ceiling] = the highest limit of any network (Wi-Fi), so the plan carries the resolutions to switch up to later.
 */
data class PlayPrefs(
    val dataSaver: Boolean = false,
    val maxHeight: Int = 720,
    val ceiling: Int = 0,
    /** An audio language chosen in the player (AudioTrack.id); null = the original. */
    val audioTrack: String? = null,
    /** Per codec, the tallest video a software decoder managed here (Prefs.learnedHeight): taller ones are not chosen. */
    val learned: Map<Codec, Int> = emptyMap(),
)

sealed class Plan(val key: String, val label: String) {
    /**
     * Separate picture and sound. [ladder] = the same codec at every resolution up to the ceiling, highest first: with index ranges
     * for all of them it plays through a DASH manifest and switches resolution on the fly (network change, step-down) without
     * dropping what is buffered; [video] is the resolution it starts with.
     */
    class Adaptive(val video: VStream, val audio: AStream, val ladder: List<VStream> = listOf(video)) : Plan(
        "a:${video.codec}:${video.height}:${video.fps}:${audio.itag}",
        "${video.codec.label} ${video.height}p${if (video.fps > 30) video.fps.toString() else ""} + ${audio.codecName.substringBefore('.')}")
    class Muxed(val stream: MStream) : Plan("m:${stream.height}", tr("Combined {0}p", stream.height))
    /** [language] = the audio language the video was playing in (BCP 47), null when it has only one. */
    class Hls(val url: String, val capHeight: Int, val language: String? = null) : Plan("hls:$capHeight", "HLS")
    /** A downloaded video: picture and sound from two local files. */
    class Local(val videoFile: String, val audioFile: String, desc: String) : Plan("local", tr("Downloaded {0}", desc))
    /** A file from Local Media (content:// URI), played as it is. */
    class File(val uri: String) : Plan("file", tr("Local file"))
}

/** FATAL: this plan failed; HEAVY / SLOW: too much for the decoder / the network; DENIED: YouTube refused the address even after a fresh lookup (403/410). */
enum class Reason { FATAL, HEAVY, SLOW, DENIED }

/**
 * Decides what to play and what to try next.
 *  - First choice: the highest resolution up to the maximum at the frame rate YouTube offers there (60 fps when the device can
 *    decode it). Quality: any codec that reaches that resolution, hardware decoders first. Data saving: AV1, then VP9, then H.264,
 *    also where that means a lower resolution (not below [SAVER_FLOOR]).
 *  - Any problem on a 60 fps stream first tries the same resolution at 30 fps.
 *  - Heavy decoding (dropped frames) and a slow network then step down in resolution with the same codec.
 *  - Fatal errors (decoder refuses, bad stream) first try the same picture with AAC sound when the sound was Opus, then another
 *    video codec, lower resolutions, HLS, a combined stream.
 *  - The audio language never changes on the way: HLS is asked for the same one, and the combined stream (YouTube's default sound,
 *    often a dub) is left out for videos with several languages.
 *  - AV1 on the CPU only up to [Caps.softwareAv1Max], and in quality mode only where no other codec reaches that height.
 */
class Planner(private val v: ResolvedVideo, private val prefs: PlayPrefs, private val caps: Caps) {
    private val tried = mutableSetOf<String>()
    private var aacAudio = false          // set once an Opus plan failed: the following plans use the AAC stream of the same language
    private var fpsLimit = Int.MAX_VALUE  // whatever YouTube offers; drops to 30 once a 60 fps stream caused trouble

    private fun audio(): AStream? = AudioPick.best(v.audioTracks.firstOrNull { it.id == prefs.audioTrack }?.streams ?: v.audio, aac = aacAudio, allowDub = prefs.audioTrack != null)

    /**
     * Codec order for pictures up to [height]. Data saving: the best compression first (AV1, VP9, H.264), putting aside the codecs
     * that would stay below [SAVER_FLOOR]. Quality: the codecs that reach the highest resolution first, among them the
     * hardware-decoded ones, then the newest.
     */
    fun codecOrder(height: Int = prefs.maxHeight): List<Codec> {
        val newest = Codec.entries.sortedByDescending { it.ordinal }
        val top = newest.associateWith { best(it, height) }
        fun tall(c: Codec) = top[c]?.height ?: 0
        if (prefs.dataSaver) {
            val floor = minOf(SAVER_FLOOR, newest.maxOf { tall(it) })
            return newest.sortedBy { if (tall(it) >= floor) 0 else 1 }   // stable: the compression order stays
        }
        fun software(c: Codec) = if (top[c]?.let { caps.support(it.codec, it.width, it.height, it.fps) } == Support.HARDWARE) 0 else 1
        return newest.sortedWith(compareByDescending<Codec> { tall(it) }.thenBy { software(it) })
    }

    /**
     * Best stream of a codec at or below [maxH]: the highest resolution the device can decode; at that resolution a hardware
     * decoder beats a software one, then the higher frame rate wins, then the higher bitrate.
     */
    fun best(codec: Codec, maxH: Int): VStream? {
        val ok = v.video.mapNotNull { s ->
            if (s.codec != codec || s.height !in 1..maxH || s.fps > fpsLimit) return@mapNotNull null
            val support = caps.support(s.codec, s.width, s.height, s.fps)
            // AV1 on the CPU only when small enough, and when not saving data only where no other codec is as tall
            if (codec == Codec.AV1 && support == Support.SOFTWARE && (s.height > caps.softwareAv1Max || (!prefs.dataSaver &&
                    v.video.any { it.codec != Codec.AV1 && it.fps <= fpsLimit && it.height in s.height..maxH && caps.support(it.codec, it.width, it.height, it.fps) != Support.NONE }))) return@mapNotNull null
            if (support != Support.HARDWARE && s.height > (prefs.learned[codec] ?: Int.MAX_VALUE)) return@mapNotNull null   // too slow before, on this device
            // 10-bit (HDR) streams only on hardware decoders: software 10-bit is too slow anyway
            if (support == Support.NONE || (support != Support.HARDWARE && s.codecs.split('.').getOrNull(3)?.toIntOrNull()?.let { it > 8 } == true)) return@mapNotNull null
            s to support
        }
        val top = ok.maxOfOrNull { it.first.height } ?: return null
        return ok.filter { it.first.height == top }.maxWithOrNull(compareBy({ it.second.ordinal }, { it.first.fps }, { it.first.bitrate }))?.first
    }

    private fun adaptive(codec: Codec, maxH: Int): Plan? {
        val s = best(codec, maxH) ?: return null
        val top = maxOf(prefs.ceiling, maxH)
        // one stream per resolution (the one best() picks there), all with index ranges, or just the one stream
        val ladder = v.video.filter { it.codec == codec && it.height <= top }.map { it.height }.distinct().sortedDescending()
            .mapNotNull { h -> best(codec, h)?.takeIf { it.height == h } }
        val dash = if (s.ranges != null && ladder.all { it.ranges != null }) ladder.ifEmpty { listOf(s) } else listOf(s)
        return Plan.Adaptive(s, audio() ?: return null, if (s in dash) dash else listOf(s))
    }

    private fun Plan?.fresh(): Plan? = this?.takeIf { it.key !in tried }?.also { tried += it.key }

    fun first(): Plan? {
        if (v.live) return hls().fresh()
        for (c in codecOrder()) adaptive(c, prefs.maxHeight).fresh()?.let { return it }
        return fallbackTail()
    }

    /** The plan after [from] failed or turned out too heavy; null when nothing is left. */
    fun next(from: Plan, reason: Reason): Plan? {
        tried += from.key
        // every separate stream of the video is refused the same way, so another codec or resolution cannot help: HLS (or a combined stream) next
        if (reason == Reason.DENIED) return fallbackTail()
        if (from is Plan.Adaptive) {
            val h = from.video.height
            if (reason == Reason.FATAL && !from.audio.isAac && !aacAudio) {
                aacAudio = true
                adaptive(from.video.codec, h).fresh()?.takeIf { (it as Plan.Adaptive).audio.isAac }?.let { return it }
            }
            if (from.video.fps > 30 && fpsLimit > 30) {
                fpsLimit = 30   // same resolution at 30 fps: half the decoding work and a lower bitrate
                adaptive(from.video.codec, h).fresh()?.let { return it }
            }
            if (reason != Reason.FATAL) adaptive(from.video.codec, h - 1).fresh()?.let { return it }
            for (step in stepsBelow(h)) for (c in codecOrder(step)) adaptive(c, step).fresh()?.let { return it }
        }
        return fallbackTail()
    }

    private fun stepsBelow(h: Int) = listOf(2160, 1440, 1080, 720, 480, 360, 240, 144).filter { it <= h } + listOf(h).filter { it < 144 }

    /** The language of the chosen audio track, else of the original one; null for videos with one language. */
    private fun language(): String? = (v.audioTracks.firstOrNull { it.id == prefs.audioTrack } ?: v.audioTracks.firstOrNull { it.original })?.id?.substringBefore('.')

    private fun hls(): Plan? = v.hlsUrl?.let { Plan.Hls(it, prefs.maxHeight, language()) }

    private fun fallbackTail(): Plan? {
        hls().fresh()?.let { return it }
        if (v.audioTracks.isNotEmpty()) return null
        return v.muxed.sortedByDescending { it.height }.firstOrNull { it.height <= maxOf(prefs.maxHeight, 360) }?.let { Plan.Muxed(it) }.fresh()
    }
}
