package io.github.dhiegosilva.namitube.ui

import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import io.github.dhiegosilva.namitube.auth.MusicPick
import io.github.dhiegosilva.namitube.auth.MusicHome
import io.github.dhiegosilva.namitube.tr
import android.view.View
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import coil3.load
import io.github.dhiegosilva.namitube.download.DownloadService
import io.github.dhiegosilva.namitube.download.DownloadStore
import io.github.dhiegosilva.namitube.download.SmartDownloads
import io.github.dhiegosilva.namitube.music.MusicService
import io.github.dhiegosilva.namitube.Prefs
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.net.Uri
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.yt.Resolver
import io.github.dhiegosilva.namitube.yt.VideoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

// Local Media, Music mode home, downloads and saved playlists: screens of MainActivity.

// ================================================================ Music mode: Home and Downloads

// ================================================================ Local Media

internal fun MainActivity.addFolder() {
    try { pickFolder.launch(null) }
    catch (e: android.content.ActivityNotFoundException) {
        ThemedDialog(this).setMessage(tr("This device has no folder picker (the system app \"Files\" / DocumentsUI is missing or disabled), so no folder can be added.")).setPositiveButton("OK", null).show()
    }
}

internal fun MainActivity.localHomeScreen() = Screen(tr("Folders")) { _ ->
    onResume = { reload() }
    val p = app.prefs
    val folders = app.local.folders()
    val rows = mutableListOf<Row>(Row.Actions(listOf(tr("Add folder") to { addFolder() })))
    if (folders.isEmpty()) {
        rows += Row.Message(tr("Add folders with videos or music: internal storage, an SD card or a USB stick. NamiTube only reads them."), tr("Add folder")) { addFolder() }
        show(rows); return@Screen
    }
    p.continueLocal().takeIf { it.isNotEmpty() }?.let { rows += Row.Header(tr("Continue watching")); rows += Row.Shelf(it.take(20)) }
    rows += Row.Header(tr("Folders"))
    show(rows + folders.map { f -> Row.Link(f.name, tr("Checking…"), R.drawable.ic_folder) { push(folderScreen(f.tree, f.rootId, f.name)) } })
    // availability needs a query per folder (a USB stick may be unplugged)
    val ok = withContext(Dispatchers.IO) { folders.associateWith { app.local.available(it) } }
    show(rows + folders.map { f ->
        Row.Link(f.name, if (ok[f] == true) tr("Tap to open · long-press to remove") else tr("Not available: unplugged, or access was revoked. Long-press to remove."), R.drawable.ic_folder,
            onLong = { ThemedDialog(this@localHomeScreen).setMessage(tr("Remove “{0}” from NamiTube? The files stay where they are.", f.name)).setPositiveButton(tr("Remove")) { _, _ -> app.local.remove(f); reload() }.setNegativeButton(tr("Cancel"), null).show() }) {
            if (ok[f] == true) push(folderScreen(f.tree, f.rootId, f.name)) else Toast.makeText(this@localHomeScreen, tr("“{0}” is not available", f.name), Toast.LENGTH_SHORT).show()
        }
    })
}

internal fun MainActivity.folderScreen(tree: Uri, docId: String, name: String): MainActivity.Screen = Screen(name) { _ ->
    if (adapter.itemCount == 0) show(Row.Loading)
    val kids = try { app.local.children(tree, docId) } catch (e: Exception) { show(Row.Message(tr("Cannot read this folder: {0}", e.message?.take(120)))); return@Screen }
    fun build() {
        val dirs = kids.filter { it.isDir }
        val videos = kids.filter { it.isVideo }.map { app.local.item(it, name) }
        val songs = kids.filter { it.isAudio }.map { app.local.item(it, name) }
        val rows = mutableListOf<Row>()
        val btns = mutableListOf<Pair<String, () -> Unit>>()
        if (videos.isNotEmpty()) btns += tr("Play videos") to { PlayerActivity.start(this@folderScreen, videos.first(), videos) }
        if (songs.isNotEmpty()) { btns += tr("Play music") to { music.play(songs); hookMini() }; btns += tr("Shuffle") to { music.play(songs, shuffle = true); hookMini() } }
        if (btns.isNotEmpty()) rows += Row.Actions(btns)
        rows += dirs.map { d -> Row.Link(d.name, null, R.drawable.ic_folder) { push(folderScreen(tree, d.docId, d.name)) } }
        if (videos.isNotEmpty()) { rows += Row.Header(count(videos.size, "video")); rows += videos.map { Row.Video(it) } }
        if (songs.isNotEmpty()) { rows += Row.Header(count(songs.size, "song")); rows += songs.map { Row.Song(it) } }
        show(rows.ifEmpty { listOf(Row.Message(tr("No videos, music or folders in here"))) })
    }
    build()
    app.local.fillMeta(kids) { if (top === this) build() }     // durations and song tags, cached after the first visit
}

