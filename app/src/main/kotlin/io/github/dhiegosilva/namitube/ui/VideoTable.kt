package io.github.dhiegosilva.namitube.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatCheckBox
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import io.github.dhiegosilva.namitube.I18n
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.tr
import io.github.dhiegosilva.namitube.yt.VideoItem
import java.util.Calendar
import java.util.Locale

/**
 * A table of videos: filters on top, a header line with "select all" and the columns (a tap sorts by one), a line per video with
 * a check box, and at the bottom the buttons for what is ticked. Shows a channel's videos (search on a channel page) and the
 * downloads. A tap on a line plays it, a long press opens the video's menu.
 */
@SuppressLint("ViewConstructor")
class VideoTable(
    context: Context,
    private val columns: List<Column>,
    private val sorts: List<TableSort>,
    /** Offers the upload date range. */
    private val dates: Boolean,
    /** Buttons on top to show everything or one channel's videos (the downloads). */
    private val byChannel: Boolean,
    private val actions: List<Pair<String, (List<TableRow>) -> Unit>>,
    private val empty: String,
    /** The tapped line and the lines on screen, in their order. */
    private val open: (TableRow, List<TableRow>) -> Unit,
    private val menu: (VideoItem) -> Unit,
) : LinearLayout(context) {

    /** A column of wide screens (narrow ones join the values under the title); a tap sorts [down], another one [up]. */
    class Column(val label: String, val width: Int, val down: TableSort, val up: TableSort, val value: (TableRow) -> String)

    private val year = Calendar.getInstance().get(Calendar.YEAR)
    private val first = FIRST_YEAR * 12
    private val last = year * 12 + 11
    private var from = first
    private var to = last
    private var query = TableQuery(sort = sorts.first())

    private var all: List<TableRow> = emptyList()
    private var shown: List<TableRow> = emptyList()
    private val ticked = LinkedHashSet<String>()
    private var wide = false
    private var roomy = 0   // how many filter groups fit next to each other
    private var short = false   // little height (car, landscape phone, keyboard open): scrolling down puts the filters away

    private val filters = LinearLayout(context).apply { orientation = VERTICAL; setPadding(dp(12), dp(6), dp(12), dp(4)) }
    private val note = context.text(13f, context.col(R.color.muted), lines = 3)
    private val noteButton = FeedAdapter.pill(context, "", outline = true)
    private val noteBar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(2), dp(12), dp(4)) }
    private val channelRow = LinearLayout(context).apply { setPadding(dp(12), dp(8), dp(4), 0) }
    private val channels = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(channelRow); visibility = GONE }
    private var channelsShown: Any? = null
    private val above = LinearLayout(context).apply { orientation = VERTICAL; addView(channels); addView(filters); addView(noteBar) }
    private val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(12), 0) }
    private val headBox = box()
    private val adapter = Lines()
    private val list = RecyclerView(context).apply { layoutManager = LinearLayoutManager(context); this.adapter = this@VideoTable.adapter; itemAnimator = null }
    private val nothing = context.text(15f, context.col(R.color.muted), lines = 6).apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(32), dp(24), dp(24)) }
    private val bar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(12), 0) }
    private val barCount = context.text(14f, bold = true)
    private val barBox = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; setBackgroundColor(context.col(R.color.card)); addView(bar, ViewGroup.LayoutParams(-2, -1)); visibility = GONE }
    private var loading = false
    /** The table is being used: the search field above can let go of the keyboard (it hides the tabs while it has it). */
    var onTouched: (() -> Unit)? = null

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) onTouched?.invoke()
        return super.dispatchTouchEvent(ev)
    }

    init {
        orientation = VERTICAL
        noteBar.addView(note, LayoutParams(0, -2, 1f)); noteBar.addView(noteButton, LayoutParams(-2, dp(34)))
        noteBar.visibility = GONE; noteButton.visibility = GONE
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() { override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) = scrolled(dy) })
        headBox.setOnClickListener { toggleAll() }
        head.setBackgroundColor(context.col(R.color.card))
        val body = FrameLayout(context)
        body.addView(list, FrameLayout.LayoutParams(-1, -1)); body.addView(nothing, FrameLayout.LayoutParams(-1, -2))
        bar.addView(barCount, LayoutParams(-2, -2).apply { marginEnd = dp(12) })
        for ((label, run) in actions) bar.addView(FeedAdapter.pill(context, label).apply { setOnClickListener { selected().takeIf { it.isNotEmpty() }?.let(run) } },
            LayoutParams(-2, dp(38)).apply { marginEnd = dp(8) })
        addView(above); addView(head, LayoutParams(-1, dp(40))); addView(body, LayoutParams(-1, 0, 1f)); addView(barBox, LayoutParams(-1, dp(54)))
        buildFilters(); render()
    }

    /** The videos to show; ticks stay with the ones that are still there. */
    fun set(rows: List<TableRow>) {
        all = rows
        val keys = rows.mapTo(HashSet()) { it.key }
        ticked.retainAll(keys)
        buildChannels()
        render()
    }

    /** The search box above: words of the title. */
    fun search(text: String) {
        if (text == query.text) return
        query = query.copy(text = text); render(); list.scrollToPosition(0); above.visibility = VISIBLE
    }

    /** A line above the table (totals, loading, a failure), with an optional button. [busy]: more videos are still coming. */
    fun status(text: String?, button: String? = null, busy: Boolean = false, onButton: (() -> Unit)? = null) {
        loading = busy
        noteBar.visibility = if (text == null) GONE else VISIBLE
        note.text = text
        noteButton.visibility = if (button == null) GONE else VISIBLE
        noteButton.text = button; noteButton.setOnClickListener { onButton?.invoke() }
        nothing.visibility = if (shown.isEmpty() && !loading) VISIBLE else GONE
    }

    /** Ticked lines that are on screen: what a filter hides is never acted on. */
    fun selected(): List<TableRow> = shown.filter { it.key in ticked }

    fun clearSelection() { ticked.clear(); refresh() }

    private fun render() {
        shown = query.apply(all)
        nothing.text = if (all.isEmpty()) empty else tr("No videos match these filters")
        nothing.visibility = if (shown.isEmpty() && !loading) VISIBLE else GONE
        refresh()
    }

    /** The header, the ticks and the bottom bar follow the selection. */
    @SuppressLint("NotifyDataSetChanged")
    private fun refresh() {
        buildHead()
        val n = shown.count { it.key in ticked }
        barBox.visibility = if (n == 0) GONE else VISIBLE
        barCount.text = tr("{0} selected", n)
        adapter.notifyDataSetChanged()
    }

    private fun toggleAll() {
        if (shown.isNotEmpty() && shown.all { it.key in ticked }) shown.forEach { ticked -= it.key } else shown.forEach { ticked += it.key }
        refresh()
    }

    private fun toggle(key: String) { if (!ticked.remove(key)) ticked += key; refresh() }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        super.onSizeChanged(w, h, oldW, oldH)
        val nowWide = w >= dp(600); val fit = if (w >= dp(900)) 3 else if (w >= dp(600)) 2 else 1
        val nowShort = h < dp(520)
        if (nowShort != short) { short = nowShort; if (!nowShort) post { above.visibility = VISIBLE } }
        if (nowWide == wide && fit == roomy) return
        wide = nowWide; roomy = fit
        post { buildFilters(); refresh() }   // not while laying out
    }

    /** On a short screen scrolling down puts the filters away; back at the top they return. */
    private fun scrolled(dy: Int) {
        if (!short) return
        // only when the list still scrolls without them, so that there is a way back
        if (dy > 0 && above.visibility == VISIBLE && list.computeVerticalScrollRange() - list.computeVerticalScrollExtent() > above.height) above.visibility = GONE
        else if (dy < 0 && !list.canScrollVertically(-1)) above.visibility = VISIBLE
    }

    // ---------------------------------------------------------------- filters

    /** "All" and one button per channel; rebuilt only when that changes, so that a download's progress does not move the row. */
    private fun buildChannels() {
        if (!byChannel) return
        val counts = all.map { it.item.channel }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
        if (query.channel != null && query.channel !in counts) query = query.copy(channel = null)   // its last video was deleted
        val state = Triple(counts, all.size, query.channel)
        if (state == channelsShown) return
        channelsShown = state
        channels.visibility = if (counts.isEmpty()) GONE else VISIBLE
        channelRow.removeAllViews()
        fun chip(label: String, channel: String?) {
            val b = FeedAdapter.pill(context, label, outline = query.channel != channel)
            b.setOnClickListener { query = query.copy(channel = channel); buildChannels(); render(); list.scrollToPosition(0) }
            channelRow.addView(b, LayoutParams(-2, dp(36)).apply { marginEnd = dp(8) })
        }
        chip(tr("All") + " · " + all.size, null)
        counts.keys.sortedBy { it.lowercase() }.forEach { chip("$it · ${counts[it]}", it) }
    }

    private fun buildFilters() {
        filters.removeAllViews()
        val months = (1..12).map { m -> java.time.Month.of(m).getDisplayName(java.time.format.TextStyle.FULL_STANDALONE, Locale.forLanguageTag(I18n.lang)).replaceFirstChar { it.uppercase() } }
        val years = (year downTo FIRST_YEAR).toList()
        fun range(label: String, value: Int, set: (Int) -> Unit) = group(label,
            drop(months[value % 12]) { choose(label, (0..11).toList(), value % 12, { months[it] }) { m -> set(value / 12 * 12 + m) } },
            drop((value / 12).toString()) { choose(label, years, value / 12, { it.toString() }) { y -> set(y * 12 + value % 12) } })
        val date = if (!dates) emptyList() else listOf(
            range(tr("From"), from) { from = it; if (to < from) to = from; changed() },
            range(tr("To"), to) { to = it; if (from > to) from = to; changed() })
        val rest = mutableListOf(
            group(tr("Duration"), drop(query.duration.label()) { choose(tr("Duration"), DurationBand.entries, query.duration, { it.label() }) { query = query.copy(duration = it); changed() } }),
            group(tr("Sort by"), drop(query.sort.label()) { choose(tr("Sort by"), sorts, query.sort, { it.label() }) { sortBy(it) } }))
        // one line on a very wide screen, dates above the rest on a tablet or car, a line each on a phone
        val lines: List<List<View>> = when (roomy) {
            3 -> listOf(date + rest)
            2 -> listOf(date, rest)
            else -> date.map { listOf(it) } + listOf(rest)
        }
        for (groups in lines.filter { it.isNotEmpty() }) {
            val line = LinearLayout(context)
            groups.forEachIndexed { i, g -> line.addView(g, LayoutParams(0, -2, if (roomy == 3 && g in date) 1.4f else 1f).apply { if (i > 0) marginStart = dp(10) }) }
            filters.addView(line, LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        }
    }

    private fun group(label: String, vararg drops: View) = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(context.text(12.5f, context.col(R.color.muted), bold = true).apply { text = label; setPadding(dp(2), 0, 0, dp(2)) })
        val row = LinearLayout(context)
        drops.forEachIndexed { i, d -> row.addView(d, LayoutParams(0, dp(38), 1f).apply { if (i > 0) marginStart = dp(8) }) }
        addView(row, LayoutParams(-1, -2))
    }

    /** A drop-down: the value in an outlined box with a chevron. */
    private fun drop(value: String, onClick: () -> Unit): View = context.text(14f).apply {
        text = value; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(8), 0)
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, context.tinted(R.drawable.ic_expand_more, context.col(R.color.muted)), null)
        background = FeedAdapter.chipShape(context, null); foreground = context.selectable()
        isClickable = true; isFocusable = true
        setOnClickListener { dropAt = it; onClick() }
    }
    /** The filter box last tapped: its choices drop down under it. */
    private var dropAt: View? = null

    private fun <T> choose(title: String, opts: List<T>, current: T, name: (T) -> String, done: (T) -> Unit) {
        val at = dropAt
        if (at != null && at.isAttachedToWindow) Menus.dropDown(at, opts, current, name, done)
        else Menus.choose(context.activity()!!, title, opts, current, name, done = done)
    }

    private fun sortBy(s: TableSort) { query = query.copy(sort = s); changed() }

    private fun changed() {
        query = query.copy(fromMonth = from.takeIf { it != first }, toMonth = to.takeIf { it != last })
        buildFilters(); render(); list.scrollToPosition(0)
    }

    // ---------------------------------------------------------------- header and lines

    private fun buildHead() {
        head.removeAllViews()
        headBox.isChecked = shown.isNotEmpty() && shown.all { it.key in ticked }
        headBox.contentDescription = tr("Select all")
        head.addView(headBox, LayoutParams(dp(48), -1))
        fun cell(label: String, down: TableSort, up: TableSort) = context.text(13f, bold = true).apply {
            text = label + when (query.sort) { down -> "  ↓"; up -> "  ↑"; else -> "" }
            gravity = Gravity.CENTER_VERTICAL; background = context.selectable(); isClickable = true; isFocusable = true
            setOnClickListener { sortBy(if (query.sort == down && up != down) up else down) }
        }
        head.addView(cell(tr("Title"), TableSort.TITLE, TableSort.TITLE), LayoutParams(0, -1, 1f))
        if (wide) columns.forEach { head.addView(cell(it.label, it.down, it.up), LayoutParams(dp(it.width), -1)) }
    }

    private fun box() = AppCompatCheckBox(context).apply {
        buttonTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(context.col(R.color.accent), context.col(R.color.muted)))
        gravity = Gravity.CENTER; setPadding(dp(8), 0, 0, 0)
    }

    private inner class Line(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        val tick = box()
        val frame = FrameLayout(context).apply { background = rounded(context.col(R.color.card), dp(6)); clipToOutline = true }
        val thumb = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val badge = context.text(11f, Color.WHITE, bold = true).apply { setPadding(dp(3), 0, dp(3), 0); background = rounded(0xcc000000.toInt(), dp(3)) }
        val saved = ImageView(context).apply { setImageDrawable(context.tinted(R.drawable.ic_download_done, Color.WHITE)); background = rounded(0xcc000000.toInt(), dp(3)); setPadding(dp(2), dp(2), dp(2), dp(2)) }
        val title = context.text(14f, lines = 2)
        val sub = context.text(12f, context.col(R.color.muted), lines = 2)
        val cells = columns.map { context.text(13f, context.col(R.color.muted), lines = 2) }

        init {
            root.gravity = Gravity.CENTER_VERTICAL; root.setPadding(dp(4), dp(5), dp(12), dp(5))
            root.background = context.selectable(); root.isFocusable = true
            root.layoutParams = RecyclerView.LayoutParams(-1, -2)
            frame.addView(thumb, FrameLayout.LayoutParams(-1, -1))
            frame.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(3), dp(3)) })
            frame.addView(saved, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.START or Gravity.TOP).apply { setMargins(dp(3), dp(3), 0, 0) })
            root.addView(tick, LayoutParams(dp(48), dp(48)))
            root.addView(frame, LayoutParams(dp(96), dp(54)).apply { marginEnd = dp(10) })
            val words = LinearLayout(context).apply { orientation = VERTICAL; addView(title); addView(sub) }
            root.addView(words, LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            cells.forEachIndexed { i, c -> root.addView(c, LayoutParams(dp(columns[i].width), -2)) }
        }

        fun bind(r: TableRow) {
            val v = r.item
            tick.isChecked = r.key in ticked; tick.contentDescription = v.title
            tick.setOnClickListener { toggle(r.key) }
            thumb.load(v.thumb)
            saved.visibility = if (r.saved) VISIBLE else GONE
            badge.visibility = if (!wide && v.durationSec > 0) VISIBLE else GONE
            badge.text = fmtDuration(v.durationSec)
            title.text = v.title
            val details = if (wide) "" else columns.filter { it.down != TableSort.LONGEST }.map { it.value(r) }.filter { it.isNotEmpty() }.joinToString(" · ")
            sub.text = r.status ?: details
            sub.visibility = if (sub.text.isEmpty()) GONE else VISIBLE
            cells.forEachIndexed { i, c -> c.visibility = if (wide) VISIBLE else GONE; c.text = columns[i].value(r) }
            root.setOnClickListener { open(r, shown) }
            root.setOnLongClickListener { menu(v); true }
        }
    }

    private inner class Lines : RecyclerView.Adapter<Line>() {
        init { setHasStableIds(true) }
        override fun getItemCount() = shown.size
        override fun getItemId(i: Int) = shown[i].key.hashCode().toLong()
        override fun onCreateViewHolder(p: ViewGroup, type: Int) = Line(LinearLayout(context))
        override fun onBindViewHolder(h: Line, i: Int) = h.bind(shown[i])
    }

    private companion object { const val FIRST_YEAR = 2005 }   // YouTube's first
}
