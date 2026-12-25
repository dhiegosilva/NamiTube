package io.github.dhiegosilva.namitube.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import io.github.dhiegosilva.namitube.yt.Segment

/**
 * SponsorBlock segments as coloured sections of the progress bar. It lies over the time bar (same size and place, in the
 * controls layout), so it shows and hides with the controls, and doesn't take touches.
 */
class SegmentBar @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : View(c, a) {
    private var segs: List<Segment> = emptyList()
    private var durationMs = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = 3 * resources.displayMetrics.density
    /** Where the bar starts inside this view (Media3's time bar keeps room for the knob). */
    private val inset = 10 * resources.displayMetrics.density

    init { isClickable = false; isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun set(list: List<Segment>, durationMs: Long) { segs = list; this.durationMs = durationMs; invalidate() }

    override fun onDraw(canvas: Canvas) {
        if (durationMs <= 0 || segs.isEmpty()) return
        val w = width - 2 * inset; val top = (height - line) / 2
        for (s in segs) {
            paint.color = s.category.color and 0x00FFFFFF or 0xE6000000.toInt()
            canvas.drawRect(inset + w * s.startMs / durationMs, top, inset + w * s.endMs.coerceAtMost(durationMs) / durationMs, top + line, paint)
        }
    }
}
