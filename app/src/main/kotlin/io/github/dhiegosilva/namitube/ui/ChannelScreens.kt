package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.yt.ChannelPage
import io.github.dhiegosilva.namitube.tr
import android.widget.TextView
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import coil3.load
import io.github.dhiegosilva.namitube.download.DownloadService
import io.github.dhiegosilva.namitube.download.DownloadStore
import io.github.dhiegosilva.namitube.HomeSection
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.yt.Channel
import io.github.dhiegosilva.namitube.yt.PlaylistEntry
import io.github.dhiegosilva.namitube.yt.Resolver
import io.github.dhiegosilva.namitube.yt.TabPage
import io.github.dhiegosilva.namitube.yt.VideoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Subscriptions, channels, the video table and public playlists: screens of MainActivity.

// ================================================================ Subscriptions


internal fun MainActivity.subsScreen() = Screen(tr("Subscriptions")) { force ->
    single = true; refreshable = true
    if (!app.auth.signedIn) { show(Row.Message(tr("Sign in with your Google account to see your subscriptions."), tr("Sign in")) { signIn() }); return@Screen }
    if (adapter.itemCount == 0) show(Row.Loading)
    val ch = app.repo.channels(force)
    if (ch.isEmpty()) { show(Row.Message(tr("You have not subscribed to any channel yet."))); return@Screen }
    val chips = Row.Chips(ch) { openChannel(it) }   // a tap opens the channel page, the same as "Go to channel"
    show(chips, Row.Loading)
    val tabs = SubsFilter.values().map { it.id to it.label() }
    val bar = Row.TabBar(tabs, subsFilter.id) { subsFilter = SubsFilter.of(it); reload() }
    val all = subsFilter.apply(app.repo.subsFeed(force))
    val shorts = all.filter { it.short }
    val body = when {
        subsFilter == SubsFilter.SHORTS -> if (shorts.isEmpty()) listOf(Row.Message(tr("No Shorts"))) else listOf(Row.Header(tr("Shorts")), Row.Shelf(shorts, portrait = true))
        else -> {
            val shelf = shorts.takeIf { it.isNotEmpty() && app.prefs.shows(HomeSection.SHORTS) }?.let { listOf(Row.Header(tr("Shorts")), Row.Shelf(it.take(20), portrait = true)) }.orEmpty()
            val videos = all.filter { !it.short }.map { Row.Video(it) }.ifEmpty { listOf(Row.Message(if (subsFilter == SubsFilter.TODAY) tr("Nothing new today") else tr("No new videos"))) }
            shelf + Row.Header(tr("Latest")) + videos
        }
    }
    show(listOf<Row>(chips, bar) + body)
}

/** Every way of opening a channel (a subscription, "Go to…", the video player, a list) goes through here. */
internal fun MainActivity.openChannel(c: Channel) = push(channelScreen(c))

/**
 * A channel: banner, picture and subscribers, then tabs for what it offers (Videos, Shorts, Live, Playlists) and About. The Videos tab has
 * Play all / Shuffle / Listen; every tab pages while scrolling. The search box searches inside this channel only.
 */
