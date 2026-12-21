package io.github.dhiegosilva.yourtube

import io.github.dhiegosilva.yourtube.player.*
import io.github.dhiegosilva.yourtube.yt.*
import org.junit.Assert.*
import org.junit.Test

class PlannerTest {
    private fun v(c: Codec, h: Int, fps: Int = 30, br: Int = h * 1000 * fps / 30) = VStream("u/$c/$h/$fps", 1, c, h * 16 / 9, h, fps, br, "video/mp4")
    private val aac = AStream("a/aac", 140, "mp4a.40.2", 128, "audio/mp4")
    private val opus = AStream("a/opus", 251, "opus", 160, "audio/webm")
    private val streams = listOf(Codec.H264, Codec.VP9, Codec.AV1).flatMap { c -> listOf(1080, 720, 480, 360).map { v(c, it) } }
    private fun video(live: Boolean = false, hls: String? = "hls", muxed: List<MStream> = emptyList(), vs: List<VStream> = streams) =
        ResolvedVideo("id", "t", "c", null, 100, live, hls, vs, listOf(opus, aac), muxed, null)
    /** hw/sw: codecs with hardware/software decoders; hwMaxFps: frame rate above which the hardware decoder gives up (software takes over if listed). */
    private fun caps(hw: Set<Codec>, sw: Set<Codec> = emptySet(), maxH: Int = 1080, hwMaxFps: Int = 60, swMaxFps: Int = 60) = object : Caps {
        override fun support(codec: Codec, width: Int, height: Int, fps: Int) = when {
            height > maxH -> Support.NONE
            codec in hw && fps <= hwMaxFps -> Support.HARDWARE
            codec in sw && fps <= swMaxFps -> Support.SOFTWARE
            else -> Support.NONE
        }
    }
    private fun Plan?.adaptive() = this as Plan.Adaptive

