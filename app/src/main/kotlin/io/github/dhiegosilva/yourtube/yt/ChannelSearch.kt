package io.github.dhiegosilva.yourtube.yt

import io.github.dhiegosilva.yourtube.auth.InnerTubeAccount.Companion.find
import io.github.dhiegosilva.yourtube.auth.InnerTubeAccount.Companion.seconds
import io.github.dhiegosilva.yourtube.auth.InnerTubeAccount.Companion.text
import io.github.dhiegosilva.yourtube.auth.InnerTubeAccount.Companion.thumb
import org.json.JSONObject

/** A playlist listed on a channel (its "Playlists" tab, or a hit of a search inside the channel). */
data class PlaylistEntry(val id: String, val title: String, val thumb: String?, val count: String)

/** One page of a channel tab or of a search inside a channel; [more] loads the next one. */
class TabPage(val videos: List<VideoItem>, val playlists: List<PlaylistEntry>, val more: (suspend () -> TabPage)?)

/** YouTube's search box of a channel page ("Search" tab of the channel), read from the InnerTube browse answer. */
object ChannelSearch {
    /** The channel's "Search" tab: this protobuf value is the same for every channel, the text and channel id go next to it. */
    private const val PARAMS = "EgZzZWFyY2jyBgQKAloA"

    fun firstBody(channelId: String, query: String, lang: String, country: String): String =
        base(lang, country).put("browseId", channelId).put("params", PARAMS).put("query", query).toString()

    fun nextBody(token: String, lang: String, country: String): String = base(lang, country).put("continuation", token).toString()

    private fun base(lang: String, country: String) = JSONObject().put("context", JSONObject().put("client",
        JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250101.00.00").put("hl", lang).put("gl", country)))

    class Parsed(val videos: List<VideoItem>, val playlists: List<PlaylistEntry>, val token: String?)

    fun parse(json: String, fallbackChannel: String, channelId: String): Parsed {
        val root = JSONObject(json)
        val videos = find(root, "videoRenderer").mapNotNull { v ->
            val id = v.optString("videoId").ifEmpty { return@mapNotNull null }
            val live = find(v, "thumbnailOverlayTimeStatusRenderer").any { it.optString("style") == "LIVE" } ||
                find(v, "metadataBadgeRenderer").any { it.optString("style") == "BADGE_STYLE_TYPE_LIVE_NOW" }
            // a stream announced for later has no length and no views yet
            if (v.has("upcomingEventData")) return@mapNotNull null
            VideoItem(id, text(v.opt("title")), text(v.opt("ownerText")).ifEmpty { fallbackChannel }, channelId,
                "https://i.ytimg.com/vi/$id/mqdefault.jpg", seconds(text(v.opt("lengthText"))),
                listOf(text(v.opt("viewCountText")), if (live) "" else text(v.opt("publishedTimeText"))).filter { it.isNotEmpty() }.joinToString(" · "), live)
        }
        val playlists = find(root, "playlistRenderer").mapNotNull { p ->
            val id = p.optString("playlistId").ifEmpty { return@mapNotNull null }
            val t = p.optJSONArray("thumbnails")?.optJSONObject(0)
            PlaylistEntry(id, text(p.opt("title")), thumb(t), p.optString("videoCount"))
        }
        val token = find(root, "continuationItemRenderer").firstNotNullOfOrNull { c ->
            c.optJSONObject("continuationEndpoint")?.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.isNotEmpty() } }
        return Parsed(videos, playlists, token)
    }
}