internal fun MainActivity.localRecentScreen() = Screen(tr("Recent")) { _ ->
    onResume = { reload() }
    val h = app.prefs.localHistory()
    if (h.isEmpty()) { show(Row.Message(tr("Videos and songs you play from your folders appear here."))); return@Screen }
    show(listOf(Row.Header(tr("Recently played"), tr("Clear")) { app.prefs.clearLocalHistory(); reload() }) + h.map { if (it.audio) Row.Song(it) else Row.Video(it) })
}

internal fun MainActivity.musicHomeScreen() = Screen(tr("Home")) { force ->
    val p = app.prefs
    radioTaps = true      // like YouTube Music: a song tapped on Home plays, then its radio continues
    refreshable = true
    val slots = keptSlots(9, force)
    val cache = app.homeCache
    val signedIn = app.auth.signedIn
    val saved = cache.account().takeIf { signedIn && online() }
    var account: MusicHome? = saved?.home
    var waiting = signedIn && online() && saved == null    // the first load of the account's mixes: hold their place
    fun publish() { val l = slots.filterNotNull().flatten(); show(l.ifEmpty { listOf(Row.Loading) }) }
    // first what YouTube Music starts with: mixes, then what was played as a whole (the last playlist first)
    fun mixes(): List<Row>? {
        if (waiting) return placeholder(tr("Mixed for you"), Row.Placeholder.Kind.CARDS)
        val cards = ArrayList<Card>()
        val own = account?.mixes.orEmpty()
        own.forEach { cards += pickCard(it) }
        p.replayMix().takeIf { it.size >= 5 }?.let { mix -> cards += Card(tr("Replay mix"), tr("Your most played · {0} songs", mix.size), mix.first().thumb, R.drawable.ic_mix) { playList(mix) } }
        if (own.isEmpty()) cards += localMixes()
        return cards.takeIf { it.isNotEmpty() }?.let { listOf(Row.Header(tr("Mixed for you")), Row.Cards(it)) }
    }
    fun recent(): List<Row>? {
        val played = p.recentLists()
        val ids = played.map { it.id }.toSet()
        val cards = played.map { recentCard(it) } + account?.listenAgain.orEmpty().filter { (it.playlistId ?: it.videoId) !in ids }.map { pickCard(it) }
        if (cards.isEmpty()) return if (waiting) placeholder(tr("Recently played"), Row.Placeholder.Kind.CARDS) else null
        return listOf(Row.Header(tr("Recently played")), Row.Cards(cards.take(20)))
    }
    fun lastSongs() = p.musicHistory().takeIf { it.isNotEmpty() }?.let { h ->
        listOf(Row.Header(tr("Recently played songs"), tr("Play all")) { playList(h.take(50)) }, Row.Shelf(h.take(20), square = true))
    }
    fun downloaded() = app.downloads.all().filter { it.state == DownloadStore.State.DONE && !it.video }.sortedByDescending { it.added }.map { it.item() }
        .takeIf { it.isNotEmpty() }?.let { listOf(Row.Header(tr("Downloaded"), tr("View all")) { selectTab(1) }, Row.Shelf(it.take(20), square = true)) }
    fun CoroutineScope.shelf(slot: Int, key: String, title: String, src: Prefs.RecentList?, load: suspend () -> List<VideoItem>) =
        homeShelf(cache, "music.$key", title, force, Row.Placeholder.Kind.SQUARE, slots, slot, { t, l ->
            listOf(Row.Header(t, tr("Play all")) { playList(l.take(50), src = src?.copy(thumb = l.first().thumb)) }, Row.Shelf(l.take(25), square = true))
        }, ::publish, action = true) { load().filter { !it.live } }
    fun quickRows(t: String, r: List<VideoItem>) = listOf(Row.Header(t, tr("Play all")) { playList(r.take(25)) }) + r.take(8).map { Row.Song(it) }
    fun local() { slots[1] = mixes(); slots[2] = recent(); slots[3] = lastSongs(); slots[5] = downloaded() }
    onResume = { local(); publish() }
    local()
    if (!online()) { slots[0] = listOf(Row.Message(tr("You are offline. Downloaded and recently played songs still play."))); publish(); return@Screen }
    coroutineScope {
        // the account's mixes and "Listen again"; a fresh install has them too, with nothing played here yet
        if (signedIn && (force || saved == null || !cache.fresh(saved.at))) launch {
            runCatching { app.api.musicHome() }.onFailure { if (it is CancellationException) throw it; Log.w("NamiTube", "music home", it) }.getOrNull()?.let {
                if (it.mixes.isNotEmpty() || it.listenAgain.isNotEmpty()) { cache.putAccount(it); account = it }
            }
            waiting = false; local(); publish()
        }
        // everything saved (or its placeholder) goes up first, then whatever is old is loaded
        val quick = cache.shelf("music.quick")
        val more = cache.shelf("music.more")
        slots[4] = quick?.let { quickRows(it.title, it.items) } ?: slots[4] ?: placeholder(tr("Quick picks"), Row.Placeholder.Kind.SONGS, action = true)
        if (more != null) slots[8] = listOf(Row.Header(more.title, tr("Play all")) { playList(more.items) }, Row.Shelf(more.items.take(25), square = true))
        if (signedIn) shelf(6, "liked", tr("Liked music"), Prefs.RecentList("pl", "LM", tr("Liked music"), null)) { app.api.playlistItems("LM", all = true) }
        shelf(7, "top", tr("Top music videos"), Prefs.RecentList("pub", Resolver.MUSIC_CHART, tr("Top 100 music videos"), null)) { app.resolver.playlist(Resolver.MUSIC_CHART) }
        publish()
        // seeds for "Quick picks": songs played in music mode, else the current number 1 of the charts (video history is no music taste)
        val history = p.musicHistory()
        if (!force && history.isEmpty() && quick != null && more != null && cache.fresh(quick.at) && cache.fresh(more.at)) return@coroutineScope
        val seeds = history.ifEmpty { runCatching { app.resolver.playlist(Resolver.MUSIC_CHART).take(2) }.onFailure { Log.w("NamiTube", "music chart", it) }.getOrDefault(emptyList()) }
        val first = seeds.firstOrNull()
        if (first == null) slots.dropPlaceholder(4) else homeShelf(cache, "music.quick", tr("Quick picks"), force, Row.Placeholder.Kind.SONGS, slots, 4, ::quickRows, ::publish, action = true) {
            app.resolver.radio(first.id).filter { !it.live && it.durationSec in 1..900 }
        }
        val second = seeds.getOrNull(1)
        if (second == null) slots[8] = null else shelf(8, "more", tr("More like “{0}”", second.title.take(40)), null) { app.resolver.radio(second.id).filter { it.durationSec in 1..900 } }
        publish()
    }
    if (slots.all { it == null }) show(Row.Message(tr("Nothing to show. Is the internet connection working?"), tr("Retry")) { reload(true) })
}

