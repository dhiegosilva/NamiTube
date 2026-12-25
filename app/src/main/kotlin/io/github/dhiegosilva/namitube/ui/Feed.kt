package io.github.dhiegosilva.namitube.ui

import io.github.dhiegosilva.namitube.tr

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import coil3.request.transformations
import coil3.request.placeholder
import coil3.request.error
import coil3.transform.CircleCropTransformation
import io.github.dhiegosilva.namitube.R
import io.github.dhiegosilva.namitube.yt.Channel
import io.github.dhiegosilva.namitube.yt.VideoItem

// ------------------------------------------------------------------ small helpers

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun View.dp(v: Int) = context.dp(v)
/** A filled shape in the theme's style: its corners, and for cards its frame or raised edges. */
fun rounded(color: Int, radius: Int): Drawable = Themes.cur.let { t -> t.shape(color, radius, color == t.colors[R.color.card] || color == t.colors[R.color.card_focus]) }
/** [res] (a classic R.drawable.ic_…) as the icon pack in use draws it, in [color]. */
fun Context.tinted(res: Int, color: Int = iconCol()): Drawable = getDrawable(Icons.res(res))!!.mutate().apply { setTint(color) }
fun Context.selectable(): Drawable? = TypedValue().let { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true); getDrawable(it.resourceId) }
// AppCompatTextView: draws emoji newer than the system font (Android 10 knows Unicode 12) with emoji2, font from Play services
fun Context.text(size: Float, color: Int = col(R.color.text), bold: Boolean = false, lines: Int = 1) = androidx.appcompat.widget.AppCompatTextView(this).apply {
    textSize = size; setTextColor(color); maxLines = lines; ellipsize = TextUtils.TruncateAt.END; typeface = if (bold) Themes.bold else Themes.regular
}
fun fmtDuration(s: Long) = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)

/** Card shapes: 16:9 videos, 9:16 Shorts, square songs. */
enum class Shape(val ratio: Float, val shelfDp: Int) { WIDE(9f / 16f, 272), TALL(16f / 9f, 150), SQUARE(1f, 176) }

/** The grey shapes of a [Row.Placeholder], sized like the cards and song rows they stand for, gently pulsing. */
class SkeletonView(c: Context) : View(c) {
    var kind = Row.Placeholder.Kind.WIDE; set(v) { field = v; requestLayout(); invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.col(R.color.card) }
    private val pulse = android.animation.ObjectAnimator.ofFloat(this, "alpha", 1f, 0.45f).apply { duration = 800; repeatCount = -1; repeatMode = android.animation.ValueAnimator.REVERSE }
    private val songs = 8

    private fun sp(v: Float) = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    private val cardWidth get() = context.dp(when (kind) { Row.Placeholder.Kind.WIDE -> Shape.WIDE.shelfDp; Row.Placeholder.Kind.TALL -> Shape.TALL.shelfDp; Row.Placeholder.Kind.SQUARE -> Shape.SQUARE.shelfDp; else -> 160 })
    private val ratio get() = when (kind) { Row.Placeholder.Kind.WIDE -> Shape.WIDE.ratio; Row.Placeholder.Kind.TALL -> Shape.TALL.ratio; else -> 1f }

    override fun onMeasure(w: Int, h: Int) {
        val height = if (kind == Row.Placeholder.Kind.SONGS) songs * context.dp(64)
            else context.dp(8 + 8 + 2 + 10) + ((cardWidth - context.dp(16)) * ratio + sp(15f) * 2.6f + sp(12.5f) * 1.35f).toInt()
        setMeasuredDimension(MeasureSpec.getSize(w), height)
    }

    override fun onDraw(c: Canvas) {
        fun box(x: Float, y: Float, w: Float, h: Float, r: Int) = c.drawRoundRect(x, y, x + w, y + h, context.dp(r).toFloat(), context.dp(r).toFloat(), paint)
        fun line(x: Float, y: Float, w: Float, size: Float) = box(x, y, w, size * 0.8f, 4)
        if (kind == Row.Placeholder.Kind.SONGS) {
            repeat(songs) { k ->
                val y = context.dp(64 * k + 6).toFloat(); val x = context.dp(84).toFloat()
                box(context.dp(16).toFloat(), y, context.dp(52).toFloat(), context.dp(52).toFloat(), 12)
                line(x, y + context.dp(10), (width - x) * 0.6f, sp(16f)); line(x, y + context.dp(32), (width - x) * 0.35f, sp(13f))
            }
            return
        }
        val inner = (cardWidth - context.dp(16)).toFloat()
        var x = context.dp(16).toFloat()
        while (x < width) {
            val top = context.dp(8).toFloat(); val under = top + inner * ratio + context.dp(8)
            box(x, top, inner, inner * ratio, 16)
            line(x, under + sp(15f) * 0.2f, inner * 0.85f, sp(15f)); line(x, under + sp(15f) * 1.5f, inner * 0.55f, sp(15f))
            line(x, under + sp(15f) * 2.6f + context.dp(2), inner * 0.4f, sp(12.5f))
            x += cardWidth
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); pulse.start() }
    override fun onDetachedFromWindow() { pulse.cancel(); super.onDetachedFromWindow() }
}

