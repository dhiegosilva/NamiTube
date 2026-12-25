package io.github.dhiegosilva.yourtube.yt

import io.github.dhiegosilva.yourtube.tr
import io.github.dhiegosilva.yourtube.net.YtDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.util.Locale

/** Everything that talks to YouTube without a login: search, stream URLs, channel feeds. */
class Resolver(val downloader: YtDownloader) {
    private val service get() = ServiceList.YouTube
    private val cache = object : LinkedHashMap<String, Pair<Long, ResolvedVideo>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<Long, ResolvedVideo>>?) = size > 12
    }

    init {
        // texts YouTube writes itself ("3 days ago") in the app's language; the country decides charts and availability
        val loc = Locale.getDefault()
        NewPipe.init(downloader, Localization(io.github.dhiegosilva.yourtube.I18n.lang, loc.country.ifEmpty { "US" }), ContentCountry(loc.country.ifEmpty { "US" }))
        runCatching { YoutubeParsingHelper.setConsentAccepted(true) }   // EU consent wall otherwise
    }

    /** After the app language changed: YouTube's own texts follow, cached lists are dropped. */
    fun relocalize() {
        val country = Locale.getDefault().country.ifEmpty { "US" }
        NewPipe.setupLocalization(Localization(io.github.dhiegosilva.yourtube.I18n.lang, country), ContentCountry(country))
        synchronized(lists) { lists.clear() }
    }

    class SearchPage(val items: List<VideoItem>, val next: Page?)

    /** [music] searches YouTube Music songs instead of videos. */
    suspend fun search(query: String, page: Page? = null, music: Boolean = false): SearchPage = withContext(Dispatchers.IO) {
        val ex = service.getSearchExtractor(query, listOf(if (music) YoutubeSearchQueryHandlerFactory.MUSIC_SONGS else YoutubeSearchQueryHandlerFactory.VIDEOS), "")
        ex.fetchPage()
        val p = if (page == null) ex.initialPage else ex.getPage(page)
        SearchPage(p.items.filterIsInstance<StreamInfoItem>().mapNotNull(::toItem), p.nextPage)
    }

    /** Fresh stream URLs (they expire after ~6 h and are bound to the extraction time, so cache briefly). */
    suspend fun resolve(id: String, fresh: Boolean = false): ResolvedVideo = withContext(Dispatchers.IO) {
        val real = synchronized(alt) { alt[id] } ?: id
        val hit = synchronized(cache) { cache[real] }
        if (!fresh && hit != null && System.currentTimeMillis() - hit.first < 20 * 60_000) return@withContext hit.second
        val r = toResolved(real, extract(real))
        synchronized(cache) { cache[real] = System.currentTimeMillis() to r }
        r
    }

    /**
     * The extraction, asked again up to twice when YouTube answers with its bot check ("Sign in to confirm you're not a bot") or a
     * rate limit. The check is per request and visitor, not a lasting ban: every attempt comes with a new visitor id, and a second
     * or third one usually passes.
     */
    private suspend fun extract(id: String): StreamInfo {
        var attempt = 0
        while (true) {
            try { return StreamInfo.getInfo(service, "https://www.youtube.com/watch?v=$id") }
            catch (e: Exception) {
                val botCheck = e is SignInConfirmNotBotException || e is ReCaptchaException
                if (!botCheck || attempt >= 2) throw e
                kotlinx.coroutines.delay(if (attempt == 0) 700L else 2500L)
                attempt++
            }
        }
    }

    /** Song id -> another upload of the same song, for songs YouTube refuses to this client or in this country. */
    private val alt = HashMap<String, String>()

    /**
     * Like [resolve], but a song that YouTube reports as unavailable (common for YouTube Music "Topic" tracks) is replaced by the
     * first YouTube Music search hit with the same title and artist. The replacement is remembered for this app run.
     */
    suspend fun resolveSong(id: String, title: String, artist: String, fresh: Boolean = false): ResolvedVideo = try {
        resolve(id, fresh)
    } catch (x: ContentNotAvailableException) {
        val other = title.takeIf { it.isNotBlank() }?.let { replacement(id, it, artist) } ?: throw x
        synchronized(alt) { alt[id] = other }
        resolve(id, fresh)
    }

    private suspend fun replacement(id: String, title: String, artist: String): String? {
        val norm = { t: String -> t.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim() }
        val who = norm(artist.removeSuffix(" - Topic"))
        val hits = runCatching { search("$title ${artist.removeSuffix(" - Topic")}", music = true).items }.getOrDefault(emptyList()).filter { it.id != id }
        val sameArtist = hits.filter { who.isEmpty() || norm(it.channel).contains(who) || who.contains(norm(it.channel)) }
        return (sameArtist.firstOrNull { norm(it.title) == norm(title) } ?: sameArtist.firstOrNull { norm(it.title).startsWith(norm(title)) })?.id
    }

    /**
     * Newest uploads of many channels, merged and newest first: up to [perChannel] videos and [shortsPerChannel] Shorts each (callers
     * split them by VideoItem.short). Runs the feeds in parallel (max 6 at once) and ignores channels that fail.
     */
    suspend fun feed(channelIds: List<String>, perChannel: Int = 4, shortsPerChannel: Int = 3, limit: Int = 160): List<VideoItem> = coroutineScope {
        val gate = Semaphore(6)
        val all = channelIds.map { ch ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    runCatching {
                        downloader.client.newCall(Request.Builder().url(Rss.url(ch)).build()).execute().use { r ->
                            if (!r.isSuccessful) return@use emptyList()
                            // a premiere or live stream announced for later is in the feed with 0 views: left out until it starts
                            val all = Rss.parse(r.body?.string().orEmpty(), ch).filter { it.views != 0L || !upcoming(it.item.id) }
                            (all.filter { !it.item.short }.take(perChannel) + all.filter { it.item.short }.take(shortsPerChannel)).map { e -> e.copy(item = e.item.copy(info = feedInfo(e), published = e.publishedMs)) }
                        }
                    }.getOrDefault(emptyList())
                }
            }
        }.flatMap { it.await() }
        all.sortedByDescending { it.publishedMs }.take(limit).map { it.item }
    }

    /** "1.2M views · 3 hours ago" for a feed entry (the feed has the views and the exact time, YouTube's lists the words). */
    private fun feedInfo(e: Rss.Entry): String = if (e.views > 0) tr("{0} views", compact(e.views)) else ""

    /** Video id -> (checked at, upcoming). */
    private val upcomingCache = HashMap<String, Pair<Long, Boolean>>()

    /**
     * Whether a video is a premiere or live stream that has not started (YouTube's player says "isUpcoming"). Asked only for feed
     * entries with 0 views, so a handful of small requests; remembered for 30 min (upcoming) or 6 h (not), errors count as "not".
     */
    private fun upcoming(id: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(upcomingCache) { upcomingCache[id] }?.let { (t, v) -> if (now - t < if (v) 30 * 60_000L else 6 * 3600_000L) return v }
        val body = org.json.JSONObject().put("videoId", id).put("context", org.json.JSONObject().put("client",
            org.json.JSONObject().put("clientName", "WEB").put("clientVersion", "2.20251201.01.00").put("hl", "en"))).toString()
        val v = runCatching {
            downloader.client.newCall(Request.Builder().url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", YtDownloader.USER_AGENT).post(body.toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
                if (!r.isSuccessful) return@use false
                val j = org.json.JSONObject(r.body?.string().orEmpty())
                j.optJSONObject("videoDetails")?.optBoolean("isUpcoming") == true || j.optJSONObject("playabilityStatus")?.optString("status") == "LIVE_STREAM_OFFLINE"
            }
        }.getOrDefault(false)
        synchronized(upcomingCache) { if (upcomingCache.size > 500) upcomingCache.clear(); upcomingCache[id] = now to v }
        return v
    }

    suspend fun channelVideos(channelId: String): List<VideoItem> = feed(listOf(channelId), perChannel = 15, shortsPerChannel = 15, limit = 30)

    /**
     * The channel page: picture, banner, subscribers and its whole upload list ("Videos" tab, ~30 per page, newest first).
     * Falls back to the RSS feed (15 newest, no paging) when the page cannot be read.
     */
    suspend fun channel(channelId: String, fallbackTitle: String = ""): ChannelPage = withContext(Dispatchers.IO) {
        runCatching {
            val info = org.schabi.newpipe.extractor.channel.ChannelInfo.getInfo(service, "https://www.youtube.com/channel/$channelId")
            val title = info.name ?: fallbackTitle
            val tab = info.tabs.firstOrNull { org.schabi.newpipe.extractor.channel.tabs.ChannelTabs.VIDEOS in it.contentFilters }
            fun items(l: List<org.schabi.newpipe.extractor.InfoItem>) = l.filterIsInstance<StreamInfoItem>().mapNotNull(::toItem)
                .map { if (it.channel.isEmpty() || it.channelId == null) it.copy(channel = it.channel.ifEmpty { title }, channelId = it.channelId ?: channelId) else it }
            fun page(list: List<VideoItem>, next: Page?): ChannelPage = ChannelPage(channelId, title, best(info.avatars, 176), best(info.banners, 1060), info.subscriberCount,
                info.description.orEmpty(), list, if (tab == null || next == null || !Page.isValid(next)) null else ({
                    withContext(Dispatchers.IO) { val p = org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo.getMoreItems(service, tab, next); page(items(p.items), p.nextPage) } }),
                info.tabs.flatMap { it.contentFilters })
            synchronized(infos) { if (infos.size > 8) infos.clear(); infos[channelId] = info }
            if (tab == null) page(channelVideos(channelId), null)
            else { val t = org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo.getInfo(service, tab); page(items(t.relatedItems), t.nextPage) }
        }.getOrElse { e ->
            android.util.Log.w("NamiTube", "channel page $channelId, using RSS", e)
            val l = channelVideos(channelId)
            ChannelPage(channelId, fallbackTitle.ifEmpty { l.firstOrNull()?.channel.orEmpty() }, null, null, -1, "", l, null)
        }
    }

    private val infos = HashMap<String, org.schabi.newpipe.extractor.channel.ChannelInfo>()

    /**
     * One tab of a channel: [kind] is a ChannelTabs id ("videos", "shorts", "livestreams", "playlists"), with paging. Uses the channel page
     * [channel] loaded just before (or loads it again).
     */
    suspend fun channelTab(channelId: String, kind: String, channelTitle: String): TabPage = withContext(Dispatchers.IO) {
        val info = synchronized(infos) { infos[channelId] } ?: org.schabi.newpipe.extractor.channel.ChannelInfo.getInfo(service, "https://www.youtube.com/channel/$channelId")
            .also { i -> synchronized(infos) { infos[channelId] = i } }
        val tab = info.tabs.firstOrNull { kind in it.contentFilters } ?: return@withContext TabPage(emptyList(), emptyList(), null)
        val who = info.name ?: channelTitle
        fun page(l: List<org.schabi.newpipe.extractor.InfoItem>, next: Page?): TabPage {
            val videos = l.filterIsInstance<StreamInfoItem>().mapNotNull { s -> toItem(s)?.let { v ->
                v.copy(channel = v.channel.ifEmpty { who }, channelId = v.channelId ?: channelId, short = kind == org.schabi.newpipe.extractor.channel.tabs.ChannelTabs.SHORTS || s.isShortFormContent) } }
            val lists = l.filterIsInstance<org.schabi.newpipe.extractor.playlist.PlaylistInfoItem>().mapNotNull { p ->
                val id = Regex("[?&]list=([\\w-]+)").find(p.url)?.groupValues?.get(1) ?: return@mapNotNull null
                PlaylistEntry(id, p.name, best(p.thumbnails, 320), if (p.streamCount >= 0) compact(p.streamCount) else "")
            }
            return TabPage(videos, lists, if (next == null || !Page.isValid(next)) null else ({
                withContext(Dispatchers.IO) { val p = org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo.getMoreItems(service, tab, next); page(p.items, p.nextPage) } }))
        }
        val t = org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo.getInfo(service, tab)
        page(t.relatedItems, t.nextPage)
    }

    private val votes = HashMap<String, Pair<Long, Long>>()

    /** (likes, dislikes) of a video from the Return YouTube Dislike service, or null when it has none or cannot be reached. */
    suspend fun votes(id: String): Pair<Long, Long>? = withContext(Dispatchers.IO) {
        synchronized(votes) { votes[id] }?.let { return@withContext it }
        runCatching {
            downloader.client.newCall(Request.Builder().url("https://returnyoutubedislikeapi.com/votes?videoId=$id").header("User-Agent", YtDownloader.USER_AGENT).build()).execute().use { r ->
                if (!r.isSuccessful) null else parseVotes(r.body?.string().orEmpty())
            }
        }.getOrNull()?.also { v -> synchronized(votes) { if (votes.size > 200) votes.clear(); votes[id] = v } }
    }

    /** A public playlist (one of a channel's), with paging; no login needed. */
    suspend fun publicPlaylist(id: String): TabPage = withContext(Dispatchers.IO) {
        val url = "https://www.youtube.com/playlist?list=$id"
        fun page(l: List<org.schabi.newpipe.extractor.InfoItem>, next: Page?): TabPage = TabPage(l.filterIsInstance<StreamInfoItem>().mapNotNull(::toItem), emptyList(),
            if (next == null || !Page.isValid(next)) null else ({ withContext(Dispatchers.IO) { val p = PlaylistInfo.getMoreItems(service, url, next); page(p.items, p.nextPage) } }))
        val info = PlaylistInfo.getInfo(service, url)
        page(info.relatedItems, info.nextPage)
    }

    /** Search inside one channel (what the search box of the channel page on youtube.com does), videos and playlists, with paging. */
    suspend fun channelSearch(channelId: String, channelTitle: String, query: String): TabPage = withContext(Dispatchers.IO) {
        val country = Locale.getDefault().country.ifEmpty { "US" }
        val lang = io.github.dhiegosilva.yourtube.I18n.lang
        fun post(body: String): ChannelSearch.Parsed = downloader.client.newCall(Request.Builder().url("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false")
            .header("User-Agent", YtDownloader.USER_AGENT).post(body.toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("channel search: HTTP ${r.code}")
            ChannelSearch.parse(r.body?.string().orEmpty(), channelTitle, channelId)
        }
        fun page(p: ChannelSearch.Parsed): TabPage = TabPage(p.videos, p.playlists, p.token?.let { t -> { withContext(Dispatchers.IO) { page(post(ChannelSearch.nextBody(t, lang, country))) } } })
        page(post(ChannelSearch.firstBody(channelId, query, lang, country)))
    }

    /** YouTube's descriptions come as HTML (links, line breaks): plain text with its line breaks. */
    private fun plainDescription(d: org.schabi.newpipe.extractor.stream.Description?): String {
        val text = d?.content().orEmpty()
        if (d?.type() != org.schabi.newpipe.extractor.stream.Description.Type.HTML) return text.trim()
        return runCatching { android.text.Html.fromHtml(text, android.text.Html.FROM_HTML_MODE_LEGACY)?.toString() }.getOrNull()?.trim()
            ?: text.replace(Regex("(?i)<br\\s*/?>"), "\n").replace(Regex("<[^>]+>"), "").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").trim()
    }

    /** The picture closest to [px] wide (YouTube lists several sizes). */
    private fun best(l: List<org.schabi.newpipe.extractor.Image>?, px: Int): String? =
        l?.filter { it.url.isNotEmpty() }?.minByOrNull { if (it.width > 0) kotlin.math.abs(it.width - px) else Int.MAX_VALUE }?.url

    /** "1.2M subscribers" in the app's language. */
    fun subscribersText(n: Long) = if (n < 0) "" else if (n == 1L) tr("1 subscriber") else tr("{0} subscribers", compact(n))
    fun countText(n: Long) = compact(n)

    /** Search suggestions as YouTube's own search box shows them. */
    suspend fun suggestions(query: String): List<String> = withContext(Dispatchers.IO) { service.suggestionExtractor.suggestionList(query).take(8) }

    /** Videos YouTube shows next to [id] ("related"); comes with the stream extraction, so it is usually cached. */
    suspend fun related(id: String): List<VideoItem> = resolve(id).related

    /**
     * YouTube Music's radio for a song (the "RDAMVM<id>" mix): only music, unlike [related], whose watch-next list mixes in
     * comedy clips and news. Falls back to [related] when the mix cannot be loaded. The seed song itself is left out.
     */
    suspend fun radio(id: String): List<VideoItem> {
        val real = synchronized(alt) { alt[id] } ?: id
        val mix = runCatching {
            cached("r:$real") { PlaylistInfo.getInfo(service, "https://www.youtube.com/watch?v=$real&list=RDAMVM$real").relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull(::toItem) }
        }.getOrDefault(emptyList()).filter { it.id != id && it.id != real }
        return mix.ifEmpty { related(id) }
    }

    private val lists = HashMap<String, Pair<Long, List<VideoItem>>>()
    /** Pull to refresh: the shelves (charts, radio mixes, kiosks) are fetched again instead of served from the 15 minute cache. */
    fun dropLists() = synchronized(lists) { lists.clear() }
    private suspend fun cached(key: String, load: () -> List<VideoItem>): List<VideoItem> = withContext(Dispatchers.IO) {
        synchronized(lists) { lists[key] }?.takeIf { System.currentTimeMillis() - it.first < 15 * 60_000 }?.let { return@withContext it.second }
        load().also { l -> synchronized(lists) { lists[key] = System.currentTimeMillis() to l } }
    }

    /** A YouTube list without login: "live", "trending_gaming", "trending_podcasts_episodes" work in 2026; general trending and music do not. */
    suspend fun kiosk(id: String): List<VideoItem> = cached("k:$id") {
        val ex = service.kioskList.getExtractorById(id, null); ex.fetchPage()
        ex.initialPage.items.filterIsInstance<StreamInfoItem>().mapNotNull(::toItem)
    }

    /** First page of a public playlist, e.g. YouTube Music's weekly charts. */
    suspend fun playlist(id: String): List<VideoItem> = cached("p:$id") {
        PlaylistInfo.getInfo(service, "https://www.youtube.com/playlist?list=$id").relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull(::toItem)
    }

    companion object {
        /** The original language among the audio tracks (key = track id, "" = streams without one). */
        internal fun originalTrack(groups: Map<String, List<org.schabi.newpipe.extractor.stream.AudioStream>>): String? {
            if (groups.size <= 1) return groups.keys.firstOrNull()
            return groups.entries.firstOrNull { (_, l) -> l.any { it.audioTrackType == AudioTrackType.ORIGINAL } }?.key
                ?: groups.entries.firstOrNull { (_, l) -> l.any { it.audioTrackName?.contains("original", ignoreCase = true) == true } }?.key
                ?: groups.entries.firstOrNull { (_, l) -> l.none { it.audioTrackType == AudioTrackType.DUBBED || it.audioTrackType == AudioTrackType.DESCRIPTIVE } }?.key
                ?: groups.keys.first()
        }

        /** {"likes":111053,"dislikes":18779,…} of returnyoutubedislikeapi.com -> (likes, dislikes); null without numbers. */
        fun parseVotes(json: String): Pair<Long, Long>? {
            val j = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null
            if (!j.has("dislikes") || j.optBoolean("deleted")) return null
            return j.optLong("likes", -1) to j.optLong("dislikes", -1)
        }

        /** "3 hours ago" for an upload time, in the app's language (YouTube's own wording and rounding). */
        fun age(ms: Long): String {
            if (ms <= 0) return ""
            val sec = ((System.currentTimeMillis() - ms) / 1000).coerceAtLeast(0)
            val (n, unit) = when {
                sec < 3600 -> sec / 60 to "minute"; sec < 86400 -> sec / 3600 to "hour"; sec < 7 * 86400 -> sec / 86400 to "day"
                sec < 30 * 86400 -> sec / (7 * 86400) to "week"; sec < 365 * 86400 -> sec / (30 * 86400) to "month"; else -> sec / (365 * 86400) to "year"
            }
            val k = n.coerceAtLeast(1).toInt()
            return when (unit) {
                "minute" -> if (k == 1) tr("1 minute ago") else tr("{0} minutes ago", k)
                "hour" -> if (k == 1) tr("1 hour ago") else tr("{0} hours ago", k)
                "day" -> if (k == 1) tr("1 day ago") else tr("{0} days ago", k)
                "week" -> if (k == 1) tr("1 week ago") else tr("{0} weeks ago", k)
                "month" -> if (k == 1) tr("1 month ago") else tr("{0} months ago", k)
                else -> if (k == 1) tr("1 year ago") else tr("{0} years ago", k)
            }
        }

        const val MUSIC_CHART = "PL4fGSI1pDJn5kI81J1fYWK5eZRl1zJ5kM"   // "Top 100 Music Videos Global", YouTube Music Charts
        private val ID = Regex("[?&]v=([\\w-]{6,20})")

        /** A YouTube caption address in the WebVTT format (fmt=vtt replaces whatever format it asks for). */
        fun vttUrl(u: String): String = if (Regex("[?&]fmt=").containsMatchIn(u)) u.replace(Regex("([?&]fmt=)[^&]*"), "$1vtt") else u + (if ('?' in u) "&" else "?") + "fmt=vtt"
    }

    private fun toItem(s: StreamInfoItem): VideoItem? {
        val id = ID.find(s.url)?.groupValues?.get(1) ?: return null
        // a premiere or live stream announced for later: NewPipe gives its start time as the upload date
        if (s.uploadDate?.let { runCatching { it.instant.isAfter(java.time.Instant.now().plusSeconds(60)) }.getOrDefault(false) } == true) return null
        val live = s.streamType == StreamType.LIVE_STREAM || s.streamType == StreamType.AUDIO_LIVE_STREAM
        val views = if (s.viewCount >= 0) (if (live) tr("{0} watching", compact(s.viewCount)) else tr("{0} views", compact(s.viewCount))) else ""
        val published = runCatching { s.uploadDate?.instant?.toEpochMilli() }.getOrNull()?.takeIf { it > 0 } ?: 0L
        // mqdefault (320x180, ~15 KB) for every list: small, always present, the same size everywhere
        return VideoItem(id, s.name, s.uploaderName.orEmpty(), s.uploaderUrl?.substringAfterLast('/'), "https://i.ytimg.com/vi/$id/mqdefault.jpg",
            s.duration.coerceAtLeast(0), listOf(views, if (live || published > 0) "" else ago(s.textualUploadDate.orEmpty())).filter { it.isNotEmpty() }.joinToString(" · "), live,
            published = if (live) 0 else published, views = s.viewCount)
    }

    private fun ranges(initStart: Int, initEnd: Int, indexStart: Int, indexEnd: Int): Ranges? =
        if (initStart < 0 || initEnd <= initStart || indexStart <= 0 || indexEnd <= indexStart) null else Ranges(initStart.toLong()..initEnd.toLong(), indexStart.toLong()..indexEnd.toLong())

    private fun toResolved(id: String, info: StreamInfo): ResolvedVideo {
        val listed = info.videoOnlyStreams.mapNotNull { s ->
            val codec = Codec.of(s.codec) ?: return@mapNotNull null
            if (!s.isUrl) return@mapNotNull null
            VStream(s.content, s.itagItem?.id ?: 0, codec, s.width, s.height, s.itagItem?.fps ?: 30, s.bitrate, if (s.format?.mimeType?.contains("webm") == true) "video/webm" else "video/mp4",
                s.itagItem?.contentLength ?: 0, s.codec.orEmpty(), ranges(s.initStart, s.initEnd, s.indexStart, s.indexEnd), s.itagItem?.approxDurationMs ?: 0)
        }
        val video = listed + DroppedFormats.av1(downloader.playerAnswers(id), listed)
        fun astream(s: org.schabi.newpipe.extractor.stream.AudioStream) = AStream(s.content, s.itagItem?.id ?: 0, s.codec.orEmpty(), s.averageBitrate, if (s.format?.mimeType?.contains("webm") == true) "audio/webm" else "audio/mp4",
            ranges(s.initStart, s.initEnd, s.indexStart, s.indexEnd), s.itagItem?.sampleRate?.takeIf { it > 0 } ?: 48000, s.itagItem?.audioChannels?.takeIf { it > 0 } ?: 2,
            s.itagItem?.approxDurationMs ?: 0, s.itagItem?.isDrc() == true, s.audioTrackId.orEmpty())
        // The original language plays by default; dubs (also YouTube's automatic ones) and descriptive audio are offered in the
        // player menu. The track is chosen first and the stream inside it second: some formats carry no track type, and picking
        // "the best Opus among everything not marked as a dub" could land on a dubbed language.
        val groups = info.audioStreams.filter { it.isUrl }.groupBy { it.audioTrackId.orEmpty() }
        val original = originalTrack(groups)
        val audio = (groups[original] ?: info.audioStreams.filter { it.isUrl }).map(::astream)
        val tracks = groups.filterKeys { it.isNotEmpty() }.map { (tid, l) ->
            val f = l.first()
            AudioTrack(tid, f.audioTrackName ?: f.audioLocale?.getDisplayName(Locale.forLanguageTag(io.github.dhiegosilva.yourtube.I18n.lang)) ?: tid,
                tid == original, l.map(::astream))
        }.takeIf { it.size > 1 }.orEmpty().sortedWith(compareBy({ !it.original }, { it.name }))
        // NewPipe lists the captions as TTML; the same address gives WebVTT, which the player reads
        val captions = info.subtitles.filter { it.isUrl }
            .map { Caption(it.languageTag, it.displayLanguageName ?: it.languageTag, vttUrl(it.content), it.isAutoGenerated) }
            .distinctBy { it.lang to it.auto }.sortedWith(compareBy({ it.auto }, { it.name }))
        val muxed = info.videoStreams.filter { it.isUrl }.map { MStream(it.content, it.itagItem?.id ?: 0, it.height, "video/mp4") }
        val live = info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM
        val views = if (info.viewCount >= 0) (if (live) tr("{0} watching", compact(info.viewCount)) else tr("{0} views", compact(info.viewCount))) else ""
        val date = if (live) "" else since(info.uploadDate, info.textualUploadDate.orEmpty())
        return ResolvedVideo(id, info.name, info.uploaderName.orEmpty(), info.uploaderUrl?.substringAfterLast('/'), info.duration, live,
            info.hlsUrl?.takeIf { it.isNotEmpty() }, video, audio, muxed, "https://i.ytimg.com/vi/$id/mqdefault.jpg",
            info.relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull(::toItem), captions, tracks,
            listOf(views, date).filter { it.isNotEmpty() }.joinToString(" · "), info.likeCount,
            plainDescription(info.description),
            best(info.uploaderAvatars, 88), info.uploaderSubscriberCount, runCatching { info.uploadDate?.instant?.toEpochMilli() }.getOrNull()?.takeIf { it > 0 } ?: 0L)
    }

    /** "15 years ago" for the watch page, where YouTube gives an exact date (2010-01-06T09:58:29-08:00) instead of the words. */
    private fun since(d: org.schabi.newpipe.extractor.localization.DateWrapper?, textual: String): String {
        val words = ago(textual)
        if (words != textual || textual.isEmpty() && d == null) return words
        val t = runCatching { d?.instant ?: java.time.OffsetDateTime.parse(textual).toInstant() }.getOrNull() ?: return textual
        val sec = java.time.Duration.between(t, java.time.Instant.now()).seconds.coerceAtLeast(0)
        val (n, unit) = when {
            sec < 3600 -> sec / 60 to "minute"; sec < 86400 -> sec / 3600 to "hour"; sec < 7 * 86400 -> sec / 86400 to "day"
            sec < 30 * 86400 -> sec / (7 * 86400) to "week"; sec < 365 * 86400 -> sec / (30 * 86400) to "month"; else -> sec / (365 * 86400) to "year"
        }
        return ago("${n.coerceAtLeast(1)} $unit ago")
    }

    /** YouTube writes "3 days ago", "22 hr ago", "Streamed 2 weeks ago" in English whatever the language: shown in the app's language. */
    private fun ago(t: String): String {
        val m = Regex("""^(?:Streamed |Premiered )?(\d+)\s*(second|sec|minute|min|hour|hr|day|week|wk|month|mo|year|yr)s?\s+ago$""", RegexOption.IGNORE_CASE).find(t.trim()) ?: return t
        val n = m.groupValues[1].toInt()
        val one = n == 1
        return when (m.groupValues[2].lowercase()) {
            "second", "sec" -> if (one) tr("1 second ago") else tr("{0} seconds ago", n)
            "minute", "min" -> if (one) tr("1 minute ago") else tr("{0} minutes ago", n)
            "hour", "hr" -> if (one) tr("1 hour ago") else tr("{0} hours ago", n)
            "day" -> if (one) tr("1 day ago") else tr("{0} days ago", n)
            "week", "wk" -> if (one) tr("1 week ago") else tr("{0} weeks ago", n)
            "month", "mo" -> if (one) tr("1 month ago") else tr("{0} months ago", n)
            else -> if (one) tr("1 year ago") else tr("{0} years ago", n)
        }
    }

    /** 1.2M, 1,2 Mio., 1,2 mi… in the app's language (plain English abbreviations where ICU is missing, as in unit tests). */
    private fun compact(n: Long) = runCatching {
        android.icu.text.CompactDecimalFormat.getInstance(Locale.forLanguageTag(io.github.dhiegosilva.yourtube.I18n.lang), android.icu.text.CompactDecimalFormat.CompactStyle.SHORT)
            .apply { maximumFractionDigits = 1 }.format(n)
    }.getOrElse { when { n >= 1_000_000_000 -> "%.1fB".format(n / 1e9); n >= 1_000_000 -> "%.1fM".format(n / 1e6); n >= 1_000 -> "%.0fK".format(n / 1e3); else -> n.toString() } }
}
