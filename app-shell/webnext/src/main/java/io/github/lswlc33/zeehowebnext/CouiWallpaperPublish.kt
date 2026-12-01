package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * 壁纸发布到车友商城（`POST /wallpapers`）。
 *
 * 契约来源：服务端 `dashboard/services/wallpaper-market/worker.mjs` 的 `publish()`，与网页版
 * `js/app/media.js` 的 `marketPackage` + FormData 组装逐项对齐。关键点：
 *  - 表单字段固定为 manifest → challenge → author_name → author_avatar? → official_id → created_day → 图片文件；
 *    服务端白名单校验，出现未知字段或多值字段直接拒。
 *  - manifest 用 **v2**、不带 `previews`：这样文件集只有 `main-source.jpg` / `speed-source.jpg`，
 *    不会触发服务端对 `thumb.webp`「≤320 像素且 ≤64KB」的严格校验（原生端没有稳定的 WebP 编码器，
 *    硬造一个 WebP 只会把发布做成「有时成功有时失败」）。
 *  - `official_id` 必须是先经官方 `wallpaper/save` 成功、且审核通过的壁纸 ID：商城只允许展示
 *    已经在车机上生效的作品，不绕过官方审核。
 *
 * 失败一律如实返回原因，不伪造成功；写操作（发布）从不自动重放。
 */
internal object CouiWallpaperPublish {

    data class Outcome(
        val ok: Boolean,
        val marketId: String,
        val duplicate: Boolean,
        val message: String,
        val unknown: Boolean,
    )

    private val executor = Executors.newCachedThreadPool { task ->
        Thread(task, "CouiWallpaperPublish").apply { isDaemon = true }
    }

    /** Only fixed stages/codes and numeric metrics cross this boundary; never request/response text. */
    data class Diagnostic(
        val phase: String,
        val transport: String = "https",
        val elapsedMs: Long = 0,
        val fileBytes: Long = 0,
        val sentBytes: Long = 0,
        val responseBytes: Long = 0,
        val httpStatus: Int = 0,
        val attempt: Int = 0,
        val retries: Int = 0,
        val timeout: Boolean = false,
        val error: String = "",
    )

    /** 每次发布独立持有取消标记和连接，取消旧任务不会断开后来任务的连接。 */
    private class RequestControl(
        private val guard: () -> Unit = {},
        private val active: () -> Boolean = { true },
        private val diagnostic: (Diagnostic) -> Unit = {},
        private val requestScope: CouiFeatureRequestScope? = null,
    ) {
        private val connection = AtomicReference<HttpURLConnection?>()
        private val startedAt = System.nanoTime()
        private val attempts = java.util.concurrent.atomic.AtomicInteger()

        fun nextAttempt(): Int = attempts.incrementAndGet()
        fun emit(event: Diagnostic) {
            runCatching { diagnostic(event.copy(elapsedMs = ((System.nanoTime() - startedAt) / 1_000_000).coerceAtLeast(0))) }
        }

        fun check() {
            requestScope?.checkCurrent()
            if (!active() || Thread.currentThread().isInterrupted) throw CancellationException("WALLPAPER_PUBLISH_CANCELLED")
            try { guard() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                throw CancellationException("STALE_WALLPAPER_PUBLISH").apply { initCause(failure) }
            }
            if (!active() || Thread.currentThread().isInterrupted) throw CancellationException("WALLPAPER_PUBLISH_CANCELLED")
        }

        fun attach(value: HttpURLConnection) {
            connection.set(value)
            requestScope?.attach(value)
            check()
        }

        fun disconnect() { release(connection.getAndSet(null)) }

        fun release(value: HttpURLConnection?) {
            if (value != null) {
                connection.compareAndSet(value, null)
                if (requestScope != null) requestScope.release(value) else runCatching { value.disconnect() }
            }
        }
    }

    private const val TIMEOUT_CONNECT = 10_000
    private const val TIMEOUT_READ = 60_000
    private const val LIMIT_RESPONSE = 256 * 1024
    private const val LIMIT_BODY = 16 * 1024 * 1024 - 64 * 1024

    private val sessions = LinkedHashMap<String, Pair<String, Long>>()

