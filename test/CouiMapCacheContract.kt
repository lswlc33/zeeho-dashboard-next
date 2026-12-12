package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.*
import java.net.*
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.pow

fun main() = runBlocking {
    testMapViewport()
    testInertia()
    testTileQueue()
    testParkingAddress()
    val calls = AtomicInteger()
    var imageSuccess = true
    var lastImageProvider = ""
    var lastImageZoom = -1
    var lastImageSize = ""
    var lastImageScale = ""
    var imageCalls = 0
    var success = true
    val normalJson = """{"status":"1","infocode":"10000","regeocode":{"formatted_address":"fixture-address"}}""".toByteArray()
    var responseJson = normalJson
    var responseLength = -1L
    var addressBytesRead = 0
    var addressStreamsOpened = 0
    var addressStreamsClosed = 0
    var addressConnectionsClosed = 0
    var addressRedirects: Boolean? = null
    var block: CountDownLatch? = null
    URL.setURLStreamHandlerFactory { protocol -> if (protocol != "https") null else object: URLStreamHandler() {
        override fun openConnection(url: URL) = object: HttpURLConnection(url) {
            override fun connect() {}
            override fun disconnect() { if (url.path.contains("regeo")) { addressConnectionsClosed++; block?.countDown() } }
            override fun usingProxy() = false
            override fun getResponseCode(): Int {
                if (url.path.contains("staticmap") || url.path.contains("appmaptile")) {
                    imageCalls++
                    lastImageProvider=if(url.path.contains("staticmap")) "amap2" else "amap"
                    if(lastImageProvider == "amap2") {
                        val query = url.query.orEmpty()
                        lastImageZoom = Regex("(?:^|&)zoom=(\\d+)(?:&|$)").find(query)?.groupValues?.get(1)?.toInt() ?: -1
                        lastImageSize = Regex("(?:^|&)size=([^&]+)").find(query)?.groupValues?.get(1)
                            ?.let { java.net.URLDecoder.decode(it, "UTF-8") }.orEmpty()
                        lastImageScale = Regex("(?:^|&)scale=(\\d+)(?:&|$)").find(query)?.groupValues?.get(1).orEmpty()
                    }
                    return if(imageSuccess) 200 else 503
                }
                addressRedirects = instanceFollowRedirects
                calls.incrementAndGet()
                check(block?.await(5, TimeUnit.SECONDS) != false)
                return if(success) 200 else 503
            }
            override fun getContentLengthLong() = responseLength
            override fun getInputStream(): java.io.InputStream {
                if (url.path.contains("staticmap")) return ByteArrayInputStream("512".toByteArray())
                if (url.path.contains("appmaptile")) return ByteArrayInputStream("256".toByteArray())
                addressStreamsOpened++
                val body = ByteArrayInputStream(responseJson)
                return object : java.io.InputStream() {
                    override fun read(): Int = body.read().also { if (it >= 0) addressBytesRead++ }
                    override fun read(bytes: ByteArray, offset: Int, length: Int): Int = body.read(bytes, offset, length).also { if (it > 0) addressBytesRead += it }
                    override fun close() { addressStreamsClosed++; body.close() }
                }
            }
        }
    } }
    val base = CouiMapTileRequest("amap",15,27446,13401,false)
    // 两种地图源的交互底图都走栅格瓦片：AMAP2 的官方静态图是视野稳定后的整图覆盖，
    // 不再按瓦片逐块请求（逐块会重复水印、截断地名，拖动时看起来像瓦片在跳动）。
    check(couiMapSourceTile(base)?.width==256 && lastImageProvider=="amap")
    check(couiMapSourceTile(base.copy(provider="amap2"))?.width==256 && lastImageProvider=="amap")
    check(couiMapSourceTile(base.copy(provider="amap2",dark=true))?.width==256)
    imageSuccess=false
    val failedImageCalls=imageCalls
    check(couiMapSourceTile(base.copy(provider="amap2"))==null)
    check(imageCalls==failedImageCalls+1) { "源加载失败必须如实返回 null，不得伪造图片" }
    imageSuccess=true
    // 静态整图换算：请求层级 s 覆盖 360/2^(s+1)，画到画布上的宽度 = 请求宽 × 2^(相机层级-s-1)。
    val tall = AmapStaticMap.request(18f, 1080, 1800)
    check(tall.zoom==16 && tall.widthPx==540 && tall.heightPx==900) {
        "高视野必须降级到能装下的层级：actual=${tall.zoom}/${tall.widthPx}x${tall.heightPx}"
    }
    val drawn = tall.widthPx * 2.0.pow(18.0 - tall.zoom - 1)
    check(abs(drawn - 1080.0) < 1.0) { "静态整图放大后必须盖住视野，actual=$drawn" }
    val cover = AmapStaticMap.request(15f, 128, 128)
    check(cover.zoom==15 && cover.widthPx==256 && cover.heightPx==256)
    check(abs(cover.widthPx * 2.0.pow(15.0 - cover.zoom - 1) - 128.0) < 1.0)
    val shot = AmapStaticMap.shot(31.2, 121.4, cover.zoom, cover.widthPx, cover.heightPx, false)
    check(shot != null && shot.widthPx==256 && shot.heightPx==256 && lastImageProvider=="amap2")
    check(lastImageZoom==cover.zoom && lastImageSize=="256*256" && lastImageScale=="2") {
        "静态整图必须按 request 的层级/尺寸请求：zoom=$lastImageZoom size=$lastImageSize scale=$lastImageScale"
    }
    println("PASS provider routing: raster tiles for both sources, static whole-view request math and signed static image (fake HTTPS)")
    val cache = CouiAmapRegeo::class.java.getDeclaredField("cache").apply { isAccessible=true }.get(CouiAmapRegeo)
    val inflight = CouiAmapRegeo::class.java.getDeclaredField("inflight").apply { isAccessible=true }.get(CouiAmapRegeo) as Map<*, *>
    suspend fun settle() = withTimeout(3000) { while(synchronized(cache){inflight.isNotEmpty()}) delay(2) }
    CouiAmapRegeo.clear()
    check(CouiAmapRegeo.address(31.2,121.4)=="fixture-address"); settle()
    check(calls.get()==1)
    repeat(6) { check(CouiAmapRegeo.address(31.2,121.4)=="fixture-address") }
    settle(); check(calls.get()==1) { "缓存命中仍启动了网络请求：${calls.get()}" }
    CouiAmapRegeo.clear(); success=false
    check(CouiAmapRegeo.address(31.2,121.4)==null); settle()
    val failedCalls=calls.get()
    repeat(6){check(CouiAmapRegeo.address(31.2,121.4)==null)}
    settle();check(calls.get()==failedCalls){"失败节流仍启动网络请求"}
    CouiAmapRegeo.clear();success=true;block=CountDownLatch(1)
    val before=calls.get()
    val a=async(Dispatchers.Default){CouiAmapRegeo.address(31.3,121.5)}
    withTimeout(3000){while(calls.get()==before)delay(2)}
    val b=async(Dispatchers.Default){CouiAmapRegeo.address(31.3,121.5)}
    yield();block!!.countDown()
    check(a.await()=="fixture-address" && b.await()=="fixture-address");settle()
    check(calls.get()==before+1){"同坐标并发没有共用请求"}
    val invalid=calls.get()
    check(CouiAmapRegeo.address(Double.NaN,121.4)==null)
    check(CouiAmapRegeo.address(0.0,0.0)==null)
    check(calls.get()==invalid)
    CouiAmapRegeo.clear();block=null
    check(CouiAmapRegeo.address(31.3,121.5)=="fixture-address");settle()
    check(calls.get()==invalid+1){"清缓存后不能重新取地址"}
    println("PASS map cache: success hit, failure throttle, shared inflight, invalid coordinates and explicit clear; production Kotlin with fake HTTPS only")
    val jsonLimit = 512 * 1024
    CouiAmapRegeo.clear(); responseLength = jsonLimit + 1L
    val beforeHeader = addressStreamsOpened
    val beforeHeaderClose = addressConnectionsClosed
    check(CouiAmapRegeo.address(31.2,121.4) == null); settle()
    check(addressStreamsOpened == beforeHeader && addressConnectionsClosed == beforeHeaderClose + 1) { "Oversized address header opened a stream or leaked its connection" }
    CouiAmapRegeo.clear(); responseLength = -1L
    responseJson = normalJson + ByteArray(jsonLimit + 3 * 8192) { 32 }
    val beforeBody = addressBytesRead
    val beforeBodyClose = addressStreamsClosed
    check(CouiAmapRegeo.address(31.2,121.4) == null); settle()
    check(addressBytesRead - beforeBody <= jsonLimit + 8192 && addressStreamsClosed == beforeBodyClose + 1) { "Chunked address response was not bounded and closed" }
    CouiAmapRegeo.clear(); responseJson = normalJson + ByteArray(jsonLimit - normalJson.size) { 32 }; responseLength = jsonLimit.toLong()
    check(CouiAmapRegeo.address(31.2,121.4) == "fixture-address"); settle()
    check(addressRedirects == false) { "Signed address requests must not follow redirects" }
    println("PASS address HTTP bounds: header rejection, unknown-length cap, exact limit, closed resources and no redirect (fake HTTPS)")
    val noRequest = calls.get()
    check(CouiAmapRegeo.addressForSession(31.2, 121.4, { false }).failure == CouiAmapRegeo.AddressFailure.InactiveSession)
    check(CouiAmapRegeo.addressForSession(Double.NaN, 121.4, { true }).failure == CouiAmapRegeo.AddressFailure.InvalidCoordinates)
    AmapIdentity.available = false
    check(CouiAmapRegeo.addressForSession(31.2, 121.4, { true }).failure == CouiAmapRegeo.AddressFailure.BuildIdentityUnavailable)
    check(calls.get() == noRequest) { "Hidden/invalid/missing identity sent an HTTP request" }
    AmapIdentity.available = true; success = false
    check(CouiAmapRegeo.addressForSession(31.2, 121.4, { true }).failure == CouiAmapRegeo.AddressFailure.ProviderFailure)
    success = true; responseJson = normalJson; responseLength = -1L
    val successful = CouiAmapRegeo.addressForSession(31.2, 121.4, { true })
    check(successful.address == "fixture-address" && successful.failure == null)
    check(!successful.toString().contains("fixture-address"))
    block = CountDownLatch(1)
    val startedAt = calls.get(); val closedAt = addressConnectionsClosed
    val cancelled = async(Dispatchers.Default) { CouiAmapRegeo.addressForSession(31.3, 121.5, { true }) }
    withTimeout(3000) { while (calls.get() == startedAt) delay(2) }
    cancelled.cancelAndJoin()
    check(cancelled.isCancelled && addressConnectionsClosed > closedAt) { "Session cancellation did not disconnect HTTPS" }
    block = null
    check(CouiAmapRegeo.addressForSession(31.3, 121.5, { true }).address == "fixture-address")
    println("PASS AMAP session: distinct missing build identity/provider failure, no hidden/invalid request, redacted status and canceled HTTPS disconnect (fake HTTPS)")
}