/** A "Recently played" card: plays the playlist, the downloads or the song radio again. */
internal fun MainActivity.recentCard(r: Prefs.RecentList): Card = when (r.kind) {
    // the card keeps only id, title and picture: the artist comes from the music history (Now Playing, lyrics and history need it)
    "radio" -> Card(r.title, tr("Song radio"), r.thumb, R.drawable.ic_mix) {
        startRadio(app.prefs.musicHistory().firstOrNull { it.id == r.id } ?: VideoItem(r.id, r.title, "", null, r.thumb, 0))
    }
    "dl" -> Card(r.title, tr("Downloads"), r.thumb, R.drawable.ic_download_done) {
        playList(app.downloads.all().filter { it.state == DownloadStore.State.DONE && !it.video }.sortedByDescending { it.added }.map { it.item() }, src = r)
    }
    "mix" -> Card(r.title, tr("Mix"), r.thumb, R.drawable.ic_mix) { playMix(r) }
    else -> Card(r.title, if (r.id == "LM") tr("Your likes") else tr("Playlist"), r.thumb, if (r.id == "LM" || r.id == "LL") R.drawable.ic_like else R.drawable.ic_playlist) {
        lifecycleScope.launch {
            val items = runCatching { if (r.kind == "pub") app.resolver.playlist(r.id) else app.api.playlistItems(r.id, all = r.id != "LL") }.getOrDefault(emptyList())
            if (items.isEmpty()) Toast.makeText(this@recentCard, tr("Could not load “{0}”", r.title), Toast.LENGTH_SHORT).show() else playList(items, src = r)
        }
    }
}

