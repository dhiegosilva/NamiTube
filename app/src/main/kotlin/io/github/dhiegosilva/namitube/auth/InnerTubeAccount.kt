package io.github.dhiegosilva.namitube.auth

import io.github.dhiegosilva.namitube.tr

import io.github.dhiegosilva.namitube.yt.Channel
import io.github.dhiegosilva.namitube.yt.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper

/**
 * The account behind the in-app Google sign-in: the same internal API ("InnerTube", youtubei/v1) that youtube.com itself calls,
 * with the session cookies and the SAPISIDHASH header a signed-in browser sends. No Google Cloud project, no API quota, no
 * "unverified app" screen. The response layout is YouTube's and can change, so parsing walks the JSON for the renderers it needs
 * instead of following fixed paths.
 */
class InnerTubeAccount(private val session: CookieSession, private val http: OkHttpClient) : Account {

    class SessionExpired : Exception(tr("Your Google sign-in has expired. Sign in again."))

    private val webVersion by lazy { runCatching { YoutubeParsingHelper.getClientVersion() }.getOrNull() ?: WEB_VERSION }
    private val musicVersion by lazy { runCatching { YoutubeParsingHelper.getYoutubeMusicClientVersion() }.getOrNull() ?: MUSIC_VERSION }

    private suspend fun call(endpoint: String, body: JSONObject = JSONObject(), music: Boolean = false): JSONObject = withContext(Dispatchers.IO) {
        if (!session.active) throw SessionExpired()
        val origin = if (music) "https://music.youtube.com" else "https://www.youtube.com"
        val client = JSONObject().put("clientName", if (music) "WEB_REMIX" else "WEB").put("clientVersion", if (music) musicVersion else webVersion)
            .put("hl", "en").put("gl", "AT")
        body.put("context", JSONObject().put("client", client).put("user", JSONObject().put("lockedSafetyMode", false)))
        val rq = Request.Builder().url("$origin/youtubei/v1/$endpoint?prettyPrint=false")
            .header("User-Agent", UA).header("Cookie", session.header()).header("Authorization", session.authorization(origin))
            .header("Origin", origin).header("X-Origin", origin).header("Referer", "$origin/").header("X-Goog-AuthUser", "0")
            .header("X-Youtube-Client-Name", if (music) "67" else "1").header("X-Youtube-Client-Version", if (music) musicVersion else webVersion)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(rq).execute().use { r ->
            session.update(r.headers("Set-Cookie"))
            val text = r.body?.string().orEmpty()
            if (r.code == 401) throw SessionExpired()
            if (!r.isSuccessful) throw IllegalStateException(runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull() ?: "HTTP ${r.code}")
            JSONObject(text.ifEmpty { "{}" })
        }
    }

    // ------------------------------------------------------------------ Account

    override suspend fun me(): Pair<String, String?>? {
        val h = find(call("account/account_menu"), "activeAccountHeaderRenderer").firstOrNull() ?: throw SessionExpired()
        return text(h.opt("accountName")) to thumb(h.optJSONObject("accountPhoto"))
    }

    override suspend fun subscriptions(): List<Channel> {
        val out = LinkedHashMap<String, Channel>()
        var j = call("browse", JSONObject().put("browseId", "FEchannels"))
        var pages = 0
        while (true) {
            for (c in find(j, "channelRenderer")) {
                val id = c.optString("channelId").ifEmpty { continue }
                out[id] = Channel(id, text(c.opt("title")), thumb(c.optJSONObject("thumbnail")))
            }
            val next = continuation(j) ?: break
            if (++pages > 30 || out.size >= 1000) break
            j = call("browse", JSONObject().put("continuation", next))
        }
        if (out.isEmpty()) {   // layout changed: the guide (left menu) lists subscriptions as well
            for (g in find(call("guide"), "guideEntryRenderer")) {
                val id = g.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
                if (id.startsWith("UC")) out[id] = Channel(id, text(g.opt("formattedTitle")).ifEmpty { g.optString("title") }, thumb(g.optJSONObject("thumbnail")))
            }
        }
        return out.values.sortedBy { it.title.lowercase() }
    }

