package io.github.dhiegosilva.yourtube

import io.github.dhiegosilva.yourtube.player.PlayLog
import io.github.dhiegosilva.yourtube.yt.Resolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlayLogTest {
    @Test fun staysBelowTwiceTheLimitAndKeepsTheNewestLines() {
        val d = File(System.getProperty("java.io.tmpdir"), "playlog-test-${System.nanoTime()}")
        PlayLog.useDir(d)
        PlayLog.clear()
        assertTrue(PlayLog.isEmpty())
        repeat(6000) { PlayLog.add("PLAY", "id$it", "x".repeat(100)) }
        val size = d.listFiles().orEmpty().sumOf { it.length() }
        assertTrue("size $size", size < 2 * PlayLog.MAX + 1024)
        val t = PlayLog.text()
        assertTrue(t.length <= 80_000)
        assertTrue(t.trimEnd().endsWith("x".repeat(100)) && t.contains("id5999"))
        assertFalse(t.contains(" id0 "))
        PlayLog.clear(); assertTrue(PlayLog.isEmpty()); d.deleteRecursively()
    }

    @Test fun ageIsWorkedOutFromTheUploadTime() {
        val now = System.currentTimeMillis()
        assertEquals("2 hours ago", Resolver.age(now - 2 * 3600_000L - 5000))
        assertEquals("1 day ago", Resolver.age(now - 26 * 3600_000L))
        assertEquals("3 weeks ago", Resolver.age(now - 22 * 86400_000L))
        assertEquals("", Resolver.age(0))
    }
}
