package io.github.dhiegosilva.namitube

import android.content.Context
import androidx.core.content.edit
import io.github.dhiegosilva.namitube.player.PlayPrefs
import io.github.dhiegosilva.namitube.yt.Channel
import io.github.dhiegosilva.namitube.yt.Codec
import io.github.dhiegosilva.namitube.yt.VideoItem
import org.json.JSONArray
import org.json.JSONObject

/** Buffer presets: minimum buffered seconds before it stops loading, maximum it will keep, and a byte ceiling that protects RAM. */
enum class BufferPreset(private val en: String, val minSec: Int, val maxSec: Int, val startSec: Double, val maxMb: Int, val chunkMb: Int) {
    LEAN(tk("Lean (low RAM)"), 5, 20, 1.0, 24, 2),
    BALANCED(tk("Balanced"), 15, 45, 2.0, 48, 4),
    STABLE(tk("Stable (weak network)"), 30, 90, 3.0, 96, 6),
    MAX(tk("Maximum"), 60, 180, 4.0, 160, 8);
    val label get() = tr(en)
}

/** Optional shelves on Home; each has a switch in Settings. */
enum class HomeSection(val key: String, private val en: String, private val enDetail: String, val default: Boolean) {
    SHORTS("home_shorts", tk("Shorts"), tk("Shorts from your subscriptions (needs sign-in)"), false),
    MUSIC("home_music", tk("Music"), tk("YouTube Music's weekly Top 100 music videos"), false),
    PODCASTS("home_podcasts", tk("Podcasts"), tk("Trending podcast episodes"), false),
    LIVE("home_live", tk("Live"), tk("Live streams happening now"), true),
    GAMING("home_gaming", tk("Gaming"), tk("Trending gaming videos"), true);
    val label get() = tr(en)
    val detail get() = tr(enDetail)
}

