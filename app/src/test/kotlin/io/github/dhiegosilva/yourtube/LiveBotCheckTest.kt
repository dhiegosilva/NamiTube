package io.github.dhiegosilva.yourtube

import io.github.dhiegosilva.yourtube.net.YtDownloader
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfo

/**
 * YouTube's bot check: with and without the visitor id header, does the extraction pass and does the middle of the audio
 * stream download (stream addresses of a rejected visitor stop after ~1 MB)?
 *   YOURTUBE_LIVE=1 ./gradlew :app:testDebugUnitTest --tests '*LiveBotCheck*' -i
 */
class LiveBotCheckTest {
    @Test fun visitorHeader() {
        assumeTrue(System.getenv("YOURTUBE_LIVE") == "1")
        val dl = YtDownloader(); NewPipe.init(dl, Localization("en", "GB"), ContentCountry("AT"))
        val ids = (System.getenv("YOURTUBE_VIDEO") ?: "kJQP7kiw5Fk,fJ9rUzIMcZQ").split(',')
        for (header in listOf(false, true)) {
            YtDownloader.visitorHeader = header
            for (id in ids) {
                val out = runCatching {
                    val a = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id").audioStreams.filter { it.isUrl }.maxByOrNull { it.averageBitrate }!!
                    val len = a.itagItem?.contentLength ?: 4_000_000
                    val mid = len / 2
                    dl.client.newCall(Request.Builder().url(a.content).header("User-Agent", YtDownloader.USER_AGENT).header("Range", "bytes=$mid-${mid + 100_000}").build()).execute().use { "itag ${a.itagItem?.id}, middle of the stream: HTTP ${it.code}" }
                }.getOrElse { "${it::class.simpleName}: ${it.message?.take(90)}" }
                println("RESULT header=$header $id -> $out")
            }
        }
        YtDownloader.visitorHeader = true
    }
}
