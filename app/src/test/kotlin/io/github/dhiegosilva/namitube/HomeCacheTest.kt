package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.auth.MusicHome
import io.github.dhiegosilva.namitube.auth.MusicPick
import io.github.dhiegosilva.namitube.yt.VideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HomeCacheTest {
    private fun file() = File.createTempFile("home", ".json").apply { delete(); deleteOnExit() }

    @Test fun survivesARestartWithEveryField() {
        val f = file()
        val video = VideoItem("a", "Title", "Channel", "UC1", "https://i/t.jpg", 61, "1.2M views", live = true, short = true, published = 5, views = 1200000)
        val bare = VideoItem("b", "Other", "")
        val pick = MusicPick("RDTMAK1", null, "My mix", "Songs", null)
        HomeCache(f) { 100 }.apply { put("video.live", "Live now", listOf(video, bare)); putAccount(MusicHome(listOf(pick), emptyList())); flush() }
        val again = HomeCache(f) { 200 }
        val shelf = again.shelf("video.live")!!
        assertEquals("Live now", shelf.title)
        assertEquals(listOf(video, bare), shelf.items)
        assertTrue(again.fresh(shelf.at))
        val home = again.account()!!.home
        assertEquals("RDTMAK1", home.mixes.single().playlistId)
        assertNull(home.mixes.single().videoId)
        assertTrue(home.listenAgain.isEmpty())
    }

    @Test fun getsOldAndCanBeCleared() {
        val f = file()
        var time = 1000L
        val c = HomeCache(f) { time }
        c.put("k", "t", List(80) { VideoItem("$it", "t", "c") })
        assertEquals(50, c.shelf("k")!!.items.size)
        time += HomeCache.FRESH_MS
        assertFalse(c.fresh(c.shelf("k")!!.at))
        c.clear(); c.flush()
        assertNull(HomeCache(f).shelf("k"))
        f.writeText("not json")
        assertNull(HomeCache(f).account())
    }
}
