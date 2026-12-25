package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.net.YtDownloader
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

class LiveAudioTracksTest {
    @Test fun tracks() {
        assumeTrue(System.getenv("NAMITUBE_LIVE") == "1")
        NewPipe.init(YtDownloader(), Localization("de", "AT"), ContentCountry("AT"))
        val q = System.getenv("NAMITUBE_Q") ?: "Mr. Sujano PlayStation Keeping Tariff Refunds Emulation on Android"
        val ex = ServiceList.YouTube.getSearchExtractor(q, listOf("videos"), ""); ex.fetchPage()
        val hit = ex.initialPage.items.filterIsInstance<StreamInfoItem>().first()
        println("HIT ${hit.name} ${hit.url} by ${hit.uploaderName}")
        val info = StreamInfo.getInfo(ServiceList.YouTube, hit.url)
        println("LANG title=${info.name}")
        info.audioStreams.forEach { println("AUDIO id=${it.audioTrackId} name=${it.audioTrackName} type=${it.audioTrackType} loc=${it.audioLocale} itag=${it.itagItem?.id} codec=${it.codec} br=${it.averageBitrate}") }
    }
}
