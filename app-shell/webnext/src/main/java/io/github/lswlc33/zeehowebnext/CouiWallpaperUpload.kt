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
import kotlin.math.max
import kotlin.math.min
import java.security.MessageDigest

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
    data class Outcome(val http: Int, val code: String, val message: String, val wallpaperId: String, val unknown: Boolean) {
        val accepted: Boolean get() = http in 200..299 && code == "10000" && wallpaperId.matches(Regex("[0-9]+"))
    }
    class Uncertain : Exception("UPLOAD_OUTCOME_UNKNOWN")

    /** 有界读取，按目标画布裁剪；实验页用 PNG，云上传用 JPEG。 */
    private fun crop(
        context: Context, uri: Uri, width: Int, height: Int,
        png: Boolean = false, zoom: Float = 1f, panX: Float = 0f, panY: Float = 0f,
        isCurrent: () -> Boolean = { true }, inputChanged: (java.io.InputStream?) -> Unit = {},
        framing: WallpaperFraming? = null,
    ): Image {
        require(width in 1..4096 && height in 1..4096)
        require(zoom.isFinite() && zoom in 1f..4f && panX in -1f..1f && panY in -1f..1f)
        val deadline = android.os.SystemClock.elapsedRealtime() + 30_000
        fun checkRead() { check(isCurrent() && !Thread.currentThread().isInterrupted && android.os.SystemClock.elapsedRealtime() < deadline) }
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
        val sourceSize = WallpaperSourceSize(bounds.outWidth, bounds.outHeight)
        val fit = framing?.fit(sourceSize)
        val sample = if (fit == null) calculateInSampleSize(bounds.outWidth, bounds.outHeight, (width * zoom).toInt(), (height * zoom).toInt())
            else Integer.highestOneBit((1.0 / fit.scale).toInt().coerceAtLeast(1))
        val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        var cropped: Bitmap? = null
        return try {
            checkRead()
            cropped = if (fit == null) centerCrop(decoded, width, height, zoom, panX, panY)
                else Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                    // 画整张采样原图，不先截整数源矩形；与取景/一键对齐共用仪表坐标。
                    val canvas = Canvas(this)
                    canvas.drawColor(Color.BLACK)
                    canvas.drawBitmap(decoded, null, RectF(fit.left.toFloat(), fit.top.toFloat(),
                        (fit.left + fit.drawWidth).toFloat(), (fit.top + fit.drawHeight).toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
                }
            val out = ByteArrayOutputStream()
            check(cropped.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, out))
            val encoded = out.toByteArray()
            require(encoded.size in 1..MAX_OUTPUT_BYTES) { "OUTPUT_TOO_LARGE" }
            checkRead()
            Image("wallpaper-${width}x$height.${if (png) "png" else "jpg"}", encoded, width, height, if (fit != null) sourceSize else null)
        } finally {
            if (cropped !== decoded) cropped?.recycle()
            decoded.recycle()
        }
    }

    suspend fun renderEditorPng(context: Context, uri: Uri, framing: WallpaperFraming, isCurrent: () -> Boolean): Image =
        readCrop(context, uri, framing.pixelWidth, framing.pixelHeight, 1f, 0f, 0f, isCurrent, true, framing)

    suspend fun cropLocal(context: Context, uri: Uri, width: Int, height: Int, zoom: Float, panX: Float, panY: Float,
        isCurrent: () -> Boolean, png: Boolean = true,
    ): Image = readCrop(context, uri, width, height, zoom, panX, panY, isCurrent, png, null)

    /** 编辑器取消/超时会立即关闭 content 流并取消 worker，迟到位图不能重新进入页面。 */
    private suspend fun readCrop(context: Context, uri: Uri, width: Int, height: Int, zoom: Float, panX: Float, panY: Float,
        isCurrent: () -> Boolean, png: Boolean, framing: WallpaperFraming?,
    ): Image = suspendCancellableCoroutine { continuation ->
        val input = AtomicReference<java.io.InputStream?>()
        val future = AtomicReference<Future<*>?>()
        continuation.invokeOnCancellation {
            runCatching { input.getAndSet(null)?.close() }
            future.getAndSet(null)?.cancel(true)
        }
        future.set(executor.submit {
            try {
                val image = crop(context, uri, width, height, png, zoom, panX, panY,
                    { continuation.isActive && isCurrent() }, { stream ->
                        input.set(stream)
                        if (!continuation.isActive) { input.getAndSet(null)?.close(); throw CancellationException() }
                    }, framing)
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
            require(name.isNotBlank() && name.length <= 80 && name.none { it.code < 32 }) { "INVALID_NAME" }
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
        val query = linkedMapOf("vinNo" to vin)
        val encodedQuery = query.entries.sortedBy { it.key }.joinToString("&") { "${android.net.Uri.encode(it.key)}=${android.net.Uri.encode(it.value)}" }
        val boundary = "----CouiWall${UUID.randomUUID().toString().replace("-", "")}"
        val body = multipart(boundary, name, main, speed)
        require(body.size <= 2 * MAX_OUTPUT_BYTES + 64 * 1024)
        if (!isCurrent()) throw CancellationException("STALE_WALLPAPER")
        val signed = CouiCredentials.signApp(query, "")
        val connection = (URL("$UPLOAD_URL?$encodedQuery").openConnection() as HttpURLConnection).apply {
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
        fun field(field: String, value: String) {
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$field\"\r\n\r\n$value\r\n".toByteArray(StandardCharsets.UTF_8))
        }
        fun file(image: Image, type: String) {
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"files\"; filename=\"${image.fileName}\"\r\nContent-Type: image/jpeg\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            out.write(image.bytes); out.write("\r\n".toByteArray(StandardCharsets.UTF_8))
            field("types", type)
        }
        field("wallpaperName", name)
        file(main, MAIN_TYPE)
        if (speed != null) file(speed, SPEED_TYPE)
        out.write("--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
        return out.toByteArray()
    }

    private fun calculateInSampleSize(sourceWidth: Int, sourceHeight: Int, targetWidth: Int, targetHeight: Int): Int {
        val scale = max(targetWidth.toDouble() / sourceWidth, targetHeight.toDouble() / sourceHeight)
        if (scale >= 1.0) return 1
        return (1.0 / scale).toInt().coerceAtLeast(1).let { sample -> Integer.highestOneBit(sample) }
    }

    private fun centerCrop(source: Bitmap, targetWidth: Int, targetHeight: Int, zoom: Float, panX: Float, panY: Float): Bitmap {
        val scale = max(targetWidth.toDouble() / source.width, targetHeight.toDouble() / source.height) * zoom
        val cropWidth = (targetWidth / scale).toInt().coerceIn(1, source.width)
        val cropHeight = (targetHeight / scale).toInt().coerceIn(1, source.height)
        val left = ((source.width - cropWidth) * (panX + 1) / 2).toInt().coerceIn(0, source.width - cropWidth)
        val top = ((source.height - cropHeight) * (panY + 1) / 2).toInt().coerceIn(0, source.height - cropHeight)
        return Bitmap.createBitmap(source, left, top, cropWidth, cropHeight).let { cropped ->
            if (cropped.width == targetWidth && cropped.height == targetHeight) cropped
            else Bitmap.createScaledBitmap(cropped, targetWidth, targetHeight, true).also { if (cropped !== source) cropped.recycle() }
        }
    }
}