/** A card from the account's YouTube Music home: a song starts its radio, a playlist plays in full, a mix or album as queued there. */
internal fun MainActivity.pickCard(m: MusicPick): Card {
    val list = m.playlistId
    if (list == null) return Card(m.title, m.sub, m.thumb, R.drawable.ic_music) { startRadio(VideoItem(m.videoId!!, m.title, m.sub.substringBefore(" •"), null, m.thumb, 0)) }
    val own = list == "LM" || list.startsWith("PL")
    val src = Prefs.RecentList(if (own) "pl" else "mix", list, m.title, m.thumb)
    return if (own) recentCard(src).let { c -> Card(m.title, m.sub, m.thumb, c.icon, c.onClick) }
    else Card(m.title, m.sub, m.thumb, R.drawable.ic_mix) { playMix(src) }
}

internal fun MainActivity.playMix(r: Prefs.RecentList) {
    lifecycleScope.launch {
        val items = runCatching { app.api.musicQueue(r.id) }.onFailure { Log.w("NamiTube", "mix ${r.id}", it) }.getOrDefault(emptyList())
        if (items.isEmpty()) Toast.makeText(this@playMix, tr("Could not load “{0}”", r.title), Toast.LENGTH_SHORT).show() else playList(items, src = r)
    }
}

/** Mixes made here when the account has none: one over the songs played most, and one per favourite artist. */
internal fun MainActivity.localMixes(): List<Card> {
    val top = app.prefs.mostPlayed()
    if (top.size < 3) return emptyList()
    val cards = ArrayList<Card>()
    cards += Card(tr("My mix"), tr("From the songs you play most"), top.first().thumb, R.drawable.ic_mix) {
        lifecycleScope.launch {
            val seeds = top.take(3)
            val radios = seeds.map { s -> async { runCatching { app.resolver.radio(s.id) }.getOrDefault(emptyList()) } }.awaitAll()
            // one of each radio in turn, so that no seed takes over
            val blend = seeds + (0 until (radios.maxOfOrNull { it.size } ?: 0)).flatMap { i -> radios.mapNotNull { it.getOrNull(i) } }
            playList(blend.distinctBy { it.id }.filter { it.durationSec in 0..900 }.take(50))
        }
    }
    fun artist(v: VideoItem) = v.channel.removeSuffix(" - Topic").removeSuffix("VEVO").trim()
    top.distinctBy { artist(it) }.filter { artist(it).isNotEmpty() }.take(4).forEach { s ->
        cards += Card(tr("{0} mix", artist(s)), tr("Song radio"), s.thumb, R.drawable.ic_mix) { startRadio(s) }
    }
    return cards
}

/** Plays a list in music mode and remembers it under "Recently played" when it is a playlist or the downloads. */
internal fun MainActivity.playList(l: List<VideoItem>, index: Int = 0, shuffle: Boolean = false, src: Prefs.RecentList? = null) {
    if (l.isEmpty()) return
    if (toCar && l.none { it.isLocal }) {
        val list = if (shuffle) l.shuffled() else l
        sendToCar(list, if (shuffle) 0 else index, music = true); src?.let { app.prefs.addRecentList(it.copy(thumb = it.thumb ?: l.first().thumb)) }; return
    }
    music.play(l, if (shuffle) l.indices.random() else index, shuffle); hookMini()   // shuffled: not always the newest first
    src?.let { app.prefs.addRecentList(it.copy(thumb = it.thumb ?: l.first().thumb)) }
}