    /** 市场站点配置：siteKey 用于 Turnstile，localTest 表示本地调试直接放行。 */
    @androidx.annotation.WorkerThread
    fun config(base: String, requestScope: CouiFeatureRequestScope): JSONObject? {
        requestScope.checkCurrent()
        val reply = read(base + "/config", "GET", null, null, null, control = RequestControl(requestScope = requestScope)) ?: return null
        if (reply.first !in 200..299) return null
        return runCatching { JSONObject(String(reply.second, Charsets.UTF_8)) }.getOrNull()
    }

    /**
     * 组装 v2 方案。坐标按「源图即最终图」写：zoom 1、pan 0，速度卡居中叠在整屏图上。
     * 服务端 `WM.validate` 会复算这些值，写错会直接拒绝，所以这里不做任何猜测。
     */
    fun manifest(name: String, hasSpeed: Boolean, canvas: WallpaperCanvas): String {
        val box = canvas.speed
        val layers = JSONArray()
        layers.put(JSONObject()
            .put("key", "main").put("source", "main")
            .put("width", canvas.width).put("height", canvas.height)
            .put("zoom", 1).put("panX", 0).put("panY", 0))
        if (hasSpeed) {
            layers.put(JSONObject()
                .put("key", "speed").put("source", "speed")
                .put("width", box.pixelWidth).put("height", box.pixelHeight)
                .put("zoom", 1).put("panX", 0).put("panY", 0))
        }
        val order = JSONArray().put("main").apply { if (hasSpeed) put("speed") }
        return JSONObject()
            .put("v", 2)
            .put("name", name.trim().take(24))
            .put("canvas", JSONObject().put("w", canvas.width).put("h", canvas.height))
            // 保留旧版几何的小数精度；源图像素尺寸单独四舍五入，800×480 也可保存。
            .put("speedBox", JSONObject().put("w", box.width).put("h", box.height).put("left", box.left).put("top", box.top))
            .put("layers", layers)
            .put("order", order)
            .toString()
    }

    /** 北京时间自然日：服务端按 `chinaDay()` 校验 created_day 不得晚于今天。 */
    fun createdDay(): String {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        format.timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        return format.format(Date())
    }

    fun validId(value: String?): String? = value?.trim()?.takeIf { it.matches(Regex("[0-9]{1,32}")) }

    /**
     * 发布自行进入工作线程。调用方必须传账号/车辆身份 guard；页面协程取消会立即断开在途连接。
     * guard 失败或协程取消始终抛 CancellationException，不把旧任务包装成可重试的业务失败。
     */
    suspend fun publish(
        base: String,
        accountToken: String,
        manifest: String,
        challenge: String,
        author: String,
        officialId: String,
        createdDay: String,
        main: CouiWallpaperUpload.Image,
        speed: CouiWallpaperUpload.Image?,
        guard: () -> Unit,
        requestScope: CouiFeatureRequestScope? = null,
        diagnostic: (Diagnostic) -> Unit = {},
    ): Outcome = suspendCancellableCoroutine { continuation ->
        val control = RequestControl(guard, { continuation.isActive }, diagnostic, requestScope)
        val future = AtomicReference<Future<*>?>()
        continuation.invokeOnCancellation {
            control.emit(Diagnostic("cancelled", error = "cancelled"))
            control.disconnect()
            future.getAndSet(null)?.cancel(true)
        }
        future.set(executor.submit {
            try {
                control.check()
                control.emit(Diagnostic("publish_start", fileBytes = main.bytes.size.toLong() + (speed?.bytes?.size ?: 0)))
                val result = publishBlocking(base, accountToken, manifest, challenge, author, officialId, createdDay, main, speed, control)
                control.check()
                control.emit(Diagnostic(if (result.ok) "publish_complete" else if (result.unknown) "result_unknown" else "publish_rejected"))
                if (continuation.isActive) continuation.resume(result)
            } catch (failure: Exception) {
                control.emit(Diagnostic(if (failure is CancellationException) "cancelled" else "publish_failed",
                    error = if (failure is CancellationException) "cancelled" else "internal_failed"))
                if (continuation.isActive) continuation.resumeWithException(failure)
            } finally { control.disconnect() }
        })
        if (!continuation.isActive) future.getAndSet(null)?.cancel(true)
    }