internal fun MainActivity.channelScreen(c: Channel) = Screen(c.title) { _ ->
    single = true; refreshable = true; channel = c
    show(Row.Loading)
    val page = app.resolver.channel(c.id, c.title)
    val m = mode
    val name = page.title.ifEmpty { c.title }
    var items = page.items.filter { !it.short }
    fun rows(l: List<VideoItem>): List<Row> = l.map { if (m) Row.Song(it) else Row.Video(it) }
    // Play all, Shuffle and Listen take every upload, not only what has been scrolled into view
    val everyUpload: suspend (((List<VideoItem>) -> Unit)) -> Unit = { add -> everyUpload(c.id, page, add) }
    fun whole(then: (List<VideoItem>) -> Unit) = withWholeList(items, everyUpload) { l -> then(l.filter { !it.live }) }
    val acts = mutableListOf<Pair<String, () -> Unit>>(
        tr("Play all") to { whole { playChannel(it, shuffle = false) } },
        tr("Shuffle") to { whole { playChannel(it, shuffle = true) } })
    if (!m) acts += tr("Listen (audio only)") to { whole { playList(it) } }
    lateinit var render: () -> Unit
    fun head() = Row.ChannelHead(name, page.thumb ?: c.thumb, page.banner, app.resolver.subscribersText(page.subscribers), page.description,
        Dialogs.subscription(this@channelScreen, Channel(c.id, name, page.thumb ?: c.thumb)) { render() })
    val offered = page.tabs
    val tabs = buildList {
        add("videos" to tr("Videos"))
        if (!m && "shorts" in offered) add("shorts" to tr("Shorts"))
        if (!m && "livestreams" in offered) add("livestreams" to tr("Live"))
        if ("playlists" in offered) add("playlists" to tr("Playlists"))
        add("about" to tr("About"))
    }
    // what each tab shows so far, and how it loads its next page
    val shown = HashMap<String, MutableList<Row>>()
    val pager = HashMap<String, (suspend () -> Unit)?>()
    var current = "videos"
    var pick: (String) -> Unit = {}
    render = {
        val lead = if (current == "videos" && items.isNotEmpty()) listOf<Row>(Row.Actions(acts)) else emptyList()
        show(listOf<Row>(head(), Row.TabBar(tabs, current) { pick(it) }) + lead + shown[current].orEmpty())
        more = pager[current]
    }
    fun pageRows(id: String, p: TabPage): List<Row> = playlistRows(p.playlists) + rows(p.videos.filter { id != "videos" || !it.short })
    fun pageOf(id: String, first: TabPage) {
        shown[id] = pageRows(id, first).toMutableList()
        if (shown[id].isNullOrEmpty()) shown[id] = mutableListOf(Row.Message(when (id) { "playlists" -> tr("No playlists found"); else -> tr("No videos found") }))
        var next = first.more
        val loadMore: suspend () -> Unit = more@{
            val load = next ?: return@more
            val p = load(); next = p.more
            val add = pageRows(id, p)
            shown.getValue(id) += add
            if (current == id) adapter.add(add)
            if (next == null) { pager[id] = null; if (current == id) more = null }
        }
        pager[id] = if (next == null) null else loadMore
    }
    // The Videos tab is the channel page itself and pages through ChannelPage.more
    shown["videos"] = rows(items).toMutableList()
    var nextVideos = page.more
    val loadVideos: suspend () -> Unit = more@{
        val load = nextVideos ?: return@more
        val p = load(); nextVideos = p.more
        val add = p.items.filter { !it.short }
        items = items + add
        val r = rows(add)
        shown.getValue("videos") += r
        if (current == "videos") adapter.add(r)
        if (nextVideos == null) { pager["videos"] = null; if (current == "videos") more = null }
    }
    pager["videos"] = if (nextVideos == null) null else loadVideos
    if (items.isEmpty()) shown["videos"] = mutableListOf(Row.Message(tr("No videos found")))
    pick = { id ->
        if (id != current) {
            current = id
            if (id == "about") {
                shown[id] = mutableListOf<Row>().apply {
                    add(Row.Header(tr("About")))
                    add(Row.Message(page.description.ifBlank { tr("This channel has no description.") }))
                    if (page.subscribers >= 0) add(Row.Link(app.resolver.subscribersText(page.subscribers), null, R.drawable.ic_subs, chevron = false))
                }
                render()
            } else if (shown[id] != null) render()
            else {
                shown[id] = mutableListOf(Row.Loading); pager[id] = null; render()
                lifecycleScope.launch {
                    try {
                        val first = app.resolver.channelTab(c.id, id, name)
                        pageOf(id, first)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { shown.remove(id); shown[id] = mutableListOf(Row.Message(tr("Could not load: {0}", e.message?.take(160)), tr("Retry")) { shown.remove(id); current = "videos"; pick(id) }) }
                    if (current == id) render()
                }
            }
        }
    }
    render()
}

/**
 * All of a channel's videos, a page at a time. YouTube keeps a hidden list of them (UULF…, 100 per page, without Shorts and
 * live streams); without it the channel page itself ([first], loaded when not given) is paged to the end.
 */
internal suspend fun MainActivity.everyUpload(channelId: String, first: ChannelPage?, add: (List<VideoItem>) -> Unit) {
    val uploads = if (channelId.startsWith("UC")) runCatching { app.resolver.publicPlaylist("UULF" + channelId.drop(2)) }.getOrNull()?.takeIf { it.videos.isNotEmpty() } else null
    if (uploads != null) return everyPage(uploads, add)
    var p: ChannelPage? = first ?: app.resolver.channel(channelId); var n = 0
    while (p != null && n < WHOLE_LIST_MAX) { add(p.items.filter { !it.short }); n += p.items.size; p = p.more?.invoke() }
}

/** The search of a channel page in Video mode: all its videos in a table, filtered as you type, sorted and ticked. */
internal fun MainActivity.channelTableScreen(c: Channel): MainActivity.Screen {
    lateinit var table: VideoTable
    val videos = LinkedHashMap<String, VideoItem>()
    var complete = false
    fun draw() = table.set(videos.values.map { TableRow(it, saved = downloaded(it.id)) })
    val screen = Screen(c.title, search = true) { _ ->
        if (complete) return@Screen draw()   // a reload after a menu action: nothing to fetch again
        table.status(tr("Loading all videos… {0}", videos.size), busy = true)
        try {
            everyUpload(c.id, null) { page ->
                // the list names no channel on some entries: a download or the menu needs both
                page.filter { !it.live }.forEach { videos[it.id] = it.copy(channel = it.channel.ifEmpty { c.title }, channelId = c.id) }
                draw(); table.status(tr("Loading all videos… {0}", videos.size), busy = true)
            }
            complete = true
            table.status(count(videos.size, "video"))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            android.util.Log.w("NamiTube", "channel table", e)
            table.status(tr("Could not load: {0}", e.message?.take(160)), tr("Retry")) { top.reload() }
        }
    }
    table = VideoTable(this, listOf(
        VideoTable.Column(tr("Date"), 116, TableSort.NEWEST, TableSort.OLDEST) { io.github.dhiegosilva.namitube.yt.Resolver.age(it.item.published) },
        VideoTable.Column(tr("Duration"), 92, TableSort.LONGEST, TableSort.SHORTEST) { fmtDuration(it.item.durationSec) },
        VideoTable.Column(tr("Views"), 116, TableSort.MOST_VIEWS, TableSort.FEWEST_VIEWS) { it.item.info }),
        sorts = listOf(TableSort.NEWEST, TableSort.OLDEST, TableSort.MOST_VIEWS, TableSort.FEWEST_VIEWS, TableSort.LONGEST, TableSort.SHORTEST, TableSort.TITLE),
        dates = true, byChannel = false,
        actions = listOf<Pair<String, (List<TableRow>) -> Unit>>(
            tr("Add to playlist") to { rows -> Dialogs.addAll(this, rows.map { it.item }, { app.repo.clear() }) { table.clearSelection() } },
            tr("Download") to { rows -> downloadSelected(rows.map { it.item }) { table.clearSelection(); draw() } }),
        empty = tr("No videos found"),
        open = { r, list -> open(r.item, list.map { it.item }) }, menu = { actions(it) })
    table.onTouched = { if (field.hasFocus()) { keyboard(false); field.clearFocus() } }
    screen.table = table
    screen.scope = c; screen.single = true
    screen.onResume = { draw() }
    return screen
}

internal fun MainActivity.downloadSelected(videos: List<VideoItem>, done: () -> Unit) {
    val h = app.prefs.dlVideoHeight
    fun start(video: Boolean) {
        app.downloads.enqueue(videos, video, "manual"); DownloadService.kick(this); done()
        Toast.makeText(this, tr("Downloading {0}", count(videos.size, "video")), Toast.LENGTH_SHORT).show()
    }
    Menus.show(this, tr("Download {0}? ({1} free)", count(videos.size, "video"), size(app.downloads.dir.usableSpace)), listOf(
        MenuItem(R.drawable.ic_video, tr("Video ({0}p)", h)) { start(true) }, MenuItem(R.drawable.ic_headphones, tr("Audio only")) { start(false) }))
}

/** The Downloads tab of Video mode: what is on the device, to watch, filter, add to a playlist or delete. */
internal fun MainActivity.videoDownloadsScreen(): MainActivity.Screen {
    lateinit var table: VideoTable
    val screen = Screen(tr("Downloads")) { _ ->
        val d = app.downloads
        val all = d.all().filter { it.video }    // songs have their own list, in Music mode
        table.set(all.map { e ->
            val status = when (e.state) {
                DownloadStore.State.DONE -> null
                DownloadStore.State.RUNNING -> tr("Downloading {0} %", (e.progress * 100).toInt())
                DownloadStore.State.QUEUED -> tr("Waiting") + if (app.prefs.dlWifiOnly) tr(" (Wi-Fi only)") else ""
                DownloadStore.State.FAILED -> tr("Failed: {0}", e.error ?: tr("unknown error"))
            }
            TableRow(e.item(), key = e.key, added = e.added, bytes = e.bytes, video = e.video, status = status)
        })
        val failed = all.count { it.state == DownloadStore.State.FAILED }
        table.status(tr("{0} · {1} used · {2} free", count(all.size, "video"), size(all.sumOf { it.bytes }), size(d.dir.usableSpace)),
            if (failed > 0) tr("Retry {0} failed", failed) else null) { d.retryFailed(video = true); DownloadService.kick(this@videoDownloadsScreen) }
    }
    table = VideoTable(this, listOf(
        VideoTable.Column(tr("Size"), 100, TableSort.LARGEST, TableSort.SMALLEST) { if (it.bytes > 0) size(it.bytes) else "" },
        VideoTable.Column(tr("Duration"), 92, TableSort.LONGEST, TableSort.SHORTEST) { if (it.item.durationSec > 0) fmtDuration(it.item.durationSec) else "" },
        VideoTable.Column(tr("Downloaded"), 132, TableSort.NEWEST, TableSort.OLDEST) { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, java.util.Locale.forLanguageTag(io.github.dhiegosilva.namitube.I18n.lang)).format(java.util.Date(it.added)) }),
        sorts = listOf(TableSort.NEWEST, TableSort.OLDEST, TableSort.LARGEST, TableSort.SMALLEST, TableSort.LONGEST, TableSort.SHORTEST, TableSort.TITLE),
        dates = false, byChannel = true,
        actions = listOf<Pair<String, (List<TableRow>) -> Unit>>(
            tr("Delete") to { rows -> deleteDownloads(rows) },
            tr("Add to playlist") to { rows -> Dialogs.addAll(this, rows.map { it.item }, { app.repo.clear() }) { table.clearSelection() } }),
        empty = tr("No downloads yet. Search a channel, tick videos and choose Download, or long-press a video."),
        open = { r, list -> open(r.item, list.map { it.item }) }, menu = { actions(it) })
    screen.table = table
    screen.watchDownloads = true
    screen.onResume = { screen.reload() }
    return screen
}

