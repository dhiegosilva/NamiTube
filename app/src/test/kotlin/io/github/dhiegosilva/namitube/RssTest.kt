package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.yt.Rss
import org.junit.Assert.assertEquals
import org.junit.Test

class RssTest {
    @Test fun parsesEntries() {
        val xml = """<feed><entry><id>yt:video:abc123DEF45</id><yt:videoId>abc123DEF45</yt:videoId><title>A &amp; B &quot;x&quot;</title>
            <author><name>Chan</name><uri>u</uri></author><published>2026-12-18T10:20:30+00:00</published></entry>
            <entry><yt:videoId>zzz</yt:videoId><title>Second</title><author><name>Chan</name></author><published>2026-12-17T10:20:30+00:00</published><media:group><media:community><media:statistics views="0"/></media:community></media:group></entry></feed>"""
        val e = Rss.parse(xml, "UC1")
        assertEquals(2, e.size); assertEquals("abc123DEF45", e[0].item.id); assertEquals("A & B \"x\"", e[0].item.title); assertEquals("Chan", e[0].item.channel)
        assertEquals(1797589230000L, e[0].publishedMs)
        assertEquals(-1L, e[0].views); assertEquals(0L, e[1].views)   // 0 views: maybe a premiere that has not started
    }
}
