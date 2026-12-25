package io.github.dhiegosilva.namitube.local

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import io.github.dhiegosilva.namitube.App
import io.github.dhiegosilva.namitube.yt.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Local Media: folders the user picked with Android's folder picker (Storage Access Framework). No storage permission is needed,
 * it works for internal storage, SD cards and USB sticks, and access survives reboots (persisted URI permission).
 * Files are listed through DocumentsContract; durations and song tags come from MediaMetadataRetriever once and are cached.
 */
class LocalLibrary(private val app: App) {
    class Folder(val tree: Uri, val name: String) { val rootId: String get() = DocumentsContract.getTreeDocumentId(tree) }

    class Entry(val tree: Uri, val docId: String, val name: String, val mime: String, val size: Long, val modified: Long) {
        val uri: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
        val isDir get() = mime == Document.MIME_TYPE_DIR
        private val ext get() = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val isVideo get() = !isDir && (mime.startsWith("video/") || ext in VIDEO_EXT) && ext !in AUDIO_EXT
        val isAudio get() = !isDir && (mime.startsWith("audio/") || ext in AUDIO_EXT)
        val isMedia get() = isVideo || isAudio
    }

    class Meta(val durationMs: Long, val title: String?, val artist: String?)

    fun folders(): List<Folder> = app.prefs.localFolders().map { (u, n) -> Folder(Uri.parse(u), n) }.sortedBy { it.name.lowercase() }

    /** Keeps read access to the picked folder across reboots and remembers it. */
    fun add(tree: Uri): Folder {
        app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val id = DocumentsContract.getTreeDocumentId(tree)
        val name = runCatching {
            app.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, id), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: id.substringAfterLast(':').substringAfterLast('/').ifEmpty { id }
        app.prefs.setLocalFolder(tree.toString(), name)
        return Folder(tree, name)
    }

