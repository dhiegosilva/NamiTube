package io.github.dhiegosilva.namitube.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.InvertedLuminanceSource
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Reads a QR code out of a picture (a photo, a screenshot or an image file) with ZXing; nothing leaves the device. */
object QrCode {
    /** The text of the QR code in the pixels (ARGB), or null when there is none. Also tries light-on-dark codes. */
    fun decode(width: Int, height: Int, pixels: IntArray): String? {
        val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
        val source = RGBLuminanceSource(width, height, pixels)
        for (s in listOf(source, InvertedLuminanceSource(source))) {
            val text = runCatching { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(s)), hints).text }.getOrNull()
            if (text != null) return text
        }
        return null
    }

    fun decode(bitmap: Bitmap): String? {
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return decode(bitmap.width, bitmap.height, px)
    }

    /** Opens the picture at [uri] (at most about 2000 px on its long side, to spare memory) and reads its QR code. */
    fun decode(c: Context, uri: Uri): String? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 2000) sample *= 2
        val bmp = c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        return try { decode(bmp) } finally { bmp.recycle() }
    }

    /**
     * The QR code of [text] as black modules on white with a 4-module quiet zone, [module] pixels per module, or null when the text does
     * not fit in one code. Low error correction: the code is shown on a screen, so it needs the room for more addresses instead.
     */
    fun encodePixels(text: String, module: Int = 8): Triple<Int, Int, IntArray>? {
        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 4, EncodeHintType.CHARACTER_SET to "UTF-8")
        val m = runCatching { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints) }.getOrNull() ?: return null
        val w = m.width * module; val h = m.height * module
        return Triple(w, h, IntArray(w * h) { i -> if (m.get(i % w / module, i / w / module)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() })
    }

    fun encode(text: String, module: Int = 8): Bitmap? = encodePixels(text, module)?.let { (w, h, px) -> Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888) }
}

/** Sharing theme repositories as one QR code: the addresses, one per line; reading it gives back the usable, new ones. */
object RepoShare {
    fun encode(repos: List<String>): String = repos.joinToString("\n")

    /** The repository addresses in [text] (one per line or separated by spaces), made into index.json addresses; words that are not addresses, unusable ones and repeats dropped. */
    fun parse(text: String): List<String> = text.split(Regex("\\s+")).filter { it.contains('.') || it.contains("://") }.mapNotNull { SkinStore.indexUrl(it) }.distinct()

    /** What of [scanned] is not among the [existing] repositories yet. */
    fun fresh(scanned: List<String>, existing: List<String>): List<String> = scanned.filter { it !in existing }
}
