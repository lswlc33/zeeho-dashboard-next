package io.github.lswlc33.zeehowebnext

import android.content.Context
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

    private class Failure(val text: String) : Exception(text)

    private const val TIMEOUT_CONNECT = 10_000
    private const val TIMEOUT_READ = 60_000
    private const val LIMIT_RESPONSE = 256 * 1024
    private const val LIMIT_BODY = 16 * 1024 * 1024 - 64 * 1024

    private val sessions = LinkedHashMap<String, Pair<String, Long>>()

    /** 市场站点配置：siteKey 用于 Turnstile，localTest 表示本地调试直接放行。 */
    @androidx.annotation.WorkerThread
    fun config(base: String): JSONObject? {
        val reply = read(base + "/config", "GET", null, null, null) ?: return null
        if (reply.first !in 200..299) return null
        return runCatching { JSONObject(String(reply.second, Charsets.UTF_8)) }.getOrNull()
    }

    /**
     * 组装 v2 方案。坐标按「源图即最终图」写：zoom 1、pan 0，速度卡居中叠在整屏图上。
     * 服务端 `WM.validate` 会复算这些值，写错会直接拒绝，所以这里不做任何猜测。
     */
    fun manifest(name: String, hasSpeed: Boolean): String {
        val layers = JSONArray()
        layers.put(JSONObject()
            .put("key", "main").put("source", "main")
            .put("width", 1024).put("height", 600)
            .put("zoom", 1).put("panX", 0).put("panY", 0))
        if (hasSpeed) {
            layers.put(JSONObject()
                .put("key", "speed").put("source", "speed")
                .put("width", 307).put("height", 460)
                .put("zoom", 1).put("panX", 0).put("panY", 0))
        }
        val order = JSONArray().put("main").apply { if (hasSpeed) put("speed") }
        return JSONObject()
            .put("v", 2)
            .put("name", name.trim().take(24))
            .put("canvas", JSONObject().put("w", 1024).put("h", 600))
            // 速度卡居中：左 358.5 = (1024-307)/2，上 70 = (600-460)/2；服务端只校验数值范围与精度。
            .put("speedBox", JSONObject().put("w", 307).put("h", 460).put("left", 358.5).put("top", 70))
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

    @androidx.annotation.WorkerThread
    fun publish(
        base: String,
        accountToken: String,
        manifest: String,
        challenge: String,
        author: String,
        officialId: String,
        createdDay: String,
        main: CouiWallpaperUpload.Image,
        speed: CouiWallpaperUpload.Image?,
    ): Outcome {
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
        val ticket = session(base, accountToken)
            ?: return Outcome(false, "", false, "市场会话验证失败", false)
        val reply = read(base + "/wallpapers", "POST", body, boundary, ticket)
            ?: return Outcome(false, "", false, "网络不可用，发布结果未知", true)
        if (reply.first == 401) sessions.remove(base + "\n" + accountToken)
        val json = runCatching { JSONObject(String(reply.second, Charsets.UTF_8)) }.getOrNull()
        if (json == null) {
            // 服务端已收但回执读不懂：不能当失败重发，只能让用户刷新列表确认。
            return Outcome(false, "", false, "服务端返回内容无法解析，请刷新商城确认", true)
        }
        if (reply.first !in 200..299) {
            val text = json.optString("error").replace(Regex("[\\u0000-\\u001f\\u007f]"), "").trim()
            return Outcome(false, "", false, text.ifBlank { "发布失败（HTTP ${reply.first}）" }, false)
        }
        if (json.optBoolean("canceled", false)) return Outcome(false, "", false, "这套壁纸已撤回", false)
        val id = json.optString("id").trim()
        if (!id.matches(Regex("[a-f0-9]{64}"))) return Outcome(false, "", false, "服务端已接受但未返回作品 ID", true)
        return Outcome(true, id, json.optBoolean("duplicate", false), "", false)
    }

    /** 市场会话票据：同一 (base, token) 30 分钟内复用，过期重新核验。 */
    private fun session(base: String, token: String): String? {
        val key = base + "\n" + token
        synchronized(sessions) {
            sessions[key]?.let { (ticket, expires) ->
                if (expires > System.currentTimeMillis() + 30_000L) return ticket
            }
        }
        val reply = read(base + "/session", "POST", null, null, null, bearer = token) ?: return null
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
    ): Pair<Int, ByteArray>? {
        val target = runCatching { URL(url) }.getOrNull() ?: return null
        if (target.protocol != "https" || target.userInfo != null ||
            (target.port != -1 && target.port != 443) || !target.host.orEmpty().contains('.')) return null
        var connection: HttpURLConnection? = null
        return try {
            connection = (target.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = TIMEOUT_CONNECT
                readTimeout = TIMEOUT_READ
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept", "application/json")
            }
            if (ticket != null) connection.setRequestProperty("X-Market-Token", ticket)
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                connection.setRequestProperty(
                    "Content-Type",
                    if (boundary != null) "multipart/form-data; boundary=$boundary" else "application/json",
                )
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val out = ByteArrayOutputStream()
            (if (status >= 400) connection.errorStream else connection.inputStream)?.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (out.size() + count > LIMIT_RESPONSE) return null
                    out.write(buffer, 0, count)
                }
            }
            status to out.toByteArray()
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}

/** 提取发布需要的最小信息，供 UI 层展示与重试判断。 */
internal fun JSONObject.marketPublishError(): String =
    optString("error").replace(Regex("[\\u0000-\\u001f\\u007f]"), "").trim().take(160)