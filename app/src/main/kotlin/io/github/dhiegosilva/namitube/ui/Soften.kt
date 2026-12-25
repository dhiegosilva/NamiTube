package io.github.dhiegosilva.namitube.ui

import android.graphics.Bitmap
import coil3.size.Size
import coil3.transform.Transformation

/**
 * Blurs a picture for use as a backdrop: shrunk to a thumbnail and box-blurred three times (close to a Gaussian blur), then
 * stretched over the screen. Cheap enough for any device, unlike a blur of the full-size picture.
 */
object Soften : Transformation() {
    private const val SIDE = 64
    private const val RADIUS = 5
    override val cacheKey = "soften-$SIDE-$RADIUS"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val small = Bitmap.createScaledBitmap(input, SIDE, SIDE, true).copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(SIDE * SIDE)
        small.getPixels(px, 0, SIDE, 0, 0, SIDE, SIDE)
        val tmp = IntArray(px.size)
        repeat(3) { pass(px, tmp, SIDE, 1); pass(tmp, px, 1, SIDE) }
        small.setPixels(px, 0, SIDE, 0, 0, SIDE, SIDE)
        return small
    }

    /** One direction: the average of the [RADIUS] pixels on each side, along steps of [step] in lines [next] apart. */
    private fun pass(from: IntArray, to: IntArray, next: Int, step: Int) {
        val n = 2 * RADIUS + 1
        for (line in 0 until SIDE) {
            val at = line * next
            fun px(i: Int) = from[at + i.coerceIn(0, SIDE - 1) * step]
            var r = 0; var g = 0; var b = 0
            for (i in -RADIUS..RADIUS) { val c = px(i); r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255 }
            for (i in 0 until SIDE) {
                to[at + i * step] = -0x1000000 or (r / n shl 16) or (g / n shl 8) or (b / n)
                val add = px(i + RADIUS + 1); val drop = px(i - RADIUS)
                r += (add shr 16 and 255) - (drop shr 16 and 255)
                g += (add shr 8 and 255) - (drop shr 8 and 255)
                b += (add and 255) - (drop and 255)
            }
        }
    }
}

/** YouTube's 4:3 thumbnails are 16:9 pictures between black bars: cut the bars off, so that square artwork does not show them. */
object Unletterbox : Transformation() {
    override val cacheKey = "unletterbox"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        if (kotlin.math.abs(input.width * 3 - input.height * 4) > 4) return input   // not 4:3
        val h = input.width * 9 / 16
        return Bitmap.createBitmap(input, 0, (input.height - h) / 2, input.width, h)
    }
}
