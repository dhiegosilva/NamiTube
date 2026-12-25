package io.github.dhiegosilva.yourtube.music

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.net.YtDownloader
import io.github.dhiegosilva.yourtube.player.ChunkedDataSource
import io.github.dhiegosilva.yourtube.yt.VideoItem
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException

/**
 * The "smart cache" of music mode: every song that is played lands in an LRU cache on disk, keyed by video id and quality, so a
 * song heard before plays again without network. Songs are addressed as yourtube://audio/<id>?q=opus, which means the best stream of the original language
 * whatever its codec (see AudioPick; the name stays so cached songs keep their keys), q=aac only as the fallback
 * when Opus fails on a device); the real googlevideo
 * URL is looked up only when the cache misses (URLs expire, the cache key does not). Downloaded songs play from their file.
 */
@UnstableApi
object MediaCache {
    @Volatile private var cache: SimpleCache? = null

    fun cache(app: App): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(File(app.cacheDir, "music"), LeastRecentlyUsedCacheEvictor(app.prefs.cacheMb * 1024L * 1024L), StandaloneDatabaseProvider(app)).also { cache = it }
    }

    fun usedBytes(app: App) = runCatching { cache(app).cacheSpace }.getOrDefault(0L)
    fun clear(app: App) { val c = cache(app); c.keys.toList().forEach { c.removeResource(it) } }

    /** Title and artist ride along so an unavailable song can be replaced by another upload of it (Resolver.resolveSong). */
    /** [track] = an audio language chosen in the video player (AudioTrack.id); empty = the original. */
    fun uri(app: App, id: String, title: String = "", artist: String = "", aac: Boolean = false, track: String = ""): Uri =
        if (id.startsWith(VideoItem.LOCAL)) Uri.parse(id.removePrefix(VideoItem.LOCAL)) else app.downloads.audioFor(id)?.takeIf { track.isEmpty() }?.let { Uri.fromFile(it) } ?: Uri.Builder().scheme("yourtube").authority("audio").appendPath(id)
            .appendQueryParameter("q", if (aac) "aac" else "opus").appendQueryParameter("t", title).appendQueryParameter("a", artist).apply { if (track.isNotEmpty()) appendQueryParameter("l", track) }.build()

    /** The cache key ignores title/artist: id + quality (+ a chosen language). */
    private fun key(u: Uri) = if (u.scheme == "yourtube") "audio:${u.lastPathSegment}:${u.getQueryParameter("q")}" + u.getQueryParameter("l")?.let { ":$it" }.orEmpty() else u.toString()

    /** Songs whose stream address was refused (403): the next lookup asks YouTube again instead of using the cached one. */
    private val stale = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** file:// goes straight to the file, yourtube:// through cache -> bounded HTTP requests -> stream lookup. */
    fun dataSource(app: App): DataSource.Factory {
        val http = OkHttpDataSource.Factory(app.downloader.client).setUserAgent(YtDownloader.USER_AGENT)
        val resolving = ResolvingDataSource.Factory(http) { spec ->
            val u = spec.uri
            if (u.scheme != "yourtube") return@Factory spec
            val id = u.lastPathSegment ?: throw IOException("bad uri $u")
            val v = runBlocking { app.resolver.resolveSong(id, u.getQueryParameter("t").orEmpty(), u.getQueryParameter("a").orEmpty(), fresh = stale.remove(id)) }   // loader thread; cached 20 min
            val chosen = u.getQueryParameter("l")?.let { l -> v.audioTracks.firstOrNull { it.id == l } }
            val a = AudioPick.best(chosen?.streams ?: v.audio, aac = u.getQueryParameter("q") == "aac", allowDub = chosen != null) ?: throw IOException("no audio stream for $id")
            spec.withUri(Uri.parse(a.url))
        }
        val chunked = DataSource.Factory {
            ChunkedDataSource(resolving.createDataSource(), 1024L * 1024L) { spec ->
                spec.uri.takeIf { it.scheme == "yourtube" }?.lastPathSegment?.let { stale.add(it); true } ?: false
            }
        }
        val cached = CacheDataSource.Factory().setCache(cache(app)).setUpstreamDataSourceFactory(chunked).setCacheKeyFactory { spec -> spec.key ?: key(spec.uri) }.setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return DefaultDataSource.Factory(app, cached)
    }

    fun item(app: App, v: VideoItem): MediaItem = MediaItem.Builder().setMediaId(v.id).setUri(uri(app, v.id, v.title, v.channel))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(v.title).setArtist(v.channel).setArtworkUri(Uri.parse(v.thumb ?: "https://i.ytimg.com/vi/${v.id}/mqdefault.jpg"))
            .setExtras(Bundle().apply { putString("ci", v.channelId); putLong("d", v.durationSec) }).build())
        .build()

    /** Items coming from a controller lose their URI; rebuild it from the id. */
    fun playable(app: App, m: MediaItem): MediaItem = m.buildUpon().setUri(uri(app, m.mediaId, m.mediaMetadata.title?.toString().orEmpty(), m.mediaMetadata.artist?.toString().orEmpty(),
        track = m.mediaMetadata.extras?.getString("al").orEmpty())).build()

    fun videoItem(m: MediaItem): VideoItem = VideoItem(m.mediaId, m.mediaMetadata.title?.toString().orEmpty(), m.mediaMetadata.artist?.toString().orEmpty(),
        m.mediaMetadata.extras?.getString("ci"), m.mediaMetadata.artworkUri?.toString(), m.mediaMetadata.extras?.getLong("d") ?: 0)
}
