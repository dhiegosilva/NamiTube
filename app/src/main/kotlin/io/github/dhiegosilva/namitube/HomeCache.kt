package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.auth.MusicHome
import io.github.dhiegosilva.namitube.auth.MusicPick
import io.github.dhiegosilva.namitube.yt.VideoItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * What the two Home pages last showed, kept on disk: they come up at once after switching between Video and Music and after a
 * restart, and only ask YouTube again once a row is older than [FRESH_MS] (or on pull-to-refresh). Use from the main thread.
 */
class HomeCache(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    class Shelf(val at: Long, val title: String, val items: List<VideoItem>)
    class Account(val at: Long, val home: MusicHome)

    private val io = Executors.newSingleThreadExecutor()
    private val shelves = HashMap<String, Shelf>()
    private var accountHome: Account? = null

    init { runCatching { read(JSONObject(file.readText())) } }   // none yet, or unreadable: start empty

    fun fresh(at: Long) = now() - at in 0 until FRESH_MS

    fun shelf(key: String) = shelves[key]
    fun put(key: String, title: String, items: List<VideoItem>) { shelves[key] = Shelf(now(), title, items.take(MAX)); write() }
    fun remove(vararg keys: String) { keys.forEach { shelves.remove(it) }; write() }

    /** The account's mixes and "Listen again". */
    fun account() = accountHome
    fun putAccount(h: MusicHome) { accountHome = Account(now(), h); write() }

    /** Another account or another language: nothing saved belongs to it. */
    fun clear() { shelves.clear(); accountHome = null; write() }

    /** Waits until everything put so far is on disk (for tests). */
    fun flush() { io.submit {}.get() }

    private fun write() {
        val s = HashMap(shelves); val a = accountHome   // entries never change, so the writer thread can read them
        io.execute {
            runCatching {
                val j = JSONObject().put("shelves", JSONObject().also { o -> s.forEach { (k, v) -> o.put(k, JSONObject().put("at", v.at).put("title", v.title).put("items", array(v.items, ::video))) } })
                a?.let { j.put("account", JSONObject().put("at", it.at).put("mixes", array(it.home.mixes, ::pick)).put("listen", array(it.home.listenAgain, ::pick))) }
                val tmp = File(file.path + ".tmp"); tmp.writeText(j.toString()); tmp.renameTo(file)
            }
        }
    }

    private fun read(j: JSONObject) {
        j.optJSONObject("shelves")?.let { o ->
            o.keys().forEach { k -> val v = o.getJSONObject(k); shelves[k] = Shelf(v.getLong("at"), v.getString("title"), list(v.getJSONArray("items"), ::video)) }
        }
        j.optJSONObject("account")?.let { a -> accountHome = Account(a.getLong("at"), MusicHome(list(a.getJSONArray("mixes"), ::pick), list(a.getJSONArray("listen"), ::pick))) }
    }

    private fun <T> array(l: List<T>, to: (T) -> JSONObject) = JSONArray().also { a -> l.forEach { a.put(to(it)) } }
    private fun <T> list(a: JSONArray, from: (JSONObject) -> T) = List(a.length()) { from(a.getJSONObject(it)) }
    private fun JSONObject.textOrNull(k: String) = if (has(k)) getString(k) else null

    // every field: unlike the history lists, a shelf shows the view count and the LIVE badge
    private fun video(v: VideoItem) = JSONObject().put("id", v.id).put("t", v.title).put("c", v.channel).putOpt("ci", v.channelId).putOpt("th", v.thumb)
        .put("d", v.durationSec).put("i", v.info).put("l", v.live).put("s", v.short).put("p", v.published).put("v", v.views)
    private fun video(o: JSONObject) = VideoItem(o.getString("id"), o.getString("t"), o.getString("c"), o.textOrNull("ci"), o.textOrNull("th"), o.getLong("d"), o.getString("i"),
        live = o.getBoolean("l"), short = o.getBoolean("s"), published = o.getLong("p"), views = o.getLong("v"))
    private fun pick(p: MusicPick) = JSONObject().putOpt("list", p.playlistId).putOpt("video", p.videoId).put("t", p.title).put("sub", p.sub).putOpt("th", p.thumb)
    private fun pick(o: JSONObject) = MusicPick(o.textOrNull("list"), o.textOrNull("video"), o.getString("t"), o.getString("sub"), o.textOrNull("th"))

    companion object {
        const val FRESH_MS = 15 * 60_000L
        private const val MAX = 50   // what "Play all" plays
    }
}
