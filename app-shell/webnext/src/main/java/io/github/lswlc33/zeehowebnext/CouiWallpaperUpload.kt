package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min

/** Confirmed multipart wallpaper upload; files are never logged or retained after use. */
internal object CouiWallpaperUpload {
    const val MAIN_TYPE = "2"
    const val SPEED_TYPE = "1"
    const val MAX_SOURCE_BYTES = 24 * 1024 * 1024
    private const val MAX_PIXELS = 32_000_000L
    private const val MAX_OUTPUT_BYTES = 8 * 1024 * 1024
    private const val MAX_RESPONSE_BYTES = 512 * 1024
    private const val UPLOAD_URL = "https://tapi.zeehoev.com/v1.0/app/cfmotoserverapp/vehicle/wallpaper/save"
    private val executor = Executors.newCachedThreadPool { task -> Thread(task, "CouiWallpaperUpload").apply { isDaemon = true } }

    data class Image(val fileName: String, val bytes: ByteArray, val width: Int, val height: Int,
        val sourceSize: WallpaperSourceSize? = null,
    ) {
        init { require(bytes.isNotEmpty() && bytes.size <= MAX_OUTPUT_BYTES) }
    }
    data class FramingPreview(val bitmap: Bitmap, val sourceSize: WallpaperSourceSize)
    data class Outcome(val http: Int, val code: String, val message: String, val wallpaperId: String, val unknown: Boolean) {
        val accepted: Boolean get() = http in 200..299 && code == "10000" && wallpaperId.matches(Regex("[0-9]+"))
    }
    class Uncertain : Exception("UPLOAD_OUTCOME_UNKNOWN")

