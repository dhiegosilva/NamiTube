package io.github.dhiegosilva.namitube.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import coil3.load
import io.github.dhiegosilva.namitube.R

/** One line of a menu: an [icon] (a classic R.drawable.ic_…, 0 = none), the [label], and on the right the current [value] or a tick. */
class MenuItem(val icon: Int, val label: CharSequence, val value: String? = null, val checked: Boolean = false, val run: () -> Unit)

/** A menu that rises from the bottom (centred on wide screens): frosted, rounded, with an icon on every line. */
object Menus {

    /** The surface of menus and dialogs in the theme's style. */
    fun surface(c: Context, radius: Int = c.dp(26)): Drawable {
        val t = Themes.cur
        val card = c.col(R.color.card)
        val solid = Color.argb(if (Glass.on) 0xE6 else 0xFA, Color.red(card), Color.green(card), Color.blue(card))
        if (t.bevel) return BevelDrawable(card or 0xFF000000.toInt())   // opaque: nothing blurs what a see-through card would show
        return GradientDrawable().apply {
            setColor(solid); cornerRadius = radius * t.corner
            setStroke(maxOf(1, c.dp(1)), t.border ?: Glass.edge(c))
        }
    }

    /** A rounded highlight for a line or a tile: the accent, mostly see-through. */
    fun soft(c: Context, radius: Int, alpha: Int = 0x2E): Drawable {
        if (Themes.cur.bevel) return BevelDrawable(c.col(R.color.card), sunken = true)
        val a = c.col(R.color.accent)
        return GradientDrawable().apply { setColor(Color.argb(alpha, Color.red(a), Color.green(a), Color.blue(a))); cornerRadius = radius * Themes.cur.corner }
    }