/** A box with a fixed aspect ratio, so thumbnails need no size guessing. */
/** Height = width x [ratio]; with [fit] it also shrinks to the available height (artwork in a short or split-screen window). */
class RatioBox(c: Context, private val ratio: Float, private val fit: Boolean = false) : FrameLayout(c) {
    override fun onMeasure(w: Int, h: Int) {
        var width = MeasureSpec.getSize(w); var height = (width * ratio).toInt()
        if (fit && MeasureSpec.getMode(h) != MeasureSpec.UNSPECIFIED && height > MeasureSpec.getSize(h)) { height = MeasureSpec.getSize(h); width = (height / ratio).toInt() }
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }
}

/** The thin "already watched" line under a thumbnail, in the accent colour. */
class WatchedBar(c: Context) : View(c) {
    var fraction = 0f; set(v) { field = v; visibility = if (v > 0f) VISIBLE else GONE; invalidate() }
    private val back = Paint().apply { color = 0x66ffffff }
    private val front = Paint().apply { color = c.col(R.color.accent) }
    override fun onDraw(c: Canvas) { c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), back); c.drawRect(0f, 0f, width * fraction, height.toFloat(), front) }
}

/** A rounded progress line, as under the mini player. */
class ProgressLine(c: Context) : View(c) {
    var fraction = 0f; set(v) { if (field != v) { field = v; invalidate() } }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.col(R.color.accent) }
    override fun onDraw(c: Canvas) { if (fraction > 0f) c.drawRoundRect(0f, 0f, width * fraction, height.toFloat(), height / 2f, height / 2f, paint) }
}

// ------------------------------------------------------------------ rows of a screen

sealed class Row {
    class Header(val title: String, val action: String? = null, val onAction: (() -> Unit)? = null) : Row()
    class Shelf(val items: List<VideoItem>, val portrait: Boolean = false, val square: Boolean = false) : Row() {
        val shape get() = if (portrait) Shape.TALL else if (square) Shape.SQUARE else Shape.WIDE
    }
    /** A song as a list row: square thumbnail, title, artist and duration (or [sub]). */
    class Song(val item: VideoItem, val sub: String? = null) : Row()
    class Video(val item: VideoItem) : Row()
    class Chips(val channels: List<Channel>, val onPick: (Channel) -> Unit) : Row()
    class Message(val text: String, val button: String? = null, val onButton: (() -> Unit)? = null) : Row()
    class Link(val title: String, val subtitle: String? = null, val icon: Int = 0, val image: String? = null, val chevron: Boolean = true,
               val onLong: (() -> Unit)? = null, val square: Boolean = false, val onClick: (() -> Unit)? = null) : Row()
    class Toggle(val title: String, val subtitle: String?, val on: Boolean, val icon: Int = 0, val onChange: (Boolean) -> Unit) : Row()
    class Account(val name: String?, val image: String?, val subtitle: String, val button: String, val onButton: () -> Unit) : Row()
    data object Loading : Row()
    /** Grey shapes of the size of a row that is still loading, so the page doesn't move when it arrives. */
    class Placeholder(val kind: Kind) : Row() { enum class Kind { WIDE, TALL, SQUARE, CARDS, SONGS } }
    /** A row of pill buttons (Play all, Shuffle, Download …). */
    class Actions(val buttons: List<Pair<String, () -> Unit>>, val rate: Rate? = null) : Row()
    /** The like and dislike buttons at the start of the watch page's actions: [status] 0 none, 1 liked, 2 disliked. */
    class Rate(val likes: String, val dislikes: String, val status: Int, val onLike: () -> Unit, val onDislike: () -> Unit)
    /** A horizontal shelf of square collection cards (playlists, mixes, radios), each played as a whole. */
    class Cards(val items: List<Card>) : Row()
    /** The watch page under the video: title, views and date (a tap shows the description), the channel. */
    class VideoHead(val title: String, val info: String, val description: String, val channel: String, val channelThumb: String?, val channelSub: String,
                    val onChannel: (() -> Unit)?, val subscribe: Subscribe? = null) : Row()
    /** The Subscribe / Subscribed button of a channel: [on] = subscribed, [onToggle] subscribes or (after a question) unsubscribes. */
    class Subscribe(val on: Boolean, val onToggle: () -> Unit)
    /** The top of a channel page: banner, picture, name, subscribers, the start of its description. */
    class ChannelHead(val title: String, val thumb: String?, val banner: String?, val sub: String, val description: String, val subscribe: Subscribe? = null) : Row()
    /** The tabs of a channel page (Videos, Shorts, Live, Playlists, About): [tabs] are id to label, the one with id [selected] is filled. */
    class TabBar(val tabs: List<Pair<String, String>>, val selected: String, val onPick: (String) -> Unit) : Row()
    /** An icon pack to choose, shown with a few of its icons. */
    class IconPack(val title: String, val subtitle: String, val pack: String, val selected: Boolean, val onClick: () -> Unit) : Row()
}

class Card(val title: String, val sub: String, val thumb: String?, val icon: Int, val onClick: () -> Unit)

interface FeedHost {
    /** [list] = the shelf or list the video was tapped in (the queue in music mode). */
    fun open(v: VideoItem, list: List<VideoItem>, song: Boolean = false)
    fun downloaded(id: String): Boolean
    fun actions(v: VideoItem)
    fun progress(id: String): Float
}

