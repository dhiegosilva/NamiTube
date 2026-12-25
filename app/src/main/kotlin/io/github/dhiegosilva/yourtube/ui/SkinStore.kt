package io.github.dhiegosilva.yourtube.ui

import io.github.dhiegosilva.yourtube.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** One theme a repository offers (an entry of its index.json). [zip] and [preview] are full addresses. */
class SkinEntry(
    val repo: String, val id: String, val name: String, val category: String, val author: String, val license: String,
    val description: String, val version: Int, val zip: String, val size: Long, val sha256: String?, val preview: String?,
    /** The day the theme was made or last changed (YYYY-MM-DD), "" when the repository does not say. */
    val created: String = "",
)

/**
 * Theme repositories: a plain web folder with an index.json that lists themes (name, category, author, licence, size, SHA-256, the
 * paths of the .zip and a preview picture, relative to the index). The app ships with the NamiTube repository added; others can be
 * added in Settings. A theme only holds colours, fonts and pictures (see Themes.importStream for what a zip may contain), so a
 * repository can't run code on the device. Only https addresses are used (plus localhost, for trying out your own repository).
 */
class SkinStore(private val client: OkHttpClient) {
    private val indexes = HashMap<String, Pair<Long, List<SkinEntry>>>()

    /** The themes of [repo] (an index address), cached for ten minutes unless [force]. */
    suspend fun entries(repo: String, force: Boolean = false): List<SkinEntry> {
        indexes[repo]?.takeIf { !force && System.currentTimeMillis() - it.first < 10 * 60_000 }?.let { return it.second }
        val body = withContext(Dispatchers.IO) { get(repo, MAX_INDEX).toString(Charsets.UTF_8) }
        val l = parse(body, repo)
        indexes[repo] = System.currentTimeMillis() to l
        return l
    }

    /** Downloads the theme's zip and checks its size and SHA-256. */
    suspend fun download(e: SkinEntry): ByteArray = withContext(Dispatchers.IO) {
        val b = get(e.zip, MAX_ZIP)
        if (e.sha256 != null && !sha256(b).equals(e.sha256, ignoreCase = true)) throw IllegalStateException(tr("The download is damaged (checksum differs)"))
        b
    }

    /** The preview picture, or null when it can't be had (a missing preview never stops an install). */
    suspend fun preview(e: SkinEntry): ByteArray? = e.preview?.let { u -> withContext(Dispatchers.IO) { runCatching { get(u, MAX_PREVIEW) }.getOrNull() } }

    private fun get(url: String, max: Long): ByteArray {
        val u = url.toHttpUrlOrNull()?.takeIf { allowed(it) } ?: throw IllegalArgumentException(tr("Only https addresses can be used"))
        val req = Request.Builder().url(u).header("User-Agent", "NamiTube").build()
        client.newBuilder().callTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException(tr("The server answered {0}", r.code))
            val src = r.body?.byteStream() ?: throw java.io.IOException(tr("Empty answer"))
            val out = ByteArrayOutputStream()
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = src.read(buf); if (n < 0) break
                if (out.size() + n > max) throw java.io.IOException(tr("The file is too big"))
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    companion object {
        private const val MAX_INDEX = 2L * 1024 * 1024
        private const val MAX_ZIP = 40L * 1024 * 1024
        private const val MAX_PREVIEW = 1L * 1024 * 1024
        private val ID = Regex("[a-z0-9][a-z0-9-]{0,31}")

        private fun allowed(u: HttpUrl) = u.isHttps || u.host == "localhost" || u.host == "127.0.0.1"

        fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

        /**
         * What a person may type to add a repository: the address of its index.json, of the folder that holds it, or of a GitHub
         * repository (github.com/user/name, read from its GitHub Pages site user.github.io/name). Null when it isn't a usable address.
         */
        fun indexUrl(input: String): String? {
            var s = input.trim()
            if (s.isEmpty()) return null
            if (!s.contains("://")) s = "https://$s"
            val u = s.toHttpUrlOrNull()?.takeIf { allowed(it) } ?: return null
            if (u.host == "github.com" || u.host == "www.github.com") {
                val seg = u.pathSegments.filter { it.isNotEmpty() }
                if (seg.size < 2) return null
                return "https://${seg[0].lowercase()}.github.io/${seg[1].removeSuffix(".git")}/index.json"
            }
            val path = u.encodedPath
            return if (path.endsWith(".json")) u.toString() else u.newBuilder().encodedPath(path.trimEnd('/') + "/index.json").build().toString()
        }

        /** A short name for a repository in lists: host and path without the index.json. */
        fun label(repo: String): String = repo.toHttpUrlOrNull()?.let { u -> u.host + u.encodedPath.removeSuffix("/index.json").removeSuffix("index.json") }?.trimEnd('/') ?: repo

        /**
         * The same theme in more than one repository is listed once: themes are told apart by their id and their author (two creators
         * may both call a theme "Ocean"; both stay listed, see [Themes.storeId]). Identical copies (same checksum) keep the first repository; different ones keep the newest: higher
         * version, then later creation date, then the earlier repository.
         */
        fun dedupe(all: List<SkinEntry>): List<SkinEntry> = all.groupBy { it.id to it.author.trim().lowercase() }.values.map { copies ->
            copies.withIndex().maxWithOrNull(compareBy<IndexedValue<SkinEntry>>({ it.value.version }, { it.value.created }).thenByDescending { it.index })!!.value
        }

        fun parse(json: String, repo: String): List<SkinEntry> {
            val base = repo.toHttpUrlOrNull() ?: throw IllegalArgumentException(tr("Not a repository address"))
            val j = JSONObject(json)
            if (j.optInt("format") != 1) throw IllegalArgumentException(tr("This is not a theme repository (no index.json of format 1)"))
            val a = j.optJSONArray("skins") ?: throw IllegalArgumentException(tr("This is not a theme repository (no index.json of format 1)"))
            fun full(rel: String?): String? = rel?.takeIf { it.isNotEmpty() }?.let { base.resolve(it) }?.takeIf { allowed(it) }?.toString()
            return (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id")
                val zip = full(o.optString("zip"))
                if (!ID.matches(id) || zip == null || o.optString("name").isBlank()) return@mapNotNull null
                val size = o.optLong("size", 0)
                if (size > MAX_ZIP) return@mapNotNull null
                SkinEntry(repo, id, o.optString("name").take(60), o.optString("category").trim().take(30).ifEmpty { Themes.OTHER }, o.optString("author").take(60),
                    o.optString("license").take(40), o.optString("description").take(200), o.optInt("version", 1), zip, size,
                    o.optString("sha256").takeIf { it.length == 64 }, full(o.optString("preview")), o.optString("created").take(10))
            }
        }
    }
}
