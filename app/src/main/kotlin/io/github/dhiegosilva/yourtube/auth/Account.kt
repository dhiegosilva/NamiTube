package io.github.dhiegosilva.yourtube.auth

import io.github.dhiegosilva.yourtube.yt.Channel
import io.github.dhiegosilva.yourtube.yt.VideoItem

/** One of the account's playlists; [count] = -1 when YouTube did not say; [has]: the video asked about is in it. */
class Playlist(val id: String, val title: String, val count: Int, val has: Boolean = false)

/** What YourTube reads from and writes to the signed-in YouTube account ([InnerTubeAccount]). */
interface Account {
    /** Name and avatar URL. */
    suspend fun me(): Pair<String, String?>?
    suspend fun subscriptions(): List<Channel>
    /** Videos of a playlist; "LL" = liked videos, "LM" = songs liked in YouTube Music. [onPage] gets the list so far and the total. */
    suspend fun playlistItems(playlistId: String, all: Boolean = false, onPage: ((List<VideoItem>, Int) -> Unit)? = null): List<VideoItem>
    /** The account's own playlists; with [videoId], each says whether that video is in it. */
    suspend fun playlists(videoId: String? = null): List<Playlist>
    suspend fun addToPlaylist(playlistId: String, videoId: String)
    /** Takes a video out of a playlist; "LL" / "LM" (liked videos / music) remove the like. */
    suspend fun removeFromPlaylist(playlistId: String, videoId: String)
    /** Creates a private playlist, returns its id. */
    suspend fun createPlaylist(title: String): String
}
