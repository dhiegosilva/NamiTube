package io.github.dhiegosilva.yourtube

import io.github.dhiegosilva.yourtube.net.YtDownloader
import io.github.dhiegosilva.yourtube.yt.Resolver
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class LiveWholeChannelTest {
    @Test fun everyUploadAndHlsLanguages() = runBlocking {
        assumeTrue(System.getenv("YOURTUBE_LIVE") == "1")
        val dl = YtDownloader(); val r = Resolver(dl)
        val channel = "UCX6OQ3DkcsbYNE6H8uQQuVA"
        var page = r.publicPlaylist("UULF" + channel.drop(2)); var n = page.videos.size; var pages = 1
        val first = page.videos.size
        while (page.more != null && pages < 40) { page = page.more!!(); n += page.videos.size; pages++ }
        println("UPLOADS first page $first, total $n in $pages pages")
        val own = r.channel(channel).items.size
        println("CHANNEL TAB first page $own")
        assertTrue(n > own)
        val v = r.resolve("0e3GPea1Tyg")
        println("TRACKS ${v.audioTracks.size} hls=${v.hlsUrl != null} muxed=${v.muxed.size}")
        v.hlsUrl?.let { u ->
            val text = dl.client.newCall(Request.Builder().url(u).header("User-Agent", YtDownloader.USER_AGENT).build()).execute().use { it.body!!.string() }
            val media = text.lines().filter { it.startsWith("#EXT-X-MEDIA:") && "TYPE=AUDIO" in it }
            println("HLS audio renditions ${media.size}, languages " + media.mapNotNull { Regex("LANGUAGE=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }.distinct().take(12))
            println("HLS original " + media.firstOrNull { "original" in it.lowercase() }?.replace(Regex("URI=\"[^\"]*\""), "URI=…")?.take(220))
        }
        Unit
    }
}