/** One adapter for every screen: video grids span one column, everything else the full width. */
class FeedAdapter(private val host: FeedHost) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var rows: List<Row> = emptyList(); private set
    fun set(l: List<Row>) { rows = l; notifyDataSetChanged() }
    /** Drops the rows of video [id] (taken out of the playlist shown). */
    fun remove(id: String) { set(rows.filterNot { (it as? Row.Video)?.item?.id == id || (it as? Row.Song)?.item?.id == id }) }
    fun add(l: List<Row>) { val s = rows.size; rows = rows + l; notifyItemRangeInserted(s, l.size) }
    fun fullWidth(i: Int) = rows.getOrNull(i) !is Row.Video
    private fun queueAt(i: Int): List<VideoItem> = when (rows.getOrNull(i)) {
        is Row.Song -> rows.filterIsInstance<Row.Song>().map { it.item }
        else -> rows.filterIsInstance<Row.Video>().map { it.item }
    }

    private val shelfPool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 24); setMaxRecycledViews(1, 16); setMaxRecycledViews(2, 20) }

    override fun getItemCount() = rows.size
    override fun getItemViewType(i: Int) = when (rows[i]) {
        is Row.Header -> 0; is Row.Shelf -> 1; is Row.Video -> 2; is Row.Chips -> 3; is Row.Message -> 4
        is Row.Link -> 5; is Row.Toggle -> 6; is Row.Account -> 7; Row.Loading -> 8; is Row.Placeholder -> 16; is Row.Song -> 9; is Row.Actions -> 10; is Row.Cards -> 11
        is Row.VideoHead -> 12; is Row.ChannelHead -> 13; is Row.TabBar -> 14; is Row.IconPack -> 15
    }

    private class Holder(v: View, val bind: (Row) -> Unit) : RecyclerView.ViewHolder(v)

    override fun onCreateViewHolder(p: ViewGroup, type: Int): RecyclerView.ViewHolder {
        val c = p.context
        val full = RecyclerView.LayoutParams(-1, -2)
        return when (type) {
            0 -> {
                val box = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(18), dp(8), dp(6)); layoutParams = full }
                val t = c.text(19f, bold = true); val a = c.text(14f, c.col(R.color.link)).apply { setPadding(dp(12), dp(6), dp(12), dp(6)); background = c.selectable() }
                box.addView(t, LinearLayout.LayoutParams(0, -2, 1f)); box.addView(a)
                Holder(box) { r -> r as Row.Header; t.text = r.title; a.text = r.action; a.visibility = if (r.action != null) View.VISIBLE else View.GONE; a.setOnClickListener { r.onAction?.invoke() } }
            }
            1 -> {
                val rv = RecyclerView(c).apply {
                    layoutParams = full; layoutManager = LinearLayoutManager(c, LinearLayoutManager.HORIZONTAL, false).apply { recycleChildrenOnDetach = true }
                    setRecycledViewPool(shelfPool); itemAnimator = null; clipToPadding = false; setPadding(dp(8), 0, dp(8), 0)
                }
                val ad = CardAdapter(host); rv.adapter = ad
                Holder(rv) { r -> r as Row.Shelf; ad.set(r.items, r.shape); rv.scrollToPosition(0) }
            }
            2 -> { val card = VideoCard(c, null); card.root.layoutParams = RecyclerView.LayoutParams(-1, -2); lateinit var h: Holder; h = Holder(card.root) { r -> card.bind((r as Row.Video).item, host) { queueAt(h.bindingAdapterPosition) } }; h }
            11 -> {
                val rv = RecyclerView(c).apply { layoutParams = full; layoutManager = LinearLayoutManager(c, LinearLayoutManager.HORIZONTAL, false); itemAnimator = null; clipToPadding = false; setPadding(dp(8), 0, dp(8), 0) }
                val ad = CollectionAdapter(); rv.adapter = ad
                Holder(rv) { r -> ad.set((r as Row.Cards).items); rv.scrollToPosition(0) }
            }
            10 -> {
                val sv = android.widget.HorizontalScrollView(c).apply { layoutParams = full; isHorizontalScrollBarEnabled = false }
                val box = LinearLayout(c).apply { setPadding(dp(12), dp(10), dp(12), dp(4)) }; sv.addView(box)
                Holder(sv) { r -> r as Row.Actions; box.removeAllViews()
                    r.rate?.let { rt ->
                        val g = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; background = chipShape(c, null) }
                        fun seg(icon: Int, label: String, on: Boolean, desc: String, click: () -> Unit) = LinearLayout(c).apply {
                            gravity = Gravity.CENTER_VERTICAL; setPadding(c.dp(16), 0, c.dp(16), 0); foreground = c.selectable(); isClickable = true; isFocusable = true; contentDescription = desc
                            val ink = c.col(if (on) R.color.accent else R.color.text)
                            addView(ImageView(c).apply { setImageDrawable(c.tinted(icon, ink)) }, LinearLayout.LayoutParams(c.dp(20), c.dp(20)))
                            if (label.isNotEmpty()) addView(c.text(14f, ink, bold = on).apply { text = label; setPadding(c.dp(8), 0, 0, 0) })
                            setOnClickListener { click() }
                        }
                        g.addView(seg(R.drawable.ic_like, rt.likes, rt.status == 1, tr("Like"), rt.onLike), LinearLayout.LayoutParams(-2, -1))
                        g.addView(View(c).apply { setBackgroundColor(c.col(R.color.divider)) }, LinearLayout.LayoutParams(c.dp(1), c.dp(22)))
                        g.addView(seg(R.drawable.ic_dislike, rt.dislikes, rt.status == 2, tr("Dislike"), rt.onDislike), LinearLayout.LayoutParams(-2, -1))
                        box.addView(g, LinearLayout.LayoutParams(-2, c.dp(40)).apply { rightMargin = c.dp(10) })
                    }
                    r.buttons.forEachIndexed { k, (label, f) -> box.addView(pill(c, label, outline = k > 0 || r.rate != null).apply { setOnClickListener { f() } }, LinearLayout.LayoutParams(-2, c.dp(40)).apply { rightMargin = c.dp(10) }) }
                }
            }
            14 -> {
                val sv = android.widget.HorizontalScrollView(c).apply { layoutParams = full; isHorizontalScrollBarEnabled = false }
                val box = LinearLayout(c).apply { setPadding(dp(12), dp(10), dp(12), dp(4)) }; sv.addView(box)
                Holder(sv) { r -> r as Row.TabBar; box.removeAllViews()
                    r.tabs.forEach { (id, label) -> box.addView(pill(c, label, outline = id != r.selected).apply { setOnClickListener { r.onPick(id) } }, LinearLayout.LayoutParams(-2, c.dp(40)).apply { rightMargin = c.dp(10) }) }
                }
            }
            15 -> {
                val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)); foreground = c.selectable(); isClickable = true; isFocusable = true }
                val holder = FrameLayout(c).apply { layoutParams = full; setPadding(dp(4), dp(5), dp(4), dp(5)); addView(box) }
                val head = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
                val words = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                val t = c.text(16.5f, bold = true); val s = c.text(13f, c.col(R.color.muted))
                words.addView(t); words.addView(s); head.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
                val mark = ImageView(c); head.addView(mark, LinearLayout.LayoutParams(c.dp(24), c.dp(24)))
                val icons = LinearLayout(c).apply { setPadding(0, dp(12), 0, 0) }
                val sample = listOf(R.drawable.ic_home, R.drawable.ic_search, R.drawable.ic_play, R.drawable.ic_download, R.drawable.ic_playlist, R.drawable.ic_like, R.drawable.ic_settings)
                val previews = sample.map { ImageView(c).also { v -> icons.addView(v, LinearLayout.LayoutParams(0, c.dp(26), 1f)) } }
                box.addView(head); box.addView(icons, LinearLayout.LayoutParams(-1, -2))
                Holder(holder) { r -> r as Row.IconPack
                    t.text = r.title; s.text = r.subtitle
                    box.background = if (r.selected) Menus.soft(c, c.dp(20)) else rounded(c.col(R.color.card), c.dp(20))
                    mark.setImageDrawable(if (r.selected) c.tinted(R.drawable.ic_check, c.col(R.color.accent)) else null)
                    previews.forEachIndexed { k, v -> v.setImageDrawable(c.getDrawable(Icons.res(sample[k], r.pack))!!.mutate().apply { setTint(c.col(if (r.selected) R.color.accent else R.color.text)) }) }
                    box.setOnClickListener { r.onClick() }
                }
            }
            9 -> {
                val box = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(6), dp(12), dp(6)); layoutParams = full; background = c.selectable() }
                val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rounded(c.col(R.color.card), c.dp(12)); clipToOutline = true }
                box.addView(img, LinearLayout.LayoutParams(c.dp(52), c.dp(52)).apply { rightMargin = c.dp(16) })
                val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                val t = c.text(16f); val s = c.text(13f, c.col(R.color.muted))
                col.addView(t); col.addView(s); box.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                val mark = ImageView(c).apply { setImageDrawable(c.tinted(R.drawable.ic_download_done, c.col(R.color.muted))) }; box.addView(mark, LinearLayout.LayoutParams(c.dp(20), c.dp(20)))
                lateinit var h: Holder
                h = Holder(box) { r -> r as Row.Song; val v = r.item
                    img.load(v.thumb); t.text = v.title
                    s.text = r.sub ?: listOf(v.channel, if (v.durationSec > 0) fmtDuration(v.durationSec) else "").filter { it.isNotEmpty() }.joinToString(" · ")
                    mark.visibility = if (host.downloaded(v.id)) View.VISIBLE else View.GONE
                    box.setOnClickListener { host.open(v, queueAt(h.bindingAdapterPosition), true) }
                    box.setOnLongClickListener { host.actions(v); true }
                }
                h
            }
            3 -> {
                val rv = RecyclerView(c).apply { layoutParams = full; layoutManager = LinearLayoutManager(c, LinearLayoutManager.HORIZONTAL, false); itemAnimator = null; clipToPadding = false; setPadding(dp(8), dp(8), dp(8), dp(4)) }
                val ad = ChipAdapter(); rv.adapter = ad
                Holder(rv) { r -> ad.set(r as Row.Chips) }
            }
            4 -> {
                val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), dp(28), dp(24), dp(28)); layoutParams = full }
                val t = c.text(16f, c.col(R.color.muted), lines = 6).apply { gravity = Gravity.CENTER }
                val b = pill(c, "")
                box.addView(t); box.addView(b, LinearLayout.LayoutParams(-2, c.dp(44)).apply { topMargin = c.dp(16) })
                Holder(box) { r -> r as Row.Message; t.text = r.text; b.text = r.button; b.visibility = if (r.button != null) View.VISIBLE else View.GONE; b.setOnClickListener { r.onButton?.invoke() } }
            }
            5 -> {
                val box = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(64); setPadding(dp(20), dp(8), dp(12), dp(8)); layoutParams = full; background = c.selectable() }
                val ic = ImageView(c); box.addView(ic, LinearLayout.LayoutParams(c.dp(24), c.dp(24)).apply { rightMargin = c.dp(24) })
                val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                val t = c.text(16.5f); val s = c.text(13f, c.col(R.color.muted), lines = 3)
                col.addView(t); col.addView(s); box.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                val chev = ImageView(c).apply { setImageDrawable(c.tinted(R.drawable.ic_chevron, c.col(R.color.muted))) }; box.addView(chev, LinearLayout.LayoutParams(c.dp(24), c.dp(24)))
                Holder(box) { r -> r as Row.Link
                    t.text = r.title; s.text = r.subtitle; s.visibility = if (r.subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
                    chev.visibility = if (r.chevron && r.onClick != null) View.VISIBLE else View.GONE
                    val big = r.image != null
                    ic.layoutParams = (ic.layoutParams as LinearLayout.LayoutParams).apply { width = c.dp(if (r.square) 56 else if (big) 40 else 24); height = width; rightMargin = c.dp(if (big) 16 else 24) }
                    ic.scaleType = if (r.square) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
                    when {
                        r.square -> { ic.load(r.image) { transformations(coil3.transform.RoundedCornersTransformation(c.dp(8).toFloat())); placeholder(c.tinted(R.drawable.ic_star, c.col(R.color.muted))) } }
                        big -> ic.load(r.image) { transformations(CircleCropTransformation()); placeholder(c.tinted(R.drawable.ic_account, c.col(R.color.muted))) }
                        r.icon != 0 -> ic.setImageDrawable(c.tinted(r.icon))
                        else -> ic.setImageDrawable(null)
                    }
                    ic.visibility = if (big || r.icon != 0) View.VISIBLE else View.GONE
                    box.isClickable = r.onClick != null; box.setOnClickListener(r.onClick?.let { f -> View.OnClickListener { f() } })
                    box.setOnLongClickListener(r.onLong?.let { f -> View.OnLongClickListener { f(); true } })
                }
            }
            6 -> {
                val box = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(64); setPadding(dp(20), dp(8), dp(16), dp(8)); layoutParams = full; background = c.selectable() }
                val ic = ImageView(c); box.addView(ic, LinearLayout.LayoutParams(c.dp(24), c.dp(24)).apply { rightMargin = c.dp(24) })
                val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                val t = c.text(16.5f); val s = c.text(13f, c.col(R.color.muted), lines = 3)
                col.addView(t); col.addView(s); box.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                val sw = Themes.toggle(c); box.addView(sw)
                Holder(box) { r -> r as Row.Toggle
                    ic.setImageDrawable(if (r.icon != 0) c.tinted(r.icon) else null); ic.visibility = if (r.icon != 0) View.VISIBLE else View.GONE
                    t.text = r.title; s.text = r.subtitle; s.visibility = if (r.subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
                    sw.isChecked = r.on; box.setOnClickListener { sw.isChecked = !sw.isChecked; r.onChange(sw.isChecked) }
                }
            }
            7 -> {
                val box = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(12)); layoutParams = full }
                val av = ImageView(c); box.addView(av, LinearLayout.LayoutParams(c.dp(64), c.dp(64)).apply { rightMargin = c.dp(18) })
                val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                val n = c.text(21f, bold = true, lines = 2).apply { androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 13, 21, 1, android.util.TypedValue.COMPLEX_UNIT_SP) }   // shrinks until the whole name fits
                val s = c.text(13.5f, c.col(R.color.muted), lines = 3)
                col.addView(n, LinearLayout.LayoutParams(-1, -2)); col.addView(s); box.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                val b = pill(c, "", outline = true); col.addView(b, LinearLayout.LayoutParams(-2, c.dp(42)).apply { topMargin = c.dp(10) })   // under the text, so a long name gets the full width
                Holder(box) { r -> r as Row.Account
                    val ph = c.tinted(R.drawable.ic_account, c.col(R.color.muted))
                    if (r.image != null) av.load(r.image) { transformations(CircleCropTransformation()); placeholder(ph); error(ph) } else av.setImageDrawable(ph)
                    n.text = r.name ?: tr("Not signed in"); s.text = r.subtitle; b.text = r.button; b.setOnClickListener { r.onButton() }
                }
            }
            12 -> {
                val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(4)); layoutParams = full }
                val top = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; background = c.selectable(); isClickable = true }
                val t = c.text(18f, bold = true, lines = 3).apply { setLineSpacing(0f, 1.08f) }
                val info = c.text(13f, c.col(R.color.muted), lines = 2).apply { setPadding(0, dp(6), 0, 0) }
                top.addView(t); top.addView(info); box.addView(top)
                val desc = c.text(14f, lines = 400).apply { setPadding(0, dp(10), 0, dp(4)); visibility = View.GONE; autoLinkMask = android.text.util.Linkify.WEB_URLS; setLinkTextColor(c.col(R.color.link)) }
                box.addView(desc)
                val ch = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(14), 0, dp(6)); background = c.selectable() }
                val av = ImageView(c); ch.addView(av, LinearLayout.LayoutParams(c.dp(40), c.dp(40)).apply { rightMargin = c.dp(12) })
                val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                val name = c.text(15.5f, bold = true); val subs = c.text(12.5f, c.col(R.color.muted))
                col.addView(name); col.addView(subs); ch.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                val subBtn = pill(c, "").apply { textSize = 13.5f; setPadding(c.dp(16), 0, c.dp(16), 0) }
                ch.addView(subBtn, LinearLayout.LayoutParams(-2, c.dp(36)).apply { rightMargin = c.dp(4) })
                val chev = ImageView(c).apply { setImageDrawable(c.tinted(R.drawable.ic_chevron, c.col(R.color.muted))) }; ch.addView(chev, LinearLayout.LayoutParams(c.dp(24), c.dp(24)))
                box.addView(ch, LinearLayout.LayoutParams(-1, -2))
                Holder(box) { r -> r as Row.VideoHead
                    t.text = r.title
                    val more = r.description.isNotBlank()
                    info.text = listOf(r.info, if (more) tr("…more") else "").filter { it.isNotEmpty() }.joinToString("  ")
                    desc.text = r.description; desc.visibility = View.GONE
                    top.setOnClickListener { if (more) { val open = desc.visibility != View.VISIBLE; desc.visibility = if (open) View.VISIBLE else View.GONE
                        info.text = listOf(r.info, if (open) tr("Show less") else tr("…more")).filter { it.isNotEmpty() }.joinToString("  ") } }
                    val ph = c.tinted(R.drawable.ic_account, c.col(R.color.muted))
                    if (r.channelThumb != null) av.load(r.channelThumb) { transformations(CircleCropTransformation()); placeholder(ph); error(ph) } else av.setImageDrawable(ph)
                    name.text = r.channel; subs.text = r.channelSub; subs.visibility = if (r.channelSub.isEmpty()) View.GONE else View.VISIBLE
                    ch.visibility = if (r.channel.isEmpty()) View.GONE else View.VISIBLE
                    chev.visibility = if (r.onChannel != null) View.VISIBLE else View.GONE
                    bindSubscribe(c, subBtn, r.subscribe)
                    ch.setOnClickListener(r.onChannel?.let { f -> View.OnClickListener { f() } }); ch.isClickable = r.onChannel != null
                }
            }
            13 -> {
                val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; layoutParams = full }
                val banner = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                val bframe = RatioBox(c, 1f / 5.5f).apply { addView(banner, FrameLayout.LayoutParams(-1, -1)) }
                box.addView(bframe, LinearLayout.LayoutParams(-1, -2).apply { setMargins(c.dp(12), c.dp(8), c.dp(12), 0) })
                bframe.background = rounded(c.col(R.color.card), c.dp(12)); bframe.clipToOutline = true
                val row = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(4)) }
                val av = ImageView(c); row.addView(av, LinearLayout.LayoutParams(c.dp(72), c.dp(72)).apply { rightMargin = c.dp(16) })
                val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                val n = c.text(21f, bold = true, lines = 2); val s2 = c.text(13.5f, c.col(R.color.muted))
                col.addView(n); col.addView(s2); row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                val subBtn = pill(c, "").apply { textSize = 13.5f; setPadding(c.dp(16), 0, c.dp(16), 0) }
                row.addView(subBtn, LinearLayout.LayoutParams(-2, c.dp(36)).apply { leftMargin = c.dp(8) })
                box.addView(row)
                val d = c.text(13.5f, c.col(R.color.muted), lines = 2).apply { setPadding(dp(16), dp(4), dp(16), 0); background = c.selectable() }
                box.addView(d)
                Holder(box) { r -> r as Row.ChannelHead
                    bframe.visibility = if (r.banner != null) View.VISIBLE else View.GONE; r.banner?.let { banner.load(it) }
                    val ph = c.tinted(R.drawable.ic_account, c.col(R.color.muted))
                    if (r.thumb != null) av.load(r.thumb) { transformations(CircleCropTransformation()); placeholder(ph); error(ph) } else av.setImageDrawable(ph)
                    bindSubscribe(c, subBtn, r.subscribe)
                    n.text = r.title; s2.text = r.sub; s2.visibility = if (r.sub.isEmpty()) View.GONE else View.VISIBLE
                    d.text = r.description; d.visibility = if (r.description.isBlank()) View.GONE else View.VISIBLE; d.maxLines = 2
                    d.setOnClickListener { d.maxLines = if (d.maxLines == 2) 60 else 2 }
                }
            }
            16 -> {
                val v = SkeletonView(c).apply { layoutParams = full }
                Holder(v) { r -> v.kind = (r as Row.Placeholder).kind }
            }
            else -> {
                val box = FrameLayout(c).apply { layoutParams = full; setPadding(0, dp(40), 0, dp(40)) }
                box.addView(ProgressBar(c).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(c.col(R.color.accent)) }, FrameLayout.LayoutParams(c.dp(40), c.dp(40), Gravity.CENTER))
                Holder(box) { }
            }
        }
    }

    override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) = (h as Holder).bind(rows[i])

    companion object {
        fun pill(c: Context, label: String, outline: Boolean = false) = androidx.appcompat.widget.AppCompatTextView(c).apply {
            typeface = Themes.bold
            text = label; textSize = 15f; gravity = Gravity.CENTER; setPadding(c.dp(20), 0, c.dp(20), 0); typeface = Themes.bold
            style(c, this, outline)
            foreground = c.selectable(); isClickable = true; isFocusable = true
        }

        /** Buttons and chips: a rectangle with 12 dp corners, the same shape whether filled or outlined, whatever the theme's own corners (like YouTube). */
        fun chipShape(c: Context, fill: Int?): Drawable = GradientDrawable().apply {
            cornerRadius = c.dp(12).toFloat()
            if (fill != null) setColor(fill) else setStroke(c.dp(1), c.col(R.color.divider))
        }

        private fun style(c: Context, v: TextView, outline: Boolean) {
            if (outline) { v.setTextColor(c.col(R.color.link)); v.background = chipShape(c, null) }
            else { v.setTextColor(Themes.selectedInk(c)); v.background = chipShape(c, c.col(R.color.accent)) }
        }

        /** The Subscribe pill of a channel: filled to subscribe, outlined ("Subscribed") when already subscribed; hidden without a [s]. */
        fun bindSubscribe(c: Context, v: TextView, s: Row.Subscribe?) {
            v.visibility = if (s == null) View.GONE else View.VISIBLE
            if (s == null) return
            v.text = if (s.on) tr("Subscribed") else tr("Subscribe"); style(c, v, outline = s.on)
            v.setOnClickListener { s.onToggle() }
        }
    }
}

