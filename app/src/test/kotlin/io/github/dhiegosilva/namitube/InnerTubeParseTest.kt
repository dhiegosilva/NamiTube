package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.auth.InnerTubeAccount.Companion.find
import io.github.dhiegosilva.namitube.auth.InnerTubeAccount.Companion.homeShelves
import io.github.dhiegosilva.namitube.auth.InnerTubeAccount.Companion.pickHome
import io.github.dhiegosilva.namitube.auth.InnerTubeAccount.Companion.queueItems
import io.github.dhiegosilva.namitube.auth.InnerTubeAccount.Companion.seconds
import io.github.dhiegosilva.namitube.auth.InnerTubeAccount.Companion.strings
import io.github.dhiegosilva.namitube.auth.InnerTubeAccount.Companion.text
import io.github.dhiegosilva.namitube.auth.InnerTubeAccount.Companion.thumb
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class InnerTubeParseTest {
    private val j = JSONObject("""{"contents":{"a":[{"itemSectionRenderer":{"contents":[
        {"channelRenderer":{"channelId":"UC1","title":{"simpleText":"One"},"thumbnail":{"thumbnails":[{"url":"//yt3.ggpht.com/s88"},{"url":"//yt3.ggpht.com/s176"}]}}},
        {"channelRenderer":{"channelId":"UC2","title":{"runs":[{"text":"Tw"},{"text":"o"}]}}},
        {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"TOK"}}}}]}}]},
        "header":{"pageHeaderViewModel":{"metadata":{"rows":[{"text":{"content":"Liked videos"}},{"text":{"content":"4,984 videos"}}]}}}}""")

    @Test fun findsNested() {
        val c = find(j, "channelRenderer")
        assertEquals(listOf("UC1", "UC2"), c.map { it.getString("channelId") })
        assertEquals("One", text(c[0].get("title"))); assertEquals("Two", text(c[1].get("title")))
        assertEquals("https://yt3.ggpht.com/s176", thumb(c[0].getJSONObject("thumbnail")))
        assertEquals("TOK", find(j, "continuationCommand").single().getString("token"))
    }

    @Test fun countAndDuration() {
        assertEquals(listOf("Liked videos", "4,984 videos"), strings(j.getJSONObject("header")))
        assertEquals(225L, seconds("3:45")); assertEquals(3725L, seconds("1:02:05"))
    }

    private fun card(title: String, nav: String, play: String? = null) = """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"$title"}]},
        "subtitle":{"runs":[{"text":"Artist • 2026"}]},"navigationEndpoint":{$nav}""" +
        (play?.let { ""","thumbnailOverlay":{"a":{"watchPlaylistEndpoint":{"playlistId":"$it"}}}""" } ?: "") + "}}"
    private fun shelf(title: String, vararg cards: String) = """{"musicCarouselShelfRenderer":{"header":{"b":{"title":{"runs":[{"text":"$title"}]}}},"contents":[${cards.joinToString(",")}]}}"""

    @Test fun musicHomeMixesAndListenAgain() {
        val page = """{"c":[${shelf("Listen again",
                card("Road trip", """"browseEndpoint":{"browseId":"VLPL1"}""", "PL1"),
                card("A song", """"watchEndpoint":{"videoId":"abc"}"""),
                card("An artist", """"browseEndpoint":{"browseId":"UC9"}"""))},
            ${shelf("Mixed for you", card("My Mix 1", """"watchPlaylistEndpoint":{"playlistId":"RDTMAK5uy_b"}"""),
                card("My Supermix", """"browseEndpoint":{}""", "RDTMAK5uy_a"))}]}"""
        val home = pickHome(homeShelves(JSONObject(page)))
        assertEquals(listOf("My Supermix", "My Mix 1"), home.mixes.map { it.title })
        assertEquals(listOf("Road trip" to "PL1", "A song" to null), home.listenAgain.map { it.title to it.playlistId })
        assertEquals("abc", home.listenAgain[1].videoId)
    }

    @Test fun mixQueueLeavesOutCounterparts() {
        fun song(id: String) = """{"playlistPanelVideoRenderer":{"videoId":"$id","title":{"runs":[{"text":"T$id"}]},
            "shortBylineText":{"runs":[{"text":"Band"}]},"lengthText":{"runs":[{"text":"3:45"}]}}}"""
        val q = queueItems(JSONObject("""{"c":[${song("a")},{"playlistPanelVideoWrapperRenderer":{"primaryRenderer":${song("b")},
            "counterpart":[{"counterpartRenderer":${song("b2")}}]}},${song("a")}]}"""))
        assertEquals(listOf("a", "b"), q.map { it.id })
        assertEquals(listOf("Ta", "Band", "225"), listOf(q[0].title, q[0].channel, q[0].durationSec.toString()))
    }
}
