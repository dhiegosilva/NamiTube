package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.net.YtDownloader
import io.github.dhiegosilva.namitube.yt.Codec
import io.github.dhiegosilva.namitube.yt.Resolver
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Network test: NAMITUBE_LIVE=1. AV1 is offered at the small sizes and the added addresses serve data. */
class LiveLowAv1Test {
    @Test fun lowResolutionAv1() = runBlocking {
        assumeTrue(System.getenv("NAMITUBE_LIVE") == "1")
        val d = YtDownloader()
        val v = Resolver(d).resolve("aqz-KE-bpKQ")
        val av1 = v.video.filter { it.codec == Codec.AV1 }.sortedBy { it.height }
        println("AV1 " + av1.joinToString { "${it.height}p${it.fps}/${it.itag} ${it.ranges != null}" })
        for (h in listOf(144, 240, 360)) assertTrue("no AV1 at ${h}p", av1.any { it.height == h })
        d.client.newCall(Request.Builder().url(av1.first { it.height == 360 }.url).header("Range", "bytes=0-999").build()).execute().use {
            assertEquals(206, it.code)
        }
    }
}