private fun testInertia() {
    fun integrate(frames: Int): Float {
        var speed=2000f; var distance=0f
        repeat(frames) {
            val decay=CouiMapInertia.decay(1f/frames)
            distance+=CouiMapInertia.distance(speed,decay); speed*=decay
        }
        check(speed in 13f..14f)
        return distance
    }
    check(kotlin.math.abs(integrate(30)-integrate(120)) < 0.01f)
    check(CouiMapInertia.decay(10f)==CouiMapInertia.decay(0.05f))
    check(CouiMapInertia.decay(-1f)==1f)
    check(CouiMapInertia.distance(-2000f,CouiMapInertia.decay(0.016f)) < 0f)
    println("PASS map inertia: equal travel at 30/120fps, signed motion and bounded stalled-frame step")
}

private fun testTileQueue() {
    val queue = CouiMapTileQueue<Int>(parallelism = 4)
    val first = Any()
    val next = Any()
    check(queue.replace(first, listOf(1, 1, 2, 3, 4, 5, 6)) == listOf(1, 2, 3, 4))
    repeat(100) { step ->
        check(queue.replace(first, listOf(4, 100 + step, 200 + step)).isEmpty())
    }
    check(queue.complete(1) == listOf(199))
    check(queue.complete(2) == listOf(299))
    check(queue.complete(2).isEmpty())
    check(queue.replace(next, listOf(400, 401, 402, 403, 404)).isEmpty())
    queue.clear(first)
    check(queue.complete(3) == listOf(400))
    queue.clear(next)
    for (request in listOf(4, 199, 299, 400)) check(queue.complete(request).isEmpty())
    check(queue.replace(next, listOf(500, 501)) == listOf(500, 501))
    println("PASS map queue: 100 viewport changes discard obsolete pending tiles; at most 4 inflight")
}