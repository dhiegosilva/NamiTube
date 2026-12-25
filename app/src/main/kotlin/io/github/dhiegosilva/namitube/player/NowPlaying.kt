package io.github.dhiegosilva.namitube.player

/**
 * Whether anything plays right now, music or video, for the top bar's moving logo (theme key logo_playing).
 * [epoch] counts "plays": it grows when playback starts after a pause or stop and when another item takes over, so the screen
 * keeps the picture it chose for as long as the epoch stays the same, whatever menus are opened in between.
 * All calls come from the main thread (the players' listeners).
 */
object NowPlaying {
    enum class Source { MUSIC, VIDEO }

    private val playing = BooleanArray(Source.values().size)
    private var media: String? = null
    private val listeners = LinkedHashSet<() -> Unit>()

    var epoch = 0; private set
    val active get() = playing.any { it }

    /** A player says whether it plays and which item ([id]); it must say so again when it changes item or is released ([isPlaying] false). */
    fun report(source: Source, isPlaying: Boolean, id: String?) {
        val was = active
        playing[source.ordinal] = isPlaying
        var next = epoch
        if (!was && active) next++
        if (isPlaying && id != null && id != media) next++
        if (isPlaying) media = id
        if (!active) media = null
        if (next == epoch && was == active) return
        epoch = next
        listeners.toList().forEach { it() }
    }

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
}
