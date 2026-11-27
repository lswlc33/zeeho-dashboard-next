package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.*
import java.net.*
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

fun main() = runBlocking {
    testMapViewport()
    testInertia()
    testTileQueue()
    val calls = AtomicInteger()
    var imageSuccess = true
    var lastImageProvider = ""
    var imageCalls = 0
    var success = true
    var block: CountDownLatch? = null
    URL.setURLStreamHandlerFactory { protocol -> if (protocol != "https") null else object: URLStreamHandler() {
        override fun openConnection(url: URL) = object: HttpURLConnection(url) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getResponseCode(): Int {
                if (url.path.contains("staticmap") || url.path.contains("appmaptile")) {
                    imageCalls++
                    lastImageProvider=if(url.path.contains("staticmap")) "amap2" else "amap"
                    if(lastImageProvider == "amap2") { check(url.query.contains("size=256*256") || url.query.contains("size=256%2A256")); check(url.query.contains("scale=2")) }
                    return if(imageSuccess) 200 else 503
                }
                calls.incrementAndGet()
                check(block?.await(5, TimeUnit.SECONDS) != false)
                return if(success) 200 else 503
            }
            override fun getInputStream() = if(url.path.contains("staticmap")) ByteArrayInputStream("512".toByteArray()) else if(url.path.contains("appmaptile")) ByteArrayInputStream("256".toByteArray()) else ByteArrayInputStream("""{"status":"1","infocode":"10000","regeocode":{"formatted_address":"fixture-address"}}""".toByteArray())
        }
    } }
    val base = CouiMapTileRequest("amap",15,27446,13401,false)
    check(couiMapSourceTile(base)?.width==256 && lastImageProvider=="amap")
    check(couiMapSourceTile(base.copy(provider="amap2"))?.width==512 && lastImageProvider=="amap2")
    imageSuccess=false
    val failedImageCalls=imageCalls
    check(couiMapSourceTile(base.copy(provider="amap2"))==null)
    check(imageCalls==failedImageCalls+1 && lastImageProvider=="amap2") { "Static failure silently changed provider" }
    imageSuccess=true
    check(couiMapSourceTile(base.copy(provider="amap2",dark=true))?.width==512)
    println("PASS provider routing: actual source loader and signed static request; selected-source retry, double-density extent, no fallback (fake HTTPS)")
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