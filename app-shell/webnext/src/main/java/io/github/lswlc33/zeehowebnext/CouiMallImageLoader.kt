package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Mall-only CDN reader for image endpoints that redirect or omit a strict content length. */
internal object CouiMallImageLoader {
    private const val TAG = "CouiMallImage"
    private const val MAX_BYTES = 3L * 1024L * 1024L
    private const val MAX_DIMENSION = 8_192
    private const val MAX_PIXELS = 40_000_000L
    private const val MAX_REDIRECTS = 3
    private const val MEMORY_KB = 16 * 1024

    // Decoded frames survive scrolling and re-entering the page; the remote cache above is cold for
    // every mall URL, so without this each list cell re-downloads on recomposition.
    private val memory = object : LruCache<String, Bitmap>(MEMORY_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val flights = ConcurrentHashMap<String, Mutex>()

    fun peek(rawUrl: String): Bitmap? = if (rawUrl.isBlank()) null else memory.get(rawUrl)

    /**
     * Downloads and decodes off the UI thread. Compose runs LaunchedEffect on the main dispatcher,
     * where the blocking socket read raises NetworkOnMainThreadException, so the hop lives here and
     * callers only ever see the suspend function.
     */
    suspend fun load(rawUrl: String): Bitmap? {
        if (rawUrl.isBlank()) return null
        peek(rawUrl)?.let { return it }
        return withContext(Dispatchers.IO) {
            val lock = flights.computeIfAbsent(rawUrl) { Mutex() }
            try {
                lock.withLock {
                    peek(rawUrl) ?: runCatching { URI(rawUrl) }
                        .getOrNull()?.let { loadAt(it, 0) }
                        ?.also { memory.put(rawUrl, it) }
                }
            } finally {
                flights.remove(rawUrl, lock)
            }
        }
    }

    private fun loadAt(target: URI, redirects: Int): Bitmap? {
        // Every rejection below used to disappear into runCatching. The step name is the only way to
        // tell a CDN redirect apart from a bad scheme, a text/html body or a size rejection on device.
        var step = "parse"
        try {
            require(VehicleAssetUrls.parse(target.toString()) != null)
            val host = target.host ?: error("mall_image_host")
            step = "dns"
            require(InetAddress.getAllByName(host).all(VehicleAssetUrls::isPublic))
            step = "open"
            val connection = NetworkHttp.open(URL(target.toString()), "mall_image")
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 7_000
                connection.readTimeout = 7_000
                connection.setRequestProperty("Accept", "image/avif,image/webp,image/png,image/jpeg,image/gif,*/*")
                step = "status"
                val status = connection.responseCode
                if (status in 300..399) {
                    require(redirects < MAX_REDIRECTS)
                    val location = connection.getHeaderField("Location") ?: error("mall_image_redirect")
                    return loadAt(target.resolve(location), redirects + 1)
                }
                step = "http:$status"
                require(status == HttpURLConnection.HTTP_OK)
                val mime = connection.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
                step = "mime:$mime"
                require(mime.startsWith("image/") || mime == "application/octet-stream")
                val declared = connection.contentLengthLong
                step = "length:$declared"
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
                step = "signature:${bytes.size}"
                require(bytes.isNotEmpty() && hasImageSignature(bytes))
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                step = "bounds:${bounds.outWidth}x${bounds.outHeight}"
                require(bounds.outWidth in 1..MAX_DIMENSION && bounds.outHeight in 1..MAX_DIMENSION)
                require(bounds.outWidth.toLong() * bounds.outHeight <= MAX_PIXELS)
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                step = "decode"
                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                val note = "ok host=${target.host} bytes=${bytes.size} mime=$mime size=${bounds.outWidth}x${bounds.outHeight} bitmap=${decoded != null}"
                Log.i(TAG, note)
                return decoded
            } finally {
                connection.disconnect()
            }
        } catch (e: Throwable) {
            val note = "fail step=$step host=${target.host} scheme=${target.scheme} port=${target.port} len=${target.toString().length} :: ${e.message}"
            Log.w(TAG, note)
            return null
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