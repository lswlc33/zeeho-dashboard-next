package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import androidx.compose.ui.graphics.asImageBitmap
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.platform.PhoneLoginCaptcha
import io.github.lswlc33.zeehocoui.platform.PhoneLoginHostPort
import io.github.lswlc33.zeehocoui.platform.PhoneLoginProtocol
import io.github.lswlc33.zeehocoui.platform.PhoneLoginTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** No NativeStore credentials, old repository, retry, or generic endpoint capability is exposed here. */
public class AndroidPhoneLoginHostPort(context: Context, private val repository: AppRepository) : PhoneLoginHostPort {
    @Suppress("unused") private val app = context.applicationContext
    private val api = CouiApi()
    override val supported: Boolean = true
    override fun nowMillis(): Long = System.currentTimeMillis()
    override fun uptimeMillis(): Long = SystemClock.uptimeMillis()

    override suspend fun fetchCaptcha(phone: String, owner: AppFeatureIdentity, isCurrent: () -> Boolean): PhoneLoginCaptcha {
        val data = request("auth_captcha", PhoneLoginProtocol.captchaBody(phone), owner, isCurrent)
        val result = decodeCaptcha(JSONObject(data.toString())) { guard(owner, isCurrent) }
        currentCoroutineContext().ensureActive()
        guard(owner, isCurrent)
        return result
    }
    override suspend fun sendSms(phone: String, captcha: PhoneLoginCaptcha, track: PhoneLoginTrack,
        owner: AppFeatureIdentity, isCurrent: () -> Boolean) {
        request("auth_sms", PhoneLoginProtocol.smsBody(phone, captcha, track), owner, isCurrent)
    }
    override suspend fun login(phone: String, code: String, owner: AppFeatureIdentity, isCurrent: () -> Boolean): String =
        PhoneLoginProtocol.accessToken(request("auth_login", PhoneLoginProtocol.loginBody(phone, code), owner, isCurrent))

    private fun guard(owner: AppFeatureIdentity, isCurrent: () -> Boolean) {
        if (!isCurrent() || !repository.featureIdentityCurrent(owner)) throw CancellationException("Phone login changed")
    }
    private suspend fun request(id: String, body: JsonObject, owner: AppFeatureIdentity, isCurrent: () -> Boolean): JsonObject {
        // The native sender owns signing (including auth_login Basic auth), cancellation and socket deadlines.
        // Its Request is private to this host and can only use these three catalogue paths.
        if (id !in AUTH_ENDPOINTS || body.toString().length > 512 * 1024) throw AppFailure("PHONE_LOGIN_REQUEST_INVALID")
        currentCoroutineContext().ensureActive()
        guard(owner, isCurrent)
        val endpoint = CouiEndpoints.byId[id] ?: throw AppFailure("PHONE_LOGIN_UNSUPPORTED")
        if (endpoint.method != "POST" || endpoint.h5 || endpoint.query.isNotEmpty()) throw AppFailure("PHONE_LOGIN_REQUEST_INVALID")
        val reply = api.execute(CouiApi.Request(endpoint, endpoint.path, emptyMap(), "", JSONObject(body.toString()),
            basicAuth = id == "auth_login", sideEffect = true,
            isCurrent = { isCurrent() && repository.featureIdentityCurrent(owner) }))
        currentCoroutineContext().ensureActive()
        guard(owner, isCurrent)
        if (!reply.ok || reply.data == false) throw AppFailure(when (id) {
            "auth_captcha" -> "PHONE_LOGIN_CAPTCHA_FAILED"
            "auth_sms" -> "PHONE_LOGIN_SMS_FAILED"
            else -> "PHONE_LOGIN_LOGIN_FAILED"
        })
        if (id == "auth_sms") return JsonObject(emptyMap())
        val text = (reply.data as? JSONObject)?.toString() ?: throw AppFailure("PHONE_LOGIN_RESPONSE_INVALID")
        return Json.parseToJsonElement(text) as? JsonObject ?: throw AppFailure("PHONE_LOGIN_RESPONSE_INVALID")
    }

