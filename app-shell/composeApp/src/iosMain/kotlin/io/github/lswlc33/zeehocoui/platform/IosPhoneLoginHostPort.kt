@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppFeatureEndpoints
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppRequestSigner
import io.github.lswlc33.zeehocoui.data.generatedProtocolCredentials
import io.github.lswlc33.zeehocoui.data.text
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import platform.Foundation.NSProcessInfo

/**
 * iOS 手机号登录宿主端口。
 *
 * 只暴露 auth_captcha / auth_sms / auth_login 三条公开端点，签名复用共享 app 协议
 * ([AppRequestSigner])，传输复用宿主注入的 Ktor Darwin client（无 cookie、无缓存、
 * 不跟随重定向、无重试）。auth_login 使用与 Android 相同的固定 Basic 凭据；其余两条
 * 不带 Authorization。响应只按共享 envelope 判定（HTTP 2xx + code=10000 + data!=false），
 * 失败按阶段映射为 PHONE_LOGIN_CAPTCHA_FAILED / SMS_FAILED / LOGIN_FAILED。
 * 身份切换时抛 CancellationException；不记录任何 token、验证码图或请求体。
 */
public class IosPhoneLoginHostPort(
    private val repository: AppRepository,
    private val client: HttpClient,
) : PhoneLoginHostPort {
    private val appPlatform = IosAppPlatform()
    private val signer = AppRequestSigner(appPlatform, generatedProtocolCredentials())

    override val supported: Boolean = true

    override fun nowMillis(): Long = appPlatform.nowMillis()

    // systemUptime 自开机单调增长（不含设备睡眠），与 Android SystemClock.uptimeMillis 语义一致。
    override fun uptimeMillis(): Long = (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()

    override suspend fun fetchCaptcha(
        phone: String,
        owner: AppFeatureIdentity,
        isCurrent: () -> Boolean,
    ): PhoneLoginCaptcha {
        val data = request("auth_captcha", PhoneLoginProtocol.captchaBody(phone), owner, isCurrent)
        val result = decodeCaptcha(data) { guard(owner, isCurrent) }
        currentCoroutineContext().ensureActive()
        guard(owner, isCurrent)
        return result
    }

    override suspend fun sendSms(
        phone: String,
        captcha: PhoneLoginCaptcha,
        track: PhoneLoginTrack,
        owner: AppFeatureIdentity,
        isCurrent: () -> Boolean,
    ) {
        request("auth_sms", PhoneLoginProtocol.smsBody(phone, captcha, track), owner, isCurrent)
    }

    override suspend fun login(
        phone: String,
        code: String,
        owner: AppFeatureIdentity,
        isCurrent: () -> Boolean,
    ): String = PhoneLoginProtocol.accessToken(
        request("auth_login", PhoneLoginProtocol.loginBody(phone, code), owner, isCurrent),
    )

    private fun guard(owner: AppFeatureIdentity, isCurrent: () -> Boolean) {
        if (!isCurrent() || !repository.featureIdentityCurrent(owner)) {
            throw CancellationException("Phone login changed")
        }
    }

    private suspend fun request(
        id: String,
        body: JsonObject,
        owner: AppFeatureIdentity,
        isCurrent: () -> Boolean,
    ): JsonObject {
        val endpoint = AppFeatureEndpoints.byId[id] ?: throw AppFailure("PHONE_LOGIN_UNSUPPORTED")
        val bodyText = body.toString()
        if (!iosPhoneLoginEndpointAllowed(id, endpoint.method, endpoint.h5, endpoint.query, bodyText.length)) {
            throw AppFailure("PHONE_LOGIN_REQUEST_INVALID")
        }
        currentCoroutineContext().ensureActive()
        guard(owner, isCurrent)
        val signed = signer.sign(emptyMap(), bodyText)
        val reply = send(id, endpoint.path, bodyText, signed.param, signed.sign) { guard(owner, isCurrent) }
        currentCoroutineContext().ensureActive()
        guard(owner, isCurrent)
        // data == false 与 !ok 一样是失败（Android 同样的 sideEffect 语义）。
        val rejectedData = (reply.data as? JsonPrimitive)?.let { it !is JsonNull && it.booleanOrNull == false } == true
        if (!reply.ok || rejectedData) throw AppFailure(failureCode(id))
        if (id == "auth_sms") return JsonObject(emptyMap())
        return reply.data as? JsonObject ?: throw AppFailure("PHONE_LOGIN_RESPONSE_INVALID")
    }

    private fun failureCode(id: String): String = when (id) {
        "auth_captcha" -> "PHONE_LOGIN_CAPTCHA_FAILED"
        "auth_sms" -> "PHONE_LOGIN_SMS_FAILED"
        else -> "PHONE_LOGIN_LOGIN_FAILED"
    }

    private class AuthReply(val ok: Boolean, val data: JsonElement?)

    private suspend fun send(
        id: String,
        path: String,
        bodyText: String,
        param: String,
        signature: String,
        guard: () -> Unit,
    ): AuthReply = try {
        client.preparePost(API_BASE + path) {
            header(HttpHeaders.UserAgent, USER_AGENT)
            header(HttpHeaders.ContentType, "application/json;charset=UTF-8")
            header(HttpHeaders.AcceptLanguage, "zh-CN")
            header("interfaceversion", "2")
            header("cfmoto-x-param", param)
            header("cfmoto-x-sign", signature)
            header("cfmoto-x-sign-type", "0")
            if (id == "auth_login") {
                header(HttpHeaders.Authorization, BASIC_AUTH)
                // Android 的发送器在 Basic 认证请求上会附上签名镜像字段；iOS 保持同样的字段，
                // 但不伪造 Android 专用的 x-app-info / UA 指纹。
                val fields = param.split('&').mapNotNull { part ->
                    val at = part.indexOf('=')
                    if (at > 0) part.substring(0, at) to part.substring(at + 1) else null
                }.toMap()
                fields["appId"]?.let { header("appid", it) }
                fields["nonce"]?.let { header("nonce", it) }
                fields["timestamp"]?.let { header("timestamp", it) }
                header("signature", signature)
            }
            setBody(bodyText)
        }.execute { response ->
            guard()
            readReply(response, guard)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: AppFailure) {
        throw failure
    } catch (_: Exception) {
        throw AppFailure(failureCode(id))
    }

    private suspend fun readReply(response: HttpResponse, guard: () -> Unit): AuthReply {
        val http = response.status.value
        val declared = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declared != null && declared !in 0..IOS_PHONE_LOGIN_MAX_RESPONSE_BYTES.toLong()) return AuthReply(false, null)
        val channel = response.bodyAsChannel()
        val chunks = mutableListOf<ByteArray>()
        val buffer = ByteArray(8192)
        var total = 0
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                guard()
                val count = channel.readAvailable(buffer, 0, buffer.size)
                if (count < 0) break
                if (count == 0) {
                    yield()
                    continue
                }
                if (count > IOS_PHONE_LOGIN_MAX_RESPONSE_BYTES - total) {
                    channel.cancel(CancellationException("Phone login response too large"))
                    return AuthReply(false, null)
                }
                total += count
                chunks += buffer.copyOf(count)
            }
        } finally {
            buffer.fill(0)
        }
        val bytes = ByteArray(total)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(bytes, offset)
            offset += chunk.size
            chunk.fill(0)
        }
        guard()
        val root = try {
            Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject
        } catch (_: Exception) {
            null
        } finally {
            bytes.fill(0)
        }
        if (root == null) return AuthReply(false, null)
        return AuthReply(iosPhoneLoginReplyOk(http, root.text("code")), root["data"])
    }

    private suspend fun decodeCaptcha(data: JsonObject, current: () -> Unit): PhoneLoginCaptcha {
        currentCoroutineContext().ensureActive()
        current()
        val id = jsonText(data, "imageCaptchaId")
        val backgroundRaw = jsonText(data, "backgroundImage")
        val pieceRaw = jsonText(data, "sliderImage")
        val sliderWidth = jsonInt(data, "sliderImageWidth") ?: 110
        val sliderHeight = jsonInt(data, "sliderImageHeight") ?: 360
        if (id.isBlank() || id.length > 1024 || backgroundRaw.isEmpty() || pieceRaw.isEmpty() ||
            sliderWidth !in 1..720 || sliderHeight !in 1..360
        ) {
            throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
        }
        val backgroundBytes = readImageBytes(backgroundRaw, current)
        val pieceBytes = try {
            readImageBytes(pieceRaw, current)
        } catch (failure: Throwable) {
            backgroundBytes.fill(0)
            throw failure
        }
        try {
            return withContext(Dispatchers.Default) {
                currentCoroutineContext().ensureActive()
                current()
                val background = decodeImageBytes(backgroundBytes, withTop = false)
                if (background.width != 720 || background.height != 360) {
                    throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
                }
                val piece = decodeImageBytes(pieceBytes, withTop = true)
                if (piece.height != 360 || piece.width !in 1..719) {
                    throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
                }
                currentCoroutineContext().ensureActive()
                current()
                PhoneLoginCaptcha(id, background.image, piece.image, sliderWidth, sliderHeight, piece.top)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: AppFailure) {
            throw failure
        } catch (_: Exception) {
            throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
        } finally {
            backgroundBytes.fill(0)
            pieceBytes.fill(0)
        }
    }

    private class DecodedPhoneImage(
        val image: ImageBitmap,
        val width: Int,
        val height: Int,
        val top: Int,
    )

    private fun decodeImageBytes(bytes: ByteArray, withTop: Boolean): DecodedPhoneImage {
        val data = Data.makeFromBytes(bytes)
        try {
            val codec = Codec.makeFromData(data)
            try {
                val info = codec.imageInfo
                val width = info.width
                val height = info.height
                if (width !in 1..2048 || height !in 1..2048) throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
                val top = if (!withTop) 0 else {
                    val pixels = codec.readPixels()
                    try {
                        iosPhoneLoginPieceTop(width, height) { x, y -> pixels.getColor(x, y) ushr 24 }
                            .takeIf { it >= 0 } ?: 0
                    } finally {
                        pixels.close()
                    }
                }
                return DecodedPhoneImage(Image.makeFromEncoded(bytes).toComposeImageBitmap(), width, height, top)
            } finally {
                codec.close()
            }
        } finally {
            data.close()
        }
    }

    private suspend fun readImageBytes(raw: String, current: () -> Unit): ByteArray {
        currentCoroutineContext().ensureActive()
        current()
        if (raw.length > IOS_PHONE_LOGIN_MAX_IMAGE_STRING) throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
        if (raw.startsWith("https://")) {
            if (!iosPhoneLoginImageUrlAllowed(raw)) throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
            val bytes = try {
                client.prepareGet(raw) {
                    header(HttpHeaders.Accept, "image/png,image/jpeg")
                    header(HttpHeaders.UserAgent, USER_AGENT)
                }.execute { response ->
                    if (response.status.value !in 200..299) throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
                    val declared = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    if (declared != null && declared !in 1..IOS_PHONE_LOGIN_MAX_IMAGE_BYTES.toLong()) {
                        throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
                    }
                    val channel = response.bodyAsChannel()
                    val chunks = mutableListOf<ByteArray>()
                    val buffer = ByteArray(8192)
                    var total = 0
                    try {
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            current()
                            val count = channel.readAvailable(buffer, 0, buffer.size)
                            if (count < 0) break
                            if (count == 0) {
                                yield()
                                continue
                            }
                            if (count > IOS_PHONE_LOGIN_MAX_IMAGE_BYTES - total) {
                                throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
                            }
                            total += count
                            chunks += buffer.copyOf(count)
                        }
                    } finally {
                        buffer.fill(0)
                    }
                    if (total == 0) throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
                    val result = ByteArray(total)
                    var offset = 0
                    for (chunk in chunks) {
                        chunk.copyInto(result, offset)
                        offset += chunk.size
                        chunk.fill(0)
                    }
                    result
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AppFailure) {
                throw failure
            } catch (_: Exception) {
                throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
            }
            try {
                currentCoroutineContext().ensureActive()
                current()
            } catch (failure: Throwable) {
                bytes.fill(0)
                throw failure
            }
            return bytes
        }
        val encoded = raw.substringAfter("base64,", raw)
        return iosPhoneLoginBase64(encoded, IOS_PHONE_LOGIN_MAX_IMAGE_BYTES)
            ?: throw AppFailure("PHONE_LOGIN_CAPTCHA_FAILED")
    }

    private fun jsonText(data: JsonObject, key: String): String =
        (data[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content.orEmpty()

    private fun jsonInt(data: JsonObject, key: String): Int? =
        (data[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.toIntOrNull()

    private companion object {
        const val API_BASE = "https://tapi.zeehoev.com"
        const val USER_AGENT = "okhttp/4.9.2"
        // 与 Android 相同的固定公开凭据，只用于 auth_login；不含账号 token 或用户密钥。
        const val BASIC_AUTH = "Basic bWNrOjEyMzQ1Ng=="
    }
}

// Phone login pure boundary. iOS-free so offline JVM contracts execute the production limits.
internal const val IOS_PHONE_LOGIN_MAX_BODY_CHARS = 512 * 1024
internal const val IOS_PHONE_LOGIN_MAX_RESPONSE_BYTES = 512 * 1024
internal const val IOS_PHONE_LOGIN_MAX_IMAGE_STRING = 6 * 1024 * 1024
internal const val IOS_PHONE_LOGIN_MAX_IMAGE_BYTES = 4 * 1024 * 1024

private val IOS_PHONE_LOGIN_AUTH_ENDPOINTS = setOf("auth_captcha", "auth_sms", "auth_login")
private const val IOS_PHONE_LOGIN_BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

internal fun iosPhoneLoginEndpointAllowed(
    id: String,
    method: String,
    h5: Boolean,
    query: Map<String, String>,
    bodyChars: Int,
): Boolean = id in IOS_PHONE_LOGIN_AUTH_ENDPOINTS && method == "POST" && !h5 && query.isEmpty() &&
    bodyChars in 0..IOS_PHONE_LOGIN_MAX_BODY_CHARS

internal fun iosPhoneLoginReplyOk(http: Int, envelopeCode: String): Boolean =
    http in 200..299 && envelopeCode == "10000"

/** https only, no userinfo, port 443 or absent, and only the vendor image hosts. */
internal fun iosPhoneLoginImageUrlAllowed(raw: String): Boolean {
    if (!raw.startsWith("https://")) return false
    val authority = raw.substring(8).takeWhile { it != '/' && it != '?' && it != '#' }
    if (authority.isEmpty() || authority.contains('@') || authority.startsWith('[')) return false
    if (authority.contains(':') && authority.substringAfter(':') != "443") return false
    val host = authority.substringBefore(':').lowercase()
    if (host.isEmpty() || host.length > 253) return false
    return host == "zeehoev.com" || host.endsWith(".zeehoev.com") || host.endsWith(".aliyuncs.com")
}

/** Lenient standard base64 (whitespace ignored, optional padding); null for anything else. */
internal fun iosPhoneLoginBase64(raw: String, limit: Int): ByteArray? {
    if (limit <= 0 || raw.isEmpty()) return null
    val text = StringBuilder(raw.length)
    for (ch in raw) if (ch != ' ' && ch != '\n' && ch != '\r' && ch != '\t') text.append(ch)
    val clean = text.toString()
    if (clean.isEmpty() || clean.length % 4 == 1) return null
    val padding = when {
        clean.endsWith("==") -> 2
        clean.endsWith("=") -> 1
        else -> 0
    }
    if (padding > 0 && clean.length % 4 != 0) return null
    val dataChars = clean.length - padding
    if (dataChars == 0 || dataChars % 4 == 1) return null
    val outputSize = (dataChars / 4) * 3 + when (dataChars % 4) {
        2 -> 1
        3 -> 2
        else -> 0
    }
    if (outputSize > limit) return null
    val output = ByteArray(outputSize)
    var index = 0
    var written = 0
    while (index < dataChars) {
        val remaining = dataChars - index
        val first = IOS_PHONE_LOGIN_BASE64_ALPHABET.indexOf(clean[index])
        val second = IOS_PHONE_LOGIN_BASE64_ALPHABET.indexOf(clean[index + 1])
        if (first < 0 || second < 0) return null
        if (remaining == 2) {
            output[written++] = ((first shl 2) or (second shr 4)).toByte()
            index += 2
            continue
        }
        val third = IOS_PHONE_LOGIN_BASE64_ALPHABET.indexOf(clean[index + 2])
        if (third < 0) return null
        output[written++] = ((first shl 2) or (second shr 4)).toByte()
        output[written++] = (((second and 15) shl 4) or (third shr 2)).toByte()
        if (remaining > 3) {
            val fourth = IOS_PHONE_LOGIN_BASE64_ALPHABET.indexOf(clean[index + 3])
            if (fourth < 0) return null
            output[written++] = (((third and 3) shl 6) or fourth).toByte()
        }
        index += 4
    }
    return output
}

/** Topmost piece row whose alpha exceeds the Android threshold; -1 when fully transparent. */
internal fun iosPhoneLoginPieceTop(width: Int, height: Int, alphaAt: (Int, Int) -> Int): Int {
    if (width <= 0 || height <= 0) return -1
    for (y in 0 until height) {
        for (x in 0 until width) {
            if (alphaAt(x, y) > 16) return y
        }
    }
    return -1
}