    override suspend fun playlistItems(playlistId: String, all: Boolean, onPage: ((List<VideoItem>, Int) -> Unit)?): List<VideoItem> {
        // Liked music through YouTube Music: youtube.com hides songs that are unavailable as videos (resolveSong replaces those)
        var music = playlistId == "LM"
        var j = call("browse", JSONObject().put("browseId", "VL$playlistId"), music)
        var page = items(j, music)
        if (page.isEmpty() && music) { music = false; j = call("browse", JSONObject().put("browseId", "VL$playlistId")); page = items(j, music) }
        val out = ArrayList<VideoItem>(); val seen = HashSet<String>()
        val total = total(j)
        while (true) {
            page.forEach { if (seen.add(it.id)) out += it }
            val next = continuation(j)
            onPage?.invoke(out.toList(), if (next == null) out.size else maxOf(total, out.size + 1))
            if (!all || next == null || out.size >= 5000) break
            j = call("browse", JSONObject().put("continuation", next), music)
            page = items(j, music)
            if (page.isEmpty()) break
        }
        return out
    }

    override suspend fun musicHome(): MusicHome {
        var j = call("browse", JSONObject().put("browseId", "FEmusic_home"), music = true)
        val shelves = ArrayList(homeShelves(j))
        var pages = 0   // the page arrives a few shelves at a time
        while (pages++ < 3 && (shelves.none { it.first == LISTEN_AGAIN } || shelves.none { s -> s.second.any(::isMix) })) {
            val next = continuation(j) ?: break
            j = call("browse", JSONObject().put("continuation", next), music = true)
            shelves += homeShelves(j)
        }
        return pickHome(shelves)
    }

    override suspend fun musicQueue(playlistId: String): List<VideoItem> =
        queueItems(call("next", JSONObject().put("playlistId", playlistId).put("isAudioOnly", true), music = true))

    override suspend fun rating(videoId: String): Int {
        val j = call("next", JSONObject().put("videoId", videoId))
        val s = likeStatus(j)
        return when (s) { "LIKE" -> 1; "DISLIKE" -> 2; else -> 0 }
    }

    override suspend fun subscribe(channelId: String) { call("subscription/subscribe", JSONObject().put("channelIds", JSONArray().put(channelId)).put("params", "EgIIAhgA")) }

    override suspend fun unsubscribe(channelId: String) { call("subscription/unsubscribe", JSONObject().put("channelIds", JSONArray().put(channelId)).put("params", "CgIIAhgA")) }

    override suspend fun savePlaylist(playlistId: String, save: Boolean) {
        call(if (save) "like/like" else "like/removelike", JSONObject().put("target", JSONObject().put("playlistId", playlistId)))
    }

    override suspend fun rate(videoId: String, status: Int) {
        call(when (status) { 1 -> "like/like"; 2 -> "like/dislike"; else -> "like/removelike" }, JSONObject().put("target", JSONObject().put("videoId", videoId)))
    }

    /** The /next answer carries the account's rating as "likeStatus": "LIKE", "DISLIKE" or "INDIFFERENT" (in more than one place). */
    private fun likeStatus(root: Any?): String? {
        when (root) {
            is JSONObject -> { val it = root.keys(); while (it.hasNext()) { val k = it.next(); val v = root.opt(k)
                if (k == "likeStatus" && v is String && v != "INDIFFERENT") return v
                if (v is JSONObject || v is JSONArray) likeStatus(v)?.let { return it } } }
            is JSONArray -> for (i in 0 until root.length()) likeStatus(root.opt(i))?.let { return it }
        }
        return null
    }

    /** The playlists a video can be added to, i.e. the account's own ones (Watch later included), from the "Save" dialog's API. */
    override suspend fun playlists(videoId: String?): List<Playlist> {
        val j = call("playlist/get_add_to_playlist", JSONObject().put("videoIds", JSONArray().put(videoId ?: ANY_VIDEO)).put("excludeWatchLater", false))
        val counts = runCatching { libraryCounts() }.getOrDefault(emptyMap())
        return find(j, "playlistAddToOptionRenderer").mapNotNull { p ->
            val id = p.optString("playlistId").ifEmpty { return@mapNotNull null }
            // "ALL" when the video is in the playlist (the tick in youtube.com's Save dialog), "NONE" when not
            Playlist(id, text(p.opt("title")), counts[id] ?: -1, has = videoId != null && p.optString("containsSelectedVideos") == "ALL")
        }
    }

