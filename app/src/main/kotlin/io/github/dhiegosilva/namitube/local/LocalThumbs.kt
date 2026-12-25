package io.github.dhiegosilva.namitube.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.Options
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.File
import java.security.MessageDigest

/**
 * Thumbnails of local files for Coil ("localthumb:<content uri>"): the embedded cover (songs, some videos) or a frame at 10 % of a
 * video, scaled to 320 px and kept as a JPEG in the cache dir, because MediaMetadataRetriever is slow on a car unit.
 */
object LocalThumbs {
    private const val SCHEME = "localthumb"
    fun key(uri: Uri) = "$SCHEME:$uri"

    class Factory(private val ctx: Context) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (data.scheme == SCHEME) Fetcher { fetch(ctx, Uri.parse(data.encodedSchemeSpecificPart)) } else null
    }

    private fun fetch(ctx: Context, uri: Uri): FetchResult {
        val dir = File(ctx.cacheDir, "localthumbs").apply { mkdirs() }
        val name = MessageDigest.getInstance("SHA-1").digest(uri.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        val f = File(dir, "$name.jpg")
        if (!f.exists()) {
            val bmp = MediaMetadataRetriever().run {
                try {
                    setDataSource(ctx, uri)
                    embeddedPicture?.let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 2 }) }
                        ?: run {
                            val us = (extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) * 100   // 10 % in µs
                            if (Build.VERSION.SDK_INT >= 27) getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 320) else getFrameAtTime(us)
                        }
                } finally { release() }
            } ?: throw IllegalStateException("no picture in $uri")
            val w = 320; val h = (bmp.height * w / bmp.width.coerceAtLeast(1)).coerceAtLeast(1)
            val small = if (bmp.width > w) Bitmap.createScaledBitmap(bmp, w, h, true) else bmp
            f.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        }
        return SourceResult(ImageSource(f.toOkioPath(), FileSystem.SYSTEM), "image/jpeg", DataSource.DISK)
    }
}
