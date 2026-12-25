package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.tr
import io.github.dhiegosilva.namitube.yt.VideoItem
import java.text.Normalizer

/** One line of a video table (a channel's videos, or the downloads). */
class TableRow(
    val item: VideoItem,
    /** Selection survives reloads and filtering by this. */
    val key: String = item.id,
    /** When it was downloaded (0 in a channel's list). */
    val added: Long = 0,
    val bytes: Long = 0,
    val video: Boolean = true,
    /** Already on the device (marked on the thumbnail). */
    val saved: Boolean = false,
    /** What a download is doing ("Downloading 40 %", "Failed: …"), shown in place of the details. */
    val status: String? = null,
) {
    /** The title as searching and sorting compare it. */
    val folded by lazy { TableQuery.fold(item.title) }
}

/** The duration choices, as youtube.com's filters split them. */
enum class DurationBand(private val from: Long, private val until: Long) {
    ANY(0, Long.MAX_VALUE), UNDER_5(1, 300), FROM_5_TO_20(300, 1200), FROM_20_TO_60(1200, 3600), OVER_60(3600, Long.MAX_VALUE);

    fun matches(seconds: Long) = this == ANY || (seconds >= from && seconds < until)

    /** Written out so the translation checker sees every string. */
    fun label() = when (this) { ANY -> tr("Any duration"); UNDER_5 -> tr("Under 5 min"); FROM_5_TO_20 -> tr("5–20 min"); FROM_20_TO_60 -> tr("20–60 min"); OVER_60 -> tr("Over 60 min") }
}

enum class TableSort {
    NEWEST, OLDEST, MOST_VIEWS, FEWEST_VIEWS, LONGEST, SHORTEST, TITLE, LARGEST, SMALLEST;

    fun label() = when (this) {
        NEWEST -> tr("Newest"); OLDEST -> tr("Oldest"); MOST_VIEWS -> tr("Most views"); FEWEST_VIEWS -> tr("Fewest views")
        LONGEST -> tr("Longest"); SHORTEST -> tr("Shortest"); TITLE -> tr("Title (A–Z)"); LARGEST -> tr("Largest"); SMALLEST -> tr("Smallest")
    }
}

/** Months as one number, year * 12 + (month - 1), so ranges compare. */
data class TableQuery(
    val text: String = "",
    val fromMonth: Int? = null,
    val toMonth: Int? = null,
    val duration: DurationBand = DurationBand.ANY,
    val sort: TableSort = TableSort.NEWEST,
    /** null = every channel. */
    val channel: String? = null,
) {
    fun apply(rows: List<TableRow>, now: Long = System.currentTimeMillis()): List<TableRow> {
        val words = fold(text).split(' ').filter { it.isNotEmpty() }
        val start = fromMonth?.let(::monthStart)
        val end = toMonth?.let { monthStart(it + 1) }
        val kept = rows.filter { r ->
            (channel == null || r.item.channel == channel) && duration.matches(r.item.durationSec) &&
                words.all { it in r.folded } && uploadedWithin(r.item.published, start, end, now)
        }
        // a channel's list comes newest first and lists have rough dates (many share one): sorting keeps that order inside a tie
        fun age(r: TableRow) = if (r.added > 0) r.added else r.item.published
        return when (sort) {
            TableSort.NEWEST -> kept.sortedByDescending(::age)
            TableSort.OLDEST -> kept.sortedByDescending(::age).asReversed()
            TableSort.MOST_VIEWS -> kept.sortedByDescending { it.item.views }
            TableSort.FEWEST_VIEWS -> kept.sortedBy { if (it.item.views < 0) Long.MAX_VALUE else it.item.views }
            TableSort.LONGEST -> kept.sortedByDescending { it.item.durationSec }
            TableSort.SHORTEST -> kept.sortedBy { if (it.item.durationSec <= 0) Long.MAX_VALUE else it.item.durationSec }
            TableSort.TITLE -> kept.sortedBy { it.folded }
            TableSort.LARGEST -> kept.sortedByDescending { it.bytes }
            TableSort.SMALLEST -> kept.sortedBy { it.bytes }
        }
    }

    companion object {
        private const val DAY = 24 * 3600_000L
        private val MARKS = Regex("\\p{Mn}+")

        /** Lower case without accents, so "cafe" finds "Café". */
        fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase().trim()

        fun monthStart(month: Int): Long = java.time.LocalDate.of(month / 12, month % 12 + 1, 1)
            .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

        /**
         * YouTube's lists only say "3 days ago", "5 months ago", "2 years ago": the upload was up to one such unit before [published].
         * A video counts when that span touches the range, so one that may belong is never hidden. No date: only without a range.
         */
        fun uploadedWithin(published: Long, start: Long?, end: Long?, now: Long): Boolean {
            if (start == null && end == null) return true
            if (published <= 0) return false
            val age = now - published
            val unit = when { age >= 360 * DAY -> 365 * DAY; age >= 28 * DAY -> 31 * DAY; age >= 7 * DAY -> 7 * DAY; else -> DAY }
            val earliest = published - if (age < DAY) 0 else unit
            return (start == null || published >= start) && (end == null || earliest < end)
        }
    }
}