    override suspend fun addToPlaylist(playlistId: String, videoIds: List<String>, onAdded: (Int) -> Unit) {
        var done = 0
        for (batch in videoIds.chunked(ADD_BATCH)) {
            val j = call("browse/edit_playlist", JSONObject().put("playlistId", playlistId).put("actions", addActions(batch, skipDuplicates = videoIds.size > 1)))
            if (j.optString("status").let { it.isNotEmpty() && it != "STATUS_SUCCEEDED" }) throw IllegalStateException(tr("YouTube refused ({0})", j.optString("status")))
            done += batch.size; onAdded(done)
        }
    }

    override suspend fun removeFromPlaylist(playlistId: String, videoId: String) {
        if (playlistId == "LL" || playlistId == "LM") {    // liked lists: what youtube.com's / YouTube Music's like button does
            call("like/removelike", JSONObject().put("target", JSONObject().put("videoId", videoId)), music = playlistId == "LM"); return
        }
        // youtube.com's Save dialog unticking a playlist: by video id, no need for the entry's own id
        val j = call("browse/edit_playlist", JSONObject().put("playlistId", playlistId)
            .put("actions", JSONArray().put(JSONObject().put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID").put("removedVideoId", videoId))))
        if (j.optString("status").let { it.isNotEmpty() && it != "STATUS_SUCCEEDED" }) throw IllegalStateException(tr("YouTube refused ({0})", j.optString("status")))
    }

    override suspend fun createPlaylist(title: String): String =
        call("playlist/create", JSONObject().put("title", title).put("privacyStatus", "PRIVATE")).optString("playlistId").ifEmpty { throw IllegalStateException(tr("YouTube did not create the playlist")) }

    // ------------------------------------------------------------------ parsing

    /** Video counts of the library's playlists ("12 videos" badges); best effort, the dialog API has none. */
    private suspend fun libraryCounts(): Map<String, Int> {
        val out = HashMap<String, Int>()
        val j = call("browse", JSONObject().put("browseId", "FEplaylist_aggregation"))
        for (l in find(j, "lockupViewModel")) {
            val id = l.optString("contentId").ifEmpty { continue }
            val n = strings(l).firstNotNullOfOrNull { COUNT.find(it)?.groupValues?.get(1)?.filter(Char::isDigit)?.toIntOrNull() } ?: continue
            out[id] = n
        }
        for (g in find(j, "gridPlaylistRenderer")) {
            val id = g.optString("playlistId").ifEmpty { continue }
            text(g.opt("videoCountText")).filter(Char::isDigit).toIntOrNull()?.let { out[id] = it }
        }
        return out
    }

    private fun items(j: JSONObject, music: Boolean): List<VideoItem> = if (music) musicItems(j) else find(j, "playlistVideoRenderer").mapNotNull { v ->
        val id = v.optString("videoId").ifEmpty { return@mapNotNull null }
        if (v.has("isPlayable") && !v.optBoolean("isPlayable")) return@mapNotNull null    // private / deleted
        val by = v.optJSONObject("shortBylineText")
        val chId = by?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
        VideoItem(id, text(v.opt("title")), text(by), chId?.ifEmpty { null }, "https://i.ytimg.com/vi/$id/mqdefault.jpg", v.optString("lengthSeconds").toLongOrNull() ?: 0)
    }.ifEmpty { lockups(j) }

    /** The 2025+ layout: every video is a "lockupViewModel" (title, channel row, duration badge). */
    private fun lockups(j: JSONObject): List<VideoItem> = find(j, "lockupViewModel").mapNotNull { l ->
        val type = l.optString("contentType")
        if (type.isNotEmpty() && type != "LOCKUP_CONTENT_TYPE_VIDEO") return@mapNotNull null
        val id = l.optString("contentId").takeIf { it.length == 11 } ?: return@mapNotNull null
        // a premiere or live stream that has not started (badge style "…UPCOMING…", whatever the language)
        if (l.optJSONObject("contentImage")?.toString()?.contains("UPCOMING") == true) return@mapNotNull null
        val meta = l.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return@mapNotNull null
        val title = text(meta.opt("title"))
        if (title.isEmpty() || title.startsWith("[Private") || title.startsWith("[Deleted")) return@mapNotNull null
        val first = meta.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")
            ?.optJSONObject(0)?.optJSONArray("metadataParts")?.optJSONObject(0)?.optJSONObject("text")
        val chId = first?.let { find(it, "browseEndpoint").firstOrNull()?.optString("browseId") }?.takeIf { it.startsWith("UC") }
        val badge = find(l.optJSONObject("contentImage"), "thumbnailBadgeViewModel").firstNotNullOfOrNull { b -> b.optString("text").takeIf { it.contains(':') } }
        VideoItem(id, title, first?.optString("content").orEmpty(), chId, "https://i.ytimg.com/vi/$id/mqdefault.jpg", badge?.let { seconds(it) } ?: 0)
    }

    private fun musicItems(j: JSONObject): List<VideoItem> = find(j, "musicResponsiveListItemRenderer").mapNotNull { m ->
        val id = m.optJSONObject("playlistItemData")?.optString("videoId").orEmpty().ifEmpty { return@mapNotNull null }
        val cols = m.optJSONArray("flexColumns")
        fun col(i: Int) = cols?.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
        val artist = col(1)?.optJSONArray("runs")?.optJSONObject(0)
        val chId = artist?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
        val dur = m.optJSONArray("fixedColumns")?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")?.let { text(it.opt("text")) }.orEmpty()
        VideoItem(id, text(col(0)), artist?.optString("text").orEmpty(), chId?.ifEmpty { null }, "https://i.ytimg.com/vi/$id/mqdefault.jpg", seconds(dur))
    }

    /** "1,234 videos" anywhere in the header; 0 when not found. */
    private fun total(j: JSONObject): Int {
        val texts = strings(j.optJSONObject("header")) +    // view models: "4,984 videos" in one string; renderers split it into runs
            (find(j, "playlistHeaderRenderer") + find(j, "playlistSidebarPrimaryInfoRenderer")).flatMap { h ->
                listOf(text(h.opt("numVideosText"))) + (h.optJSONArray("stats")?.let { a -> (0 until a.length()).map { text(a.opt(it)) } } ?: emptyList()) }
        return texts.firstNotNullOfOrNull { COUNT.find(it.trim())?.groupValues?.get(1)?.filter(Char::isDigit)?.toIntOrNull() } ?: 0
    }

    private fun continuation(j: JSONObject): String? {
        for (c in find(j, "continuationItemRenderer") + find(j, "continuationItemViewModel"))
            find(c, "continuationCommand").firstNotNullOfOrNull { it.optString("token").ifEmpty { null } }?.let { return it }
        // YouTube Music style
        for (c in find(j, "nextContinuationData")) c.optString("continuation").takeIf { it.isNotEmpty() }?.let { return it }
        return null
    }

    companion object {
        private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        private const val WEB_VERSION = "2.20251215.01.00"
        private const val MUSIC_VERSION = "1.20251215.01.00"
        /** Any public video; the "Save to playlist" API needs one to list the playlists. */
        private const val ANY_VIDEO = "jNQXAC9IVRw"
        private val COUNT = Regex("^([\\d.,]+)\\s+(videos?|songs?|tracks?)\\b", RegexOption.IGNORE_CASE)
        /** How many videos one edit of a playlist takes. */
        private const val ADD_BATCH = 50

        /** The "add" actions of browse/edit_playlist; adding many, the ones already there are left alone. */
        fun addActions(videoIds: List<String>, skipDuplicates: Boolean): JSONArray = JSONArray(videoIds.map { id ->
            JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", id).apply { if (skipDuplicates) put("dedupeOption", "DEDUPE_OPTION_SKIP") }
        })

        /** Every object stored under [key] anywhere in the tree. */
        fun find(root: Any?, key: String, out: MutableList<JSONObject> = ArrayList()): List<JSONObject> {
            when (root) {
                is JSONObject -> { val it = root.keys(); while (it.hasNext()) { val k = it.next(); val v = root.opt(k)
                    if (k == key && v is JSONObject) out += v; if (v is JSONObject || v is JSONArray) find(v, key, out) } }
                is JSONArray -> for (i in 0 until root.length()) root.opt(i).let { if (it is JSONObject || it is JSONArray) find(it, key, out) }
            }
            return out
        }

        /** All "simpleText", "text" and "content" strings in the tree, in order. */
        fun strings(root: Any?, out: MutableList<String> = ArrayList()): List<String> {
            when (root) {
                is JSONObject -> { val it = root.keys(); while (it.hasNext()) { val k = it.next(); val v = root.opt(k)
                    if (v is String && (k == "simpleText" || k == "text" || k == "content")) out += v else if (v is JSONObject || v is JSONArray) strings(v, out) } }
                is JSONArray -> for (i in 0 until root.length()) strings(root.opt(i), out)
            }
            return out
        }

        /** YouTube text: {"simpleText": …}, {"runs": [{"text": …}]} or {"content": …}. */
        fun text(o: Any?): String = when (o) {
            is String -> o
            is JSONObject -> o.optString("simpleText").ifEmpty { o.optString("content") }.ifEmpty {
                o.optJSONArray("runs")?.let { r -> (0 until r.length()).joinToString("") { r.optJSONObject(it)?.optString("text").orEmpty() } }.orEmpty() }
            else -> ""
        }

        /** The largest thumbnail URL, with "//host" made absolute. */
        fun thumb(o: JSONObject?): String? {
            val a = o?.optJSONArray("thumbnails") ?: return null
            val u = a.optJSONObject(a.length() - 1)?.optString("url").orEmpty().ifEmpty { return null }
            return if (u.startsWith("//")) "https:$u" else u
        }

        private const val LISTEN_AGAIN = "Listen again"   // the client asks in English (see call)

        /** The rows of cards on YouTube Music's home: title to cards. */
        fun homeShelves(j: JSONObject): List<Pair<String, List<MusicPick>>> = find(j, "musicCarouselShelfRenderer").map { s ->
            text(find(s.opt("header"), "title").firstOrNull()) to find(s, "musicTwoRowItemRenderer").mapNotNull { c ->
                val nav = c.optJSONObject("navigationEndpoint")
                val video = nav?.optJSONObject("watchEndpoint")?.optString("videoId")?.ifEmpty { null }
                val list = (find(c.opt("thumbnailOverlay"), "watchPlaylistEndpoint").firstOrNull() ?: nav?.optJSONObject("watchPlaylistEndpoint"))?.optString("playlistId")?.ifEmpty { null }
                if (video == null && list == null) null
                else MusicPick(list.takeIf { video == null }, video, text(c.opt("title")), text(c.opt("subtitle")), thumb(find(c.opt("thumbnailRenderer"), "thumbnail").firstOrNull()))
            }
        }

        /** A mix made for the account (Supermix, My Mix 1…) or an artist's mix, not an ordinary playlist or album. */
        fun isMix(p: MusicPick) = p.playlistId?.let { id -> id.startsWith("RDTMAK") || id.startsWith("RDEM") || id.startsWith("RDAMPL") } == true

        fun pickHome(shelves: List<Pair<String, List<MusicPick>>>): MusicHome {
            val mixes = shelves.flatMap { it.second }.filter(::isMix).distinctBy { it.playlistId }.sortedBy { "Supermix" !in it.title }
            val again = shelves.firstOrNull { it.first == LISTEN_AGAIN }?.second.orEmpty().filter { !isMix(it) }
            return MusicHome(mixes, again)
        }

        /** The songs of a "next" answer; the video / song counterpart of a track is left out. */
        fun queueItems(j: JSONObject): List<VideoItem> {
            find(j, "playlistPanelVideoWrapperRenderer").forEach { it.remove("counterpart") }
            return find(j, "playlistPanelVideoRenderer").mapNotNull { v ->
                val id = v.optString("videoId").ifEmpty { return@mapNotNull null }
                val artist = find(v.opt("longBylineText"), "browseEndpoint").firstNotNullOfOrNull { b -> b.optString("browseId").takeIf { it.startsWith("UC") } }
                VideoItem(id, text(v.opt("title")), text(v.opt("shortBylineText")), artist, "https://i.ytimg.com/vi/$id/mqdefault.jpg", seconds(text(v.opt("lengthText"))))
            }.distinctBy { it.id }
        }

        fun seconds(d: String): Long = d.split(':').mapNotNull { it.trim().toLongOrNull() }.fold(0L) { acc, n -> acc * 60 + n }
    }
}
