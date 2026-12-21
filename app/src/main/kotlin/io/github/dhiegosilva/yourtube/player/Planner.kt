package io.github.dhiegosilva.yourtube.player

import io.github.dhiegosilva.yourtube.tr

import io.github.dhiegosilva.yourtube.music.AudioPick
import io.github.dhiegosilva.yourtube.yt.AStream
import io.github.dhiegosilva.yourtube.yt.Codec
import io.github.dhiegosilva.yourtube.yt.MStream
import io.github.dhiegosilva.yourtube.yt.ResolvedVideo
import io.github.dhiegosilva.yourtube.yt.VStream

enum class Support { NONE, SOFTWARE, HARDWARE }

/** What this device can decode. */
interface Caps { fun support(codec: Codec, width: Int, height: Int, fps: Int): Support }

/**
 * User choices that steer the plan. codecPref == null means "auto" (hardware decoders first, AV1 before VP9 before H.264). [maxHeight] = the limit of the network
 * in use now; [ceiling] = the highest limit of any network (Wi-Fi), so the plan carries the resolutions to switch up to later.
 */
data class PlayPrefs(
    val codecPref: Codec? = null,
    val maxHeight: Int = 720,
    val maxFps: Int = 30,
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
    class Hls(val url: String, val capHeight: Int) : Plan("hls:$capHeight", "HLS")
    /** A downloaded video: picture and sound from two local files. */
    class Local(val videoFile: String, val audioFile: String, desc: String) : Plan("local", tr("Downloaded {0}", desc))
    /** A file from Local Media (content:// URI), played as it is. */
    class File(val uri: String) : Plan("file", tr("Local file"))
}

enum class Reason { FATAL, HEAVY, SLOW }

/**
 * Decides what to play and what to try next.
 *  - First choice: the highest resolution up to the maximum, at the highest frame rate allowed (30 fps, or 60 fps when the user
 *    switched it on and the device can decode it), with the chosen codec or, on "auto", a hardware-decoded one.
 *  - Any problem on a 60 fps stream first tries the same resolution at 30 fps.
 *  - Heavy decoding (dropped frames) and a slow network then step down in resolution with the same codec.
 *  - Fatal errors (decoder refuses, bad stream) first try the same picture with AAC sound when the sound was Opus (the audio
 *    language stays the chosen one), then another video codec, lower resolutions, HLS, a combined stream. HLS and the combined
 *    stream come last because they carry YouTube's default sound, which on dubbed videos can be a dub of the user's language.
 */
class Planner(private val v: ResolvedVideo, private val prefs: PlayPrefs, private val caps: Caps) {
    private val tried = mutableSetOf<String>()
    private var aacAudio = false          // set once an Opus plan failed: the following plans use the AAC stream of the same language
    private var fpsLimit = prefs.maxFps   // the user's choice (30 or 60); drops to 30 once a 60 fps stream caused trouble

    private fun audio(): AStream? = AudioPick.best(v.audioTracks.firstOrNull { it.id == prefs.audioTrack }?.streams ?: v.audio, aac = aacAudio, allowDub = prefs.audioTrack != null)

    /**
     * Codec order. A chosen codec starts a chain from the newest to the oldest codec: AV1 -> VP9 -> H.264, VP9 -> H.264, H.264 alone;
     * the codecs above the choice come last, only when nothing else plays. A codec the device cannot decode is skipped by [best]
     * (AV1 also when only a software decoder exists). "Auto": hardware decoders before software ones, the newest codec first.
     */
    fun codecOrder(height: Int = prefs.maxHeight): List<Codec> {
        prefs.codecPref?.let { c ->
            val chain = listOf(Codec.AV1, Codec.VP9, Codec.H264)
            return chain.dropWhile { it != c } + chain.takeWhile { it != c }.reversed()
        }
        val ref = v.video.filter { it.height <= height }.maxByOrNull { it.height }
        fun rank(c: Codec) = when (if (ref != null) caps.support(c, ref.width, ref.height, 30) else Support.SOFTWARE) {
            Support.HARDWARE -> 0; Support.SOFTWARE -> if (c == Codec.AV1) 9 else 1; Support.NONE -> 9
        }
        // hardware first, and among equals the newest codec: AV1, then VP9, then H.264
        return Codec.entries.sortedWith(compareBy({ rank(it) }, { -it.ordinal }))
    }

    /**
     * Best stream of a codec at or below [maxH]: the highest resolution the device can decode; at that resolution a hardware
     * decoder beats a software one, then the higher frame rate wins, then the higher bitrate.
     */
    fun best(codec: Codec, maxH: Int): VStream? {
        val ok = v.video.mapNotNull { s ->
            if (s.codec != codec || s.height !in 1..maxH || s.fps > fpsLimit) return@mapNotNull null
            val support = caps.support(s.codec, s.width, s.height, s.fps)
            if (codec == Codec.AV1 && support != Support.HARDWARE) return@mapNotNull null   // AV1 only on a hardware decoder (CPU decoding is too slow); VP9 comes next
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
        if (v.live) return v.hlsUrl?.let { Plan.Hls(it, prefs.maxHeight) }.fresh()
        for (c in codecOrder()) adaptive(c, prefs.maxHeight).fresh()?.let { return it }
        if (fpsLimit < Int.MAX_VALUE && v.video.any { it.fps > fpsLimit }) {   // a video offered only at 60 fps: better 60 than nothing
            fpsLimit = Int.MAX_VALUE
            for (c in codecOrder()) adaptive(c, prefs.maxHeight).fresh()?.let { return it }
        }
        return fallbackTail()
    }

    /** The plan after [from] failed or turned out too heavy; null when nothing is left. */
    fun next(from: Plan, reason: Reason): Plan? {
        tried += from.key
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

    private fun fallbackTail(): Plan? {
        v.hlsUrl?.let { Plan.Hls(it, prefs.maxHeight) }.fresh()?.let { return it }
        return v.muxed.sortedByDescending { it.height }.firstOrNull { it.height <= maxOf(prefs.maxHeight, 360) }?.let { Plan.Muxed(it) }.fresh()
    }
}
