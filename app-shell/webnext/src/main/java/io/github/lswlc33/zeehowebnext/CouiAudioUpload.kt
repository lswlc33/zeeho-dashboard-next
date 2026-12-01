// 音效上传（custom_audio_add）：multipart 契约按原版 web 实现取证。
//
// 字段来源：dashboard/public/js/app/audio.js 的 upload() ——
//   form.append('file', file, file.name)      → 文件 part 名 file
//   form.append('vinNo', view.scope.vin)      → 表单字段 vinNo
//   form.append('name', name)                 → 表单字段 name
// 原版注释写明文件 part 名是「暂按 file，取得真实上传抓包后校准」，
// 因此这里保持同一口径，并在失败时不谎报成功：结果未知一律要求刷新列表确认，
// 绝不自动重试（上传无幂等键，重发可能产生重复音效）。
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
    fun upload(vin: String, token: String, name: String, picked: Picked, isCurrent: (() -> Boolean)? = null): Outcome {
        require(name.length in 1..30) { "名称长度必须在 1–30 字" }
        require(picked.bytes.size in 1..MAX_BYTES) { "上传文件必须在 200KB 以内" }
        val query = linkedMapOf("vinNo" to vin)
        val encodedQuery = query.entries.sortedBy { it.key }
            .joinToString("&") { "${Uri.encode(it.key)}=${Uri.encode(it.value)}" }
        val boundary = "----CouiAudio${UUID.randomUUID().toString().replace("-", "")}"
        val body = multipart(boundary, vin, name, picked)
        require(body.size <= MAX_BYTES + 64 * 1024)
        // 签名口径与其它接口一致：query 原样不编码参与 sha1，URL 上才编码。
        val signed = CouiCredentials.signApp(query, "")
        var connection: HttpURLConnection? = null
        return try {
            if (isCurrent?.invoke() == false) return Outcome(0, "CANCELLED", "", unknown = false, accepted = false)
            connection = NetworkHttp.open(URL("https://tapi.zeehoev.com$UPLOAD_PATH?$encodedQuery"), "audio_upload").apply {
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
            connection.setRequestProperty("interfaceversion", "2")
            connection.setRequestProperty("cfmoto-x-param", signed.param)
            connection.setRequestProperty("cfmoto-x-sign", signed.sign)
            connection.setRequestProperty("cfmoto-x-sign-type", "0")
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.setFixedLengthStreamingMode(body.size)
            if (isCurrent?.invoke() == false) return Outcome(0, "CANCELLED", "", unknown = false, accepted = false)
            connection.outputStream.use { output ->
                if (isCurrent?.invoke() == false) return Outcome(0, "CANCELLED", "", unknown = true, accepted = false)
                output.write(body)
            }
            val http = connection.responseCode
            val stream = if (http >= 400) connection.errorStream else connection.inputStream
            val text = stream?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(out.size() + n <= MAX_RESPONSE_BYTES) { "RESPONSE_TOO_LARGE" }
                    out.write(buffer, 0, n)
                }
                out.toString(Charsets.UTF_8.name())
            }.orEmpty()
            val json = runCatching { org.json.JSONObject(text) }.getOrNull()
                ?: return Outcome(http, "", "上传结果未知，请刷新列表确认后再决定是否重试", unknown = true, accepted = false)
            val code = json.opt("code")?.toString().orEmpty()
            if (http !in 200..299) return Outcome(http, code, "", unknown = true, accepted = false)
            if (code != "10000") {
                return Outcome(http, code, json.optString("message", "服务器未接受上传"), unknown = false, accepted = false)
            }
            // data 可能是 true / 对象；只要 code=10000 且 data !== false 就算接受。
            val data = json.opt("data")
            val rejected = data == false || data == org.json.JSONObject.NULL
            Outcome(http, code, if (rejected) "服务端返回未接受" else "", unknown = rejected, accepted = !rejected)
        } catch (failure: Exception) {
            Outcome(0, "NETWORK", failure.message.orEmpty(), unknown = true, accepted = false)
        } finally {
            connection?.disconnect()
        }
    }

    private fun multipart(boundary: String, vin: String, name: String, picked: Picked): ByteArray {
        val out = ByteArrayOutputStream()
        fun field(key: String, value: String) {
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n".toByteArray(Charsets.UTF_8))
        }
        // 字段顺序与 web 端 FormData 的 append 顺序一致：file → vinNo → name。
        val safeName = picked.fileName.replace("\"", "")
        val header = "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$safeName\"\r\n" +
            "Content-Type: ${picked.mime}\r\n\r\n"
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
