package io.github.dhiegosilva.yourtube.music

import io.github.dhiegosilva.yourtube.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.abs

/** Lyrics of a song: [synced] lines carry a start time in ms. */
class Lyrics(val lines: List<Line>, val synced: Boolean, val source: String) {
    class Line(val ms: Long, val text: String)

    /** Index of the line being sung at [posMs], -1 before the first one. */
    fun lineAt(posMs: Long): Int {
        if (!synced) return -1
        var lo = 0; var hi = lines.size - 1; var ans = -1
        while (lo <= hi) { val mid = (lo + hi) / 2; if (lines[mid].ms <= posMs) { ans = mid; lo = mid + 1 } else hi = mid - 1 }
        return ans
    }
}

/**
 * Lyrics like YouTube Music shows them, in this order:
 *  1. YouTube Music's own lyrics with timing (the Android Music client gets the synced Musixmatch/LyricFind lines),
 *  2. LRCLIB (lrclib.net, free, open) synced lyrics, matched by title, artist and duration,
 *  3. YouTube Music's plain lyrics, 4. LRCLIB plain lyrics.
 * Results (also "none found") are kept on disk, so downloaded songs have their lyrics offline.
 */
object LyricsRepo {
    private const val WEB_VERSION = "1.20251201.01.00"
    private const val ANDROID_VERSION = "7.27.52"
    private val json = "application/json".toMediaType()
    private val memory = object : LinkedHashMap<String, Lyrics?>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Lyrics?>?) = size > 8
    }

    /** Video ids are safe file names; Local Media ids (content URIs) are hashed. */
    private fun file(app: App, id: String) = File(app.filesDir, "lyrics/" + (if (id.matches(Regex("[\\w-]{1,40}"))) id
        else java.security.MessageDigest.getInstance("SHA-1").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }) + ".json")

    /** Cached lyrics without network, null when not fetched yet or none exist. */
    fun cached(app: App, id: String): Lyrics? = synchronized(memory) { memory[id] } ?: read(file(app, id))?.first

    suspend fun get(app: App, id: String, title: String, artist: String, durationSec: Long): Lyrics? = withContext(Dispatchers.IO) {
        synchronized(memory) { if (memory.containsKey(id)) return@withContext memory[id] }
        val f = file(app, id)
        read(f)?.let { (l, at) -> if (l != null || System.currentTimeMillis() - at < 3 * 86_400_000L) { synchronized(memory) { memory[id] = l }; return@withContext l } }
        val yt = if (id.startsWith("local:")) null else runCatching { youtubeMusic(app, id) }.getOrNull()
        val result = if (yt?.synced == true) yt else {
            val lrc = runCatching { lrclib(app, title, artist, durationSec) }.getOrNull()
            when { lrc?.synced == true -> lrc; yt != null -> yt; else -> lrc }
        }
        write(f, result)
        synchronized(memory) { memory[id] = result }
        result
    }

    // ------------------------------------------------------------------ YouTube Music

    private fun post(app: App, path: String, body: JSONObject, android: Boolean): JSONObject {
        val rq = Request.Builder().url("https://music.youtube.com/youtubei/v1/$path?prettyPrint=false").post(body.toString().toRequestBody(json))
            .header("Origin", "https://music.youtube.com")
        if (android) rq.header("User-Agent", "com.google.android.apps.youtube.music/$ANDROID_VERSION (Linux; U; Android 11) gzip")
            .header("X-YouTube-Client-Name", "21").header("X-YouTube-Client-Version", ANDROID_VERSION)
        else rq.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; rv:128.0) Gecko/20100101 Firefox/128.0")
        app.downloader.client.newCall(rq.build()).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
            return JSONObject(r.body?.string().orEmpty())
        }
    }

    private fun context(android: Boolean): JSONObject {
        val loc = Locale.getDefault()
        val c = JSONObject().put("hl", loc.language.ifEmpty { "en" }).put("gl", loc.country.ifEmpty { "US" })
        if (android) c.put("clientName", "ANDROID_MUSIC").put("clientVersion", ANDROID_VERSION).put("androidSdkVersion", 30)
        else c.put("clientName", "WEB_REMIX").put("clientVersion", WEB_VERSION)
        return JSONObject().put("client", c)
    }

    private fun youtubeMusic(app: App, id: String): Lyrics? {
        val next = post(app, "next", JSONObject().put("context", context(false)).put("videoId", id), false)
        val browseId = find(next, "browseEndpoint").mapNotNull { (it as? JSONObject)?.optString("browseId") }.firstOrNull { it.startsWith("MPLY") } ?: return null
        // the Android Music client returns the timed lines when YouTube Music has them, otherwise the same lines without times
        val timed = runCatching { post(app, "browse", JSONObject().put("context", context(true)).put("browseId", browseId), true) }.getOrNull()
        if (timed != null) {
            val data = find(timed, "timedLyricsData").firstOrNull() as? JSONArray
            if (data != null && data.length() > 0) {
                val src = (find(timed, "sourceMessage").firstOrNull() as? String).orEmpty().ifEmpty { "YouTube Music" }
                val lines = (0 until data.length()).map { data.getJSONObject(it) }
                val synced = lines.all { it.has("cueRange") }
                return Lyrics(lines.map { Lyrics.Line(it.optJSONObject("cueRange")?.optString("startTimeMilliseconds")?.toLongOrNull() ?: 0, it.optString("lyricLine")) }, synced, src)
            }
        }
        val web = post(app, "browse", JSONObject().put("context", context(false)).put("browseId", browseId), false)
        val shelf = find(web, "musicDescriptionShelfRenderer").firstOrNull() as? JSONObject ?: return null
        val text = runs(shelf.optJSONObject("description")).ifBlank { return null }
        return Lyrics(text.lines().map { Lyrics.Line(0, it) }, false, runs(shelf.optJSONObject("footer")).ifEmpty { "YouTube Music" })
    }

    private fun runs(o: JSONObject?): String {
        val a = o?.optJSONArray("runs") ?: return ""
        return (0 until a.length()).joinToString("") { a.getJSONObject(it).optString("text") }
    }

    /** Depth-first search for every value stored under [key]. */
    private fun find(o: Any?, key: String, out: MutableList<Any> = ArrayList()): List<Any> {
        when (o) {
            is JSONObject -> o.keys().forEach { k -> val v = o.opt(k); if (k == key && v != null) out += v; find(v, key, out) }
            is JSONArray -> for (i in 0 until o.length()) find(o.opt(i), key, out)
        }
        return out
    }

    // ------------------------------------------------------------------ LRCLIB

    private fun lrclibGet(app: App, path: String, params: Map<String, String>): Any? {
        val u = "https://lrclib.net/api/$path".toHttpUrl().newBuilder().apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        app.downloader.client.newCall(Request.Builder().url(u).header("User-Agent", "YourTube (Android music player)").build()).execute().use { r ->
            if (r.code == 404) return null
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
            val s = r.body?.string().orEmpty()
            return if (s.trimStart().startsWith("[")) JSONArray(s) else JSONObject(s)
        }
    }

    private fun lrclib(app: App, title: String, artist: String, durationSec: Long): Lyrics? {
        val (t, a) = clean(title, artist)
        val exact = if (durationSec > 0) lrclibGet(app, "get", mapOf("track_name" to t, "artist_name" to a, "duration" to durationSec.toString())) as? JSONObject else null
        val hit = exact?.takeIf { it.optString("syncedLyrics").isNotBlank() } ?: run {
            val list = lrclibGet(app, "search", mapOf("track_name" to t, "artist_name" to a)) as? JSONArray
                ?: lrclibGet(app, "search", mapOf("q" to "$t $a")) as? JSONArray ?: JSONArray()
            val all = (0 until list.length()).map { list.getJSONObject(it) }
                .filter { durationSec <= 0 || abs(it.optDouble("duration", 0.0) - durationSec) <= 4 }
            all.firstOrNull { it.optString("syncedLyrics").isNotBlank() } ?: exact ?: all.firstOrNull { it.optString("plainLyrics").isNotBlank() }
        } ?: return null
        val synced = hit.optString("syncedLyrics")
        if (synced.isNotBlank()) parseLrc(synced).takeIf { it.isNotEmpty() }?.let { return Lyrics(it, true, "LRCLIB") }
        val plain = hit.optString("plainLyrics").ifBlank { return null }
        return Lyrics(plain.lines().map { Lyrics.Line(0, it) }, false, "LRCLIB")
    }

    /** "[01:02.50] text" (also several stamps per line) -> lines sorted by time. */
    fun parseLrc(s: String): List<Lyrics.Line> {
        val stamp = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)]")
        return s.lines().flatMap { line ->
            val text = line.replace(stamp, "").trim()
            stamp.findAll(line).map { m -> Lyrics.Line(m.groupValues[1].toLong() * 60_000 + (m.groupValues[2].toDouble() * 1000).toLong(), text) }.toList()
        }.sortedBy { it.ms }
    }

    /** YouTube titles -> track and artist: "Artist - Title (Official Video)" or a "Topic" channel with a clean title. */
    fun clean(title: String, artist: String): Pair<String, String> {
        var t = title; var a = artist.removeSuffix(" - Topic").removeSuffix("VEVO").trim()
        if (!artist.endsWith(" - Topic") && " - " in t) { a = t.substringBefore(" - ").trim(); t = t.substringAfter(" - ") }
        t = t.substringBefore(" | ")
            .replace(Regex("\\s*[(\\[][^)\\]]*(official|lyric|audio|video|visuali[sz]er|hd|4k|8k|remaster)[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(official\\s+)?(music\\s+)?video.*$", RegexOption.IGNORE_CASE), "")
            .trim()
        return t to a
    }

    // ------------------------------------------------------------------ disk cache

    private fun read(f: File): Pair<Lyrics?, Long>? = runCatching {
        if (!f.exists()) return null
        val o = JSONObject(f.readText())
        if (o.optBoolean("none")) return null to o.optLong("at")
        val a = o.getJSONArray("l")
        Lyrics((0 until a.length()).map { a.getJSONArray(it).let { l -> Lyrics.Line(l.getLong(0), l.getString(1)) } }, o.getBoolean("s"), o.optString("src")) to 0L
    }.getOrNull()

    private fun write(f: File, l: Lyrics?) = runCatching {
        f.parentFile?.mkdirs()
        val o = if (l == null) JSONObject().put("none", true).put("at", System.currentTimeMillis())
        else JSONObject().put("s", l.synced).put("src", l.source).put("l", JSONArray().apply { l.lines.forEach { put(JSONArray().put(it.ms).put(it.text)) } })
        f.writeText(o.toString())
    }

    fun delete(app: App, id: String) { file(app, id).delete(); synchronized(memory) { memory.remove(id) } }
}
