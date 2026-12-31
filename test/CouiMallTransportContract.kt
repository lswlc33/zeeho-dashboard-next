package io.github.lswlc33.zeehowebnext

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLStreamHandler
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** All identities and payloads are synthetic. HTTPS terminates in memory; no sockets are opened. */
private const val ACCOUNT_TOKEN = "synthetic-mall-account-token"
private const val APP_INFO = "MOBILE|Android|17|ZEEHO_APP|3.0.5|Dalvik/2.1.0 (Linux; U; Android 17; 2510DRK44C Build/CP2A.260605.016)|1156*2510|1|100|5G|xiaomi"
private var checks = 0
private fun verify(value: Boolean, label: String) { checks++; check(value) { label } }

private class MallTrace : CouiRequestObservation {
    val terminals = ConcurrentLinkedQueue<String>()
    val sent = AtomicInteger()
    override fun sent() { sent.incrementAndGet() }
    override fun complete(code: String, ok: Boolean, unknown: Boolean) { terminals += if (ok && !unknown) "ok" else "failed" }
    override fun failed(reason: String) { terminals += "failed" }
    override fun cancelled() { terminals += "cancelled" }
    override fun timeout() { terminals += "timeout" }
}

private class MallFixture(val beforeOutput: () -> Unit = {}) {
    @Volatile var url: URL? = null
    @Volatile var method = ""
    @Volatile var headers: Map<String, List<String>> = emptyMap()
    @Volatile var fixedLength = -1
    @Volatile var redirects = true
    @Volatile var caches = true
    @Volatile var inputEnabled = false
    @Volatile var connectDeadline = -1
    @Volatile var readDeadline = -1
    val outputOpens = AtomicInteger()
    val outputCloses = AtomicInteger()
    val headerReads = AtomicInteger()
    val disconnects = AtomicInteger()
    val closed = CountDownLatch(1)
    val outputClosed = CountDownLatch(1)
    val body = ByteArrayOutputStream()
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.singleOrNull()
}

private val pending = AtomicReference<MallFixture?>()
private val connectionCount = AtomicInteger()

private fun installFakeHttps() {
    URL.setURLStreamHandlerFactory { protocol ->
        if (protocol != "https" && protocol != "http") null else object : URLStreamHandler() {
            override fun openConnection(url: URL): HttpURLConnection {
                check(url.protocol == "https") { "Unexpected transport protocol" }
                val fixture = pending.getAndSet(null) ?: error("Unexpected HTTP request; real network is blocked")
                connectionCount.incrementAndGet()
                fixture.url = url
                return object : HttpURLConnection(url) {
                    override fun connect() = Unit
                    override fun usingProxy() = false
                    override fun disconnect() { fixture.disconnects.incrementAndGet(); fixture.closed.countDown() }
                    private fun capture() {
                        fixture.method = requestMethod
                        fixture.headers = requestProperties
                        fixture.fixedLength = fixedContentLength
                        fixture.redirects = instanceFollowRedirects
                        fixture.caches = useCaches
                        fixture.inputEnabled = doInput
                        fixture.connectDeadline = connectTimeout
                        fixture.readDeadline = readTimeout
                    }
                    override fun getOutputStream(): OutputStream {
                        capture()
                        fixture.outputOpens.incrementAndGet()
                        fixture.beforeOutput()
                        return object : OutputStream() {
                            override fun write(value: Int) { fixture.body.write(value) }
                            override fun write(bytes: ByteArray, offset: Int, length: Int) { fixture.body.write(bytes, offset, length) }
                            override fun close() {
                                fixture.outputCloses.incrementAndGet()
                                fixture.outputClosed.countDown()
                            }
                        }
                    }
                    override fun getResponseCode(): Int { capture(); fixture.headerReads.incrementAndGet(); return 200 }
                    override fun getInputStream(): InputStream = ByteArrayInputStream(
                        "{\"code\":10000,\"data\":{\"synthetic\":true}}".toByteArray(Charsets.UTF_8))
                    override fun getErrorStream(): InputStream = inputStream
                }
            }
        }
    }
}

