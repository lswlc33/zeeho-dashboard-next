package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One-shot signed HTTP transport. Cancellation disconnects the active socket; no retry path exists. */
internal class CouiApi(private val deadlineMs: Long = 20_000) : CouiTransport {
    data class Request(
        val endpoint: CouiEndpoint,
        val path: String,
        val query: Map<String, String>,
        val token: String,
        val body: JSONObject? = null,
        val basicAuth: Boolean = false,
        val observation: CouiRequestObservation? = null,
        val sideEffect: Boolean = false,
        val isCurrent: (() -> Boolean)? = null,
    )

    override suspend fun execute(request: Request): CouiReply {
        val terminal = java.util.concurrent.atomic.AtomicBoolean()
        val original = request.observation
        // Exactly once at the transport boundary, even for fake observers and timeout/worker races.
        val observation = original?.let { delegate -> object : CouiRequestObservation {
            override fun executing() { if (!terminal.get()) runCatching { delegate.executing() } }
            override fun sent() { if (!terminal.get()) runCatching { delegate.sent() } }
            override fun headers(status: Int) { if (!terminal.get()) runCatching { delegate.headers(status) } }
            override fun complete(code: String, ok: Boolean, unknown: Boolean) { if (terminal.compareAndSet(false,true)) runCatching { delegate.complete(code,ok,unknown) } }
            override fun failed(reason: String) { if (terminal.compareAndSet(false,true)) runCatching { delegate.failed(reason) } }
            override fun cancelled() { if (terminal.compareAndSet(false,true)) runCatching { delegate.cancelled() } }
            override fun timeout() { if (terminal.compareAndSet(false,true)) runCatching { delegate.timeout() } }
            override fun rejected() { if (terminal.compareAndSet(false,true)) runCatching { delegate.rejected() } }
            // 透传详细模式的请求头/正文与响应摘要；漏掉这里会让详细开关看起来「开着但什么都没记」。
            override fun detail(headers: Map<String, String>, body: String?) { if (!terminal.get()) runCatching { delegate.detail(headers, body) } }
            override fun detailResponse(body: String?) { if (!terminal.get()) runCatching { delegate.detailResponse(body) } }
        } }
        val captured = request.copy(observation = observation)
        val reply = withTimeoutOrNull(deadlineMs) { executeOnce(captured) }
            ?: transportFailure(java.net.SocketTimeoutException()).also { observation?.timeout() }
        return reply.copy(observation = original)
    }

    private suspend fun executeOnce(request: Request): CouiReply = suspendCancellableCoroutine { continuation ->
        val active = AtomicReference<HttpURLConnection?>(null)
        val future = AtomicReference<Future<*>?>(null)
        fun cancelWorker() {
            future.getAndSet(null)?.let { task ->
                task.cancel(true)
                (task as? Runnable)?.let(executor::remove)
            }
        }
        continuation.invokeOnCancellation { cause ->
            if (cause is kotlinx.coroutines.TimeoutCancellationException) request.observation?.timeout() else request.observation?.cancelled()
            cancelWorker()
            // disconnect 也可能阻塞；绝不能占住取消者（主线程或 repository mutex）。
            if (active.get() != null) try {
                cleanup.execute { active.getAndSet(null)?.disconnectQuietly() }
            } catch (_: RejectedExecutionException) {
                // 清理队列满时仍保留连接所有权，工作线程在 finally 中清理。
            }
        }
        try { future.set(executor.submit {
            try {
                request.observation?.executing()
                val reply = perform(request, active) { !continuation.isActive }
                if (continuation.isActive) continuation.resume(reply)
            } catch (cancelled: CancellationException) {
                request.observation?.cancelled()
                if (continuation.isActive) continuation.resumeWithException(cancelled)
            } catch (failure: Exception) {
                if (continuation.isActive) {
                    request.observation?.failed(when (failure) {
                        is java.net.SocketTimeoutException -> "read_timeout"
                        is java.net.UnknownHostException -> "dns_failure"
                        else -> "transport_error"
                    })
                    continuation.resume(transportFailure(failure))
                }
            } finally {
                active.getAndSet(null)?.disconnectQuietly()
            }
        }) } catch (_: RejectedExecutionException) {
            request.observation?.rejected()
            if (continuation.isActive) continuation.resume(CouiReply(code = "NETWORK_BUSY", message = "请求较多，请稍后重试"))
        }
        if (!continuation.isActive) cancelWorker()
    }

