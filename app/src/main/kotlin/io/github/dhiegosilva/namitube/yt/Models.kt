package io.github.dhiegosilva.namitube.yt

/** What a list row shows. */
data class VideoItem(
    val id: String,
    val title: String,
    val channel: String,
    val channelId: String? = null,
    val thumb: String? = null,
    val durationSec: Long = 0,
    val info: String = "",
    val live: Boolean = false,
    val short: Boolean = false,
    /** Local media only: an audio file (plays in the music service) rather than a video. */
    val audio: Boolean = false,
    /** When it was uploaded (epoch ms, 0 = unknown): "3 hours ago" is worked out when the card is drawn, so saved lists stay right. */
    val published: Long = 0,
    /** View count where the list it came from says it (rounded there: "1.2M"), -1 = unknown; what tables sort by. */
    val views: Long = -1,
) {
    /** A file from a folder the user added (id = "local:" + its content:// URI), not a YouTube video. */
    val isLocal get() = id.startsWith(LOCAL)
    val localUri get() = id.removePrefix(LOCAL)
    companion object { const val LOCAL = "local:" }
}

/** A subscribed channel. */
data class Channel(val id: String, val title: String, val thumb: String? = null)

enum class Codec(val label: String, val prefix: String, val mime: String) {
    H264("H.264", "avc1", "video/avc"),
    VP9("VP9", "vp09", "video/x-vnd.on2.vp9"),
    AV1("AV1", "av01", "video/av01");

    companion object {
        /** "avc1.64002A", "vp9", "vp09.00.40.08", "av01.0.13M.08" -> codec */
        fun of(codecString: String?): Codec? {
            val c = codecString?.lowercase() ?: return null
            return when {
                c.startsWith("avc") -> H264
                c.startsWith("vp9") || c.startsWith("vp09") -> VP9
                c.startsWith("av01") || c.startsWith("av1") -> AV1
                else -> null
            }
        }
    }
}

/** Byte ranges of a stream's header and index (sidx / WebM Cues), needed to play it through a DASH manifest. */
data class Ranges(val init: LongRange, val index: LongRange)

data class VStream(val url: String, val itag: Int, val codec: Codec, val width: Int, val height: Int, val fps: Int, val bitrate: Int, val mime: String,
                   val contentLength: Long = 0, val codecs: String = "", val ranges: Ranges? = null, val approxMs: Long = 0)
data class AStream(val url: String, val itag: Int, val codecName: String, val bitrate: Int, val mime: String,
                   val ranges: Ranges? = null, val sampleRate: Int = 48000, val channels: Int = 2, val approxMs: Long = 0,
                   /** YouTube's "stable volume" copy (dynamics compressed): never the first choice. */
                   val drc: Boolean = false,
                   /** YouTube's audio track id ("en-US.4"), empty when the video has only one. */
                   val track: String = "") {
    /** YouTube marks its (automatic) dubs in the address: xtags=acont=dubbed-auto:lang=de-DE. */
    val dubbed get() = url.contains("acont%3Ddubbed") || url.contains("acont=dubbed")
    val isAac get() = codecName.startsWith("mp4a")
    val isOpus get() = codecName.startsWith("opus")
}
/** A stream that already contains picture and sound (YouTube's itag 18 / 22). */
data class MStream(val url: String, val itag: Int, val height: Int, val mime: String)

data class ResolvedVideo(
    val id: String,
    val title: String,
    val channel: String,
    val channelId: String?,
    val durationSec: Long,
    val live: Boolean,
    val hlsUrl: String?,
    val video: List<VStream>,
    val audio: List<AStream>,
    val muxed: List<MStream>,
    val thumb: String?,
    val related: List<VideoItem> = emptyList(),
    /** YouTube's captions (WebVTT), uploaded ones and the automatic one. */
    val captions: List<Caption> = emptyList(),
    /** Audio languages when the video has more than one (original plus dubs); empty otherwise. */
    val audioTracks: List<AudioTrack> = emptyList(),
    /** For the watch page: "1.2M views · 3 days ago", likes, the description, the channel's picture and subscribers. */
    val info: String = "",
    val likes: Long = -1,
    val description: String = "",
    val channelThumb: String? = null,
    val subscribers: Long = -1,
    val published: Long = 0,
)

/** A channel's own page: picture, banner, subscribers and its uploads (newest first), paged. */
class ChannelPage(val id: String, val title: String, val thumb: String?, val banner: String?, val subscribers: Long, val description: String,
                  val items: List<VideoItem>, val more: (suspend () -> ChannelPage)?,
                  /** The tabs the channel offers, as ChannelTabs ids ("videos", "shorts", "livestreams", "playlists"). */
                  val tabs: List<String> = emptyList())

data class Caption(val lang: String, val name: String, val url: String, val auto: Boolean)
data class AudioTrack(val id: String, val name: String, val original: Boolean, val streams: List<AStream>)
