package io.github.dhiegosilva.namitube.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import io.github.dhiegosilva.namitube.R

/**
 * Frosted glass. On Android 12 and newer the panels really blur what scrolls underneath them (on the graphics chip, so it costs
 * no copies of the screen); older versions, such as the car unit's Android 10, get the same panels, only less see-through.
 * Windows 95 has none of it.
 */
object Glass {
    val supported get() = Build.VERSION.SDK_INT >= 31
    val on get() = supported && !Themes.cur.bevel

    /** Open menus and dialogs per screen: each screen loses its blur when its own last one is gone. */
    private val blurred = java.util.WeakHashMap<Activity, Int>()

    /**
     * Blurs the whole screen of [a] while a menu or dialog lies over it. True if it did; then, and only then, a [clearBehind] is
     * due.
     */
    fun blurBehind(a: Activity): Boolean {
        if (!on) return false
        val open = blurred[a] ?: 0
        if (open == 0) a.window.decorView.setRenderEffect(RenderEffect.createBlurEffect(a.dp(18).toFloat(), a.dp(18).toFloat(), Shader.TileMode.CLAMP))
        blurred[a] = open + 1
        return true
    }

    fun clearBehind(a: Activity) {
        if (!supported) return
        val open = blurred[a] ?: return
        if (open > 1) blurred[a] = open - 1 else { blurred.remove(a); a.window.decorView.setRenderEffect(null) }
    }

    /** A hairline along the edge of a pane, lighter on dark themes and darker on light ones. */
    fun edge(c: Context): Int = if (Themes.luminance(c.col(R.color.bg)) < 0.5) 0x17ffffff else 0x14000000
}

/** What the glass panels look through: it draws its children into a layer of their own that the panels draw again, blurred. */
class GlassSource(c: Context) : FrameLayout(c) {
    internal val node: RenderNode? = if (Build.VERSION.SDK_INT >= 31) RenderNode("glass-source") else null

    override fun dispatchDraw(canvas: Canvas) {
        val n = node
        if (n == null || Build.VERSION.SDK_INT < 31 || !Glass.on || !canvas.isHardwareAccelerated) { super.dispatchDraw(canvas); return }
        n.setPosition(0, 0, width, height)
        val rec = n.beginRecording(width, height)
        try { super.dispatchDraw(rec) } finally { n.endRecording() }
        canvas.drawRenderNode(n)
    }
}

/**
 * A pane of glass over a [source]: the blur, a tint of [tint] on top, and a hairline edge. [radius] rounds the corners (0 = a bar
 * across the screen, edged on the side given by [lineTop] / [lineBottom]).
 */
class GlassPanel(c: Context, private val source: GlassSource, private val radius: Float, private val tint: () -> Int,
                 private val lineTop: Boolean = false, private val lineBottom: Boolean = false) : FrameLayout(c) {
    private val blur: RenderNode? = if (Build.VERSION.SDK_INT >= 31) RenderNode("glass-blur") else null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = c.dp(1).toFloat().coerceAtLeast(1f) }
    private val box = RectF()
    private val clip = Path()
    private val here = IntArray(2)
    private val there = IntArray(2)
    /** The panel is drawn again whenever something in the window scrolls, as that moves what is behind it. */
    private val scrolled = ViewTreeObserver.OnScrollChangedListener { if (Glass.on) invalidate() }

    init {
        setWillNotDraw(false)
        if (radius > 0) {
            outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, radius) }
            clipToOutline = true
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); viewTreeObserver.addOnScrollChangedListener(scrolled) }
    override fun onDetachedFromWindow() { viewTreeObserver.removeOnScrollChangedListener(scrolled); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        clip.reset(); clip.addRoundRect(box, radius, radius, Path.Direction.CW)
        val glass = Glass.on && c.isHardwareAccelerated
        if (glass && Build.VERSION.SDK_INT >= 31) drawBlur(c)
        val t = tint()
        // without the blur the pane must hide what is under it, or text on text is unreadable
        fill.color = if (glass) Color.argb((Color.alpha(t) * 0.66f).toInt(), Color.red(t), Color.green(t), Color.blue(t)) else Color.argb(maxOf(Color.alpha(t), 0xF2), Color.red(t), Color.green(t), Color.blue(t))
        c.drawPath(clip, fill)
        if (Themes.cur.bevel) return
        line.color = Glass.edge(context)
        val h = line.strokeWidth / 2
        if (radius > 0) c.drawRoundRect(h, h, width - h, height - h, radius, radius, line)
        if (lineTop) c.drawLine(0f, h, width.toFloat(), h, line)
        if (lineBottom) c.drawLine(0f, height - h, width.toFloat(), height - h, line)
    }

    @androidx.annotation.RequiresApi(31)
    private fun drawBlur(c: Canvas) {
        val b = blur ?: return
        val src = source.node ?: return
        if (!src.hasDisplayList() || width == 0 || height == 0) return
        getLocationInWindow(here); source.getLocationInWindow(there)
        val r = dp(22).toFloat()
        b.setPosition(0, 0, width, height)
        b.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
        val rec = b.beginRecording(width, height)
        try {
            // behind the screens: the window's background colour or the theme's picture
            rec.save(); rec.translate(-here[0].toFloat(), -here[1].toFloat())
            (context.activity()?.window?.decorView?.background)?.draw(rec)
            rec.restore()
            rec.translate((there[0] - here[0]).toFloat(), (there[1] - here[1]).toFloat())
            rec.drawRenderNode(src)
        } finally { b.endRecording() }
        c.save(); c.clipPath(clip); c.drawRenderNode(b); c.restore()
    }
}

fun Context.activity(): Activity? = generateSequence(this) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