/** The three switches in the top bar. */
enum class AppMode(private val en: String) { VIDEO(tk("Video")), MUSIC(tk("Music")), LOCAL(tk("Local"));
    val label get() = tr(en) }

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("namitube", Context.MODE_PRIVATE)
    private val installed = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime }.getOrDefault(0L).toString()

    /**
     * The tallest video a software decoder (libvpx, Android's own) managed on this device without dropping frames, learned
     * while playing: after a step-down for dropped frames the next videos start at that height instead of dropping frames again.
     * Forgotten after an app update (a new decoder may be faster). Int.MAX_VALUE = no limit learned.
     */
    fun learnedHeight(c: Codec): Int =
        sp.getString("slow.${c.name}", null)?.split('@')?.takeIf { it.getOrNull(1) == installed }?.get(0)?.toIntOrNull() ?: Int.MAX_VALUE
    fun learnHeight(c: Codec, h: Int) { if (h < learnedHeight(c)) sp.edit { putString("slow.${c.name}", "$h@$installed") } }

    init {
        // the codec choice became "quality or data saving": someone who had picked AV1 wanted little data
        if (sp.getString("codec", null) == "AV1") sp.edit { putBoolean("dataSaver", true) }
        sp.edit { listOf("fpsCap", "hwOnly", "fav", "codec", "fps60", "downshift", "glass").forEach { remove(it) } }   // settings and lists that no longer exist
    }

    /** Off (default): keep the wanted resolution. On: prefer the codecs that need less data, also at a lower resolution. */
    var dataSaver: Boolean get() = sp.getBoolean("dataSaver", false); set(v) = sp.edit { putBoolean("dataSaver", v) }
    /** Highest resolution on Wi-Fi (and other unmetered networks) and on mobile data / metered networks; the player switches on the fly. */
    var maxHeight: Int get() = sp.getInt("maxHeight", 720); set(v) = sp.edit { putInt("maxHeight", v) }
    var maxHeightMobile: Int get() = sp.getInt("maxHeightMob", 360); set(v) = sp.edit { putInt("maxHeightMob", v) }
    fun maxHeight(mobile: Boolean) = if (mobile) maxHeightMobile else maxHeight
    fun shows(s: HomeSection) = sp.getBoolean(s.key, s.default)
    fun setShows(s: HomeSection, on: Boolean) = sp.edit { putBoolean(s.key, on) }
    /** Active theme: "default" or the id of a built-in theme (assets/themes/<id>). */
    var theme: String get() = sp.getString("theme", null) ?: "default"; set(v) = sp.edit { putString("theme", v) }
    // --- remote: this device as the car (host) or as the phone that controls it ---
    var remoteHost: Boolean get() = sp.getBoolean("rHost", false); set(v) = sp.edit { putBoolean("rHost", v) }
    /** 4-digit pairing code shown on the car; a new code also unpairs all phones. */
    val remoteCode: String get() = sp.getString("rCode", null) ?: newRemoteCode()
    fun newRemoteCode(): String = "%04d".format(java.security.SecureRandom().nextInt(10000)).also { sp.edit(commit = true) { putString("rCode", it); remove("rTokens") } }
    fun remoteTokens(): Set<String> = sp.getStringSet("rTokens", null).orEmpty()
    @Synchronized fun addRemoteToken(t: String) = sp.edit(commit = true) { putStringSet("rTokens", (remoteTokens().toList().takeLast(7) + t).toSet()) }
    var remoteAddr: String? get() = sp.getString("rAddr", null); set(v) = sp.edit { putString("rAddr", v) }
    var remoteToken: String? get() = sp.getString("rToken", null); set(v) = sp.edit { putString("rToken", v) }
    var remoteName: String? get() = sp.getString("rName", null); set(v) = sp.edit { putString("rName", v) }
    var remoteOn: Boolean get() = sp.getBoolean("rOn", false); set(v) = sp.edit { putBoolean("rOn", v) }
    /** App font: "theme" (the theme's), "system", "serif", "monospace", "condensed", "casual" or "t:<theme id>". */
    /** Captions language chosen in the player (null = captions off). */
    var captionLang: String? get() = sp.getString("captionLang", null); set(v) = sp.edit { putString("captionLang", v) }
    /** App language: "system" or a code from [I18n.languages]. */
    var lang: String get() = sp.getString("lang", null) ?: "system"; set(v) = sp.edit { putString("lang", v) }
    var font: String get() = sp.getString("font", null) ?: "theme"; set(v) = sp.edit { putString("font", v) }
    /** The icon pack: "theme" (what the theme asks for) or the id of one (see ui/Icons). */
    var icons: String get() = sp.getString("icons", null) ?: "theme"; set(v) = sp.edit { putString("icons", v) }
    /** Dislike counts come from the Return YouTube Dislike service (YouTube hides them), which gets the video id: off until asked for. */
    var dislikeCount: Boolean get() = sp.getBoolean("dislikeCount", false); set(v) = sp.edit { putBoolean("dislikeCount", v) }
    var showStats: Boolean get() = sp.getBoolean("stats", false); set(v) = sp.edit { putBoolean("stats", v) }
    var buffer: BufferPreset
        get() = BufferPreset.entries.firstOrNull { it.name == sp.getString("buffer", null) } ?: BufferPreset.BALANCED
        set(v) = sp.edit { putString("buffer", v.name) }

    fun playPrefs(mobile: Boolean) = PlayPrefs(dataSaver, maxHeight(mobile), ceiling = maxOf(maxHeight, maxHeightMobile),
        learned = Codec.entries.associateWith { learnedHeight(it) }.filterValues { it < Int.MAX_VALUE })

    // --- music mode, downloads and the smart cache ---
    var appMode: AppMode
        get() = enumValues<AppMode>().firstOrNull { it.name == sp.getString("appmode", null) } ?: if (sp.getBoolean("music", false)) AppMode.MUSIC else AppMode.VIDEO
        set(v) = sp.edit { putString("appmode", v.name) }
    /** Picture-in-picture when leaving a playing video; default on phones and small tablets only (a car unit shows video over the map otherwise). */
    /** Leaving a playing video (Home, screen off) keeps its sound playing in the music service; back in the player the video continues there. */
    var backgroundPlay: Boolean get() = sp.getBoolean("bgPlay", true); set(v) = sp.edit { putBoolean("bgPlay", v) }
    var pip: Boolean get() = sp.getBoolean("pip", phone); set(v) = sp.edit { putBoolean("pip", v) }
    private val phone = ctx.resources.configuration.smallestScreenWidthDp < 600
    /** Folders added in Local Media: tree URI -> display name. */
    fun localFolders(): Map<String, String> = JSONObject(sp.getString("lfolders", "{}")!!).let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
    fun setLocalFolder(uri: String, name: String?) = sp.edit { putString("lfolders", JSONObject(sp.getString("lfolders", "{}")!!).apply { if (name == null) remove(uri) else put(uri, name) }.toString()) }
    fun localHistory() = list("lhist")
    fun addLocalHistory(v: VideoItem) { val l = localHistory(); l.removeAll { it.id == v.id }; l.add(0, v); save("lhist", l.take(100)) }
    fun removeLocalHistory(id: String) { save("lhist", localHistory().filter { it.id != id }); setResume(id, 0, 0) }
    fun clearLocalHistory() { localHistory().forEach { setResume(it.id, 0, 0) }; save("lhist", emptyList()) }
    fun continueLocal(): List<VideoItem> { val m = resumeMap(); return localHistory().filter { m.has(it.id) } }
    var dlVideoHeight: Int get() = sp.getInt("dlvh", 720); set(v) = sp.edit { putInt("dlvh", v) }
    var dlWifiOnly: Boolean get() = sp.getBoolean("dlwifi", false); set(v) = sp.edit { putBoolean("dlwifi", v) }
    /** Songs kept by smart downloads, 0 = off. */
    var smartCount: Int get() = sp.getInt("smart", 0); set(v) = sp.edit { putInt("smart", v) }
    var smartAt: Long get() = sp.getLong("smartAt", 0); set(v) = sp.edit { putLong("smartAt", v) }
    /** Size of the cache of played songs (LRU), MB; takes effect at the next start. */
    var cacheMb: Int get() = sp.getInt("cacheMb", 1024); set(v) = sp.edit { putInt("cacheMb", v) }
    var autoplay: Boolean get() = sp.getBoolean("radio", true); set(v) = sp.edit { putBoolean("radio", v) }
    /** Videos: what plays when one ends (after the list it was opened from): "off", "related" (YouTube's suggestions) or "channel" (the channel's next upload). */
    /** SponsorBlock: skipping parts of YouTube videos (sponsor.ajay.app); what happens per kind of segment. */
    /** Addresses (index.json) of the theme repositories added in Settings; none is added by default. */
    var themeRepos: List<String>
        get() = sp.getString("themeRepos", null)?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
        set(v) = sp.edit { putString("themeRepos", v.joinToString("\n")) }
    var sponsorBlock: Boolean get() = sp.getBoolean("sb_on", true); set(v) = sp.edit { putBoolean("sb_on", v) }
    fun sbAction(c: io.github.dhiegosilva.namitube.yt.SbCategory) = runCatching { io.github.dhiegosilva.namitube.yt.SbAction.valueOf(sp.getString("sb_" + c.api, null).orEmpty()) }.getOrDefault(c.default)
    fun setSbAction(c: io.github.dhiegosilva.namitube.yt.SbCategory, a: io.github.dhiegosilva.namitube.yt.SbAction) = sp.edit { putString("sb_" + c.api, a.name) }
    var videoAutoplay: String get() = sp.getString("vauto", null) ?: "channel"; set(v) = sp.edit { putString("vauto", v) }
    /** Music visualizer: "theme" (what the theme suggests), "off", "spectrum", "scope", "milkdrop" or "geiss". */
    var visualizer: String get() = sp.getString("visualizer", null) ?: "theme"; set(v) = sp.edit { putString("visualizer", v) }
    /** Now Playing shows the visualizer instead of the artwork. */
    var visOn: Boolean get() = sp.getBoolean("visOn", true); set(v) = sp.edit { putBoolean("visOn", v) }
    /** Options of a visualizer ("classic" for Winamp's analyser and scope, "milkdrop", "geiss"), as JSON; see VisConfig. */
    fun visConfig(kind: String): JSONObject = runCatching { JSONObject(sp.getString("vcfg.$kind", null) ?: "{}") }.getOrDefault(JSONObject())
    fun setVisConfig(kind: String, j: JSONObject) = sp.edit { putString("vcfg.$kind", j.toString()) }
    /** MilkDrop verdicts of this device, as JSON {"ok":[...],"slow":[...]}, for the "low" and the "full" mode; null = never stored. See MilkVerdicts. */
    fun milkVerdictJson(low: Boolean): String? = sp.getString(if (low) "milkv.low" else "milkv.full", null)
    fun setMilkVerdictJson(low: Boolean, v: String) = sp.edit { putString(if (low) "milkv.low" else "milkv.full", v) }
    /** MilkDrop's preset names, as its page last reported them (the settings list them without running it). */
    var milkNames: List<String>
        get() = runCatching { JSONArray(sp.getString("vnames", null) ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
        set(v) = sp.edit { putString("vnames", JSONArray(v).toString()) }
    /** Visualizers in low-performance mode: null = decided by the device (see Vis.low). */
    var visLow: Boolean?
        get() = if (sp.contains("visLow")) sp.getBoolean("visLow", false) else null
        set(v) = sp.edit { if (v == null) remove("visLow") else putBoolean("visLow", v) }
    var lyricsOn: Boolean get() = sp.getBoolean("lyrics", false); set(v) = sp.edit { putBoolean("lyrics", v) }
    /** Lyrics text size in percent of the normal size (see LyricsPanel.SIZES). */
    var lyricsSize: Int get() = sp.getInt("lyricsSize", 100); set(v) = sp.edit { putInt("lyricsSize", v) }
    /** Playlists kept downloaded and in sync ("LL" = liked videos): id -> title. */
    fun syncedPlaylists(): Map<String, String> = JSONObject(sp.getString("synced", "{}")!!).let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
    fun setSynced(id: String, title: String?) = sp.edit { putString("synced", JSONObject(sp.getString("synced", "{}")!!).apply { if (title == null) remove(id) else put(id, title) }.toString()) }
    private inline fun <reified E : Enum<E>> enumOr(key: String, def: E): E = enumValues<E>().firstOrNull { it.name == sp.getString(key, null) } ?: def

    // --- the account shown in "You" (the session itself is in CookieSession) ---
    init { if (sp.contains("rt") || sp.contains("scope")) sp.edit { remove("rt"); remove("at"); remove("atx"); remove("scope") } }   // tokens of the removed code sign-in
    var accountName: String? get() = sp.getString("me", null); set(v) = sp.edit { putString("me", v) }
    var accountThumb: String? get() = sp.getString("meth", null); set(v) = sp.edit { putString("meth", v) }

    // --- local lists ---
    /** The saved picture; YouTube's own when there is none, or it was the file of a download that is gone (a local file has no other). */
    private fun thumbOf(id: String, saved: String): String? =
        saved.takeIf { it.isNotEmpty() && !(it.startsWith("file:") && android.net.Uri.parse(it).path?.let { p -> java.io.File(p).exists() } != true) }
            ?: if (id.startsWith(VideoItem.LOCAL)) null else "https://i.ytimg.com/vi/$id/mqdefault.jpg"
    private fun list(key: String): MutableList<VideoItem> {
        val a = JSONArray(sp.getString(key, "[]"))
        return MutableList(a.length()) { i -> a.getJSONObject(i).let { VideoItem(it.getString("id"), it.getString("t"), it.optString("c"), it.optString("ci").ifEmpty { null }, thumbOf(it.getString("id"), it.optString("th")), it.optLong("d"), it.optString("i"), audio = it.optBoolean("au"), published = it.optLong("p")) } }
    }
    private fun save(key: String, l: List<VideoItem>) = sp.edit {
        putString(key, JSONArray().also { a -> l.forEach { a.put(JSONObject().put("id", it.id).put("t", it.title).put("c", it.channel).put("ci", it.channelId ?: "").put("th", it.thumb ?: "").put("d", it.durationSec).put("p", it.published).apply { if (it.isLocal) put("i", it.info).put("au", it.audio) }) } }.toString())
    }

    fun musicHistory() = list("mhist")
    /** Also counts plays, for the Replay mix (counts are kept only for songs still in the history). */
    fun addMusicHistory(v: VideoItem) {
        val l = musicHistory(); l.removeAll { it.id == v.id }; l.add(0, v); val keep = l.take(200); save("mhist", keep)
        val c = JSONObject(sp.getString("mplays", "{}")!!); c.put(v.id, c.optInt(v.id) + 1)
        val ids = keep.map { it.id }.toSet(); c.keys().asSequence().toList().forEach { if (it !in ids) c.remove(it) }
        sp.edit { putString("mplays", c.toString()) }
    }
    fun clearMusicHistory() { save("mhist", emptyList()); sp.edit { remove("mplays"); remove("mlists") } }
    /** The songs of the music history, most played first (the latest first among equals). */
    fun mostPlayed(): List<VideoItem> {
        val c = JSONObject(sp.getString("mplays", "{}")!!)
        return musicHistory().sortedByDescending { c.optInt(it.id) }
    }
    /** Your most played songs (at least 2 plays), most played first. */
    fun replayMix(): List<VideoItem> {
        val c = JSONObject(sp.getString("mplays", "{}")!!)
        return musicHistory().filter { c.optInt(it.id) >= 2 }.sortedByDescending { c.optInt(it.id) }.take(50)
    }

    /** Something played as a whole: a playlist ("pl" own/liked via the API, "pub" public), the downloads ("dl"), a song radio ("radio"). */
    data class RecentList(val kind: String, val id: String, val title: String, val thumb: String?)
    fun recentLists(): List<RecentList> = JSONArray(sp.getString("mlists", "[]")).let { a ->
        List(a.length()) { a.getJSONObject(it).let { o -> RecentList(o.getString("k"), o.getString("id"), o.getString("t"), o.optString("th").ifEmpty { null }) } }
    }
    fun addRecentList(r: RecentList) = sp.edit {
        val l = listOf(r) + recentLists().filter { !(it.kind == r.kind && it.id == r.id) }
        putString("mlists", JSONArray().also { a -> l.take(12).forEach { a.put(JSONObject().put("k", it.kind).put("id", it.id).put("t", it.title).put("th", it.thumb ?: "")) } }.toString())
    }

    fun history() = list("hist")
    fun addHistory(v: VideoItem) { val l = history(); l.removeAll { it.id == v.id }; l.add(0, v); save("hist", l.take(100)) }
    fun removeHistory(id: String) { save("hist", history().filter { it.id != id }); setResume(id, 0, 0) }
    fun clearHistory() { save("hist", emptyList()); sp.edit { remove("resume") } }

    // --- resume positions: id -> [position ms, duration ms]; kept only for videos still in the history ---
    private fun resumeMap() = JSONObject(sp.getString("resume", "{}")!!)
    /** Position to continue from, 0 when the video was not started or was watched to the end. */
    fun resumeMs(id: String): Long = resumeMap().optJSONArray(id)?.optLong(0) ?: 0
    /** Watched share 0..1 for the red bar under a thumbnail, 0 when none. */
    fun progress(id: String): Float = resumeMap().optJSONArray(id)?.let { a -> if (a.optLong(1) > 0) (a.optLong(0).toFloat() / a.optLong(1)).coerceIn(0f, 1f) else 0f } ?: 0f
    fun setResume(id: String, posMs: Long, durMs: Long) {
        val m = resumeMap()
        if (posMs < 10_000 || durMs <= 0 || posMs > durMs - 20_000) m.remove(id) else m.put(id, JSONArray().put(posMs).put(durMs))
        val keep = (history() + localHistory()).map { it.id }.toSet()
        m.keys().asSequence().toList().forEach { if (it !in keep) m.remove(it) }
        sp.edit { putString("resume", m.toString()) }
    }
    fun continueWatching(): List<VideoItem> { val m = resumeMap(); return history().filter { m.has(it.id) } }

    // --- recent searches ---
    fun searches(): List<String> = JSONArray(sp.getString("searches", "[]")).let { a -> List(a.length()) { a.getString(it) } }
    fun addSearch(q: String) = sp.edit { putString("searches", JSONArray((listOf(q) + searches().filter { !it.equals(q, true) }).take(15)).toString()) }
    fun removeSearch(q: String) = sp.edit { putString("searches", JSONArray(searches().filter { it != q }).toString()) }

    // --- subscribed channels, refreshed from the Data API once a day ---
    fun channels(): List<Channel> = JSONArray(sp.getString("subs", "[]")).let { a -> List(a.length()) { a.getJSONObject(it).let { o -> Channel(o.getString("id"), o.getString("t"), o.optString("th").ifEmpty { null }) } } }
    val channelsAge: Long get() = System.currentTimeMillis() - sp.getLong("subsAt", 0)
    fun saveChannels(l: List<Channel>) = sp.edit {
        putString("subs", JSONArray().also { a -> l.forEach { a.put(JSONObject().put("id", it.id).put("t", it.title).put("th", it.thumb ?: "")) } }.toString())
        putLong("subsAt", if (l.isEmpty()) 0 else System.currentTimeMillis())
    }
}