    fun remove(f: Folder) {
        runCatching { app.contentResolver.releasePersistableUriPermission(f.tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        app.prefs.setLocalFolder(f.tree.toString(), null)
        walked = null
    }

    /** False when the folder is gone (USB stick removed, permission revoked). */
    fun available(f: Folder) = app.contentResolver.persistedUriPermissions.any { it.uri == f.tree && it.isReadPermission } &&
        runCatching { app.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(f.tree, f.rootId), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.count > 0 } }.getOrNull() == true

    /** Subfolders and media files of one folder, folders first, then by name (numbers in natural order). */
    suspend fun children(tree: Uri, docId: String): List<Entry> = withContext(Dispatchers.IO) {
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        val out = ArrayList<Entry>()
        app.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId), cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (name.startsWith(".")) continue
                val e = Entry(tree, c.getString(0), name, c.getString(2).orEmpty(), if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
                if (e.isDir || e.isMedia) out += e
            }
        }
        out.sortedWith(compareBy<Entry> { !it.isDir }.then { a, b -> natural(a.name, b.name) })
    }

    // ------------------------------------------------------------------ durations and tags, cached by URI + modification time

    private val metaFile = File(app.filesDir, "local_meta.json")
    private val meta: JSONObject by lazy { runCatching { JSONObject(metaFile.readText()) }.getOrDefault(JSONObject()) }

    fun cachedMeta(e: Entry): Meta? = synchronized(meta) {
        meta.optJSONArray(e.uri.toString())?.takeIf { it.optLong(0) == e.modified }?.let { Meta(it.optLong(1), it.optString(2).ifEmpty { null }, it.optString(3).ifEmpty { null }) }
    }

    /** Reads duration (and title/artist of songs) of the files that have none cached yet; slow on big folders, so call it in the background. */
    suspend fun fillMeta(entries: List<Entry>, onBatch: () -> Unit) = withContext(Dispatchers.IO) {
        var n = 0
        for (e in entries) {
            if (!e.isMedia || cachedMeta(e) != null) continue
            val m = runCatching {
                MediaMetadataRetriever().run {
                    try {
                        setDataSource(app, e.uri)
                        Meta(extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0,
                            extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE), extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST))
                    } finally { release() }
                }
            }.getOrElse { Meta(0, null, null) }
            synchronized(meta) { meta.put(e.uri.toString(), JSONArray().put(e.modified).put(m.durationMs).put(m.title ?: "").put(m.artist ?: "")) }
            if (++n % 12 == 0) { save(); withContext(Dispatchers.Main) { onBatch() } }
        }
        if (n > 0) { save(); withContext(Dispatchers.Main) { onBatch() } }
    }

    private fun save() = synchronized(meta) { runCatching { metaFile.writeText(meta.toString()) } }

    /** A row for the lists; [folder] is the folder name shown under a video. */
    fun item(e: Entry, folder: String): VideoItem {
        val m = cachedMeta(e)
        val base = e.name.substringBeforeLast('.')
        val ext = e.name.substringAfterLast('.', "").uppercase(Locale.ROOT)
        return VideoItem(VideoItem.LOCAL + e.uri, if (e.isAudio) m?.title?.takeIf { it.isNotBlank() } ?: base else base,
            if (e.isAudio) m?.artist?.takeIf { it.isNotBlank() } ?: folder else folder, null, LocalThumbs.key(e.uri), (m?.durationMs ?: 0) / 1000,
            listOf(size(e.size), ext).filter { it.isNotEmpty() }.joinToString(" · "), audio = e.isAudio)
    }

    // ------------------------------------------------------------------ search in all folders

    private var walked: Pair<Long, List<Pair<Entry, String>>>? = null

    /** Every media file of every folder (breadth first, at most 5000, 8 levels deep); kept for 10 minutes. */
    suspend fun all(): List<Pair<Entry, String>> = withContext(Dispatchers.IO) {
        walked?.takeIf { System.currentTimeMillis() - it.first < 600_000 }?.let { return@withContext it.second }
        val out = ArrayList<Pair<Entry, String>>()
        for (f in folders()) {
            val queue = ArrayDeque(listOf(Triple(f.rootId, f.name, 0)))
            while (queue.isNotEmpty() && out.size < 5000) {
                val (id, name, depth) = queue.removeFirst()
                val kids = runCatching { children(f.tree, id) }.getOrDefault(emptyList())
                kids.forEach { k -> if (k.isDir) { if (depth < 8) queue += Triple(k.docId, k.name, depth + 1) } else out += k to name }
            }
        }
        walked = System.currentTimeMillis() to out
        out
    }

    suspend fun search(q: String): List<VideoItem> {
        val words = q.lowercase().split(' ').filter { it.isNotBlank() }
        return all().filter { (e, _) -> val n = e.name.lowercase(); words.all { it in n } }.take(300).map { (e, folder) -> item(e, folder) }
    }

    companion object {
        val VIDEO_EXT = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "ts", "m2ts", "mts", "3gp", "flv", "mpg", "mpeg")
        val AUDIO_EXT = setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "amr", "mka")

        fun size(b: Long) = when { b <= 0 -> ""; b >= 1L shl 30 -> "%.1f GB".format(b / 1073741824.0); b >= 1L shl 20 -> "%d MB".format(b / 1048576); else -> "%d KB".format(b / 1024) }

        /** "Episode 2" before "Episode 10". */
        fun natural(a: String, b: String): Int {
            val ra = Regex("\\d+|\\D+").findAll(a.lowercase()).map { it.value }.toList()
            val rb = Regex("\\d+|\\D+").findAll(b.lowercase()).map { it.value }.toList()
            for (i in 0 until minOf(ra.size, rb.size)) {
                val x = ra[i]; val y = rb[i]
                val c = if (x[0].isDigit() && y[0].isDigit()) (x.toBigInteger()).compareTo(y.toBigInteger()) else x.compareTo(y)
                if (c != 0) return c
            }
            return ra.size - rb.size
        }
    }
}
