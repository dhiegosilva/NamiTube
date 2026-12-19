package io.github.dhiegosilva.yourtube.download

import io.github.dhiegosilva.yourtube.App
import io.github.dhiegosilva.yourtube.yt.Resolver
import io.github.dhiegosilva.yourtube.yt.VideoItem

/**
 * Keeps music available offline without picking songs one by one, like YouTube Music's smart downloads:
 *  - "smart": the N songs most likely to be wanted: recently played and liked songs, YouTube Music radio of them, then the charts;
 *  - synced playlists (liked videos, own playlists): new entries are downloaded, removed ones deleted.
 * Runs at most every 12 hours (or on demand) and only replaces the smart set when the new one is complete enough.
 */
object SmartDownloads {
    suspend fun refresh(app: App, force: Boolean = false) {
        val p = app.prefs
        if (!force && System.currentTimeMillis() - p.smartAt < 12 * 3600_000L) { DownloadService.kick(app); return }
        p.smartAt = System.currentTimeMillis()
        val store = app.downloads

        if (app.auth.signedIn) for ((id, _) in p.syncedPlaylists()) {
            runCatching { app.api.playlistItems(id, all = true) }.getOrNull()?.let { store.sync("pl:$id", it) }
        }

        val n = p.smartCount
        if (n == 0) store.sync("smart", emptyList())
        else {
            // music taste only: songs played in music mode and songs liked in YouTube Music (video history would bring in vlogs)
            val played = p.musicHistory()
            val liked = if (app.auth.signedIn) runCatching { app.api.playlistItems("LM") }.getOrDefault(emptyList()) else emptyList()
            val chart = runCatching { app.resolver.playlist(Resolver.MUSIC_CHART) }.getOrDefault(emptyList())
            val seeds = (played.take(4) + liked.take(3)).distinctBy { it.id }.ifEmpty { chart.take(2) }
            val radio = seeds.map { s -> runCatching { app.resolver.radio(s.id) }.getOrDefault(emptyList()).filter { !it.live && it.durationSec in 60..900 } }
            val target = (played.take(n / 3) + liked.take(n / 4) + interleave(radio) + chart).distinctBy { it.id }.take(n)
            if (target.size >= minOf(n, 10)) store.sync("smart", target)   // offline or a failed lookup must not wipe the set
        }
        DownloadService.kick(app)
    }

    /** a1 b1 c1 a2 b2 c2 … so every seed song contributes to the top of the list. */
    private fun interleave(lists: List<List<VideoItem>>): List<VideoItem> {
        val out = ArrayList<VideoItem>(); var i = 0
        while (lists.any { it.size > i }) { lists.forEach { l -> l.getOrNull(i)?.let(out::add) }; i++ }
        return out
    }
}