internal fun MainActivity.deleteDownloads(rows: List<TableRow>) {
    ThemedDialog(this).setMessage(if (rows.size == 1) tr("Delete “{0}”?", rows[0].item.title) else tr("Delete {0} downloads?", rows.size))
        .setPositiveButton(tr("Delete")) { _, _ -> rows.forEach { app.downloads.remove(it.key) }; top.reload() }
        .setNegativeButton(tr("Cancel"), null).show()
}

/** A channel's playlists as list rows; a tap opens the playlist. */
internal fun MainActivity.playlistRows(l: List<PlaylistEntry>): List<Row> = l.map { p ->
    Row.Link(p.title, if (p.count.isEmpty()) tr("Playlist") else if (p.count == "1") tr("1 video") else tr("{0} videos", p.count), R.drawable.ic_playlist, image = p.thumb, square = true) { push(publicPlaylistScreen(p.id, p.title)) }
}

/** A public playlist (of a channel): Play all / Shuffle, the videos, more pages while scrolling. */
internal fun MainActivity.publicPlaylistScreen(id: String, title: String) = Screen(title) { _ ->
    single = true
    show(Row.Loading)
    val first = app.resolver.publicPlaylist(id)
    val m = mode
    var items = first.videos
    fun rows(l: List<VideoItem>): List<Row> = l.map { if (m) Row.Song(it) else Row.Video(it) }
    if (items.isEmpty()) { show(Row.Message(tr("This playlist is empty"))); return@Screen }
    var saved = false
    lateinit var draw: () -> Unit
    draw = {
        fun whole(shuffle: Boolean) = withWholeList(items, { add -> everyPage(first, add) }) { playChannel(it, shuffle) }
        val acts = listOf(tr("Play all") to { whole(false) }, tr("Shuffle") to { whole(true) },
            (if (saved) tr("Saved ✓") else tr("Save playlist")) to { Dialogs.savePlaylist(this@publicPlaylistScreen, id, title, !saved) { saved = !saved; draw() } })
        show(listOf<Row>(Row.Actions(acts)) + rows(items))
    }
    draw()
    var next = first.more
    more = more@{
        val load = next ?: return@more
        val p = load(); next = p.more
        items = items + p.videos; adapter.add(rows(p.videos))
        if (next == null) more = null
    }
}