private fun request(
    id: String,
    query: Map<String, String>? = null,
    body: JSONObject? = null,
    basic: Boolean = false,
    current: (() -> Boolean)? = null,
    trace: MallTrace? = null,
): CouiApi.Request {
    val endpoint = CouiEndpoints.byId.getValue(id)
    return CouiApi.Request(endpoint, endpoint.path, query ?: endpoint.query, ACCOUNT_TOKEN, body,
        basicAuth = basic, observation = trace, sideEffect = body != null, isCurrent = current)
}

private fun digest(algorithm: String, text: String): String = MessageDigest.getInstance(algorithm)
    .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
private fun signature(rawQuery: String, body: String, param: String): String =
    digest("MD5", digest("SHA-1", rawQuery + body + param + ApiClient.APP_SECRET))

private fun assertSigned(fixture: MallFixture, request: CouiApi.Request, expectedRawQuery: String, mall: Boolean = true) {
    val param = fixture.header("cfmoto-x-param").orEmpty()
    val sign = fixture.header("cfmoto-x-sign").orEmpty()
    val pairs = param.split('&').mapNotNull { part ->
        val split = part.indexOf('=')
        if (split < 1) null else part.substring(0, split) to part.substring(split + 1)
    }
    val fields = pairs.toMap()
    verify(pairs.size == 3 && fields.keys == setOf("appId", "nonce", "timestamp"), "one complete app signing tuple")
    verify(fields["appId"] == ApiClient.APP_ID, "synthetic app credentials used by production signer")
    val timestamp = fields["timestamp"].orEmpty()
    val nonce = fields["nonce"].orEmpty()
    verify(timestamp.toLongOrNull()?.let { it > 0 } == true, "timestamp is a positive millisecond value")
    verify(nonce.startsWith(timestamp) && nonce.removePrefix(timestamp).matches(Regex("[A-Za-z0-9]{16}")), "nonce and timestamp share the same signing tuple")
    verify(sign.matches(Regex("[0-9a-f]{32}")), "app signature format")
    verify(sign == signature(expectedRawQuery, request.body?.toString().orEmpty(), param), "signature covers raw sorted query, body bytes and this exact tuple")
    verify(fixture.header("cfmoto-x-sign-type") == "0", "app signature type")
    verify(fixture.header("Content-Type") == "application/json;charset=UTF-8", "JSON content type")
    verify(fixture.header("Accept-Language") == "zh-CN", "app language header")
    verify(fixture.header("interfaceversion") == "2", "app interface version")
    if (request.basicAuth) verify(fixture.header("Authorization")?.startsWith("Basic ") == true, "explicit Basic authorization remains supported")
    else verify(fixture.header("Authorization") == "Bearer $ACCOUNT_TOKEN", "normal mall requests retain the supplied account Bearer token")
    if (mall) {
        verify(fixture.header("appid") == fields["appId"], "supplemental appid matches cfmoto-x-param")
        verify(fixture.header("nonce") == nonce, "supplemental nonce is not regenerated")
        verify(fixture.header("timestamp") == timestamp, "supplemental timestamp is not regenerated")
        verify(fixture.header("signature") == sign, "supplemental signature matches cfmoto-x-sign")
        verify(fixture.header("x-app-info") == APP_INFO, "complete mall app profile header")
        verify(fixture.header("User-Agent") == "okhttp/4.12.0", "mall user agent")
    } else {
        for (key in listOf("appid", "nonce", "timestamp", "signature", "x-app-info"))
            verify(fixture.header(key) == null, "supplemental $key stays scoped to mall or explicit Basic requests")
        verify(fixture.header("User-Agent") == "okhttp/4.9.2", "ordinary app user agent remains unchanged")
    }
    verify(fixture.url?.protocol == "https" && fixture.url?.host == "tapi.zeehoev.com", "expected HTTPS API host")
    verify(fixture.url?.path == request.path, "catalog path reaches the transport unchanged")
    verify(fixture.method == request.endpoint.method, "catalog method reaches the transport unchanged")
    verify(!fixture.redirects && !fixture.caches && fixture.inputEnabled, "one-shot connection flags")
    verify(fixture.connectDeadline == 10_000 && fixture.readDeadline == 20_000, "bounded socket deadlines")
}

