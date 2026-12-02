// 音效上传契约已按原生客户端抓包校准：无 query、无 cfmoto 签名，
// multipart 顺序固定为 file → vinNo → name；只接受完整、匹配的对象回执。
// 上传无幂等键：结果未知必须回读确认，绝不自动重试。
package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.net.Uri
import androidx.annotation.WorkerThread
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

internal object CouiAudioUpload {
    /** 与原版一致：文件不超过 200KB。 */
    const val MAX_BYTES = 200_000
    private const val MAX_RESPONSE_BYTES = 512 * 1024
    private const val UPLOAD_PATH = "/v1.0/app/cfmotoserverapp/vehicleSet/customAudio/add"

    private const val TAG = "音效上传"
    private const val PREFS = "coui_audio_upload_attempts"

    data class Picked(val bytes: ByteArray, val fileName: String, val mime: String, val sha256: String)

    data class Outcome(
        val http: Int,
        val code: String,
        val message: String,
        val unknown: Boolean,
        /** 只有服务端明确接受了才为 true。 */
        val accepted: Boolean,
        /** 用于列表回读核对，不能只用同名条目冒充本次上传。 */
        val receiptId: String = "",
    )

    /** 读取并校验用户选中的音频（大小/类型），失败返回原因。 */
    @WorkerThread
    fun pick(context: Context, uri: Uri, maxBytes: Int = MAX_BYTES): Result<Picked> {
        require(maxBytes in MAX_BYTES..(10 * 1024 * 1024))
        val resolver = context.contentResolver
        val type = resolver.getType(uri).orEmpty().lowercase()
        val fileName = queryName(context, uri).ifBlank { "audio" }
        if (!type.startsWith("audio/") && !Regex("\\.(wav|mp3|m4a|aac|ogg|flac)$", RegexOption.IGNORE_CASE).containsMatchIn(fileName)) {
            return Result.failure(IllegalArgumentException("不是音频文件"))
        }
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(output.size() + n <= maxBytes) { "文件超过处理上限" }
                output.write(buffer, 0, n)
            }
            output.toByteArray()
        } ?: return Result.failure(IllegalStateException("无法读取所选文件"))
        if (bytes.isEmpty()) return Result.failure(IllegalArgumentException("文件为空"))
        val mime = when {
            type.startsWith("audio/") -> type
            fileName.endsWith(".mp3", true) -> "audio/mpeg"
            fileName.endsWith(".m4a", true) -> "audio/mp4"
            fileName.endsWith(".aac", true) -> "audio/aac"
            fileName.endsWith(".ogg", true) -> "audio/ogg"
            fileName.endsWith(".flac", true) -> "audio/flac"
            else -> "audio/wav"
        }
        return Result.success(Picked(bytes, fileName, mime, bytes.sha256Hex()))
    }

    /**
     * 发送一次上传。**调用方必须先落一次尝试票据**（同一 VIN + 同一文件 + 同一名称只发一次），
     * 避免结果未知时重复提交产生重复音效。
     */
    @WorkerThread
    fun upload(
        vin: String,
        token: String,
        name: String,
        picked: Picked,
        requestScope: CouiFeatureRequestScope? = null,
        isCurrent: (() -> Boolean)? = null,
    ): Outcome {
        require(vin.isNotBlank() && token.isNotBlank())
        require(name.isNotBlank() && name.length in 1..30) { "名称长度必须在 1–30 字" }
        require(picked.bytes.size in 1..MAX_BYTES) { "上传文件必须在 200KB 以内" }
        val boundary = "----CouiAudio${UUID.randomUUID().toString().replace("-", "")}"
        val body = multipart(boundary, vin, name, picked)
        require(body.size <= MAX_BYTES + 64 * 1024)
        var connection: HttpURLConnection? = null
        // 获取输出流也可能已经发出请求头；此后取消不能声称撤回服务端副作用。
        var mayHaveSent = false
        fun current() = !Thread.currentThread().isInterrupted && requestScope?.isActive != false && isCurrent?.invoke() != false
        fun cancelled() = Outcome(0, "CANCELLED", "", unknown = mayHaveSent, accepted = false)
        return try {
            if (!current()) return cancelled()
            connection = NetworkHttp.open(URL("https://tapi.zeehoev.com$UPLOAD_PATH"), "audio_upload")
            requestScope?.attach(connection)
            connection.apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                doInput = true
                doOutput = true
                useCaches = false
            }
            connection.setRequestProperty("User-Agent", "okhttp/4.9.2")
            connection.setRequestProperty("Accept-Language", "zh-CN")
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.setFixedLengthStreamingMode(body.size)
            if (!current()) return cancelled()
            mayHaveSent = true
            connection.outputStream.use { output ->
                if (!current()) return cancelled()
                output.write(body)
            }
            if (!current()) return cancelled()
            val http = connection.responseCode
            val stream = if (http >= 400) connection.errorStream else connection.inputStream
            val text = stream?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    if (!current()) return cancelled()
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(out.size() + n <= MAX_RESPONSE_BYTES) { "RESPONSE_TOO_LARGE" }
                    out.write(buffer, 0, n)
                }
                out.toString(Charsets.UTF_8.name())
            }.orEmpty()
            if (!current()) return cancelled()
            val json = runCatching { org.json.JSONObject(text) }.getOrNull()
                ?: return Outcome(http, "", "", unknown = true, accepted = false)
            val code = json.opt("code")?.toString().orEmpty()
            if (http !in 200..299) return Outcome(http, code, "", unknown = true, accepted = false)
            if (code.isBlank() || code == "null") return Outcome(http, code, "", unknown = true, accepted = false)
            if (code != "10000") return Outcome(http, code, "", unknown = false, accepted = false)
            val receiptId = receiptId(json.optJSONObject("data"), name, picked)
            Outcome(http, code, "", unknown = receiptId == null, accepted = receiptId != null, receiptId = receiptId.orEmpty())
        } catch (_: java.util.concurrent.CancellationException) {
            cancelled()
        } catch (_: Exception) {
            // 异常可能含 URL 或请求上下文，不把它回显到界面或日志。
            Outcome(0, "NETWORK", "", unknown = mayHaveSent, accepted = false)
        } finally {
            connection?.let { if (requestScope != null) requestScope.release(it) else it.disconnect() }
        }
    }

    private fun receiptId(data: org.json.JSONObject?, name: String, picked: Picked): String? {
        data ?: return null
        val fields = listOf("id", "showName", "audioMd5", "audioUrl", "audioType", "audioNo", "createDate", "source")
            .associateWith { key -> (data.opt(key) as? String)?.takeIf { it.isNotBlank() && !it.equals("null", true) } }
        if (fields.values.any { it == null } || fields["showName"] != name) return null
        val md5 = java.security.MessageDigest.getInstance("MD5").digest(picked.bytes).joinToString("") { "%02x".format(it) }
        if (!md5.equals(fields["audioMd5"], true)) return null
        val url = runCatching { java.net.URI(fields.getValue("audioUrl")!!) }.getOrNull() ?: return null
        if (!url.scheme.equals("https", true) || url.host.isNullOrBlank() || url.rawUserInfo != null || url.rawFragment != null) return null
        return fields.getValue("id")
    }

    private fun multipart(boundary: String, vin: String, name: String, picked: Picked): ByteArray {
        val out = ByteArrayOutputStream()
        fun field(key: String, value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            val header = "--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n" +
                "Content-Transfer-Encoding: binary\r\nContent-Type: text/plain; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n\r\n"
            out.write(header.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.write("\r\n".toByteArray(Charsets.UTF_8))
        }
        // 文件名/part 类型是原生接口的固定约定，不采用文档提供者返回的头字段。
        val header = "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"soundEffect.mp3\"\r\n" +
            "Content-Type: multipart/form-data\r\nContent-Length: ${picked.bytes.size}\r\n\r\n"
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(picked.bytes)
        out.write("\r\n".toByteArray(Charsets.UTF_8))
        field("vinNo", vin)
        field("name", name)
        out.write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    /** 同一 VIN + 文件哈希 + 名称只允许提交一次；结果未知时靠它防止重复上传。 */
    fun claimAttempt(context: Context, vin: String, picked: Picked, name: String): Boolean {
        val ticket = "$vin|${picked.sha256}|$name".toByteArray().sha256Hex()
        val store = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(NativeStore.LOCK) {
            if (store.getBoolean(ticket, false)) return false
            return store.edit().putBoolean(ticket, true).commit()
        }
    }

    private fun queryName(context: Context, uri: Uri): String =
        runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else "" }
        }.getOrNull().orEmpty()
}