internal suspend fun MainActivity.everyPage(first: TabPage, add: (List<VideoItem>) -> Unit) {
    var p: TabPage? = first; var n = 0
    while (p != null && n < WHOLE_LIST_MAX) { add(p.videos); n += p.videos.size; p = p.more?.invoke() }
}

/**
 * Runs [play] with a whole list: [load] hands over its pages one by one while a dialog counts them. "Play now" goes on with
 * what is there; [shown] is used when nothing could be loaded.
 */
internal fun MainActivity.withWholeList(shown: List<VideoItem>, load: suspend (((List<VideoItem>) -> Unit)) -> Unit, play: (List<VideoItem>) -> Unit) {
    val all = LinkedHashMap<String, VideoItem>()
    var job: Job? = null
    var over = false
    var dialog: AlertDialog? = null
    fun stop() { over = true; job?.cancel() }
    fun go() { if (over) return; stop(); dialog?.dismiss(); play(all.values.toList().ifEmpty { shown }) }
    dialog = ThemedDialog(this).setMessage(tr("Loading all videos… {0}", shown.size))
        .setPositiveButton(tr("Play now")) { _, _ -> go() }.setNegativeButton(tr("Cancel")) { _, _ -> stop() }
        .setOnCancelListener { stop() }.show()
    job = lifecycleScope.launch {
        try {
            load { page -> page.forEach { all[it.id] = it }; dialog?.findViewById<TextView>(android.R.id.message)?.text = tr("Loading all videos… {0}", all.size) }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("NamiTube", "whole list", e) }
        go()
    }
}

/** Play all / Shuffle on a channel: videos in the player (the list in order or shuffled), songs in the music service. */
internal fun MainActivity.playChannel(l: List<VideoItem>, shuffle: Boolean) {
    if (l.isEmpty()) return
    if (mode) return playList(l, 0, shuffle)
    val list = if (shuffle) l.shuffled() else l
    if (toCar) sendToCar(list, 0, music = false) else PlayerActivity.start(this, list[0], list)
}