private suspend fun settle(fixture: MallFixture) {
    verify(withContext(Dispatchers.IO) { fixture.closed.await(3, TimeUnit.SECONDS) }, "transport releases tracked connection")
    verify(fixture.disconnects.get() == 1, "connection has exactly one cleanup owner")
}

private suspend fun successful(request: CouiApi.Request, expectedRawQuery: String, expectedUrlQuery: String?, mall: Boolean = true): MallFixture {
    val fixture = MallFixture()
    val before = connectionCount.get()
    check(pending.compareAndSet(null, fixture))
    val reply = CouiApi(5_000).execute(request)
    settle(fixture)
    verify(reply.ok && reply.code == "10000" && reply.http == 200 && reply.obj().optBoolean("synthetic"), "synthetic response is decoded by the production transport")
    verify(connectionCount.get() == before + 1 && pending.get() == null, "exactly one connection; no automatic retry")
    verify(fixture.url?.query == expectedUrlQuery, "URL uses encoded sorted query and omits empty values")
    assertSigned(fixture, request, expectedRawQuery, mall)
    if (request.body == null) {
        verify(fixture.outputOpens.get() == 0 && fixture.body.size() == 0, "GET never acquires an output stream")
    } else {
        val bytes = request.body.toString().toByteArray(Charsets.UTF_8)
        verify(fixture.body.toByteArray().contentEquals(bytes), "POST sends exactly the signed UTF-8 JSON bytes")
        verify(fixture.fixedLength == bytes.size, "POST fixed length counts UTF-8 bytes")
        verify(fixture.outputOpens.get() == 1 && fixture.outputCloses.get() == 1, "POST output stream is acquired and closed once")
    }
    return fixture
}

/** Model a platform stream acquisition that may return despite Future interruption. */
private fun awaitOutputGate(gate: CountDownLatch) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    var interrupted = false
    try {
        while (true) {
            val remaining = deadline - System.nanoTime()
            check(remaining > 0) { "Synthetic output gate timed out" }
            try { check(gate.await(remaining, TimeUnit.NANOSECONDS)); return }
            catch (_: InterruptedException) { interrupted = true }
        }
    } finally { if (interrupted) Thread.currentThread().interrupt() }
}

