package io.github.dhiegosilva.yourtube

import io.github.dhiegosilva.yourtube.auth.InnerTubeAccount.Companion.find
import io.github.dhiegosilva.yourtube.auth.InnerTubeAccount.Companion.seconds
import io.github.dhiegosilva.yourtube.auth.InnerTubeAccount.Companion.strings
import io.github.dhiegosilva.yourtube.auth.InnerTubeAccount.Companion.text
import io.github.dhiegosilva.yourtube.auth.InnerTubeAccount.Companion.thumb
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
}
