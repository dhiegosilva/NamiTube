package io.github.dhiegosilva.yourtube

import io.github.dhiegosilva.yourtube.net.YtDownloader
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

class LiveKioskTest {
    @Test fun sources() {
        assumeTrue(System.getenv("YOURTUBE_LIVE") == "1")
        val dl = YtDownloader()
        NewPipe.init(dl, Localization("de", "AT"), ContentCountry("AT"))
        val s = ServiceList.YouTube
        println("FILTERS " + s.searchQHFactory.availableContentFilter.toList())
        for (c in listOf("US", "AT")) try {
            NewPipe.setupLocalization(Localization("en", c), ContentCountry(c))
            val ex = s.kioskList.getExtractorById("trending_music", null); ex.fetchPage()
            println("MUSICKIOSK $c ${ex.initialPage.items.size}")
        } catch (e: Exception) { println("MUSICKIOSK $c FAIL ${e.message}") }
        NewPipe.setupLocalization(Localization("de", "AT"), ContentCountry("AT"))
        // YouTube Music chart playlists (candidates)
        for (id in listOf("PL4fGSI1pDJn6puJdseH2Rt9sMvt9E2M4i", "PL4fGSI1pDJn6O1LS0XSdF3RyO0Rq_LDeI", "PL4fGSI1pDJn5kI81J1fYWK5eZRl1zJ5kM", "PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI", "PL4fGSI1pDJn69On1f-8NAvX_CYlx7QyZc")) try {
            val p = PlaylistInfo.getInfo(s, "https://www.youtube.com/playlist?list=$id")
            println("PLAYLIST $id '${p.name}' by ${p.uploaderName} items=${p.relatedItems.size} first=${p.relatedItems.firstOrNull()?.name?.take(40)}")
        } catch (e: Exception) { println("PLAYLIST $id FAIL ${e.javaClass.simpleName} ${e.message?.take(80)}") }
        // shorts via search
        for (q in listOf("#shorts")) try {
            val ex = s.getSearchExtractor(q, listOf("videos"), ""); ex.fetchPage()
            val it = ex.initialPage.items.filterIsInstance<StreamInfoItem>()
            println("SEARCH $q n=${it.size} short=${it.count { x -> x.isShortFormContent }} durations=${it.take(8).map { x -> x.duration }} urls=${it.take(2).map { x -> x.url }}")
        } catch (e: Exception) { println("SEARCH FAIL ${e.message}") }
        // shorts in RSS and shorts thumbnail
        dl.client.newCall(Request.Builder().url("https://www.youtube.com/feeds/videos.xml?channel_id=UCX6OQ3DkcsbYNE6H8uQQuVA").build()).execute().use { r ->
            val b = r.body!!.string(); println("RSS shorts links=" + Regex("youtube.com/shorts/").findAll(b).count() + " watch links=" + Regex("watch\\?v=").findAll(b).count())
            Regex("shorts/([\\w-]{11})").find(b)?.groupValues?.get(1)?.let { id ->
                for (n in listOf("oardefault.jpg", "oar2.jpg", "hqdefault.jpg", "mqdefault.jpg")) dl.client.newCall(Request.Builder().url("https://i.ytimg.com/vi/$id/$n").head().build()).execute().use { h -> println("THUMB $n ${h.code} ${h.header("content-length")}") }
            }
        }
    }
}
