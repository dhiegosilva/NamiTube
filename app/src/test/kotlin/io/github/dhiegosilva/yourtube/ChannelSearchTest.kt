package io.github.dhiegosilva.yourtube

import io.github.dhiegosilva.yourtube.yt.ChannelSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelSearchTest {
    private val json = """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
        {"itemSectionRenderer":{"contents":[
          {"videoRenderer":{"videoId":"aqz-KE-bpKQ","title":{"runs":[{"text":"Big Buck "},{"text":"Bunny"}]},"lengthText":{"simpleText":"10:34"},
            "viewCountText":{"simpleText":"1.2M views"},"publishedTimeText":{"simpleText":"14 years ago"},"ownerText":{"runs":[{"text":"Blender"}]}}},
          {"videoRenderer":{"videoId":"liveid","title":{"simpleText":"Live now"},"viewCountText":{"runs":[{"text":"300 watching"}]},
            "thumbnailOverlays":[{"thumbnailOverlayTimeStatusRenderer":{"style":"LIVE"}}]}},
          {"videoRenderer":{"videoId":"soon","title":{"simpleText":"Premiere"},"upcomingEventData":{"startTime":"1"}}},
          {"playlistRenderer":{"playlistId":"PL123","title":{"simpleText":"Open movies"},"videoCount":"7","thumbnails":[{"thumbnails":[{"url":"https://i.ytimg.com/a.jpg"}]}]}},
          {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"TOK"}}}}]}}]}}}}]}}}"""

    @Test fun parsesVideosPlaylistsAndToken() {
        val p = ChannelSearch.parse(json, "Fallback", "UC1")
        assertEquals(listOf("aqz-KE-bpKQ", "liveid"), p.videos.map { it.id })
        val v = p.videos[0]
        assertEquals("Big Buck Bunny", v.title); assertEquals(634L, v.durationSec); assertEquals("Blender", v.channel); assertEquals("UC1", v.channelId)
        assertEquals("1.2M views · 14 years ago", v.info)
        assertTrue(p.videos[1].live); assertEquals("Fallback", p.videos[1].channel)
        assertEquals(1, p.playlists.size); assertEquals("PL123", p.playlists[0].id); assertEquals("Open movies", p.playlists[0].title)
        assertEquals("7", p.playlists[0].count); assertEquals("https://i.ytimg.com/a.jpg", p.playlists[0].thumb)
        assertEquals("TOK", p.token)
    }

    @Test fun emptyResult() {
        val p = ChannelSearch.parse("""{"contents":{}}""", "x", "UC1")
        assertTrue(p.videos.isEmpty()); assertTrue(p.playlists.isEmpty()); assertNull(p.token)
    }

    @Test fun requestBodies() {
        val b = org.json.JSONObject(ChannelSearch.firstBody("UC1", "big buck", "de", "AT"))
        assertEquals("UC1", b.getString("browseId")); assertEquals("big buck", b.getString("query")); assertEquals("de", b.getJSONObject("context").getJSONObject("client").getString("hl"))
        assertEquals("T", org.json.JSONObject(ChannelSearch.nextBody("T", "en", "US")).getString("continuation"))
    }
}
