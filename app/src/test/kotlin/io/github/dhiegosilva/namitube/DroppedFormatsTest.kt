package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.yt.Codec
import io.github.dhiegosilva.namitube.yt.DroppedFormats
import io.github.dhiegosilva.namitube.yt.VStream
import org.junit.Assert.assertEquals
import org.junit.Test

class DroppedFormatsTest {
    private fun format(itag: Int, codecs: String, height: Int, extra: String = "") =
        """{"itag":$itag,"url":"https://v/$itag?a=1","mimeType":"video/mp4; codecs=\"$codecs\"","width":${height * 16 / 9},"height":$height,
           "fps":30,"bitrate":1000,"contentLength":"5000","initRange":{"start":"0","end":"699"},"indexRange":{"start":"700","end":"999"}$extra}"""

    private val answer = """{"streamingData":{"adaptiveFormats":[${format(134, "avc1.4d401e", 360)},${format(396, "av01.0.01M.08", 360)},
        ${format(696, "av01.0.01M.10", 360, ""","colorInfo":{"transferCharacteristics":"COLOR_TRANSFER_CHARACTERISTICS_SMPTEST2084"}""")}]}}"""

    private val listed = listOf(VStream("https://v/134?a=1&cpn=abc", 134, Codec.H264, 640, 360, 30, 1000, "video/mp4"))

    @Test fun addsTheAv1TheExtractorDropped() {
        val s = DroppedFormats.av1(listOf(answer), listed).single()
        assertEquals(396, s.itag)
        assertEquals(Codec.AV1, s.codec)
        assertEquals("https://v/396?a=1&cpn=abc", s.url)
        assertEquals("av01.0.01M.08", s.codecs)
        assertEquals(700L..999L, s.ranges!!.index)
        assertEquals(5000L, s.contentLength)
    }

    @Test fun leavesAnAnswerFromAnotherClientAlone() {
        assertEquals(0, DroppedFormats.av1(listOf(answer), listOf(listed[0].copy(url = "https://other/134"))).size)
        assertEquals(0, DroppedFormats.av1(listOf("not json"), listed).size)
    }
}
