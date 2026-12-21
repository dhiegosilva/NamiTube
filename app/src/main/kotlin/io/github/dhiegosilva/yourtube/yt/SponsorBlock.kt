package io.github.dhiegosilva.yourtube.yt

import io.github.dhiegosilva.yourtube.tk
import io.github.dhiegosilva.yourtube.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** What to do with a kind of segment. */
enum class SbAction { SKIP, ASK, OFF }

/** The segment types of SponsorBlock (sponsor.ajay.app) that can be skipped; colours are the ones its own extension shows. */
enum class SbCategory(val api: String, private val en: String, private val enShort: String, val color: Int, val default: SbAction) {
    SPONSOR("sponsor", tk("Sponsor"), tk("sponsor"), 0xFF00D400.toInt(), SbAction.SKIP),
    SELFPROMO("selfpromo", tk("Unpaid or self promotion"), tk("self-promotion"), 0xFFFFFF00.toInt(), SbAction.ASK),
    INTERACTION("interaction", tk("Interaction reminder (like, subscribe)"), tk("reminder"), 0xFFCC00FF.toInt(), SbAction.ASK),
    INTRO("intro", tk("Intermission or intro"), tk("intro"), 0xFF00FFFF.toInt(), SbAction.ASK),
    OUTRO("outro", tk("Outro or credits"), tk("outro"), 0xFF0202ED.toInt(), SbAction.ASK),
    PREVIEW("preview", tk("Preview or recap"), tk("recap"), 0xFF008FD6.toInt(), SbAction.ASK),
    FILLER("filler", tk("Filler or tangent"), tk("filler"), 0xFF7300FF.toInt(), SbAction.OFF),
    MUSIC("music_offtopic", tk("Non-music part"), tk("non-music part"), 0xFFFF9900.toInt(), SbAction.ASK);

    val label get() = tr(en)
    /** For "Skip {0}" / "Skipped {0}". */
    val short get() = tr(enShort)

    companion object { fun of(api: String) = entries.firstOrNull { it.api == api } }
}

class Segment(val category: SbCategory, val startMs: Long, val endMs: Long, val uuid: String) {
    /** Playing at [posMs]: not in the last 400 ms of the segment (a skip there would only jump over what is already gone). */
    fun covers(posMs: Long) = posMs >= startMs && posMs < endMs - 400
}

/**
 * Segments for a video from the SponsorBlock community database. The video id is not sent: only the first 4 characters of its
 * SHA-256 (the API's privacy mode); the answer holds every video with that prefix and the right one is picked here.
 * Answers are kept on disk for 12 hours (a video without segments too), and an old copy is used when the server can't be reached.
 */
class SponsorBlock(private val client: OkHttpClient, private val dir: File) {
    private val memory = object : LinkedHashMap<String, List<Segment>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<Segment>>) = size > 30
    }

    suspend fun segments(id: String): List<Segment> = withContext(Dispatchers.IO) {
        synchronized(memory) { memory[id] }?.let { return@withContext it }
        val file = File(dir, "$id.txt")
        val cached = runCatching { if (file.exists()) readCache(file.readText()) else null }.getOrNull()
        if (cached != null && System.currentTimeMillis() - file.lastModified() < CACHE_MS) return@withContext cached.also { synchronized(memory) { memory[id] = it } }
        val fresh = runCatching { fetch(id) }.getOrNull()
        if (fresh == null) return@withContext cached.orEmpty()   // offline or the server is down: an old copy, else none
        runCatching { dir.mkdirs(); file.writeText(writeCache(fresh)) }
        synchronized(memory) { memory[id] = fresh }
        fresh
    }

    private fun fetch(id: String): List<Segment> {
        val url = okhttp3.HttpUrl.Builder().scheme("https").host("sponsor.ajay.app").addPathSegments("api/skipSegments/${hashPrefix(id)}")
            .addQueryParameter("categories", SbCategory.entries.joinToString(",", "[", "]") { "\"${it.api}\"" })
            .addQueryParameter("actionTypes", "[\"skip\"]").build()
        val call = client.newBuilder().callTimeout(10, TimeUnit.SECONDS).build().newCall(Request.Builder().url(url).build())
        call.execute().use { r ->
            if (r.code == 404) return emptyList()   // nobody has marked anything in this video (or in any with this prefix)
            if (!r.isSuccessful) error("SponsorBlock answered ${r.code}")
            return parse(r.body?.string().orEmpty(), id)
        }
    }

    companion object {
        private const val CACHE_MS = 12 * 3600_000L

        fun hashPrefix(id: String) = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }.take(4)

        /** The answer for a hash prefix: a list of videos, each with its segments; only skips of known categories, by start. */
        fun parse(json: String, id: String): List<Segment> {
            val all = JSONArray(json)
            for (i in 0 until all.length()) {
                val v = all.getJSONObject(i)
                if (v.optString("videoID") != id) continue
                val segs = v.optJSONArray("segments") ?: return emptyList()
                return (0 until segs.length()).mapNotNull { k ->
                    val s = segs.getJSONObject(k)
                    if (s.optString("actionType", "skip") != "skip") return@mapNotNull null
                    val cat = SbCategory.of(s.optString("category")) ?: return@mapNotNull null
                    val t = s.optJSONArray("segment") ?: return@mapNotNull null
                    val a = (t.optDouble(0) * 1000).toLong(); val b = (t.optDouble(1) * 1000).toLong()
                    if (b - a < 500 || a < 0) null else Segment(cat, a, b, s.optString("UUID", "$cat$a"))
                }.sortedBy { it.startMs }
            }
            return emptyList()
        }

        internal fun writeCache(l: List<Segment>) = l.joinToString("\n") { "${it.category.api} ${it.startMs} ${it.endMs} ${it.uuid}" }
        internal fun readCache(t: String) = t.lineSequence().mapNotNull { line ->
            val p = line.split(' ', limit = 4)
            val c = p.getOrNull(0)?.let(SbCategory::of) ?: return@mapNotNull null
            val a = p.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null; val b = p.getOrNull(2)?.toLongOrNull() ?: return@mapNotNull null
            Segment(c, a, b, p.getOrElse(3) { "$c$a" })
        }.toList()
    }
}
