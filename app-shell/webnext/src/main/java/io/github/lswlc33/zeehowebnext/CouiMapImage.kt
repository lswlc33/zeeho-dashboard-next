package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection

// A map-sized encoded payload gets a generous 4 MiB budget, independent of HTTP headers.
// Static requests clamp to 1024 at scale=2; tiles require only 256 or 512 pixels per edge.
private const val MAX_MAP_IMAGE_BYTES = 4 * 1024 * 1024
private const val MAX_MAP_IMAGE_EDGE = 2048

/** The caller owns disconnect; this function closes its stream before any pixel decode. */
internal fun couiReadMapImage(connection: HttpURLConnection, expectedWidth: Int, expectedHeight: Int): Bitmap? {
    if (expectedWidth !in 1..MAX_MAP_IMAGE_EDGE || expectedHeight !in 1..MAX_MAP_IMAGE_EDGE) return null
    if (connection.contentLengthLong > MAX_MAP_IMAGE_BYTES) return null
    val output = ByteArrayOutputStream()
    connection.inputStream.use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            // Probe just one excess byte, including when Content-Length is absent or deceptive.
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_MAP_IMAGE_BYTES - output.size() + 1))
            if (count < 0) break
            if (count == 0 || count > MAX_MAP_IMAGE_BYTES - output.size()) return null
            output.write(buffer, 0, count)
        }
    }
    val bytes = output.toByteArray()
    val options = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
        inScaled = false
    }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth != expectedWidth || options.outHeight != expectedHeight) return null
    options.inJustDecodeBounds = false
    val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    if (image.width != expectedWidth || image.height != expectedHeight) {
        image.recycle()
        return null
    }
    return image
}
