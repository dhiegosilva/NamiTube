package io.github.dhiegosilva.yourtube.ui

import io.github.dhiegosilva.yourtube.tr
import io.github.dhiegosilva.yourtube.yt.VideoItem

/** The filter bar of the Subscriptions feed: everything, what came in the last day, only videos, only Shorts. */
enum class SubsFilter(val id: String) {
    ALL("all"), TODAY("today"), VIDEOS("videos"), SHORTS("shorts");

    /** The tab text; written out so the translation checker sees every string. */
    fun label() = when (this) { ALL -> tr("All"); TODAY -> tr("Today"); VIDEOS -> tr("Videos"); SHORTS -> tr("Shorts") }

    /** The feed items this filter lets through. Live streams count as videos; an upload of unknown time is not "today". */
    fun apply(items: List<VideoItem>, now: Long = System.currentTimeMillis()): List<VideoItem> = when (this) {
        ALL -> items
        TODAY -> items.filter { it.published > 0 && now - it.published < DAY }
        VIDEOS -> items.filter { !it.short }
        SHORTS -> items.filter { it.short }
    }

    companion object {
        private const val DAY = 24 * 3600_000L
        fun of(id: String) = values().firstOrNull { it.id == id } ?: ALL
    }
}