    private suspend fun decodeCaptcha(data: JSONObject, current: () -> Unit): PhoneLoginCaptcha = suspendCancellableCoroutine { continuation ->
        val connection = AtomicReference<HttpURLConnection?>(null)
        val future = AtomicReference<Future<*>?>(null)
        fun checkActive() {
            if (!continuation.isActive || Thread.currentThread().isInterrupted) throw CancellationException("Captcha cancelled")
            current()
        }
        continuation.invokeOnCancellation {
            future.getAndSet(null)?.let { task -> task.cancel(true); (task as? Runnable)?.let(images::remove) }
            if (connection.get() != null) try {
                cleanup.execute { connection.getAndSet(null)?.let { runCatching { it.disconnect() } } }
            } catch (_: RejectedExecutionException) { /* Worker still owns final cleanup. */ }
        }
        try { future.set(images.submit {
            try {
                checkActive()
                val id = data.getString("imageCaptchaId")
                require(id.isNotBlank() && id.length <= 1024)
                val background = decodeImage(data.getString("backgroundImage"), connection, ::checkActive)
                val piece = decodeImage(data.getString("sliderImage"), connection, ::checkActive)
                require(background.width == 720 && background.height == 360 && piece.height == 360 && piece.width in 1..719)
                var minY = piece.height
                for (y in 0 until piece.height) {
                    checkActive()
                    for (x in 0 until piece.width) if ((piece.getPixel(x, y) ushr 24) > 16 && y < minY) minY = y
                }
                val result = PhoneLoginCaptcha(id, background.asImageBitmap(), piece.asImageBitmap(),
                    data.optInt("sliderImageWidth", 110), data.optInt("sliderImageHeight", 360), if (minY < piece.height) minY else 0)
                checkActive()
                if (continuation.isActive) continuation.resume(result)
            } catch (cancelled: CancellationException) {
                if (continuation.isActive) continuation.resumeWithException(cancelled)
            } catch (_: Exception) {
                if (continuation.isActive) continuation.resumeWithException(AppFailure("PHONE_LOGIN_CAPTCHA_FAILED"))
            } finally { connection.getAndSet(null)?.let { runCatching { it.disconnect() } } }
        }) } catch (_: RejectedExecutionException) {
            if (continuation.isActive) continuation.resumeWithException(AppFailure("PHONE_LOGIN_CAPTCHA_FAILED"))
        }
        if (!continuation.isActive) future.getAndSet(null)?.cancel(true)
    }
    private fun decodeImage(raw: String, active: AtomicReference<HttpURLConnection?>, current: () -> Unit): Bitmap {
        current()
        require(raw.length <= 6 * 1024 * 1024)
        val bytes = if (raw.startsWith("https://")) {
            val url = URL(raw)
            require(url.protocol == "https" && url.userInfo == null && (url.port == -1 || url.port == 443) &&
                (url.host.endsWith(".zeehoev.com") || url.host == "zeehoev.com" || url.host.endsWith(".aliyuncs.com")))
            val connection = NetworkHttp.open(url, "captcha_image")
            active.set(connection)
            try {
                current()
                connection.connectTimeout = 10_000; connection.readTimeout = 15_000
                connection.instanceFollowRedirects = false; connection.useCaches = false
                require(connection.responseCode in 200..299)
                connection.inputStream.use { input ->
                    val out = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                    while (true) {
                        current()
                        val n = input.read(buffer)
                        if (n < 0) break
                        require(out.size() + n <= 4 * 1024 * 1024)
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                }
            } finally { active.compareAndSet(connection, null); connection.disconnect() }
        } else Base64.decode(raw.substringAfter("base64,", raw), Base64.DEFAULT)
        try {
            current()
            require(bytes.size <= 4 * 1024 * 1024)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth in 1..2048 && bounds.outHeight in 1..2048)
            return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        } finally { bytes.fill(0) }
    }
    private companion object {
        val AUTH_ENDPOINTS = setOf("auth_captcha", "auth_sms", "auth_login")
        fun pool(threads: Int, queue: Int, name: String) = ThreadPoolExecutor(threads, threads, 30L, TimeUnit.SECONDS,
            ArrayBlockingQueue(queue), { runnable -> Thread(runnable, name).apply { isDaemon = true } }).apply { allowCoreThreadTimeOut(true) }
        val images = pool(2, 8, "PhoneLoginImage")
        val cleanup = pool(1, 8, "PhoneLoginImageCleanup")
    }
}