/**
 * Lines of settings and lists that belong together sit on one rounded card. A run of [Row.Link] and [Row.Toggle] rows is one card;
 * headers and everything else part them.
 */
class CardGroups(context: Context, private val ad: FeedAdapter) : RecyclerView.ItemDecoration() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.col(R.color.card) }
    private val radius = context.dp(22) * Themes.cur.corner
    private val path = android.graphics.Path()
    private val box = android.graphics.RectF()
    private fun grouped(i: Int) = ad.rows.getOrNull(i).let { it is Row.Link || it is Row.Toggle }

    override fun getItemOffsets(out: android.graphics.Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val i = parent.getChildAdapterPosition(view)
        if (!grouped(i)) return
        if (i == 0 || !grouped(i - 1)) out.top = view.dp(4)
        if (!grouped(i + 1)) out.bottom = view.dp(8)
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        for (k in 0 until parent.childCount) {
            val v = parent.getChildAt(k)
            val i = parent.getChildAdapterPosition(v)
            if (!grouped(i)) continue
            val top = if (i == 0 || !grouped(i - 1)) radius else 0f
            val bottom = if (!grouped(i + 1)) radius else 0f
            box.set(v.left + v.dp(4).toFloat(), v.top + v.translationY, v.right - v.dp(4).toFloat(), v.bottom + v.translationY)
            path.reset(); path.addRoundRect(box, floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom), android.graphics.Path.Direction.CW)
            c.drawPath(path, paint)
        }
    }
}

