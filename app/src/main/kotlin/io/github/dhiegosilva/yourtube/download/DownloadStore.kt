package io.github.dhiegosilva.yourtube.download

import io.github.dhiegosilva.yourtube.tr

import android.content.Context
import android.net.Uri
import io.github.dhiegosilva.yourtube.yt.VideoItem
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What is downloaded or waiting: one entry per video id and kind ("<id>:a" = song/audio only, "<id>:v" = video + audio).
 * Each entry remembers why it exists (origins: "manual", "smart", "pl:<playlist id>"); when the last origin goes, the files go.
 */
class DownloadStore(ctx: Context) {
    enum class State { QUEUED, RUNNING, DONE, FAILED }

    class Entry(
        val id: String, val video: Boolean, var title: String, var channel: String, var channelId: String?, var durationSec: Long,
        var state: State = State.QUEUED, var progress: Float = 0f, var bytes: Long = 0, var audioFile: String? = null, var videoFile: String? = null,
        var thumbFile: String? = null, var label: String = "", val origins: MutableSet<String> = mutableSetOf(), var added: Long = System.currentTimeMillis(), var error: String? = null,
    ) {
        val key get() = key(id, video)
        fun item() = VideoItem(id, title, channel, channelId, thumbFile?.let { Uri.fromFile(File(it)).toString() } ?: "https://i.ytimg.com/vi/$id/mqdefault.jpg", durationSec)
    }

    val dir: File = (ctx.getExternalFilesDir("downloads") ?: File(ctx.filesDir, "downloads")).apply { mkdirs() }
    private val index = File(dir, "index.json")
    private val map = LinkedHashMap<String, Entry>()
    /** Bumped on every change; screens collect it to refresh. */
    val changes = MutableStateFlow(0L)

    init { load(); synchronized(this) { map.values.filter { it.state == State.RUNNING }.forEach { it.state = State.QUEUED } } }

    @Synchronized fun all(): List<Entry> = map.values.toList()
    @Synchronized fun get(key: String) = map[key]
    @Synchronized fun done(id: String, video: Boolean) = map[key(id, video)]?.takeIf { it.state == State.DONE }
    /** The audio file of a song (or of a downloaded video) for offline music playback. */
    @Synchronized fun audioFor(id: String): File? = (done(id, false) ?: done(id, true))?.audioFile?.let(::File)?.takeIf { it.exists() }
    @Synchronized fun isQueuedOrDone(id: String, video: Boolean) = map.containsKey(key(id, video))
    @Synchronized fun nextQueued() = map.values.firstOrNull { it.state == State.QUEUED }
    @Synchronized fun pending() = map.values.count { it.state == State.QUEUED || it.state == State.RUNNING }
    @Synchronized fun totalBytes() = map.values.sumOf { it.bytes }

    /** Adds what is not there yet (or adds [origin] to it); returns how many are new. */
    @Synchronized fun enqueue(items: List<VideoItem>, video: Boolean, origin: String): Int {
        var n = 0
        for (v in items) {
            if (v.live) continue
            val e = map.getOrPut(key(v.id, video)) { n++; Entry(v.id, video, v.title, v.channel, v.channelId, v.durationSec) }
            e.origins += origin
            if (e.state == State.FAILED && origin == "manual") { e.state = State.QUEUED; e.error = null }
        }
        changed(true); return n
    }

    /** Makes the entries of [origin] exactly [items]: new ones are queued, the rest lose this origin (and are deleted if nothing else keeps them). */
    @Synchronized fun sync(origin: String, items: List<VideoItem>, video: Boolean = false) {
        enqueue(items, video, origin)
        val keep = items.map { key(it.id, video) }.toSet()
        map.values.filter { origin in it.origins && it.key !in keep }.forEach { it.origins -= origin; if (it.origins.isEmpty()) delete(it) }
        changed(true)
    }

    @Synchronized fun remove(key: String) { map[key]?.let(::delete); changed(true) }
    @Synchronized fun removeAll() { map.values.toList().forEach(::delete); changed(true) }
    @Synchronized fun retryFailed() { map.values.filter { it.state == State.FAILED }.forEach { it.state = State.QUEUED; it.error = null }; changed(true) }

    private fun delete(e: Entry) {
        map.remove(e.key)
        listOfNotNull(e.audioFile, e.videoFile, e.thumbFile).forEach { File(it).delete() }
        dir.listFiles { f -> f.name.startsWith("${e.id}.${if (e.video) "v" else "a"}") && f.name.endsWith(".part") }?.forEach { it.delete() }
    }

    /** Call after changing an entry; [persist] = false for progress-only updates. */
    @Synchronized fun changed(persist: Boolean) { if (persist) save(); changes.value = changes.value + 1 }

    private fun save() {
        val a = JSONArray()
        map.values.forEach { e ->
            a.put(JSONObject().put("id", e.id).put("v", e.video).put("t", e.title).put("c", e.channel).put("ci", e.channelId ?: "").put("d", e.durationSec)
                .put("s", e.state.name).put("b", e.bytes).put("af", e.audioFile ?: "").put("vf", e.videoFile ?: "").put("tf", e.thumbFile ?: "")
                .put("l", e.label).put("o", JSONArray(e.origins.toList())).put("at", e.added).put("err", e.error ?: ""))
        }
        val tmp = File(dir, "index.json.tmp"); tmp.writeText(a.toString()); tmp.renameTo(index)
    }

    private fun load() {
        if (!index.exists()) return
        val a = runCatching { JSONArray(index.readText()) }.getOrNull() ?: return
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            fun str(k: String) = o.optString(k).ifEmpty { null }
            val e = Entry(o.getString("id"), o.getBoolean("v"), o.optString("t"), o.optString("c"), str("ci"), o.optLong("d"),
                State.valueOf(o.optString("s", "QUEUED")), if (o.optString("s") == "DONE") 1f else 0f, o.optLong("b"), str("af"), str("vf"), str("tf"), o.optString("l"),
                o.optJSONArray("o")?.let { oa -> MutableList(oa.length()) { oa.getString(it) }.toMutableSet() } ?: mutableSetOf("manual"), o.optLong("at"), str("err"))
            map[e.key] = e
        }
    }

    companion object { fun key(id: String, video: Boolean) = "${id}:${if (video) "v" else "a"}" }
}