    private fun press(c: Context, radius: Int): Drawable = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(Color.argb(0x33, 0x80, 0x80, 0x80)), null,
        GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = radius * Themes.cur.corner })

    private fun row(c: Context, item: MenuItem, close: () -> Unit) = LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = c.dp(52); setPadding(c.dp(14), c.dp(6), c.dp(14), c.dp(6))
        if (item.checked) background = soft(c, c.dp(14))
        foreground = press(c, c.dp(14)); isClickable = true; isFocusable = true
        val ink = c.col(if (item.checked) R.color.accent else R.color.text)
        if (item.icon != 0) addView(ImageView(c).apply { setImageDrawable(c.tinted(item.icon, if (themeHasIconColour() && !item.checked) c.iconCol() else ink)) },
            LinearLayout.LayoutParams(c.dp(22), c.dp(22)).apply { marginEnd = c.dp(16) })
        addView(c.text(15.5f, ink, bold = item.checked, lines = 3).apply { text = item.label }, LinearLayout.LayoutParams(0, -2, 1f))
        item.value?.let { v -> addView(c.text(13.5f, c.col(R.color.muted)).apply { text = v; gravity = Gravity.END; setPadding(c.dp(12), 0, 0, 0); maxWidth = c.dp(150) }) }
        if (item.checked) addView(ImageView(c).apply { setImageDrawable(c.tinted(R.drawable.ic_check, c.col(R.color.accent))) }, LinearLayout.LayoutParams(c.dp(20), c.dp(20)).apply { marginStart = c.dp(12) })
        setOnClickListener { close(); item.run() }
    }

    /**
     * Shows [items] under [title] (with [subtitle] and a picture [image] when given). Long lists scroll. [extra] adds its own views
     * under the items.
     */
    fun show(a: Activity, title: CharSequence?, items: List<MenuItem>, subtitle: String? = null, image: String? = null, extra: (LinearLayout, () -> Unit) -> Unit = { _, _ -> }): Dialog {
        val d = Dialog(a, androidx.appcompat.R.style.Theme_AppCompat_Dialog)
        val dm = a.resources.displayMetrics
        val wide = a.resources.configuration.screenWidthDp >= 600
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(a.dp(8), a.dp(10), a.dp(8), a.dp(12)) }
        // the grip of a sheet
        if (!wide) box.addView(View(a).apply { background = GradientDrawable().apply { setColor(a.col(R.color.divider)); cornerRadius = a.dp(2).toFloat() } },
            LinearLayout.LayoutParams(a.dp(36), a.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = a.dp(8) })
        if (title != null) {
            val head = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(a.dp(14), a.dp(6), a.dp(14), a.dp(10)) }
            if (image != null) head.addView(ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rounded(a.col(R.color.bg), a.dp(10)); clipToOutline = true; load(image) },
                LinearLayout.LayoutParams(a.dp(80), a.dp(45)).apply { marginEnd = a.dp(14) })
            val words = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            words.addView(a.text(16.5f, bold = true, lines = 2).apply { text = title })
            if (!subtitle.isNullOrEmpty()) words.addView(a.text(13f, a.col(R.color.muted), lines = 2).apply { text = subtitle; setPadding(0, a.dp(2), 0, 0) })
            head.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(head)
            box.addView(View(a).apply { setBackgroundColor(a.col(R.color.divider)) }, LinearLayout.LayoutParams(-1, 1).apply { setMargins(a.dp(10), 0, a.dp(10), a.dp(6)) })
        }
        for (i in items) box.addView(row(a, i) { d.dismiss() }, LinearLayout.LayoutParams(-1, -2))
        extra(box) { d.dismiss() }

        val scroll = object : ScrollView(a) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec((dm.heightPixels * 0.84f).toInt(), MeasureSpec.AT_MOST))
        }.apply { addView(box); background = surface(a); clipToOutline = true; overScrollMode = View.OVER_SCROLL_NEVER; isVerticalScrollBarEnabled = false }
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.setContentView(FrameLayout(a).apply { setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10)); addView(scroll, FrameLayout.LayoutParams(-1, -2)) })
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(if (wide) a.dp(440).coerceAtMost(dm.widthPixels) else dm.widthPixels, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(if (wide) Gravity.CENTER else Gravity.BOTTOM)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(if (Glass.on) 0.34f else 0.55f)
            setWindowAnimations(if (wide) R.style.Pop else R.style.Sheet)
        }
        present(a, d)
        // a long list opens with the current choice in view
        items.indexOfFirst { it.checked }.takeIf { it > 3 }?.let { i -> scroll.post { scroll.scrollTo(0, (box.getChildAt(box.childCount - items.size + i)?.top ?: 0) - a.dp(104)) } }
        return d
    }

    /** Shows a dialog over [a]: blurred behind, and over a full-screen activity without bringing the system bars back. */
    fun present(a: Activity, d: Dialog) {
        // blur only once the dialog is on screen: one that is closed before that (a list that was already loaded) is never
        // attached, so it never reports being detached either and the blur would stay
        d.window?.decorView?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            private var blurred = false
            override fun onViewAttachedToWindow(v: View) { blurred = Glass.blurBehind(a) }
            override fun onViewDetachedFromWindow(v: View) { if (blurred) { blurred = false; Glass.clearBehind(a) } }
        })
        @Suppress("DEPRECATION") val flags = a.window.decorView.systemUiVisibility
        @Suppress("DEPRECATION") val immersive = flags and (View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN) != 0
        val w = d.window
        if (!immersive || w == null) { d.show(); return }
        // a window that gets the focus on its own brings the status bar back, over the buttons at the top (the car unit's does)
        w.setFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        d.show()
        @Suppress("DEPRECATION") run { w.decorView.systemUiVisibility = flags }
        w.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    /** A pick of one of [options]: the current one is ticked. */
    fun <T> choose(a: Activity, title: String, options: List<T>, current: T?, name: (T) -> CharSequence, icon: (T) -> Int = { 0 }, done: (T) -> Unit): Dialog =
        show(a, title, options.map { o -> MenuItem(icon(o), name(o), checked = o == current) { done(o) } })

    /** A drop-down under (or over) [anchor], for filters: the same surface, sized to its lines. */
    fun <T> dropDown(anchor: View, options: List<T>, current: T?, name: (T) -> CharSequence, done: (T) -> Unit) {
        val c = anchor.context
        var popup: PopupWindow? = null
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(c.dp(6), c.dp(6), c.dp(6), c.dp(6)) }
        var at = 0
        options.forEachIndexed { i, o ->
            if (o == current) at = i
            box.addView(row(c, MenuItem(0, name(o), checked = o == current) { done(o) }) { popup?.dismiss() }.apply { minimumHeight = c.dp(44) }, LinearLayout.LayoutParams(-1, -2))
        }
        val width = maxOf(anchor.width, c.dp(180))
        val scroll = ScrollView(c).apply { addView(box); background = surface(c, c.dp(18)); clipToOutline = true; overScrollMode = View.OVER_SCROLL_NEVER }
        box.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val height = minOf(box.measuredHeight, c.dp(320), (c.resources.displayMetrics.heightPixels * 0.6f).toInt())
        popup = PopupWindow(scroll, width, height, true).apply {
            elevation = c.dp(10).toFloat(); setBackgroundDrawable(InsetDrawable(ColorDrawable(Color.TRANSPARENT), 0))
            animationStyle = R.style.Pop
            showAsDropDown(anchor, 0, c.dp(4))
        }
        scroll.post { scroll.scrollTo(0, (box.getChildAt(at)?.top ?: 0) - c.dp(88)) }
    }
}
