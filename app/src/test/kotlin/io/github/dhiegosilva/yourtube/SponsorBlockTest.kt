package io.github.dhiegosilva.yourtube

import io.github.dhiegosilva.yourtube.yt.SbCategory
import io.github.dhiegosilva.yourtube.yt.Segment
import io.github.dhiegosilva.yourtube.yt.SponsorBlock
import org.junit.Assert.*
import org.junit.Test

class SponsorBlockTest {
    private val answer = """[
      {"videoID":"other","hash":"abcd1234","segments":[{"category":"sponsor","actionType":"skip","segment":[1,9],"UUID":"x"}]},
      {"videoID":"vid12345678","hash":"abcd5678","segments":[
        {"category":"outro","actionType":"skip","segment":[300.5,320],"UUID":"u3"},
        {"category":"sponsor","actionType":"skip","segment":[10.25,40.5],"UUID":"u1"},
        {"category":"poi_highlight","actionType":"poi","segment":[50,50],"UUID":"u9"},
        {"category":"selfpromo","actionType":"mute","segment":[60,70],"UUID":"u8"},
        {"category":"chapter","actionType":"chapter","segment":[0,30],"UUID":"u7"},
        {"category":"intro","actionType":"skip","segment":[0,0.2],"UUID":"u6"}]}]"""

    @Test fun picksTheRightVideoAndOnlySkippableSegments() {
        val l = SponsorBlock.parse(answer, "vid12345678")
        assertEquals(listOf("u1", "u3"), l.map { it.uuid })               // sorted by start; poi, mute, chapter, tiny ones dropped
        assertEquals(SbCategory.SPONSOR, l[0].category)
        assertEquals(10250L, l[0].startMs); assertEquals(40500L, l[0].endMs)
        assertTrue(SponsorBlock.parse(answer, "nobody").isEmpty())
    }

    @Test fun hashPrefixIsFourHexCharsOfSha256() {
        assertEquals("ba78", SponsorBlock.hashPrefix("abc"))   // sha256("abc") = ba7816bf…
    }

    @Test fun coversStopsShortOfTheEnd() {
        val s = Segment(SbCategory.SPONSOR, 10_000, 20_000, "u")
        assertFalse(s.covers(9_999)); assertTrue(s.covers(10_000)); assertTrue(s.covers(19_599)); assertFalse(s.covers(19_600))
    }

    @Test fun cacheRoundTrip() {
        val l = SponsorBlock.parse(answer, "vid12345678")
        val back = SponsorBlock.readCache(SponsorBlock.writeCache(l))
        assertEquals(l.map { Triple(it.category, it.startMs, it.endMs) }, back.map { Triple(it.category, it.startMs, it.endMs) })
        assertEquals(listOf("u1", "u3"), back.map { it.uuid })
        assertTrue(SponsorBlock.readCache("").isEmpty())
    }
}
