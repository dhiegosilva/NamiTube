package io.github.dhiegosilva.namitube

import io.github.dhiegosilva.namitube.ui.SubsFilter
import io.github.dhiegosilva.namitube.yt.VideoItem
import org.junit.Assert.assertEquals
import org.junit.Test

class SubsFilterTest {
    private val now = 1_000_000_000_000L
    private val hour = 3600_000L
    private val feed = listOf(
        VideoItem("new", "t", "c", published = now - 3 * hour),
        VideoItem("old", "t", "c", published = now - 30 * hour),
        VideoItem("unknown", "t", "c"),
        VideoItem("shortNew", "t", "c", short = true, published = now - hour),
        VideoItem("shortOld", "t", "c", short = true, published = now - 50 * hour),
        VideoItem("live", "t", "c", live = true, published = now - 2 * hour),
    )
    private fun ids(f: SubsFilter) = f.apply(feed, now).map { it.id }

    @Test fun allKeepsEverything() = assertEquals(feed.map { it.id }, ids(SubsFilter.ALL))
    @Test fun todayIsTheLastDayOfEitherKind() = assertEquals(listOf("new", "shortNew", "live"), ids(SubsFilter.TODAY))
    @Test fun videosLeavesOutShorts() = assertEquals(listOf("new", "old", "unknown", "live"), ids(SubsFilter.VIDEOS))
    @Test fun shortsKeepsOnlyShorts() = assertEquals(listOf("shortNew", "shortOld"), ids(SubsFilter.SHORTS))
    @Test fun anUnknownIdMeansAll() = assertEquals(SubsFilter.ALL, SubsFilter.of("nonsense"))
}