/** A video: 16:9 thumbnail with duration or LIVE badge and the watched line, two-line title, channel and info. */
class VideoCard(c: Context, widthPx: Int?, private val shape: Shape = Shape.WIDE) {
    private val portrait = shape == Shape.TALL
    val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(10)); foreground = c.selectable(); isClickable = true; isFocusable = true }
    private val frame = RatioBox(c, shape.ratio).apply { background = rounded(c.col(R.color.card), c.dp(16)); clipToOutline = true }
    private val thumb = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val badge = c.text(12f, Color.WHITE, bold = true).apply { setPadding(dp(5), dp(1), dp(5), dp(1)) }
    private val bar = WatchedBar(c)
    private val saved = ImageView(c).apply { setImageDrawable(c.tinted(R.drawable.ic_download_done, Color.WHITE)); background = rounded(0xcc000000.toInt(), c.dp(4)); setPadding(dp(3), dp(3), dp(3), dp(3)) }
    private val title = c.text(15f, bold = false, lines = 2).apply { setPadding(dp(2), dp(8), dp(2), 0); setLineSpacing(0f, 1.05f) }
    private val meta = c.text(12.5f, c.col(R.color.muted), lines = 2).apply { setPadding(dp(2), dp(2), dp(2), 0) }

    init {
        if (widthPx != null) root.layoutParams = RecyclerView.LayoutParams(widthPx, -2)
        frame.addView(thumb, FrameLayout.LayoutParams(-1, -1))
        frame.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, c.dp(6), c.dp(8)) })
        frame.addView(bar, FrameLayout.LayoutParams(-1, c.dp(4), Gravity.BOTTOM))
        frame.addView(saved, FrameLayout.LayoutParams(c.dp(22), c.dp(22), Gravity.START or Gravity.TOP).apply { setMargins(c.dp(6), c.dp(6), 0, 0) })
        root.addView(frame, LinearLayout.LayoutParams(-1, -2)); root.addView(title); root.addView(meta)
    }

    fun bind(v: VideoItem, host: FeedHost, list: () -> List<VideoItem>) {
        val c = root.context
        thumb.load(v.thumb)
        when {
            v.live -> { badge.text = tr("LIVE"); badge.background = rounded(0xffcc0000.toInt(), c.dp(4)); badge.visibility = View.VISIBLE }
            v.durationSec > 0 && !portrait -> { badge.text = fmtDuration(v.durationSec); badge.background = rounded(0xcc000000.toInt(), c.dp(4)); badge.visibility = View.VISIBLE }
            else -> badge.visibility = View.GONE
        }
        bar.fraction = host.progress(v.id)
        saved.visibility = if (host.downloaded(v.id)) View.VISIBLE else View.GONE
        title.text = v.title
        meta.text = if (portrait) v.channel else listOf(v.channel, v.info, if (v.live) "" else io.github.dhiegosilva.namitube.yt.Resolver.age(v.published)).filter { it.isNotEmpty() }.joinToString(" · ")
        meta.maxLines = if (portrait) 1 else 2
        root.setOnClickListener { host.open(v, list()) }
        root.setOnLongClickListener { host.actions(v); true }
    }
}