    private fun publishBlocking(
        base: String,
        accountToken: String,
        manifest: String,
        challenge: String,
        author: String,
        officialId: String,
        createdDay: String,
        main: CouiWallpaperUpload.Image,
        speed: CouiWallpaperUpload.Image?,
        control: RequestControl,
    ): Outcome {
        control.check()
        val safeOfficial = validId(officialId)
            ?: return Outcome(false, "", false, "缺少已通过审核的官方壁纸 ID，未发布", false)
        if (manifest.toByteArray(Charsets.UTF_8).size > 8192)
            return Outcome(false, "", false, "壁纸方案超出 8192 字节", false)
        val files = buildList {
            add(Triple("main-source.jpg", main.bytes, "image/jpeg"))
            if (speed != null) add(Triple("speed-source.jpg", speed.bytes, "image/jpeg"))
        }
        val boundary = "----CouiPublish" + UUID.randomUUID().toString().replace("-", "")
        val body = multipart(boundary, listOf(
            "manifest" to manifest,
            "challenge" to challenge,
            "author_name" to author.trim().take(80),
            "official_id" to safeOfficial,
            "created_day" to createdDay,
        ), files)
        if (body.size > LIMIT_BODY) return Outcome(false, "", false, "整套壁纸超出 16MB 限制", false)
        val ticket = session(base, accountToken, control)
            ?: return Outcome(false, "", false, "市场会话验证失败", false)
        control.check()
        val reply = read(base + "/wallpapers", "POST", body, boundary, ticket, control = control, stage = "upload")
            ?: return Outcome(false, "", false, "网络不可用，发布结果未知", true)
        control.check()
        if (reply.first == 401) synchronized(sessions) { sessions.remove(base + "\n" + accountToken) }
        val json = runCatching { JSONObject(String(reply.second, Charsets.UTF_8)) }.getOrNull()
        if (json == null) {
            // 服务端已收但回执读不懂：不能当失败重发，只能让用户刷新列表确认。
            return Outcome(false, "", false, "服务端返回内容无法解析，请刷新商城确认", true)
        }
        if (reply.first !in 200..299) {
            val text = json.optString("error").replace(Regex("[\\u0000-\\u001f\\u007f]"), "").trim()
            return Outcome(false, "", false, text.ifBlank { "发布失败（HTTP ${reply.first}）" }, false)
        }
        control.check()
        if (json.opt("data") == false || json.opt("ok") == false) return Outcome(false, "", false, "服务端拒绝发布", false)
        if (json.optBoolean("canceled", false)) return Outcome(false, "", false, "这套壁纸已撤回", false)
        val id = json.optString("id").trim()
        if (!id.matches(Regex("[a-f0-9]{64}"))) return Outcome(false, "", false, "服务端已接受但未返回作品 ID", true)
        return Outcome(true, id, json.optBoolean("duplicate", false), "", false)
    }

    /** 市场会话票据：同一 (base, token) 30 分钟内复用，过期重新核验。 */
    private fun session(base: String, token: String, control: RequestControl): String? {
        control.check()
        val key = base + "\n" + token
        synchronized(sessions) {
            sessions[key]?.let { (ticket, expires) ->
                if (expires > System.currentTimeMillis() + 30_000L) { control.check(); return ticket }
            }
        }
        val reply = read(base + "/session", "POST", null, null, null, bearer = token, control = control, stage = "session") ?: return null
        control.check()
        if (reply.first !in 200..299) return null
        val json = runCatching { JSONObject(String(reply.second, Charsets.UTF_8)) }.getOrNull() ?: return null
        val ticket = json.optString("token")
        if (ticket.length !in 20..1024 || ticket.any { it.code < 33 || it.code > 126 }) return null
        val expires = json.optLong("expiresAt", 0L).takeIf { it > System.currentTimeMillis() + 30_000L }
            ?: (System.currentTimeMillis() + 30 * 60_000L)
        synchronized(sessions) {
            if (sessions.size >= 8) sessions.keys.firstOrNull()?.let { sessions.remove(it) }
            sessions[key] = ticket to expires
        }
        control.check()
        return ticket
    }

