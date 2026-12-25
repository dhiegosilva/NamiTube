package io.github.dhiegosilva.yourtube

import io.github.dhiegosilva.yourtube.auth.InnerTubeAccount
import io.github.dhiegosilva.yourtube.ui.DurationBand
import io.github.dhiegosilva.yourtube.ui.TableQuery
import io.github.dhiegosilva.yourtube.ui.TableRow
import io.github.dhiegosilva.yourtube.ui.TableSort
import io.github.dhiegosilva.yourtube.yt.VideoItem
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class TableQueryTest {
    private val day = 24 * 3600_000L
    private fun at(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val now = at(2026, 12, 24)
    private fun month(y: Int, m: Int) = y * 12 + m - 1
    private fun row(id: String, title: String = id, sec: Long = 600, views: Long = 0, daysAgo: Long = 1) =
        TableRow(VideoItem(id, title, "c", durationSec = sec, views = views, published = now - daysAgo * day))
    private fun ids(q: TableQuery, rows: List<TableRow>) = q.apply(rows, now).map { it.item.id }

    @Test fun durationBands() {
        val rows = listOf(row("short", sec = 299), row("five", sec = 300), row("twenty", sec = 1200), row("hour", sec = 3600), row("unknown", sec = 0))
        fun of(b: DurationBand) = ids(TableQuery(duration = b), rows)
        assertEquals(5, of(DurationBand.ANY).size)
        assertEquals(listOf("short"), of(DurationBand.UNDER_5))
        assertEquals(listOf("five"), of(DurationBand.FROM_5_TO_20))
        assertEquals(listOf("twenty"), of(DurationBand.FROM_20_TO_60))
        assertEquals(listOf("hour"), of(DurationBand.OVER_60))
    }

    @Test fun searchIgnoresCaseAndAccentsAndTakesEveryWord() {
        val rows = listOf(row("a", "Café in Vienna"), row("b", "cafe in Lisbon"), row("c", "Vienna by night"))
        assertEquals(listOf("a"), ids(TableQuery(text = "vienna CAFE"), rows))
        assertEquals(listOf("a", "b"), ids(TableQuery(text = "café"), rows))
    }

    @Test fun sortingKeepsTheListOrderInsideATie() {
        // rough dates: two share one; the list had "new" before "older"
        val rows = listOf(row("new", views = 5, daysAgo = 10), row("older", views = 9, daysAgo = 10), row("old", views = 1, daysAgo = 400))
        assertEquals(listOf("new", "older", "old"), ids(TableQuery(sort = TableSort.NEWEST), rows))
        assertEquals(listOf("old", "older", "new"), ids(TableQuery(sort = TableSort.OLDEST), rows))
        assertEquals(listOf("older", "new", "old"), ids(TableQuery(sort = TableSort.MOST_VIEWS), rows))
        assertEquals(listOf("old", "new", "older"), ids(TableQuery(sort = TableSort.FEWEST_VIEWS), rows))
    }

    @Test fun recentUploadsAreFilteredByMonth() {
        val rows = listOf(row("thisMonth", daysAgo = 3), row("october", daysAgo = 65))
        assertEquals(listOf("thisMonth"), ids(TableQuery(fromMonth = month(2026, 12)), rows))
        assertEquals(listOf("october"), ids(TableQuery(toMonth = month(2026, 10)), rows))
    }

    @Test fun aRoughYearIsNeverHidden() {
        // "2 years ago" on 2026-12-24: somewhere between late 2023 and late 2024
        val rows = listOf(row("twoYears", daysAgo = 730))
        assertEquals(1, ids(TableQuery(fromMonth = month(2024, 6), toMonth = month(2024, 6)), rows).size)
        assertEquals(1, ids(TableQuery(fromMonth = month(2024, 12)), rows).size)
        assertEquals(0, ids(TableQuery(fromMonth = month(2025, 3)), rows).size)
        assertEquals(0, ids(TableQuery(toMonth = month(2023, 6)), rows).size)
    }

    @Test fun channelShowsOnlyItsVideos() {
        val rows = listOf(row("a"), TableRow(row("b").item.copy(channel = "other")))
        assertEquals(listOf("b"), ids(TableQuery(channel = "other"), rows))
        assertEquals(2, ids(TableQuery(), rows).size)
    }

    @Test fun addingSeveralToAPlaylistSkipsDuplicates() {
        val a = InnerTubeAccount.addActions(listOf("x", "y"), skipDuplicates = true)
        assertEquals(2, a.length())
        assertEquals("y", a.getJSONObject(1).getString("addedVideoId"))
        assertEquals("DEDUPE_OPTION_SKIP", a.getJSONObject(0).getString("dedupeOption"))
        assertFalse(InnerTubeAccount.addActions(listOf("x"), skipDuplicates = false).getJSONObject(0).has("dedupeOption"))
    }
}