/** Cards of a horizontal shelf. */
private class CardAdapter(private val host: FeedHost) : RecyclerView.Adapter<CardAdapter.H>() {
    private var items: List<VideoItem> = emptyList()
    private var shape = Shape.WIDE
    fun set(l: List<VideoItem>, shape: Shape) { items = l; this.shape = shape; notifyDataSetChanged() }
    class H(val card: VideoCard) : RecyclerView.ViewHolder(card.root)
    override fun getItemViewType(i: Int) = shape.ordinal
    override fun onCreateViewHolder(p: ViewGroup, t: Int) = Shape.entries[t].let { H(VideoCard(p.context, p.context.dp(it.shelfDp), it)) }
    override fun onBindViewHolder(h: H, i: Int) = h.card.bind(items[i], host) { items }
    override fun getItemCount() = items.size
}

/** Square cards with a thumbnail, a round icon badge (mix, playlist, radio …), title and subtitle. */
private class CollectionAdapter : RecyclerView.Adapter<CollectionAdapter.H>() {
    private var items: List<Card> = emptyList()
    fun set(l: List<Card>) { items = l; notifyDataSetChanged() }
    class H(val root: LinearLayout, val img: ImageView, val icon: ImageView, val title: TextView, val sub: TextView) : RecyclerView.ViewHolder(root)
    override fun onCreateViewHolder(p: ViewGroup, t: Int): H {
        val c = p.context
        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; layoutParams = RecyclerView.LayoutParams(c.dp(160), -2); setPadding(dp(8), dp(8), dp(8), dp(10)); foreground = c.selectable(); isClickable = true; isFocusable = true }
        val frame = RatioBox(c, 1f).apply { background = rounded(c.col(R.color.card), c.dp(16)); clipToOutline = true }
        val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        frame.addView(img, FrameLayout.LayoutParams(-1, -1))
        val icon = ImageView(c).apply { background = rounded(0xcc000000.toInt(), c.dp(18)); setPadding(dp(7), dp(7), dp(7), dp(7)) }
        frame.addView(icon, FrameLayout.LayoutParams(c.dp(36), c.dp(36), Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, c.dp(8), c.dp(8)) })
        val title = c.text(15f, lines = 2).apply { setPadding(dp(2), dp(8), dp(2), 0) }
        val sub = c.text(12.5f, c.col(R.color.muted)).apply { setPadding(dp(2), dp(2), dp(2), 0) }
        root.addView(frame, LinearLayout.LayoutParams(-1, -2)); root.addView(title); root.addView(sub)
        return H(root, img, icon, title, sub)
    }
    override fun onBindViewHolder(h: H, i: Int) {
        val k = items[i]; val c = h.root.context
        h.img.load(k.thumb); h.icon.setImageDrawable(c.tinted(k.icon, Color.WHITE)); h.title.text = k.title; h.sub.text = k.sub
        h.root.setOnClickListener { k.onClick() }
    }
    override fun getItemCount() = items.size
}

