package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.yt.Rss
import org.junit.Assert.assertEquals
import org.junit.Test

class RssShortsTest {
    private fun entry(id: String, path: String) = """<entry><yt:videoId>$id</yt:videoId><title>T $id</title><link rel="alternate" href="https://www.youtube.com/$path"/>
        <author><name>Chan</name></author><published>2026-12-18T10:20:30+00:00</published></entry>"""

    @Test fun shortsAreMarkedAndGetThePortraitFriendlyThumbnail() {
        val l = Rss.parse("<feed>${entry("aaaaaaaaaaa", "watch?v=aaaaaaaaaaa")}${entry("bbbbbbbbbbb", "shorts/bbbbbbbbbbb")}</feed>", "UCx")
        assertEquals(listOf(false, true), l.map { it.item.short })
        assertEquals("https://i.ytimg.com/vi/bbbbbbbbbbb/hqdefault.jpg", l[1].item.thumb)
    }
}
