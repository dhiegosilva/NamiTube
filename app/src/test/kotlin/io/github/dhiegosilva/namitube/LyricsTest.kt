package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.music.Lyrics
import io.github.dhiegosilva.namitube.music.LyricsRepo
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsTest {
    @Test fun parsesLrcWithSeveralStamps() {
        val l = LyricsRepo.parseLrc("[00:10.90] Over worked\n[00:14.25][01:02.5] Chorus\n[ar:Someone]\n")
        assertEquals(listOf(10_900L, 14_250L, 62_500L), l.map { it.ms })
        assertEquals("Chorus", l[2].text)
    }

    @Test fun findsTheCurrentLine() {
        val l = Lyrics(listOf(Lyrics.Line(1000, "a"), Lyrics.Line(5000, "b"), Lyrics.Line(9000, "c")), true, "")
        assertEquals(-1, l.lineAt(500)); assertEquals(0, l.lineAt(1000)); assertEquals(1, l.lineAt(8999)); assertEquals(2, l.lineAt(60_000))
    }

    @Test fun cleansYoutubeTitles() {
        assertEquals("Lovetok" to "Softspoken", LyricsRepo.clean("Lovetok", "Softspoken - Topic"))
        assertEquals("Forever" to "Chris Brown", LyricsRepo.clean("Chris Brown - Forever (Official HD Video)", "ChrisBrownVEVO"))
        assertEquals("Calm Down" to "Rema, Selena Gomez", LyricsRepo.clean("Rema, Selena Gomez - Calm Down (Official Music Video)", "Selena Gomez"))
        assertEquals("KALYANI (with Shreya Ghoshal)" to "MONEY VERSE RECORDS and ARJN", LyricsRepo.clean("KALYANI (with Shreya Ghoshal) OFFICIAL MUSIC VIDEO | ARJN | KDS", "MONEY VERSE RECORDS and ARJN"))
    }
}

class LocalOrderTest {
    @Test fun naturalOrder() {
        val names = listOf("Episode 10.mp4", "Episode 2.mp4", "episode 1.mp4", "Bonus.mkv")
        assertEquals(listOf("Bonus.mkv", "episode 1.mp4", "Episode 2.mp4", "Episode 10.mp4"), names.sortedWith { a, b -> io.github.dhiegosilva.namitube.local.LocalLibrary.natural(a, b) })
    }
}