/** Round channel avatars with names; a tap opens the channel. */
private class ChipAdapter : RecyclerView.Adapter<ChipAdapter.H>() {
    private var row: Row.Chips? = null
    fun set(r: Row.Chips) { row = r; notifyDataSetChanged() }
    class H(val root: LinearLayout, val img: ImageView, val name: TextView) : RecyclerView.ViewHolder(root)
    override fun onCreateViewHolder(p: ViewGroup, t: Int): H {
        val c = p.context
        val root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; layoutParams = RecyclerView.LayoutParams(c.dp(84), -2); setPadding(dp(4), dp(4), dp(4), dp(4)); foreground = c.selectable(); isClickable = true }
        val img = ImageView(c); root.addView(img, LinearLayout.LayoutParams(c.dp(52), c.dp(52)))
        val name = c.text(12f, c.col(R.color.muted)).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) }; root.addView(name, LinearLayout.LayoutParams(-1, -2))
        return H(root, img, name)
    }
    override fun onBindViewHolder(h: H, i: Int) {
        val r = row ?: return; val c = h.root.context
        val ch = r.channels[i]
        h.img.load(ch.thumb) { transformations(CircleCropTransformation()); placeholder(c.tinted(R.drawable.ic_account, c.col(R.color.muted))) }
        h.name.text = ch.title
        h.root.setOnClickListener { r.onPick(ch) }
    }
    override fun getItemCount() = row?.channels?.size ?: 0
}
