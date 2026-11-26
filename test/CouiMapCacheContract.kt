package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.*
import java.net.*
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

fun main() = runBlocking {
    val calls = AtomicInteger()
    var success = true
    var block: CountDownLatch? = null
    URL.setURLStreamHandlerFactory { protocol -> if (protocol != "https") null else object: URLStreamHandler() {
        override fun openConnection(url: URL) = object: HttpURLConnection(url) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getResponseCode(): Int {
                calls.incrementAndGet()
                check(block?.await(5, TimeUnit.SECONDS) != false)
                return if(success) 200 else 503
            }
            override fun getInputStream() = ByteArrayInputStream("""{"status":"1","infocode":"10000","regeocode":{"formatted_address":"fixture-address"}}""".toByteArray())
        }
    } }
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
