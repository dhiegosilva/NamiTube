package io.github.dhiegosilva.yourtube.ui

import android.animation.ValueAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.media3.ui.PlayerView
import io.github.dhiegosilva.yourtube.tr
import kotlin.math.abs
import kotlin.math.max

/**
 * Free pinch zoom and pan of the picture in full screen, like YouTube and Morphe: the spot under the fingers stays under them,
 * one finger moves a zoomed picture, letting go of a nearly full picture snaps to "fills the screen", letting go of a nearly
 * whole one goes back to it. Only the video is transformed (Media3's content frame), never the controls on top of it.
 *
 * [active] says whether zooming is allowed right now (full screen, not in the floating window); when it is not, a pinch out is
 * reported to [pinchOutElsewhere] instead (the watch page uses it to go to full screen).
 */
class VideoZoom(c: Context, private val pv: PlayerView, private val active: () -> Boolean, private val hint: (String) -> Unit, private val pinchOutElsewhere: () -> Unit) {
    private val frame: View? get() = pv.findViewById(androidx.media3.ui.R.id.exo_content_frame)
    var scale = 1f; private set
    private var tx = 0f; private var ty = 0f
    private var factor = 1f
    private var animator: ValueAnimator? = null
    /** A picture that is bigger than the screen: one finger moves it instead of dragging the player down. */
    val zoomed get() = scale > 1.02f

    private val detector = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var fx = 0f; private var fy = 0f
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { animator?.cancel(); factor = 1f; fx = d.focusX; fy = d.focusY; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            factor *= d.scaleFactor
            if (active()) {
                val old = scale
                val new = (old * d.scaleFactor).coerceIn(1f, maxScale())
                // the picture point under the fingers stays under them, and it follows them when they move
                val cx = pv.width / 2f; val cy = pv.height / 2f
                tx = d.focusX - cx - (fx - cx - tx) * new / old
                ty = d.focusY - cy - (fy - cy - ty) * new / old
                scale = new; fx = d.focusX; fy = d.focusY
                apply()
            }
            return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) {
            if (active()) settle() else if (factor > 1.12f) pinchOutElsewhere()
        }
    })

    /** Feeds a touch event; true while two fingers are on the screen (the caller should then leave the event alone). */
    fun touch(e: MotionEvent): Boolean { detector.onTouchEvent(e); return e.pointerCount > 1 || detector.isInProgress }

    /** One finger on a zoomed picture. */
    fun pan(dx: Float, dy: Float) { tx += dx; ty += dy; clamp(); apply() }

    fun reset() { animator?.cancel(); scale = 1f; tx = 0f; ty = 0f; factor = 1f; apply() }

    /** The scale at which the picture just fills the screen (the bars of a wider or taller video are gone). */
    private fun fillScale(): Float {
        val f = frame ?: return 1f
        if (f.width == 0 || f.height == 0) return 1f
        return max(pv.width / f.width.toFloat(), pv.height / f.height.toFloat())
    }
    private fun maxScale() = max(4f, fillScale() * 3f)

    private fun settle() {
        val fill = fillScale()
        val target = when {
            scale < 1.15f -> 1f
            fill > 1.05f && abs(scale - fill) / fill < 0.08f -> fill.also { hint(tr("Zoom to fill screen")) }
            else -> scale
        }
        if (target == scale) { clamp(); apply(); return }
        val s0 = scale; val x0 = tx; val y0 = ty
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 160; interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                scale = s0 + (target - s0) * t; tx = x0 * (1 - t); ty = y0 * (1 - t)
                if (t == 1f && target == 1f) { tx = 0f; ty = 0f }
                clamp(); apply()
            }
            start()
        }
    }

    /** The edges of the picture never move inside the screen: no gap appears beside a picture bigger than the screen. */
    private fun clamp() {
        val f = frame ?: return
        val mx = max(0f, (f.width * scale - pv.width) / 2f)
        val my = max(0f, (f.height * scale - pv.height) / 2f)
        tx = tx.coerceIn(-mx, mx); ty = ty.coerceIn(-my, my)
    }

    private fun apply() {
        val f = frame ?: return
        f.pivotX = f.width / 2f; f.pivotY = f.height / 2f
        f.scaleX = scale; f.scaleY = scale; f.translationX = tx; f.translationY = ty
    }
}
