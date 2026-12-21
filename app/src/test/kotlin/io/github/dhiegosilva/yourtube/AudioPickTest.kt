package io.github.dhiegosilva.yourtube

import io.github.dhiegosilva.yourtube.music.AudioPick
import io.github.dhiegosilva.yourtube.yt.AStream
import io.github.dhiegosilva.yourtube.yt.Resolver
import org.junit.Assert.assertEquals
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType

class AudioPickTest {
    private fun a(itag: Int, codec: String, br: Int, drc: Boolean = false) = AStream("u/$itag/$drc", itag, codec, br, "audio/x", drc = drc)
    private val opus = a(251, "opus", 160)
    private val aac = a(140, "mp4a.40.2", 128)

    @Test fun bestQualityWhateverTheCodec() {
        assertEquals(opus, AudioPick.best(listOf(aac, opus)))
        val aac256 = a(141, "mp4a.40.2", 256)
        assertEquals(aac256, AudioPick.best(listOf(opus, aac, aac256)))
    }

    @Test fun aDubIsNeverPlayedUnlessChosen() {
        val dub = AStream("https://x/videoplayback?xtags=acont%3Ddubbed-auto%3Alang%3Dde-DE&itag=251", 251, "opus", 160, "audio/webm", track = "de-DE.10")
        val orig = AStream("https://x/videoplayback?xtags=acont%3Doriginal%3Alang%3Den-US&itag=140", 140, "mp4a.40.2", 128, "audio/mp4", track = "en-US.4")
        assertEquals(orig, AudioPick.best(listOf(dub, orig)))                          // better quality, but a dub
        assertEquals(dub, AudioPick.best(listOf(dub, orig), allowDub = true))          // the user picked that language
        assertEquals(dub, AudioPick.best(listOf(dub)))                                 // nothing else to play
    }

    @Test fun opusWinsATie() = assertEquals(opus, AudioPick.best(listOf(a(140, "mp4a.40.2", 160), opus)))

    @Test fun drcCopiesAndDolbyOnlyWhenNothingElse() {
        val drc = a(251, "opus", 160, drc = true)
        val ec3 = a(328, "ec-3", 384)
        assertEquals(opus, AudioPick.best(listOf(drc, ec3, opus, aac)))
        assertEquals(drc, AudioPick.best(listOf(drc)))
        assertEquals(ec3, AudioPick.best(listOf(ec3)))
    }

    @Test fun aacFallback() = assertEquals(aac, AudioPick.best(listOf(opus, aac), aac = true))

    @Test fun unknownBitrateUsesTheItag() = assertEquals(a(251, "opus", 0), AudioPick.best(listOf(a(251, "opus", 0), a(140, "mp4a.40.2", 0))))

    private fun s(track: String?, type: AudioTrackType?, name: String? = null, fmt: MediaFormat = MediaFormat.WEBMA) = AudioStream.Builder()
        .setId("x").setContent("https://x/$track/$type/$fmt", true).setMediaFormat(fmt).setAverageBitrate(128)
        .setAudioTrackId(track).setAudioTrackName(name).setAudioTrackType(type).build()

    @Test fun originalTrackIsTheMarkedOne() {
        // the Opus streams carry no type at all, only the AAC one of the original is marked: the old filter took a dub's Opus
        val g = listOf(s("de.3", null), s("en.4", null), s("en.4", AudioTrackType.ORIGINAL, fmt = MediaFormat.M4A), s("fr.3", null)).groupBy { it.audioTrackId.orEmpty() }
        assertEquals("en.4", Resolver.originalTrack(g))
    }

    @Test fun originalTrackByNameOrByNotBeingADub() {
        assertEquals("es.4", Resolver.originalTrack(listOf(s("de.3", null, "German"), s("es.4", null, "Spanish (original)")).groupBy { it.audioTrackId.orEmpty() }))
        assertEquals("ja.4", Resolver.originalTrack(listOf(s("en.3", AudioTrackType.DUBBED), s("ja.4", null)).groupBy { it.audioTrackId.orEmpty() }))
    }

    @Test fun singleTrack() = assertEquals("", Resolver.originalTrack(listOf(s(null, null), s(null, null, fmt = MediaFormat.M4A)).groupBy { it.audioTrackId.orEmpty() }))
}

/** A real multi-language video: which track counts as original, and which stream plays. YOURTUBE_LIVE=1, YOURTUBE_VIDEO=<id>. */
class LiveAudioTrackTest {
    @Test fun originalTrackOfADubbedVideo() {
        org.junit.Assume.assumeTrue(System.getenv("YOURTUBE_LIVE") == "1")
        val dl = io.github.dhiegosilva.yourtube.net.YtDownloader()
        org.schabi.newpipe.extractor.NewPipe.init(dl, org.schabi.newpipe.extractor.localization.Localization("de", "AT"), org.schabi.newpipe.extractor.localization.ContentCountry("AT"))
        val id = System.getenv("YOURTUBE_VIDEO") ?: "0e3GPea1Tyg"
        val info = org.schabi.newpipe.extractor.stream.StreamInfo.getInfo(org.schabi.newpipe.extractor.ServiceList.YouTube, "https://www.youtube.com/watch?v=$id")
        info.videoOnlyStreams.filter { it.isUrl }.forEach { println("V itag=${it.itagItem?.id} ${it.codec} ${it.height}p${it.fps}") }
        info.audioStreams.filter { it.isUrl }.forEach { println("A itag=${it.itagItem?.id} ${it.codec} br=${it.averageBitrate} track=${it.audioTrackId} type=${it.audioTrackType} drc=${it.itagItem?.isDrc()} name=${it.audioTrackName}") }
        val groups = info.audioStreams.filter { it.isUrl }.groupBy { it.audioTrackId.orEmpty() }
        val orig = Resolver.originalTrack(groups)
        println("ORIGINAL TRACK: $orig  (of ${groups.size})")
        val old = info.audioStreams.filter { it.isUrl && (it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL) }
        println("OLD FILTER would consider tracks: ${old.map { it.audioTrackId }.distinct()}")
    }
}