    private fun readSource(
        context: Context, uri: Uri, checkRead: () -> Unit, inputChanged: (java.io.InputStream?) -> Unit,
    ): Pair<ByteArray, WallpaperSourceSize> {
        checkRead()
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            inputChanged(input)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                checkRead()
                val count = input.read(buffer)
                if (count < 0) break
                require(out.size() + count <= MAX_SOURCE_BYTES) { "SOURCE_TOO_LARGE" }
                out.write(buffer, 0, count)
            }
            inputChanged(null)
            out.toByteArray()
        } ?: throw FileNotFoundException()
        require(bytes.isNotEmpty())
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= MAX_PIXELS) { "INVALID_IMAGE_DIMENSIONS" }
        return bytes to WallpaperSourceSize(bounds.outWidth, bounds.outHeight)
    }

    private fun decodeSource(bytes: ByteArray, sample: Int): Bitmap {
        val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
    }

    /** 有界读取，按目标画布裁剪；实验页用 PNG，云上传用 JPEG。 */
    private fun crop(
        context: Context, uri: Uri, framing: WallpaperFraming, png: Boolean,
        checkRead: () -> Unit, inputChanged: (java.io.InputStream?) -> Unit,
    ): Image {
        val width = framing.pixelWidth
        val height = framing.pixelHeight
        val (bytes, sourceSize) = readSource(context, uri, checkRead, inputChanged)
        val fit = framing.fit(sourceSize)
        val sample = Integer.highestOneBit((1.0 / fit.scale).toInt().coerceAtLeast(1))
        val decoded = decodeSource(bytes, sample)
        var cropped: Bitmap? = null
        return try {
            checkRead()
            cropped = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            // 两种编码只在压缩时分流；预览和发送都使用这次导出的字节，不重新裁取原图。
            val canvas = Canvas(cropped)
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(decoded, null, RectF(fit.left.toFloat(), fit.top.toFloat(),
                (fit.left + fit.drawWidth).toFloat(), (fit.top + fit.drawHeight).toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
            val out = ByteArrayOutputStream()
            check(cropped.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, if (png) 100 else 90, out))
            val encoded = out.toByteArray()
            require(encoded.size in 1..MAX_OUTPUT_BYTES) { "OUTPUT_TOO_LARGE" }
            checkRead()
            Image("wallpaper-${width}x$height.${if (png) "png" else "jpg"}", encoded, width, height, sourceSize)
        } finally {
            if (cropped !== decoded) cropped?.recycle()
            decoded.recycle()
        }
    }

    suspend fun renderEditorPng(context: Context, uri: Uri, framing: WallpaperFraming, isCurrent: () -> Boolean): Image =
        readCrop(context, uri, framing, png = true, isCurrent)

    suspend fun renderEditorJpeg(context: Context, uri: Uri, framing: WallpaperFraming, isCurrent: () -> Boolean): Image =
        readCrop(context, uri, framing, png = false, isCurrent)

    /** 编辑器取消/超时会立即关闭 content 流并取消 worker，迟到位图不能重新进入页面。 */
    private suspend fun readCrop(context: Context, uri: Uri, framing: WallpaperFraming, png: Boolean, isCurrent: () -> Boolean,
    ): Image = readImage(isCurrent) { checkRead, inputChanged ->
        crop(context, uri, framing, png, checkRead, inputChanged)
    }

    suspend fun loadFramingPreview(context: Context, uri: Uri): FramingPreview =
        readImage({ true }) { checkRead, inputChanged ->
            val (bytes, size) = readSource(context, uri, checkRead, inputChanged)
            var sample = 1
            while (maxOf(size.width, size.height) / sample > 1600) sample *= 2
            checkRead()
            FramingPreview(decodeSource(bytes, sample), size)
        }

    private suspend fun <T> readImage(isCurrent: () -> Boolean, read: (() -> Unit, (java.io.InputStream?) -> Unit) -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        val input = AtomicReference<java.io.InputStream?>()
        val future = AtomicReference<Future<*>?>()
        continuation.invokeOnCancellation {
            runCatching { input.getAndSet(null)?.close() }
            future.getAndSet(null)?.cancel(true)
        }
        future.set(executor.submit {
            try {
                val deadline = android.os.SystemClock.elapsedRealtime() + 30_000
                fun checkRead() {
                    check(continuation.isActive && isCurrent() && !Thread.currentThread().isInterrupted &&
                        android.os.SystemClock.elapsedRealtime() < deadline)
                }
                val image = read(::checkRead) { stream ->
                    input.set(stream)
                    if (!continuation.isActive) { input.getAndSet(null)?.close(); throw CancellationException() }
                }
                checkRead()
                if (continuation.isActive) continuation.resume(image)
            } catch (failure: Exception) { if (continuation.isActive) continuation.resumeWithException(failure) }
            finally { runCatching { input.getAndSet(null)?.close() } }
        })
        if (!continuation.isActive) future.getAndSet(null)?.cancel(true)
    }

    /** Sends exactly one request. A socket/response failure is uncertain and must never trigger auto-retry. */
    suspend fun upload(vin: String, token: String, name: String, main: Image, speed: Image?, canvas: WallpaperCanvas, isCurrent: () -> Boolean): Outcome =
        suspendCancellableCoroutine { continuation ->
            require(vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))) { "INVALID_VIN" }
            require(CouiCredentials.validToken(CouiCredentials.cleanToken(token))) { "INVALID_TOKEN" }
            require(name.isNotBlank() && name.length <= 15 && name.none { it.code < 32 }) { "INVALID_NAME" }
            require(main.width == canvas.width && main.height == canvas.height) { "INVALID_MAIN_IMAGE" }
            require(speed == null || speed.width == canvas.speed.pixelWidth && speed.height == canvas.speed.pixelHeight) { "INVALID_SPEED_IMAGE" }
            val connectionRef = AtomicReference<HttpURLConnection?>(null)
            val futureRef = AtomicReference<Future<*>?>(null)
            continuation.invokeOnCancellation {
                connectionRef.getAndSet(null)?.disconnect()
                futureRef.getAndSet(null)?.cancel(true)
            }
            futureRef.set(executor.submit {
                val result = try {
                    check(continuation.isActive && isCurrent()) { "STALE_WALLPAPER" }
                    send(vin, CouiCredentials.cleanToken(token), name, main, speed, connectionRef, isCurrent)
                } catch (cancelled: CancellationException) {
                    if (continuation.isActive) continuation.resumeWithException(cancelled)
                    return@submit
                } catch (_: Throwable) {
                    Outcome(0, "", "上传结果未知。请刷新列表确认，不能重复上传。", "", unknown = true)
                } finally {
                    connectionRef.getAndSet(null)?.disconnect()
                }
                if (continuation.isActive) continuation.resume(result)
            })
            if (!continuation.isActive) futureRef.getAndSet(null)?.cancel(true)
        }

    private fun send(
        vin: String,
        token: String,
        name: String,
        main: Image,
        speed: Image?,
        connectionRef: AtomicReference<HttpURLConnection?>,
        isCurrent: () -> Boolean,
    ): Outcome {
        val query = linkedMapOf("vinNo" to vin, "wallpaperName" to name)
        val encodedQuery = query.entries.sortedBy { it.key }.joinToString("&") { "${android.net.Uri.encode(it.key)}=${android.net.Uri.encode(it.value)}" }
        val boundary = "----CouiWall${UUID.randomUUID().toString().replace("-", "")}"
        val body = multipart(boundary, name, main, speed)
        require(body.size <= 2 * MAX_OUTPUT_BYTES + 64 * 1024)
        if (!isCurrent()) throw CancellationException("STALE_WALLPAPER")
        val signed = CouiCredentials.signApp(query, "")
        val connection = NetworkHttp.open(URL("$UPLOAD_URL?$encodedQuery"), "wallpaper_upload").apply {
            requestMethod = "POST"; connectTimeout = 10_000; readTimeout = 30_000
            instanceFollowRedirects = false; doInput = true; doOutput = true; useCaches = false
        }
        connectionRef.set(connection)
        connection.setRequestProperty("User-Agent", "okhttp/4.9.2")
        connection.setRequestProperty("Accept-Language", "zh-CN")
        connection.setRequestProperty("interfaceversion", "2")
        connection.setRequestProperty("cfmoto-x-param", signed.param)
        connection.setRequestProperty("cfmoto-x-sign", signed.sign)
        connection.setRequestProperty("cfmoto-x-sign-type", "0")
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        connection.setFixedLengthStreamingMode(body.size)
        check(isCurrent() && !Thread.currentThread().isInterrupted) { "STALE_WALLPAPER" }
        connection.outputStream.use { output ->
            var offset = 0
            while (offset < body.size) {
                check(isCurrent() && !Thread.currentThread().isInterrupted) { "STALE_WALLPAPER" }
                val count = min(32 * 1024, body.size - offset)
                output.write(body, offset, count)
                offset += count
            }
        }
        val http = connection.responseCode
        val stream = if (http >= 400) connection.errorStream else connection.inputStream
        val response = stream?.use { input ->
            val out = ByteArrayOutputStream(); val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer); if (n < 0) break
                require(out.size() + n <= MAX_RESPONSE_BYTES) { "RESPONSE_TOO_LARGE" }
                out.write(buffer, 0, n)
            }
            out.toString(StandardCharsets.UTF_8.name())
        }.orEmpty()
        val json = runCatching { org.json.JSONObject(response) }.getOrNull()
            ?: return Outcome(http, "", "上传结果未知。请刷新列表确认，不能重复上传。", "", unknown = true)
        val code = json.opt("code")?.toString().orEmpty()
        if (http !in 200..299) return Outcome(http, code, "", "", unknown = true)
        if (code != "10000") return Outcome(http, code, json.optString("message", "上传失败"), "", unknown = false)
        if (json.opt("data") == false) return Outcome(http, code, json.optString("message", "上传被拒绝"), "", unknown = false)
        val id = json.opt("data").let { if (it == null || it == org.json.JSONObject.NULL) "" else it.toString() }
        return if (id.matches(Regex("[0-9]+"))) Outcome(http, code, "", id, unknown = false)
            else Outcome(http, code, "服务端已接受上传但未提供有效壁纸 ID；请刷新确认", "", unknown = true)
    }

    private fun multipart(boundary: String, name: String, main: Image, speed: Image?): ByteArray {
        val out = ByteArrayOutputStream()
        fun typePart(type: String) {
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"types\"\r\nContent-Type: text/plain\r\n\r\n$type\r\n".toByteArray(StandardCharsets.UTF_8))
        }
        fun mime(fileName: String): String = when {
            fileName.endsWith(".png", ignoreCase = true) -> "image/png"
            fileName.endsWith(".jpg", ignoreCase = true) || fileName.endsWith(".jpeg", ignoreCase = true) -> "image/jpeg"
            fileName.endsWith(".webp", ignoreCase = true) -> "image/webp"
            else -> "image/*"
        }
        fun file(image: Image) {
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"files\"; filename=\"${image.fileName}\"\r\nContent-Type: ${mime(image.fileName)}\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            out.write(image.bytes); out.write("\r\n".toByteArray(StandardCharsets.UTF_8))
        }
        // Official order: all files first, then ordered text/plain types; the name travels in the query.
        file(main)
        if (speed != null) file(speed)
        typePart(MAIN_TYPE)
        if (speed != null) typePart(SPEED_TYPE)
        out.write("--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
        return out.toByteArray()
    }
}