    @Test fun autoPicksHardwareCodecAtMaxHeight() {
        val p = Planner(video(), PlayPrefs(maxHeight = 720), caps(hw = setOf(Codec.H264), sw = setOf(Codec.VP9, Codec.AV1)))
        val a = p.first().adaptive(); assertEquals(Codec.H264, a.video.codec); assertEquals(720, a.video.height); assertTrue(a.audio.isOpus)
    }
    @Test fun userChoiceWinsButFallsBackToWhatTheDeviceCanDo() {
        val p = Planner(video(), PlayPrefs(codecPref = Codec.AV1, maxHeight = 1080), caps(hw = setOf(Codec.H264), sw = setOf(Codec.VP9)))
        assertEquals(Codec.VP9, p.first().adaptive().video.codec)   // AV1 has no decoder at all: the next in the chain, VP9
        val q = Planner(video(), PlayPrefs(codecPref = Codec.VP9, maxHeight = 1080), caps(hw = setOf(Codec.H264), sw = setOf(Codec.VP9)))
        assertEquals(Codec.VP9, q.first().adaptive().video.codec)
    }
    @Test fun chosenCodecChainsDownToH264() {
        val p = { c: Codec -> Planner(video(), PlayPrefs(codecPref = c), caps(hw = setOf(Codec.H264))).codecOrder() }
        assertEquals(listOf(Codec.AV1, Codec.VP9, Codec.H264), p(Codec.AV1))
        assertEquals(listOf(Codec.VP9, Codec.H264, Codec.AV1), p(Codec.VP9))
        assertEquals(listOf(Codec.H264, Codec.VP9, Codec.AV1), p(Codec.H264))
        val noAv1 = Planner(video(), PlayPrefs(codecPref = Codec.AV1, maxHeight = 1080), caps(hw = setOf(Codec.H264)))
        assertEquals(Codec.H264, noAv1.first().adaptive().video.codec)   // neither AV1 nor VP9 decodable: H.264
    }
    @Test fun av1OnlyOnAHardwareDecoder() {
        // AV1 has only a software decoder here: never chosen, not even when picked; VP9 plays
        val sw = Planner(video(), PlayPrefs(codecPref = Codec.AV1, maxHeight = 1080), caps(hw = setOf(Codec.H264), sw = setOf(Codec.VP9, Codec.AV1)))
        assertEquals(Codec.VP9, sw.first().adaptive().video.codec)
        val auto = Planner(video(), PlayPrefs(maxHeight = 1080), caps(hw = emptySet(), sw = setOf(Codec.VP9, Codec.AV1)))
        assertEquals(Codec.VP9, auto.first().adaptive().video.codec)
        // a hardware decoder is never limited by what a software one managed
        val r = Planner(video(), PlayPrefs(codecPref = Codec.AV1, maxHeight = 1080, learned = mapOf(Codec.AV1 to 480)), caps(hw = setOf(Codec.AV1)))
        assertEquals(1080, r.first().adaptive().video.height)
    }
    @Test fun autoPrefersTheNewestHardwareCodec() {
        val order = { hw: Set<Codec>, sw: Set<Codec> -> Planner(video(), PlayPrefs(maxHeight = 1080), caps(hw, sw)).first().adaptive().video.codec }
        assertEquals(Codec.AV1, order(setOf(Codec.AV1, Codec.VP9, Codec.H264), emptySet()))
        assertEquals(Codec.VP9, order(setOf(Codec.VP9, Codec.H264), emptySet()))
        assertEquals(Codec.H264, order(setOf(Codec.H264), setOf(Codec.VP9)))   // hardware H.264 beats software VP9
    }
    @Test fun aFatalErrorOnOpusFirstTriesTheSamePictureWithAac() {
        val p = Planner(video(), PlayPrefs(maxHeight = 720), caps(hw = setOf(Codec.H264), sw = setOf(Codec.VP9)))
        val first = p.first().adaptive(); assertTrue(first.audio.isOpus)
        val next = p.next(first, Reason.FATAL).adaptive()
        assertEquals(first.video, next.video); assertTrue(next.audio.isAac)
        val after = p.next(next, Reason.FATAL).adaptive()   // then the other codec, still with AAC
        assertEquals(Codec.VP9, after.video.codec); assertTrue(after.audio.isAac)
    }
    @Test fun audioIsAlwaysTheBestOpusAacOnlyWithoutIt() {
        assertTrue(Planner(video(), PlayPrefs(), caps(hw = setOf(Codec.H264))).first().adaptive().audio.isOpus)
        assertTrue(io.github.dhiegosilva.yourtube.music.AudioPick.best(listOf(aac))!!.isAac)
        assertTrue(io.github.dhiegosilva.yourtube.music.AudioPick.best(listOf(aac, opus), aac = true)!!.isAac)
    }
    @Test fun ladderCarriesEveryResolutionUpToTheCeilingWhenAllHaveIndexRanges() {
        val r = io.github.dhiegosilva.yourtube.yt.Ranges(0L..700L, 701L..2000L)
        val vs = listOf(1080, 720, 480, 360).map { v(Codec.H264, it).copy(ranges = r) }
        val res = video(hls = null, vs = vs)
        val a = Planner(res, PlayPrefs(maxHeight = 360, ceiling = 1080), caps(hw = setOf(Codec.H264))).first().adaptive()
        assertEquals(360, a.video.height)                                       // starts at the mobile limit
        assertEquals(listOf(1080, 720, 480, 360), a.ladder.map { it.height })   // can switch up to the Wi-Fi limit
        val noRanges = res.copy(video = vs.map { it.copy(ranges = null) })
        assertEquals(1, Planner(noRanges, PlayPrefs(maxHeight = 360, ceiling = 1080), caps(hw = setOf(Codec.H264))).first().adaptive().ladder.size)
    }
    @Test fun fatalErrorTriesOtherCodecThenLowerResolutionThenHlsThenMuxed() {
        val pl = Planner(video(muxed = listOf(MStream("m", 18, 360, "video/mp4"))), PlayPrefs(maxHeight = 480), caps(hw = setOf(Codec.H264), sw = setOf(Codec.VP9)))
        var p: Plan? = pl.first(); val seen = mutableListOf<String>()
        while (p != null) { seen += p.key; p = pl.next(p, Reason.FATAL) }
        assertEquals(seen.size, seen.toSet().size)               // never the same plan twice
        assertTrue(seen.first().startsWith("a:H264:480"))
        assertTrue(seen.any { it.startsWith("a:VP9:480:30:") })   // other codec at the same height (keys end with the audio itag)
        assertTrue(seen.indexOf("hls:480") > seen.indexOfLast { it.startsWith("a:VP9:360:30:") })   // HLS only after all resolutions
        assertEquals("m:360", seen.last())                       // combined stream is the last resort
    }
    @Test fun heavyDecodingStepsDownInResolutionWithTheSameCodec() {
        val pl = Planner(video(), PlayPrefs(maxHeight = 1080), caps(hw = setOf(Codec.H264)))
        val a = pl.first().adaptive(); assertEquals(1080, a.video.height)
        val b = pl.next(a, Reason.HEAVY).adaptive(); assertEquals(Codec.H264, b.video.codec); assertEquals(720, b.video.height)
        val c = pl.next(b, Reason.SLOW).adaptive(); assertEquals(480, c.video.height)
    }
    @Test fun sixtyFpsIsPlayedWhenTheVideoHasItAndTheDeviceCanDecodeIt() {
        val vs = listOf(v(Codec.H264, 720, 60), v(Codec.H264, 720, 30), v(Codec.H264, 480, 30))
        val a = Planner(video(vs = vs), PlayPrefs(maxHeight = 720, maxFps = 60), caps(hw = setOf(Codec.H264))).first().adaptive()
        assertEquals(720, a.video.height); assertEquals(60, a.video.fps)
    }
    @Test fun thirtyFpsAtTheSameHeightWhenSixtyIsNotDecodable() {
        val vs = listOf(v(Codec.H264, 720, 60), v(Codec.H264, 720, 30), v(Codec.H264, 480, 60))
        val a = Planner(video(vs = vs), PlayPrefs(maxHeight = 720, maxFps = 60), caps(hw = setOf(Codec.H264), hwMaxFps = 30)).first().adaptive()
        assertEquals(720, a.video.height); assertEquals(30, a.video.fps)
    }
    @Test fun hardwareThirtyBeatsSoftwareSixtyAtTheSameHeight() {
        val vs = listOf(v(Codec.H264, 720, 60), v(Codec.H264, 720, 30))
        val a = Planner(video(vs = vs), PlayPrefs(maxHeight = 720, maxFps = 60), caps(hw = setOf(Codec.H264), sw = setOf(Codec.H264), hwMaxFps = 30)).first().adaptive()
        assertEquals(30, a.video.fps)
    }
    @Test fun troubleOnSixtyTriesThirtyAtTheSameHeightFirstAndStaysAtThirty() {
        val vs = listOf(720, 480).flatMap { listOf(v(Codec.H264, it, 60), v(Codec.H264, it, 30)) }
        val pl = Planner(video(vs = vs), PlayPrefs(maxHeight = 720, maxFps = 60), caps(hw = setOf(Codec.H264)))
        val a = pl.first().adaptive(); assertEquals(60, a.video.fps)
        val b = pl.next(a, Reason.HEAVY).adaptive(); assertEquals(720, b.video.height); assertEquals(30, b.video.fps)
        val c = pl.next(b, Reason.HEAVY).adaptive(); assertEquals(480, c.video.height); assertEquals(30, c.video.fps)
    }
    @Test fun thirtyFpsByDefault() {
        val vs = listOf(v(Codec.H264, 720, 60), v(Codec.H264, 720, 30), v(Codec.H264, 480, 30))
        val a = Planner(video(vs = vs), PlayPrefs(maxHeight = 720), caps(hw = setOf(Codec.H264))).first().adaptive()
        assertEquals(720, a.video.height); assertEquals(30, a.video.fps)
        val typical60 = listOf(v(Codec.H264, 1080, 60), v(Codec.H264, 720, 60), v(Codec.H264, 480, 30))   // how YouTube offers 60 fps uploads
        assertEquals(480, Planner(video(vs = typical60), PlayPrefs(maxHeight = 720), caps(hw = setOf(Codec.H264))).first().adaptive().video.height)
    }
    @Test fun sixtyOnlyVideoStillPlaysWhenTheSwitchIsOff() {
        val a = Planner(video(vs = listOf(v(Codec.H264, 720, 60))), PlayPrefs(maxHeight = 720), caps(hw = setOf(Codec.H264))).first().adaptive()
        assertEquals(60, a.video.fps)
    }
    @Test fun liveUsesHls() { val p = Planner(video(live = true), PlayPrefs(), caps(hw = setOf(Codec.H264))).first(); assertTrue(p is Plan.Hls) }
    @Test fun noPlayableStreamAnywhereGivesNull() {
        assertNull(Planner(video(hls = null, vs = emptyList()), PlayPrefs(), caps(hw = emptySet())).first())
    }
}