/** The song, then YouTube Music's radio of it (MusicService appends the mix as the queue runs out). */
internal fun MainActivity.startRadio(v: VideoItem) {
    if (toCar) { sendToCar(listOf(v), 0, music = true); return }
    music.play(listOf(v)); hookMini()
    app.prefs.addRecentList(Prefs.RecentList("radio", v.id, v.title, v.thumb ?: "https://i.ytimg.com/vi/${v.id}/mqdefault.jpg"))
}


internal fun MainActivity.downloadsScreen() = Screen(tr("Downloads")) { _ ->
    watchDownloads = true
    val d = app.downloads; val p = app.prefs
    val all = d.all().filter { !it.video }    // videos have their own list, in Video mode
    val songs = all.filter { it.state == DownloadStore.State.DONE }.sortedByDescending { it.added }.map { it.item() }
    val active = all.filter { it.state == DownloadStore.State.QUEUED || it.state == DownloadStore.State.RUNNING }.sortedBy { it.state != DownloadStore.State.RUNNING }
    val failed = all.filter { it.state == DownloadStore.State.FAILED }
    val synced = p.syncedPlaylists()
    val btns = mutableListOf<Pair<String, () -> Unit>>()
    source = Prefs.RecentList("dl", "dl", tr("Downloaded songs"), songs.firstOrNull()?.thumb)
    if (songs.isNotEmpty()) { btns += tr("Shuffle all") to { playList(songs, shuffle = true, src = source) }; btns += tr("Play all") to { playList(songs, src = source) } }
    btns += tr("Smart downloads: {0}", if (p.smartCount == 0) tr("off") else tr("{0} songs", p.smartCount)) to { pickSmart() }
    if (failed.isNotEmpty()) btns += tr("Retry {0} failed", failed.size) to { d.retryFailed(video = false); DownloadService.kick(this@downloadsScreen) }
    if (active.isNotEmpty()) btns += tr("Cancel {0}", active.size) to {
        ThemedDialog(this@downloadsScreen).setMessage(tr("Cancel {0} downloads that are not finished?", active.size)).setPositiveButton(tr("Cancel downloads")) { _, _ -> active.forEach { d.remove(it.key) } }.setNegativeButton(tr("Keep"), null).show()
    }
    val rows = mutableListOf<Row>(Row.Actions(btns))
    rows += Row.Header(tr("{0} · {1} used · {2} free", count(songs.size, "song"), size(all.sumOf { it.bytes }), size(d.dir.usableSpace)))
    if (active.isNotEmpty()) {
        rows += Row.Header(tr("Downloading ({0})", active.size))
        active.take(15).forEach { e -> rows += Row.Song(e.item(), if (e.state == DownloadStore.State.RUNNING) tr("Downloading {0} %", (e.progress * 100).toInt()) else tr("Waiting") + if (p.dlWifiOnly) tr(" (Wi-Fi only)") else "") }
        if (active.size > 15) rows += Row.Message(tr("and {0} more", active.size - 15))
    }
    if (failed.isNotEmpty()) { rows += Row.Header(tr("Failed")); failed.take(10).forEach { rows += Row.Song(it.item(), tr("Failed: {0}", it.error ?: tr("unknown error"))) } }
    if (synced.isNotEmpty()) {
        rows += Row.Header(tr("Kept downloaded"))
        synced.forEach { (id, title) -> rows += Row.Link(title, tr("New songs in this playlist download automatically. Tap to stop."), R.drawable.ic_playlist) { stopSync(id, title) } }
    }
    if (songs.isNotEmpty()) { rows += Row.Header(tr("Songs")); rows += songs.map { Row.Song(it) } }
    if (all.isEmpty() && synced.isEmpty()) rows += Row.Message(tr("Nothing downloaded yet. Long-press a song and choose Download, open a playlist and choose Download all, or turn on smart downloads."))
    show(rows)
}