    private fun HttpURLConnection.disconnectQuietly() { runCatching { disconnect() } }

    private fun perform(request: Request, active: AtomicReference<HttpURLConnection?>, isCancelled: () -> Boolean): CouiReply {
        fun checkActive() {
            if (isCancelled() || request.isCurrent?.invoke() == false) throw CancellationException("HTTP request cancelled")
        }
        checkActive()
        val requestedAt = System.currentTimeMillis()
        val endpoint = request.endpoint
        // 签名用的 query 与 URL 上的 query 是两套口径：
        //   · 签名（cfmoto-x-sign 里参与 sha1 的）必须**原样不编码**、按 key 排序、跳过空值，
        //     与原版 js/sign.js 的 toQuery() 完全一致；
        //   · URL 上的参数才需要 percent-encode。
        // 之前两者共用一套编码后的串，中文/空格参数会导致签名对不上，服务端按 430 拒绝。
        val signQuery = request.query.entries.asSequence().filter { it.value.isNotEmpty() }.sortedBy { it.key }
            .joinToString("&") { "${it.key}=${it.value}" }
        val urlQuery = request.query.entries.asSequence().filter { it.value.isNotEmpty() }.sortedBy { it.key }
            .joinToString("&") { "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val base = if (endpoint.h5) H5_BASE else API_BASE
        val url = URL(base + request.path + if (urlQuery.isEmpty()) "" else "?$urlQuery")
        val expectedHost = if (endpoint.h5) "h5.zeehoev.com" else "tapi.zeehoev.com"
        require(url.protocol == "https" && url.host == expectedHost) { "URL_HOST" }
        val bodyText = request.body?.toString()
        val signed = if (endpoint.h5) CouiCredentials.signH5(
            request.query,
            bodyText,
            signin = endpoint.id == "signin_info",
        ) else CouiCredentials.signApp(request.query, bodyText)
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = endpoint.method
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            instanceFollowRedirects = false
            useCaches = false
            doInput = true
        }
        active.set(connection)
        // 取消可能早于连接登记，Future.interrupt 对连接创建不一定有效。
        checkActive()
        connection.setRequestProperty("User-Agent", "okhttp/4.9.2")
        connection.setRequestProperty("Content-Type", "application/json;charset=UTF-8")
        connection.setRequestProperty("Accept-Language", "zh-CN")
        connection.setRequestProperty("interfaceversion", "2")
        connection.setRequestProperty("cfmoto-x-param", signed.param)
        connection.setRequestProperty("cfmoto-x-sign", signed.sign)
        connection.setRequestProperty("cfmoto-x-sign-type", "0")
        when {
            request.basicAuth -> connection.setRequestProperty("Authorization", "Basic bWNrOjEyMzQ1Ng==")
            request.token.isNotEmpty() -> connection.setRequestProperty("Authorization", "Bearer ${request.token}")
        }
        // Mall requests mirror the signed app fields in supplemental headers.
        if (request.basicAuth || request.path.startsWith("/v1.0/mall/cfmotoservermall/")) {
            val parts = signed.param.split('&').mapNotNull { part ->
                val at = part.indexOf('=')
                if (at > 0) part.substring(0, at) to part.substring(at + 1) else null
            }.toMap()
            connection.setRequestProperty("appid", parts["appId"])
            connection.setRequestProperty("nonce", parts["nonce"])
            connection.setRequestProperty("timestamp", parts["timestamp"])
            connection.setRequestProperty("signature", signed.sign)
            connection.setRequestProperty("User-Agent", "okhttp/4.12.0")
            connection.setRequestProperty("x-app-info", "MOBILE|Android|17|ZEEHO_APP|3.0.5|Dalvik/2.1.0 (Linux; U; Android 17; 2510DRK44C Build/CP2A.260605.016)|1156*2510|1|100|5G|xiaomi")
        }
        // 详细模式才入账；Authorization 的值由日志侧统一隐藏成 token 占位。
        request.observation?.detail(linkedMapOf(
            "Content-Type" to "application/json;charset=UTF-8",
            "Accept-Language" to "zh-CN",
            "interfaceversion" to "2",
            "cfmoto-x-param" to signed.param,
            "cfmoto-x-sign" to signed.sign,
            "cfmoto-x-sign-type" to "0",
            "Authorization" to if (request.basicAuth) "Basic" else if (request.token.isNotEmpty()) "Bearer" else "",
        ), bodyText)
        checkActive()
        if (bodyText != null) {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(bodyText.toByteArray(StandardCharsets.UTF_8).size)
            request.observation?.sent()
            connection.outputStream.use { output ->
                checkActive() // Acquiring the stream can block while the page loses its authorization.
                output.write(bodyText.toByteArray(StandardCharsets.UTF_8))
            }
        }
        checkActive()
        request.observation?.sent()
        val http = connection.responseCode
        request.observation?.headers(http)
        val stream = if (http >= 400) connection.errorStream else connection.inputStream
        val (text, truncated) = if (stream == null) "" to false else stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var overflow = false
            while (true) {
                checkActive()
                val n = input.read(buffer)
                if (n < 0) break
                if (output.size() + n > MAX_RESPONSE_BYTES) {
                    val keep = MAX_RESPONSE_BYTES - output.size()
                    if (keep > 0) output.write(buffer, 0, keep)
                    overflow = true
                    break
                }
                output.write(buffer, 0, n)
            }
            String(output.toByteArray(), StandardCharsets.UTF_8) to overflow
        }
        val json = try { JSONObject(text) } catch (_: JSONException) { null }
        val array = if (json == null) try { JSONArray(text) } catch (_: JSONException) { null } else null
        val code = json?.opt("code")?.toString() ?: ""
        val message = json?.optString("message", "") ?: if (http in 200..299) "响应不是 JSON" else "HTTP $http"
        val data = when {
            json == null -> array
            json.has("data") -> json.opt("data").let { if (it == JSONObject.NULL) null else it }
            else -> null
        }
        val ok = !truncated && http in 200..299 && code == "10000"
        val auth = http == 401 || (!ok && isAuthFailure(code, message))
        request.observation?.detailResponse(if (text.isEmpty()) null else text)
        request.observation?.complete(code, ok && !(request.sideEffect && data == false), truncated || json == null)
        return CouiReply(ok = ok, code = code, message = message, data = data, http = http, auth = auth,
            requestAt = requestedAt, receivedAt = System.currentTimeMillis())
    }

    private fun isAuthFailure(code: String, message: String): Boolean {
        val text = "$code $message".lowercase()
        return listOf("invalid_token", "invalidtoken", "登录已过期", "登录失效", "请重新登录", "未登录", "token过期", "token失效")
            .any(text::contains)
    }

    private fun transportFailure(failure: Exception) = CouiReply(
        ok = false,
        code = "NETWORK",
        message = when (failure) {
            is java.net.SocketTimeoutException -> "请求超时"
            is java.net.UnknownHostException -> "网络不可用"
            else -> "请求失败（${failure.javaClass.simpleName}）"
        },
        http = 0,
        auth = false,
    )

    companion object {
        private const val API_BASE = "https://tapi.zeehoev.com"
        private const val H5_BASE = "https://h5.zeehoev.com"
        private const val CONNECT_TIMEOUT = 10_000
        private const val READ_TIMEOUT = 20_000
        private const val MAX_RESPONSE_BYTES = 512 * 1024
        private fun pool(threads: Int, queue: Int, name: String) = ThreadPoolExecutor(
            threads, threads, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(queue),
            { runnable -> Thread(runnable, name).apply { isDaemon = true } },
        ).apply { allowCoreThreadTimeOut(true) }
        private val executor = pool(8, 48, "CouiApi")
        private val cleanup = pool(2, 48, "CouiApiCleanup")
    }
}
