package io.github.lswlc33.zeehowebnext

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.*
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLStreamHandler
import kotlin.coroutines.CoroutineContext
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// Synthetic image headers and HTTPS only. The BitmapFactory fake records real production
// decode calls, without native codecs or width*height allocations; Android decoding is unverified.
private const val IMAGE_LIMIT = 4 * 1024 * 1024
private const val READ_CHUNK = 8192

private fun imageBytes(width: Int, height: Int = width, actualWidth: Int = width, actualHeight: Int = height, length: Int = 96): ByteArray {
    val header = "$width,$height,$actualWidth,$actualHeight|".toByteArray()
    return ByteArray(maxOf(length, header.size)) { 32 }.also { header.copyInto(it) }
}

// The production IO dispatcher stays intact; only the caller's return dispatch is gated.
private class ImageHandoffDispatcher : CoroutineDispatcher() {
    private val work = LinkedBlockingQueue<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) { work.add(block) }
    fun take(): Runnable = checkNotNull(work.poll(3, TimeUnit.SECONDS)) { "Bitmap handoff was not queued" }
}

private class ImageHttpFixture(var body: ByteArray) {
    var length = -1L
    var status = 200
    var failAt = ""
    var blockRead = false
    var onDisconnect: (() -> Unit)? = null
    val enteredRead = CountDownLatch(1)
    val releaseRead = CountDownLatch(1)
    val bytesRead = AtomicInteger()
    val opened = AtomicInteger()
    val closed = AtomicInteger()
    val disconnected = AtomicInteger()
    @Volatile var followRedirects: Boolean? = null
    @Volatile var url: URL? = null

    fun connection(address: URL) = object : HttpURLConnection(address) {
        @Volatile var stopped = false
        init { this@ImageHttpFixture.url = address }
        override fun connect() {}
        override fun usingProxy() = false
        override fun setRequestProperty(key: String, value: String) {
            if (failAt == "configure") throw IOException("synthetic configuration failure")
            super.setRequestProperty(key, value)
        }
        override fun disconnect() {
            stopped = true; disconnected.incrementAndGet(); releaseRead.countDown()
            val hook = onDisconnect; onDisconnect = null; hook?.invoke()
        }
        override fun getResponseCode(): Int {
            followRedirects = instanceFollowRedirects
            if (failAt == "status") throw IOException("synthetic status failure")
            return status
        }
        override fun getContentLengthLong(): Long {
            if (failAt == "length") throw IOException("synthetic length failure")
            return length
        }
        override fun getInputStream(): InputStream {
            if (failAt == "open") throw IOException("synthetic stream-open failure")
            opened.incrementAndGet()
            val input = ByteArrayInputStream(body)
            return object : InputStream() {
                private fun beforeRead() {
                    enteredRead.countDown()
                    if (blockRead) check(releaseRead.await(5, TimeUnit.SECONDS)) { "Synthetic cancellation read timed out" }
                    if (stopped || failAt == "read") throw IOException("synthetic read failure")
                }
                override fun read(): Int {
                    beforeRead()
                    return input.read().also { if (it >= 0) bytesRead.incrementAndGet() }
                }
                override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
                    beforeRead()
                    return input.read(bytes, offset, count).also { if (it > 0) bytesRead.addAndGet(it) }
                }
                override fun close() {
                    closed.incrementAndGet(); input.close()
                    if (failAt == "close") throw IOException("synthetic close failure")
                }
            }
        }
    }

    fun released(streams: Int) {
        check(opened.get() == streams && closed.get() == streams && disconnected.get() >= 1) {
            "Image resources not released: ${summary()}"
        }
    }
    fun summary() = "bytes=${bytesRead.get()}/body=${body.size}, streams=${opened.get()}/${closed.get()}, disconnects=${disconnected.get()}, redirects=$followRedirects, bounds=${BitmapFactory.boundsDecodes}, pixelDecodes=${BitmapFactory.pixelDecodes}, bitmaps=${Bitmap.created.size}"
}