internal fun MainActivity.count(n: Int, word: String) = if (word == "song") (if (n == 1) tr("1 song") else tr("{0} songs", n)) else (if (n == 1) tr("1 video") else tr("{0} videos", n))

internal fun MainActivity.size(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(b / 1073741824.0) else "%d MB".format(b / 1048576)

internal fun MainActivity.pickSmart() {
    val p = app.prefs
    val perSong = MB_PER_SONG
    pick(tr("Smart downloads"), listOf(0, 25, 50, 100, 200, 500), p.smartCount, { if (it == 0) tr("Off") else tr("{0} songs   (about {1} MB)", it, (it * perSong).toInt()) }) {
        p.smartCount = it; app.scope.launch { SmartDownloads.refresh(app, force = true) }; top.reload()
        if (it > 0) Toast.makeText(this, tr("Picking songs from what you play and like, their radio and the charts"), Toast.LENGTH_LONG).show()
    }
}

/** "Download all" of a playlist: songs are kept in sync with the playlist; videos are a one-time download. */
internal fun MainActivity.downloadPlaylist(id: String, title: String, items: List<VideoItem>) {
    if (items.isEmpty()) return
    val p = app.prefs
    val perSong = MB_PER_SONG
    val free = size(app.downloads.dir.usableSpace)
    fun songs() {
        p.setSynced(id, title); app.downloads.sync("pl:$id", items); DownloadService.kick(this)
        Toast.makeText(this, tr("Downloading {0} songs; new ones in “{1}” follow automatically", items.size, title), Toast.LENGTH_LONG).show(); top.reload()
    }
    val opts = listOf(tr("Songs (audio) – about {0}, kept in sync", size((items.size * perSong * 1048576).toLong())), tr("Videos ({0}p) – much larger, one-time", p.dlVideoHeight))
    Menus.show(this, tr("Download {0} from “{1}”? ({2} free)", items.size, title, free), listOf(
        MenuItem(R.drawable.ic_music, opts[0]) { songs() },
        MenuItem(R.drawable.ic_video, opts[1]) { app.downloads.enqueue(items, true, "manual"); DownloadService.kick(this); Toast.makeText(this, tr("Downloading {0} videos", items.size), Toast.LENGTH_SHORT).show() }))
}

internal fun MainActivity.stopSync(id: String, title: String) {
    ThemedDialog(this).setMessage(tr("Stop keeping “{0}” downloaded? Songs that are only there because of this playlist are deleted.", title))
        .setPositiveButton(tr("Stop")) { _, _ -> app.prefs.setSynced(id, null); app.downloads.sync("pl:$id", emptyList()); top.reload() }.setNegativeButton(tr("Cancel"), null).show()
}

internal fun MainActivity.playlistScreen(id: String, title: String, empty: String) = Screen(title) { _ ->
    playlist = id to title; refreshable = true
    if (adapter.itemCount == 0) show(Row.Loading)
    // long lists (liked videos can be thousands): show the first page at once, the buttons once everything is there
    val render = { items: List<VideoItem>, total: Int, complete: Boolean ->
        val synced = id in app.prefs.syncedPlaylists()
        val btns = mutableListOf<Pair<String, () -> Unit>>()
        if (complete) {
            source = Prefs.RecentList("pl", id, title, items.firstOrNull()?.thumb)
            if (mode) { btns += tr("Play all") to { playList(items, src = source) }; btns += tr("Shuffle") to { playList(items, shuffle = true, src = source) } }
            btns += (if (synced) tr("Kept downloaded  ✓") else tr("Download all")) to { if (synced) stopSync(id, title) else downloadPlaylist(id, title, items) }
        }
        val head = Row.Header(if (complete) count(items.size, if (mode) "song" else "video") else tr("Loading {0} of {1}…", items.size, total))
        show((if (btns.isEmpty()) listOf<Row>(head) else listOf(Row.Actions(btns), head)) + if (mode) items.map { Row.Song(it) } else items.map { Row.Video(it) })
    }
    var shown = 0
    val items = app.api.playlistItems(id, all = true) { sofar, total -> if (shown == 0 && sofar.size < total) { shown = sofar.size; render(sofar, total, false) } }
    if (items.isEmpty()) { show(Row.Message(empty)); return@Screen }
    render(items, items.size, true)
}
