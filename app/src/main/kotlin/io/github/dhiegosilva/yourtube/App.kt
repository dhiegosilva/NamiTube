package io.github.dhiegosilva.yourtube

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import io.github.dhiegosilva.yourtube.auth.GoogleAuth
import io.github.dhiegosilva.yourtube.auth.Account
import io.github.dhiegosilva.yourtube.auth.CookieSession
import io.github.dhiegosilva.yourtube.auth.InnerTubeAccount
import io.github.dhiegosilva.yourtube.download.DownloadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import io.github.dhiegosilva.yourtube.net.YtDownloader
import io.github.dhiegosilva.yourtube.player.DeviceCaps
import io.github.dhiegosilva.yourtube.yt.Channel
import io.github.dhiegosilva.yourtube.yt.Resolver
import io.github.dhiegosilva.yourtube.yt.VideoItem
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class App : Application(), ImageLoaderFactory {
    lateinit var prefs: Prefs; private set
    val downloader by lazy { YtDownloader() }
    val resolver by lazy { Resolver(downloader) }
    val caps by lazy { DeviceCaps() }
    val skins by lazy { io.github.dhiegosilva.yourtube.ui.SkinStore(downloader.client) }
    val sponsor by lazy { io.github.dhiegosilva.yourtube.yt.SponsorBlock(downloader.client, java.io.File(cacheDir, "sponsorblock")) }
    val session by lazy { CookieSession(this) }
    val auth by lazy { GoogleAuth(prefs, downloader.client, session) }
    /** The signed-in account, through YouTube's own web API. */
    val api: Account by lazy { InnerTubeAccount(session, downloader.client) }
    val repo by lazy { Repo(this) }
    val downloads by lazy { DownloadStore(this) }
    val local by lazy { io.github.dhiegosilva.yourtube.local.LocalLibrary(this) }
    /** For work that outlives a screen (smart downloads). */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate(); prefs = Prefs(this); I18n.init(this, prefs.lang)
        // themes that can't be read any more, or that the app has built in, are removed; a theme in use that is gone gives way to its built-in twin or the plain look
        val gone = io.github.dhiegosilva.yourtube.ui.Themes.cleanup(this)
        if (prefs.theme in gone) prefs.theme = gone[prefs.theme] ?: "default"
        if (io.github.dhiegosilva.yourtube.ui.Themes.load(this, prefs.theme) == null) prefs.theme = "default"
        io.github.dhiegosilva.yourtube.ui.Themes.init(this, prefs.theme, prefs.font); if (prefs.remoteHost) remoteHost.start()
        // left behind by the removed Winamp skins (imported .wsz files and their unpacked fonts), and an interrupted theme import
        scope.launch(Dispatchers.IO) {
            runCatching {
                java.io.File(filesDir, "skins").deleteRecursively()
                cacheDir.listFiles { f -> f.name.startsWith("skinfont-") }?.forEach { it.delete() }
                java.io.File(cacheDir, "theme-import").deleteRecursively()
            }
        }
    }

    /** This device as the car: phones on the same network control it. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    val remoteHost by lazy { io.github.dhiegosilva.yourtube.remote.RemoteHost(this) }
    /** This device as the phone that controls a car. */
    val remote by lazy { io.github.dhiegosilva.yourtube.remote.RemoteClient(this) }

    /** Thumbnails: 16-bit bitmaps and a small memory cache keep the image RAM low on a 32-bit car unit. */
    override fun newImageLoader() = ImageLoader.Builder(this)
        .okHttpClient { downloader.client }
        .allowRgb565(true)
        .crossfade(false)
        .components { add(io.github.dhiegosilva.yourtube.local.LocalThumbs.Factory(this@App)) }
        .memoryCache { MemoryCache.Builder(this).maxSizeBytes(20 * 1024 * 1024).build() }   // fixed cap, not a share of the heap class
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("thumbs")).maxSizeBytes(64L * 1024 * 1024).build() }
        .build()
}

/** Data shared by all screens, with short-lived caches so switching tabs does not reload. */
class Repo(private val app: App) {
    private val lock = Mutex()
    private var feed: Pair<Long, List<VideoItem>>? = null

    /** Subscribed channels; asks YouTube at most once a day. */
    suspend fun channels(force: Boolean = false): List<Channel> {
        val saved = app.prefs.channels()
        if (!force && saved.isNotEmpty() && app.prefs.channelsAge < 24 * 3600_000L && saved.all { it.thumb != null }) return saved
        return app.api.subscriptions().also { app.prefs.saveChannels(it) }
    }

    /** Newest videos of all subscriptions (public RSS feeds, no API quota), cached 10 minutes. */
    suspend fun subsFeed(force: Boolean = false): List<VideoItem> = lock.withLock {
        feed?.takeIf { !force && System.currentTimeMillis() - it.first < 10 * 60_000 }?.let { return it.second }
        val l = app.resolver.feed(channels(force).map { it.id })
        feed = System.currentTimeMillis() to l
        l
    }

    /** Name and avatar of the account, fetched once after sign-in. */
    suspend fun account(): Pair<String, String?>? {
        app.prefs.accountName?.let { return it to app.prefs.accountThumb }
        val me = runCatching { app.api.me() }.getOrNull() ?: return null
        app.prefs.accountName = me.first; app.prefs.accountThumb = me.second
        return me
    }

    fun clear() { feed = null }
}