fun main() = runBlocking {
    var fixture = ImageHttpFixture(imageBytes(256))
    URL.setURLStreamHandlerFactory { protocol -> if (protocol != "https") null else object : URLStreamHandler() {
        override fun openConnection(url: URL): HttpURLConnection {
            check(url.path.contains("appmaptile") || url.path.contains("staticmap")) { "Unexpected synthetic URL" }
            return fixture.connection(url)
        }
    } }
    val failures = mutableListOf<String>()
    var passed = 0
    suspend fun case(name: String, block: suspend () -> Unit) {
        try { block(); passed++ } catch (failure: Throwable) {
            val message = "$name: ${failure.message}; ${fixture.summary()}"
            failures.add(message)
            println("FAIL image boundary: $message")
        }
    }
    fun reset(bytes: ByteArray): ImageHttpFixture {
        BitmapFactory.reset()
        fixture = ImageHttpFixture(bytes)
        return fixture
    }
    suspend fun load(provider: String, dark: Boolean = false): Bitmap? =
        couiMapSourceTile(CouiMapTileRequest(provider, 15, 27446, 13401, dark))

    for (provider in listOf("amap", "amap2")) {
        // 两种地图源的交互底图都是 256×256 栅格瓦片；AMAP2 的静态整图走 AmapStaticMap。
        val side = 256
        case("$provider normal expected dimensions") {
            val http = reset(imageBytes(side))
            val image = load(provider)
            check(image?.width == side && image.height == side)
            http.released(1)
            check(http.followRedirects == false) { "Image request follows redirects" }
            check(BitmapFactory.boundsDecodes == 1 && BitmapFactory.pixelDecodes == 1) { "Missing bounds pass before pixel decode" }
        }
        case("$provider oversized Content-Length") {
            val http = reset(imageBytes(side)).apply { length = IMAGE_LIMIT + 1L }
            val image = load(provider)
            check(image == null && http.opened.get() == 0 && BitmapFactory.pixelDecodes == 0) { "Oversized header opened or decoded image" }
            http.released(0)
            println("PASS $provider oversized header: ${http.summary()}")
        }
        case("$provider unknown-length oversized body") {
            val http = reset(imageBytes(side, length = IMAGE_LIMIT + 3 * READ_CHUNK))
            val image = load(provider)
            check(image == null && http.bytesRead.get() == IMAGE_LIMIT + 1 && BitmapFactory.pixelDecodes == 0) { "Oversized body fully read or pixel-decoded" }
            http.released(1)
            println("PASS $provider bounded unknown length: ${http.summary()}")
        }
        case("$provider deceptive small Content-Length") {
            val http = reset(imageBytes(side, length = IMAGE_LIMIT + 3 * READ_CHUNK)).apply { length = 96 }
            check(load(provider) == null && http.bytesRead.get() == IMAGE_LIMIT + 1 && BitmapFactory.pixelDecodes == 0) { "Small header bypassed encoded cap" }
            http.released(1)
        }
        case("$provider exact encoded limit") {
            val http = reset(imageBytes(side, length = IMAGE_LIMIT)).apply { length = IMAGE_LIMIT.toLong() }
            check(load(provider)?.width == side)
            check(http.bytesRead.get() == IMAGE_LIMIT && BitmapFactory.pixelDecodes == 1)
            http.released(1)
        }
        case("$provider huge dimension preflight") {
            val http = reset(imageBytes(1_000_000_000))
            check(load(provider) == null)
            check(BitmapFactory.boundsDecodes == 1 && BitmapFactory.pixelDecodes == 0 && Bitmap.created.isEmpty()) { "Huge dimensions reached pixel decoder (fake bitmap only; no huge allocation)" }
            http.released(1)
            println("PASS $provider huge-size preflight: ${http.summary()}")
        }
        case("$provider unexpected ordinary dimensions") {
            val http = reset(imageBytes(side + 1, side))
            check(load(provider) == null && BitmapFactory.pixelDecodes == 0) { "Unexpected dimensions reached pixel decoder" }
            http.released(1)
        }
        case("$provider invalid bounds") {
            val http = reset(imageBytes(0, -1))
            check(load(provider) == null && BitmapFactory.pixelDecodes == 0) { "Invalid bounds reached pixel decoder" }
            http.released(1)
        }
        case("$provider undecodable image") {
            val http = reset("synthetic invalid image".toByteArray())
            check(load(provider) == null && BitmapFactory.pixelDecodes == 0)
            http.released(1)
        }
        case("$provider final dimension readback and recycle") {
            val http = reset(imageBytes(side, actualWidth = side + 1))
            check(load(provider) == null)
            check(BitmapFactory.pixelDecodes == 1 && Bitmap.created.single().isRecycled) { "Post-decode mismatch was not rejected and recycled" }
            http.released(1)
        }
        case("$provider redirect rejection") {
            val http = reset(imageBytes(side)).apply { status = 302 }
            check(load(provider) == null && http.opened.get() == 0 && BitmapFactory.pixelDecodes == 0)
            check(http.followRedirects == false) { "Redirect flag enabled" }
            http.released(0)
        }
        for (stage in listOf("configure", "status", "length", "open", "read", "close")) {
            case("$provider $stage exception cleanup") {
                val http = reset(imageBytes(side)).apply { failAt = stage }
                check(load(provider) == null)
                http.released(if (stage == "read" || stage == "close") 1 else 0)
            }
        }
        case("$provider dark-copy ownership") {
            val http = reset(imageBytes(side))
            val image = load(provider, dark = true)
            check(image?.width == side && !image.isRecycled)
            check(Bitmap.created.size == 2 && Bitmap.created.first().isRecycled && Bitmap.created.last() === image) { "Dark-copy bitmap ownership changed" }
            http.released(1)
        }
    }
    for ((width, height) in listOf(1024 to 1024, 320 to 140, 2000 to -5)) {
        case("staticMap exact request ${width}x$height scale2") {
            val expectedWidth = width.coerceIn(1, 1024) * 2
            val expectedHeight = height.coerceIn(1, 1024) * 2
            val http = reset(imageBytes(expectedWidth, expectedHeight))
            val image = CouiAmapRegeo.staticMap(31.2, 121.4, 15, width, height)
            check(image?.width == expectedWidth && image.height == expectedHeight)
            val query = URLDecoderForFixture(http.url!!.query)
            check("size=${width.coerceIn(1, 1024)}*${height.coerceIn(1, 1024)}" in query && "scale=2" in query)
            check(BitmapFactory.boundsDecodes == 1 && BitmapFactory.pixelDecodes == 1)
            http.released(1)
        }
    }
    case("staticMap rejects arbitrary image extent before decoding") {
        val http = reset(imageBytes(512))
        check(CouiAmapRegeo.staticMap(31.2, 121.4, 15, 1024, 1024) == null && BitmapFactory.pixelDecodes == 0)
        http.released(1)
    }
    case("cancelled tile disconnects and closes blocked read") {
        val http = reset(imageBytes(256)).apply { blockRead = true }
        val pending = async(Dispatchers.IO) { load("amap") }
        check(withContext(Dispatchers.IO) { http.enteredRead.await(3, TimeUnit.SECONDS) })
        withTimeout(3000) { pending.cancelAndJoin() }
        http.released(1)
        check(Bitmap.created.isEmpty())
    }
    suspend fun handoff(name: String, side: Int, dark: Boolean = false, cancelAt: String, action: suspend () -> Bitmap?) {
        case(name) {
            val http = reset(imageBytes(side))
            val gate = ImageHandoffDispatcher()
            val scope = CoroutineScope(gate)
            val cached = mutableListOf<Bitmap>()
            var propagated = false
            val pending = scope.launch {
                try { action()?.let { cached.add(it) } }
                catch (cancelled: CancellationException) { propagated = true; throw cancelled }
            }
            if (cancelAt == "disconnect") http.onDisconnect = { pending.cancel() }
            try {
                gate.take().run() // Enter real production IO from the controlled caller.
                val delivery = gate.take() // IO finished; the caller cannot consume it yet.
                check(Bitmap.created.isNotEmpty()) { "Cancellation did not follow a pixel decode" }
                if (cancelAt == "queued") {
                    check(Bitmap.created.size == if (dark) 2 else 1) { "IO result not ready before cancellation" }
                    pending.cancel()
                }
                delivery.run()
                withTimeout(3000) { pending.join() }
                http.released(1)
                if (cancelAt == "delivered") {
                    check(!propagated && cached.size == 1 && !cached.single().isRecycled) { "Normal result was not delivered alive" }
                    scope.cancel() // Later caller cancellation must not reclaim a cached bitmap.
                    check(cached.single().recycleCalls == 0) { "Already cached bitmap was reclaimed" }
                    check(Bitmap.created.filter { it !== cached.single() }.all { it.recycleCalls == 1 })
                } else {
                    check(pending.isCancelled && propagated && cached.isEmpty()) { "Cancellation was swallowed or a result reached cache" }
                    check(Bitmap.created.all { it.recycleCalls == 1 && it.isRecycled }) {
                        "Undelivered Bitmap recycle counts: ${Bitmap.created.map { it.recycleCalls }}"
                    }
                }
            } finally { http.onDisconnect = null; scope.cancel() }
        }
    }
    for (provider in listOf("amap", "amap2")) {
        // 两种地图源的交互底图都是 256×256 栅格瓦片；AMAP2 的静态整图走 AmapStaticMap。
        val side = 256
        for (dark in listOf(false, true)) {
            handoff("$provider dark=$dark queued IO result cancellation", side, dark, "queued") { load(provider, dark) }
            handoff("$provider dark=$dark decoded disconnect cancellation", side, dark, "disconnect") { load(provider, dark) }
            handoff("$provider dark=$dark delivered cache ownership", side, dark, "delivered") { load(provider, dark) }
        }
    }
    for (cancelAt in listOf("queued", "disconnect", "delivered")) {
        handoff("direct staticMap $cancelAt handoff", 640, cancelAt = cancelAt) {
            CouiAmapRegeo.staticMap(31.2, 121.4, 15, 320, 320)
        }
    }
    suspend fun sameDispatcher(name: String, side: Int, duringDarkCopy: Boolean = false, action: suspend () -> Bitmap?) {
        case(name) {
            val http = reset(imageBytes(side))
            val scope = CoroutineScope(Dispatchers.IO)
            val cached = mutableListOf<Bitmap>()
            var propagated = false
            val pending = scope.launch(start = CoroutineStart.LAZY) {
                try { action()?.let { cached.add(it) } }
                catch (cancelled: CancellationException) { propagated = true; throw cancelled }
            }
            if (duringDarkCopy) Bitmap.onCreated = { if (Bitmap.created.size == 2) pending.cancel() }
            else http.onDisconnect = { pending.cancel() }
            try {
                pending.start()
                withTimeout(3000) { pending.join() }
                http.released(1)
                check(Bitmap.created.size == if (duringDarkCopy) 2 else 1) { "Wrong cancellation injection stage" }
                check(propagated && pending.isCancelled && cached.isEmpty()) {
                    "Same-IO cancellation swallowed: propagated=$propagated, cached=${cached.size}, recycle=${Bitmap.created.map { it.recycleCalls }}"
                }
                check(Bitmap.created.all { it.isRecycled && it.recycleCalls == 1 }) { "Same-IO result not reclaimed exactly once" }
            } finally { Bitmap.onCreated = null; http.onDisconnect = null; scope.cancel() }
        }
    }
    for (provider in listOf("amap", "amap2")) {
        // 两种地图源的交互底图都是 256×256 栅格瓦片；AMAP2 的静态整图走 AmapStaticMap。
        val side = 256
        for (dark in listOf(false, true)) {
            sameDispatcher("$provider dark=$dark same-IO decoded cancellation", side) { load(provider, dark) }
        }
        sameDispatcher("$provider same-IO dark-copy creation cancellation", side, duringDarkCopy = true) { load(provider, true) }
    }
    sameDispatcher("direct staticMap same-IO decoded cancellation", 640) {
        CouiAmapRegeo.staticMap(31.2, 121.4, 15, 320, 320)
    }
    println("Image boundary cases: $passed passed, ${failures.size} failed (synthetic HTTPS/Options/Bitmap only; no actual pixels or HTTP)")
    check(failures.isEmpty()) { "Image resource boundary failures: ${failures.size}" }
}

private fun URLDecoderForFixture(query: String): String = java.net.URLDecoder.decode(query, "UTF-8")
