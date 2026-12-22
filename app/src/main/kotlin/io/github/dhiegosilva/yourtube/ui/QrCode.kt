package io.github.dhiegosilva.yourtube.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.InvertedLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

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
}