    private fun multipart(
        boundary: String,
        fields: List<Pair<String, String>>,
        files: List<Triple<String, ByteArray, String>>,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val crlf = "\r\n"
        for ((key, value) in fields) {
            out.write(("--$boundary$crlf" +
                "Content-Disposition: form-data; name=\"$key\"$crlf$crlf").toByteArray(Charsets.UTF_8))
            out.write(value.toByteArray(Charsets.UTF_8))
            out.write(crlf.toByteArray(Charsets.UTF_8))
        }
        for ((name, bytes, type) in files) {
            require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}"))) { "图片字段名无效" }
            out.write(("--$boundary$crlf" +
                "Content-Disposition: form-data; name=\"$name\"; filename=\"$name\"$crlf" +
                "Content-Type: $type$crlf$crlf").toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.write(crlf.toByteArray(Charsets.UTF_8))
        }
        out.write(("--$boundary--$crlf").toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    private fun read(
        url: String,
        method: String,
        body: ByteArray?,
        boundary: String?,
        ticket: String?,
        bearer: String? = null,
        control: RequestControl = RequestControl(),
        stage: String = "config",
    ): Pair<Int, ByteArray>? {
        control.check()
        val target = runCatching { URL(url) }.getOrNull() ?: return null
        if (target.protocol != "https" || target.userInfo != null ||
            (target.port != -1 && target.port != 443) || !target.host.orEmpty().contains('.')) return null
        var connection: HttpURLConnection? = null
        val attempt = control.nextAttempt()
        var sentBytes = 0L
        var responseBytes = 0L
        var httpStatus = 0
        fun emit(suffix: String, error: String = "", timeout: Boolean = false) = control.emit(Diagnostic(
            "${stage}_$suffix", fileBytes = body?.size?.toLong() ?: 0, sentBytes = sentBytes,
            responseBytes = responseBytes, httpStatus = httpStatus, attempt = attempt, timeout = timeout, error = error))
        emit("start")
        return try {
            control.check()
            connection = NetworkHttp.open(target, "wallpaper_publish")
            // 先登记再做任何可能连接服务器的操作；登记时发现取消也由 finally 回收。
            control.attach(connection)
            connection.requestMethod = method
            connection.connectTimeout = TIMEOUT_CONNECT
            connection.readTimeout = TIMEOUT_READ
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            if (ticket != null) connection.setRequestProperty("X-Market-Token", ticket)
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                connection.setRequestProperty("Content-Type",
                    if (boundary != null) "multipart/form-data; boundary=$boundary" else "application/json")
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                control.check()
                connection.outputStream.use { output ->
                    try {
                        control.check()
                        var offset = 0
                        while (offset < body.size) {
                            control.check()
                            val count = minOf(32768, body.size - offset)
                            output.write(body, offset, count)
                            sentBytes += count
                            control.check()
                            offset += count
                        }
                        control.check()
                        output.flush()
                        control.check()
                    } catch (failure: Exception) {
                        // 先断连接再关闭正文流，避免取消后的 close 隐式冲刷未发送的字节。
                        control.disconnect()
                        throw failure
                    }
                }
                control.check()
            }
            control.check()
            val status = connection.responseCode
            httpStatus = status
            control.check()
            val out = ByteArrayOutputStream()
            val response = if (status >= 400) connection.errorStream else connection.inputStream
            control.check()
            response?.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    control.check()
                    val count = input.read(buffer)
                    control.check()
                    if (count < 0) break
                    if (out.size() + count > LIMIT_RESPONSE) { emit("failed", "response_too_large"); return null }
                    out.write(buffer, 0, count)
                    responseBytes += count
                }
            }
            control.check()
            emit("complete", if (status in 200..299) "" else "http_rejected")
            status to out.toByteArray()
        } catch (cancelled: CancellationException) {
            emit("cancelled", "cancelled")
            throw cancelled
        } catch (failure: Exception) {
            val code = when (failure) {
                is java.net.SocketTimeoutException -> "timeout"
                is javax.net.ssl.SSLException -> "tls_failed"
                is java.net.ConnectException -> "connect_failed"
                is java.net.UnknownHostException -> "dns_failed"
                is java.io.IOException -> "io_failed"
                else -> "internal_failed"
            }
            emit("failed", code, failure is java.net.SocketTimeoutException)
            control.check()
            null
        } finally { control.release(connection) }
    }

}

/** 提取发布需要的最小信息，供 UI 层展示与重试判断。 */
internal fun JSONObject.marketPublishError(): String =
    optString("error").replace(Regex("[\\u0000-\\u001f\\u007f]"), "").trim().take(160)