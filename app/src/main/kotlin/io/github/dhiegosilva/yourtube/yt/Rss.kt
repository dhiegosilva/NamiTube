package io.github.dhiegosilva.yourtube.yt

/** YouTube's public channel feed (https://www.youtube.com/feeds/videos.xml?channel_id=UC...): the 15 newest uploads, no API quota, no login. */
object Rss {
    fun url(channelId: String) = "https://www.youtube.com/feeds/videos.xml?channel_id=$channelId"

    data class Entry(val item: VideoItem, val publishedMs: Long)

    private val ENTRY = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
    private fun tag(s: String, t: String) = Regex("<$t[^>]*>(.*?)</$t>", RegexOption.DOT_MATCHES_ALL).find(s)?.groupValues?.get(1)?.let(::unescape)
    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&")

    fun parse(xml: String, channelId: String): List<Entry> = ENTRY.findAll(xml).mapNotNull { m ->
        val e = m.groupValues[1]
        val id = tag(e, "yt:videoId") ?: return@mapNotNull null
        val title = tag(e, "title") ?: return@mapNotNull null
        val channel = tag(Regex("<author>(.*?)</author>", RegexOption.DOT_MATCHES_ALL).find(e)?.groupValues?.get(1) ?: "", "name") ?: ""
        val published = parseTime(tag(e, "published"))
        // Shorts link to /shorts/ID; their hqdefault holds the portrait frame in the middle, which a 9:16 card crops out
        val short = e.contains("youtube.com/shorts/")
        Entry(VideoItem(id, title, channel, channelId, "https://i.ytimg.com/vi/$id/${if (short) "hqdefault" else "mqdefault"}.jpg", short = short), published)
    }.toList()

    /** 2026-12-18T10:20:30+00:00 -> epoch ms (0 when unreadable). */
    fun parseTime(s: String?): Long = try { java.time.OffsetDateTime.parse(s ?: "").toInstant().toEpochMilli() } catch (_: Exception) { 0L }
}
