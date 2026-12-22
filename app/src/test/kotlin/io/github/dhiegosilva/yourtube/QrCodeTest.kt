package io.github.dhiegosilva.yourtube

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import io.github.dhiegosilva.yourtube.ui.QrCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrCodeTest {
    /** A QR code of [text] as ARGB pixels with a 4-module quiet zone, each module [scale] pixels. */
    private fun render(text: String, scale: Int = 6, invert: Boolean = false): Triple<Int, Int, IntArray> {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0)
        val w = m.width * scale; val h = m.height * scale
        val px = IntArray(w * h) { i -> if (m.get(i % w / scale, i / w / scale) != invert) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        return Triple(w, h, px)
    }

    @Test fun readsARepositoryAddress() {
        val url = "https://example.github.io/Skins/index.json"
        val (w, h, px) = render(url)
        assertEquals(url, QrCode.decode(w, h, px))
    }

    @Test fun readsALightOnDarkCode() {
        val url = "https://example.org/skins/index.json"
        val (w, h, px) = render(url, invert = true)
        assertEquals(url, QrCode.decode(w, h, px))
    }

    @Test fun nothingInAPlainPicture() {
        assertNull(QrCode.decode(50, 50, IntArray(2500) { 0xFFFFFFFF.toInt() }))
    }
}
