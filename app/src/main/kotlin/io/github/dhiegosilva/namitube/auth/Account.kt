package io.github.dhiegosilva.namitube.auth

import io.github.dhiegosilva.namitube.yt.Channel
import io.github.dhiegosilva.namitube.yt.VideoItem

/** One of the account's playlists; [count] = -1 when YouTube did not say; [has]: the video asked about is in it. */
class Playlist(val id: String, val title: String, val count: Int, val has: Boolean = false)

/** A card of YouTube Music's own home page: a mix, playlist or album ([playlistId]) or a single song ([videoId]). */
class MusicPick(val playlistId: String?, val videoId: String?, val title: String, val sub: String, val thumb: String?)
/** What NamiTube takes from that page: the mixes made for the account, and "Listen again". */
class MusicHome(val mixes: List<MusicPick>, val listenAgain: List<MusicPick>)

/** What NamiTube reads from and writes to the signed-in YouTube account ([InnerTubeAccount]). */
interface Account {
    /** Name and avatar URL. */
    suspend fun me(): Pair<String, String?>?
    suspend fun subscriptions(): List<Channel>
    /** Videos of a playlist; "LL" = liked videos, "LM" = songs liked in YouTube Music. [onPage] gets the list so far and the total. */
    suspend fun playlistItems(playlistId: String, all: Boolean = false, onPage: ((List<VideoItem>, Int) -> Unit)? = null): List<VideoItem>
    suspend fun musicHome(): MusicHome
    /** The songs of a mix or album, as YouTube Music would queue them. */
    suspend fun musicQueue(playlistId: String): List<VideoItem>
    /** The account's own playlists; with [videoId], each says whether that video is in it. */
    suspend fun playlists(videoId: String? = null): List<Playlist>
    /** Adds videos in the order given; several at once skip those already in the playlist. [onAdded] counts what is in. */
    suspend fun addToPlaylist(playlistId: String, videoIds: List<String>, onAdded: (Int) -> Unit = {})
    /** Takes a video out of a playlist; "LL" / "LM" (liked videos / music) remove the like. */
    suspend fun removeFromPlaylist(playlistId: String, videoId: String)
    /** What the account rated a video: 0 none, 1 like, 2 dislike. */
    suspend fun rating(videoId: String): Int
    /** Likes (1), dislikes (2) or clears (0) the rating of a video. */
    suspend fun rate(videoId: String, status: Int)
    /** Subscribes to / unsubscribes from a channel. */
    suspend fun subscribe(channelId: String)
    suspend fun unsubscribe(channelId: String)
    /** Adds a whole public playlist to the account's library ([save] = true) or removes it again. */
    suspend fun savePlaylist(playlistId: String, save: Boolean)
    /** Creates a private playlist, returns its id. */
    suspend fun createPlaylist(title: String): String
}
