package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.net.YtDownloader
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * Live checks against YouTube for music mode (run with NAMITUBE_LIVE=1, skipped otherwise):
 * the YouTube Music radio mix used for radio and smart downloads, and the search used to replace unavailable songs.
 */
class LiveMusicTest {
    companion object {
        @BeforeClass @JvmStatic fun init() {
            if (System.getenv("NAMITUBE_LIVE") == "1") NewPipe.init(YtDownloader(), Localization("de", "AT"), ContentCountry("AT"))
        }
    }

    @Test fun radioMixHasSongs() {
        assumeTrue(System.getenv("NAMITUBE_LIVE") == "1")
        val id = "kZLMFoMGdyE"   // Summer Wars - Out of Touch
        val items = PlaylistInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id&list=RDAMVM$id").relatedItems.filterIsInstance<StreamInfoItem>()
        println("radio: ${items.size} items, e.g. ${items.take(5).map { it.name }}")
        assertTrue(items.size >= 10)
    }

    @Test fun musicSearchFindsSameSong() {
        assumeTrue(System.getenv("NAMITUBE_LIVE") == "1")
        val ex = ServiceList.YouTube.getSearchExtractor("Lovetok Softspoken", listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
        ex.fetchPage()
        val first = ex.initialPage.items.filterIsInstance<StreamInfoItem>().first()
        println("replacement: ${first.name} by ${first.uploaderName}")
        assertTrue(first.name.equals("Lovetok", true))
    }

    @Test fun musicChartHasSongs() {
        assumeTrue(System.getenv("NAMITUBE_LIVE") == "1")
        val items = PlaylistInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/playlist?list=PL4fGSI1pDJn5kI81J1fYWK5eZRl1zJ5kM").relatedItems.filterIsInstance<StreamInfoItem>()
        println("chart: ${items.size} items, e.g. ${items.take(3).map { it.name }}")
        assertTrue(items.size >= 10)
    }
}