fun main() = runBlocking {
    installFakeHttps()
    val categories = request("mall_categories")
    verify(categories.endpoint in CouiMallEndpoints.all && !categories.basicAuth, "normal GET uses the real mall catalog without Basic opt-in")
    successful(categories, "channel=1", "channel=1")

    val rawQuery = "a key=A B+C/?&channel=1&z=尾 &+="
    val encodedQuery = "a+key=A+B%2BC%2F%3F&channel=1&z=%E5%B0%BE+%26%2B%3D"
    val query = linkedMapOf("z" to "尾 &+=", "empty" to "", "channel" to "1", "a key" to "A B+C/?")
    val encoded = successful(request("mall_products", query), rawQuery, encodedQuery)
    verify(encoded.header("cfmoto-x-sign") != signature(encodedQuery, "", encoded.header("cfmoto-x-param").orEmpty()), "percent-encoded URL text is not used as the signing query")

    val body = JSONObject().put("productId", "synthetic-product").put("skuId", "synthetic-sku")
        .put("quantity", 2).put("note", "Synthetic 音乐 & +")
    val post = request("mall_cart_add", query, body)
    verify(post.endpoint.method == "POST" && !post.basicAuth, "normal POST uses the real mall catalog without Basic opt-in")
    val posted = successful(post, rawQuery, encodedQuery)
    verify(posted.fixedLength > body.toString().length, "synthetic non-ASCII POST distinguishes characters from UTF-8 bytes")
    verify(posted.header("cfmoto-x-sign") != signature(rawQuery, "", posted.header("cfmoto-x-param").orEmpty()), "POST body participates in the signature")
    successful(request("vehicle_list"), "", null, mall = false)
    successful(request("vehicle_list", basic = true), "", null)

    // A request stale before the worker dispatches must never acquire a connection.
    val beforeStale = connectionCount.get()
    val staleTrace = MallTrace()
    val stale = try {
        CouiApi(5_000).execute(request("mall_cart_add", body = body, current = { false }, trace = staleTrace))
        false
    } catch (_: CancellationException) { true }
    verify(stale && connectionCount.get() == beforeStale && pending.get() == null, "stale before dispatch opens no connection")
    verify(staleTrace.terminals.toList() == listOf("cancelled") && staleTrace.sent.get() == 0, "stale work reports one cancellation before sending")

    // Invalidate authorization while outputStream is blocked, then let acquisition return.
    val authorized = AtomicBoolean(true)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val invalidated = MallFixture { entered.countDown(); awaitOutputGate(release) }
    val invalidatedTrace = MallTrace()
    val beforeInvalidated = connectionCount.get()
    check(pending.compareAndSet(null, invalidated))
    val staleOutput = async(Dispatchers.Default) {
        try {
            CouiApi(5_000).execute(request("mall_cart_add", body = body, current = { authorized.get() }, trace = invalidatedTrace))
            false
        } catch (_: CancellationException) { true }
    }
    try {
        verify(withContext(Dispatchers.IO) { entered.await(3, TimeUnit.SECONDS) }, "stale-stream fixture reaches output acquisition")
        authorized.set(false)
    } finally { release.countDown() }
    verify(staleOutput.await(), "authorization lost during output acquisition cancels the request")
    settle(invalidated)
    verify(invalidated.body.size() == 0 && invalidated.headerReads.get() == 0, "stale output acquisition writes no bytes and requests no response")
    verify(invalidated.outputOpens.get() == 1 && invalidated.outputCloses.get() == 1, "stale acquired stream closes exactly once")
    verify(invalidatedTrace.terminals.toList() == listOf("cancelled"), "stale output reports exactly one cancellation")
    verify(connectionCount.get() == beforeInvalidated + 1, "stale output is never retried")

    // Actual coroutine cancellation has the same no-body guarantee even if acquisition ignores interrupt.
    val cancelEntered = CountDownLatch(1)
    val cancelRelease = CountDownLatch(1)
    val cancelledFixture = MallFixture { cancelEntered.countDown(); awaitOutputGate(cancelRelease) }
    val cancelledTrace = MallTrace()
    val beforeCancelled = connectionCount.get()
    check(pending.compareAndSet(null, cancelledFixture))
    val cancelled = async(Dispatchers.Default) {
        CouiApi(5_000).execute(request("mall_cart_add", body = body, trace = cancelledTrace))
    }
    try {
        verify(withContext(Dispatchers.IO) { cancelEntered.await(3, TimeUnit.SECONDS) }, "cancel fixture reaches output acquisition")
        cancelled.cancel()
    } finally { cancelRelease.countDown() }
    cancelled.join()
    verify(withContext(Dispatchers.IO) { cancelledFixture.outputClosed.await(3, TimeUnit.SECONDS) }, "cancelled worker closes the acquired stream")
    settle(cancelledFixture)
    verify(cancelledFixture.body.size() == 0 && cancelledFixture.headerReads.get() == 0, "cancelled mid-output request writes no bytes and requests no response")
    verify(cancelledFixture.outputCloses.get() == 1 && cancelledTrace.terminals.toList() == listOf("cancelled"), "coroutine cancellation closes and reports once")
    verify(cancelled.isCancelled && connectionCount.get() == beforeCancelled + 1 && pending.get() == null, "cancelled request is settled without automatic retry")
    println("PASS mall transport: $checks checks; complete production API/signing/catalog/models, synthetic HTTPS only")
}
