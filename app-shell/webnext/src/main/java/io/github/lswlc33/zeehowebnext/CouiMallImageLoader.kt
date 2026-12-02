package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.util.Locale

/** Mall-only CDN reader for image endpoints that redirect or omit a strict content length. */
internal object CouiMallImageLoader {
    private const val MAX_BYTES = 3L * 1024L * 1024L
    private const val MAX_DIMENSION = 8_192
    private const val MAX_PIXELS = 40_000_000L
    private const val MAX_REDIRECTS = 3

    fun load(rawUrl: String): Bitmap? = runCatching { loadAt(URI(rawUrl), 0) }.getOrNull()

    private fun loadAt(target: URI, redirects: Int): Bitmap? {
        require(VehicleAssetUrls.parse(target.toString()) != null)
        val host = target.host ?: error("mall_image_host")
        require(InetAddress.getAllByName(host).all(VehicleAssetUrls::isPublic))
        val connection = NetworkHttp.open(URL(target.toString()), "mall_image")
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 7_000
            connection.readTimeout = 7_000
            connection.setRequestProperty("Accept", "image/avif,image/webp,image/png,image/jpeg,image/gif,*/*")
            val status = connection.responseCode
            if (status in 300..399) {
                require(redirects < MAX_REDIRECTS)
                val location = connection.getHeaderField("Location") ?: error("mall_image_redirect")
                return loadAt(target.resolve(location), redirects + 1)
            }
            require(status == HttpURLConnection.HTTP_OK)
            val mime = connection.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            require(mime.startsWith("image/") || mime == "application/octet-stream")
            val declared = connection.contentLengthLong
            require(declared <= MAX_BYTES)
            val body = ByteArrayOutputStream(minOf(if (declared > 0) declared.toInt() else 32 * 1024, MAX_BYTES.toInt()))
            connection.inputStream.use { input ->
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_BYTES)
                    body.write(buffer, 0, count)
                }
            }
            val bytes = body.toByteArray()
            require(bytes.isNotEmpty() && hasImageSignature(bytes))
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth in 1..MAX_DIMENSION && bounds.outHeight in 1..MAX_DIMENSION)
            require(bounds.outWidth.toLong() * bounds.outHeight <= MAX_PIXELS)
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } finally {
            connection.disconnect()
        }
    }

    private fun sampleFor(width: Int, height: Int): Int {
        var sample = 1
        while ((maxOf(width, height) + sample - 1) / sample > 2_048) sample *= 2
        return sample
    }

    private fun hasImageSignature(bytes: ByteArray): Boolean {
        fun starts(prefix: ByteArray) = bytes.size >= prefix.size && bytes.copyOf(prefix.size).contentEquals(prefix)
        return starts(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) ||
            starts(byteArrayOf(-1, -40, -1)) ||
            (bytes.size >= 12 && bytes.copyOfRange(0, 4).contentEquals("RIFF".toByteArray()) &&
                bytes.copyOfRange(8, 12).contentEquals("WEBP".toByteArray())) ||
            (bytes.size >= 6 && (bytes.copyOfRange(0, 6).contentEquals("GIF87a".toByteArray()) ||
                bytes.copyOfRange(0, 6).contentEquals("GIF89a".toByteArray())))
    }
}
