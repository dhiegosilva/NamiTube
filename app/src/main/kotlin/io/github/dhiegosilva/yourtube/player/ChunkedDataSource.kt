package io.github.dhiegosilva.yourtube.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener

/**
 * googlevideo throttles any request without an end ("bytes=0-") down to the video's own bitrate, so the player can never build a buffer.
 * Requests with an explicit end are served at full speed. This wrapper turns every open into a series of bounded requests of [chunk] bytes.
 * It is also the buffer-control knob on the byte level: small chunks mean less memory and quicker reaction to seeks.
 *
 * [onForbidden]: a chunk answered 403 / 410 (the address expired, or YouTube stopped honouring it after the first megabyte). If it
 * returns true, the address has been marked for a fresh lookup and the chunk is asked again (twice at most), so the song or video
 * goes on instead of failing in the middle.
 */
@UnstableApi
class ChunkedDataSource(private val inner: DataSource, private val chunk: Long, private val onForbidden: ((DataSpec) -> Boolean)? = null) : DataSource {
    private var spec: DataSpec? = null
    private var pos = 0L            // next absolute byte to request
    private var end = C.LENGTH_UNSET.toLong()   // absolute end (exclusive) when known
    private var open = false
    private var opened = false

    override fun addTransferListener(l: TransferListener) = inner.addTransferListener(l)

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec; pos = dataSpec.position
        end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.position + dataSpec.length else C.LENGTH_UNSET.toLong()
        opened = false; open = false
        openChunk()
        // total size from the first answer: Content-Range: bytes a-b/total
        val total = inner.responseHeaders["Content-Range"]?.firstOrNull()?.substringAfter('/')?.toLongOrNull()
        if (end == C.LENGTH_UNSET.toLong() && total != null) end = total
        return if (end != C.LENGTH_UNSET.toLong()) end - dataSpec.position else C.LENGTH_UNSET.toLong()
    }

    private fun openChunk() {
        val s = spec!!
        var len = chunk
        if (end != C.LENGTH_UNSET.toLong()) len = minOf(len, end - pos)
        val part = s.buildUpon().setPosition(pos).setLength(len).build()
        var tries = 0
        while (true) {
            try { inner.open(part); break }
            catch (e: HttpDataSource.InvalidResponseCodeException) {
                if ((e.responseCode != 403 && e.responseCode != 410) || tries >= 2 || onForbidden?.invoke(s) != true) throw e
                runCatching { inner.close() }
                Thread.sleep(if (tries == 0) 300L else 1500L)   // loader thread
                tries++
            }
        }
        open = true; opened = true
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            if (end != C.LENGTH_UNSET.toLong() && pos >= end) return C.RESULT_END_OF_INPUT
            if (!open) {
                try { openChunk() } catch (e: HttpDataSource.InvalidResponseCodeException) {
                    if (e.responseCode == 416) return C.RESULT_END_OF_INPUT   // asked past the end
                    throw e
                }
            }
            val n = inner.read(buffer, offset, length)
            if (n == C.RESULT_END_OF_INPUT) { inner.close(); open = false; continue }   // chunk done, next one
            pos += n
            return n
        }
    }

    override fun getUri(): Uri? = inner.uri
    override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders
    override fun close() { if (open) inner.close(); open = false; spec = null }
}
