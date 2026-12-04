package io.github.lswlc33.zeehowebnext

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLStreamHandler
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*

/** Executes real CouiApi against synthetic in-process URL connections. No sockets or accounts. */
private class Trace : CouiRequestObservation {
    val events = ConcurrentLinkedQueue<String>()
    val statuses = ConcurrentLinkedQueue<Int>()
    val headersSeen = CompletableDeferred<Unit>()
    val terminals = AtomicInteger()
    var terminal = ""
    var response: String? = null
    override fun detailResponse(body: String?) { response = body }
    override fun executing() { events += "executing" }
    override fun sent() { events += "sent" }
    override fun headers(status: Int) { statuses += status; events += "headers"; headersSeen.complete(Unit) }
    override fun complete(code: String, ok: Boolean, unknown: Boolean) { finish(if (unknown) "unknown" else if(ok) "ok" else "failed") }
    override fun failed(reason: String) { finish(reason) }
    override fun cancelled() { finish("cancelled") }
    override fun timeout() { finish("timeout") }
    override fun rejected() { finish("rejected") }
    @Synchronized private fun finish(value: String) { if(terminals.getAndIncrement()==0) terminal=value }
}
fun main() = runBlocking {
    val mode = AtomicInteger()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val calls = AtomicInteger()
    val bodyEntered = CountDownLatch(1)
    val bodyRelease = CountDownLatch(1)
    val written = AtomicInteger()
    URL.setURLStreamHandlerFactory { scheme ->
        if (scheme != "https") null else object : URLStreamHandler() {
            override fun openConnection(url: URL): HttpURLConnection {
                calls.incrementAndGet()
                val selected = mode.get()
                return object : HttpURLConnection(url) {
                    override fun connect() = Unit
                    override fun usingProxy() = false
                    override fun disconnect() { release.countDown() }
                    override fun getResponseCode() = if (selected==2) 503 else 200
                    override fun getInputStream(): InputStream = when (selected) {
                        1 -> ByteArrayInputStream("not-json-synthetic".toByteArray())
                        2 -> throw IOException("synthetic-private-token-must-never-be-logged")
                        5 -> ByteArrayInputStream("{\"code\":10000,\"data\":{\"encryptInfo\":\"synthetic-private-key\",\"vin\":\"synthetic-private-vin\"}}".replace("\\\"","\"").toByteArray())
                        6 -> ByteArrayInputStream("{\"code\":10000,\"data\":false}".replace("\\\"","\"").toByteArray())
                        3,4 -> object : InputStream() { override fun read(): Int { entered.countDown(); Thread.sleep(3_000); return -1 } }
                        else -> ByteArrayInputStream("{\"code\":10000,\"data\":true}".toByteArray())
                    }
                    override fun getErrorStream(): InputStream = inputStream
                    override fun getOutputStream(): java.io.OutputStream {
                        if (selected != 7) return java.io.ByteArrayOutputStream()
                        bodyEntered.countDown()
                        check(bodyRelease.await(5, TimeUnit.SECONDS))
                        return object : java.io.OutputStream() { override fun write(value: Int) { written.incrementAndGet() } }
                    }
                }
            }
        }
    }
    val endpoint = CouiEndpoints.byId.getValue("ota_check_version")
    suspend fun request(trace: Trace, deadline: Long=2000): CouiReply = CouiApi(deadline).execute(
        CouiApi.Request(endpoint,endpoint.path,emptyMap(),"synthetic-private-token",observation=trace))
    val ok=Trace(); check(request(ok).ok); check(ok.terminal=="ok" && ok.terminals.get()==1)
    check(ok.events.toList()==listOf("executing","sent","headers") && ok.statuses.single()==200)
    check(ok.response?.contains("10000")==true) { "transport reports the response excerpt to its observer" }
    mode.set(1); val malformed=Trace(); check(!request(malformed).ok && malformed.terminal=="unknown")
    mode.set(2); val stream=Trace(); check(!request(stream).ok && stream.statuses.single()==503 && stream.terminals.get()==1)
    mode.set(3); val timeout=Trace(); check(request(timeout,100).code=="NETWORK")
    check(timeout.terminal=="timeout" && timeout.terminals.get()==1)
    mode.set(4)
    val cancel = Trace()
    val cancelled = launch { request(cancel,5_000) }
    cancel.headersSeen.await()
    cancelled.cancelAndJoin()
    check(cancel.terminal=="cancelled" && cancel.terminals.get()==1)
    check(calls.get()==5) { "one connection per executed request, without retry" }
    mode.set(6)
    val denied=Trace()
    check(CouiApi().execute(CouiApi.Request(endpoint,endpoint.path,emptyMap(),"synthetic-private-token",observation=denied,sideEffect=true)).ok)
    check(denied.terminal=="failed" && denied.terminals.get()==1)
    val executor=CouiApi::class.java.getDeclaredField("executor").apply { isAccessible=true }.get(null) as java.util.concurrent.ThreadPoolExecutor
    val blocked=CountDownLatch(8);val unblock=CountDownLatch(1)
    try {
        repeat(8) { executor.execute { blocked.countDown();unblock.await(5,TimeUnit.SECONDS) } }
        check(blocked.await(2,TimeUnit.SECONDS))
        repeat(48) { executor.execute { unblock.await(5,TimeUnit.SECONDS) } }
        val rejected=Trace();check(request(rejected).code=="NETWORK_BUSY")
        check(rejected.terminal=="rejected" && rejected.terminals.get()==1 && rejected.events.isEmpty())
        check(calls.get()==6) { "rejected queued work must not open a connection" }
    } finally { unblock.countDown() }
    val context=android.content.Context(java.nio.file.Files.createTempDirectory("coui-network-private-").toFile())
    try {
        mode.set(5)
        val scope=AppLog.account(context,"synthetic-account-private-id","synthetic-account-private-name","native")
        val observed=CouiNetworkLog.request(scope,endpoint)
        val reply=CouiApi().execute(CouiApi.Request(endpoint.copy(method="POST"),endpoint.path,
            mapOf("vinNo" to "synthetic-private-vin","latitude" to "synthetic-private-coordinate"),"synthetic-private-token",
            org.json.JSONObject().put("password","synthetic-private-password").put("phone","synthetic-private-phone"),observation=observed))
        check(reply.ok && reply.observation===observed)
        observed.discarded()
        val journal=AppLog.readJson(context,"",200)
        val exported=AppLog.exportText(context)
        for(secret in listOf("synthetic-account-private-id","synthetic-account-private-name","synthetic-private-vin","synthetic-private-coordinate","synthetic-private-token","synthetic-private-password","synthetic-private-phone","synthetic-private-key")) {
            check(!journal.contains(secret) && !exported.contains(secret)) { "private data escaped metadata boundary" }
        }
        check(journal.contains("ota_check_version") && journal.contains("discarded"))
        AppLog.setDetailEnabled(context,true)
        val detailedScope=AppLog.account(context,"synthetic-account-private-id","synthetic-account-private-name","native")
        val detailedObserved=CouiNetworkLog.request(detailedScope,endpoint.copy(method="POST"))
        CouiApi().execute(CouiApi.Request(endpoint.copy(method="POST"),endpoint.path,emptyMap(),"synthetic-private-token",observation=detailedObserved))
        val detailed=AppLog.readJson(context,"",200)
        check(detailed.contains("\\\"code\\\":10000") || detailed.contains("\"code\":10000")) { "detailed mode keeps a searchable response excerpt" }
        AppLog.setDetailEnabled(context,false)
    } finally { context.filesDir.deleteRecursively() }
    // Live authorization must be checked by the actual HTTP worker, not just its caller.
    val authorized = java.util.concurrent.atomic.AtomicBoolean(true)
    suspend fun guarded(trace: Trace): Boolean = try {
        CouiApi(5000).execute(CouiApi.Request(endpoint.copy(method="PUT"), endpoint.path,
            emptyMap(), "synthetic-private-token", org.json.JSONObject().put("synthetic", true),
            observation=trace, sideEffect=true, isCurrent={ authorized.get() }))
        false
    } catch (_: CancellationException) { true }
    withTimeout(5000) { while (executor.activeCount != 0 || executor.queue.isNotEmpty()) delay(5) }
    val workerEntered=CountDownLatch(8); val workerRelease=CountDownLatch(1)
    val countBeforeQueued=calls.get()
    try {
        repeat(8) { executor.execute { workerEntered.countDown(); workerRelease.await(5,TimeUnit.SECONDS) } }
        check(withContext(Dispatchers.IO) { workerEntered.await(2,TimeUnit.SECONDS) })
        val trace=Trace(); val queued=async { guarded(trace) }
        withTimeout(3000) { while (executor.queue.isEmpty()) delay(5) }
        authorized.set(false); workerRelease.countDown()
        check(queued.await()); check(calls.get()==countBeforeQueued)
        check(trace.terminal=="cancelled" && trace.terminals.get()==1)
    } finally { workerRelease.countDown() }
    authorized.set(true); mode.set(7)
    val trace=Trace(); val connecting=async { guarded(trace) }
    check(withContext(Dispatchers.IO) { bodyEntered.await(2,TimeUnit.SECONDS) })
    authorized.set(false); bodyRelease.countDown()
    check(connecting.await()); check(written.get()==0)
    check(trace.terminal=="cancelled" && trace.terminals.get()==1)
    println("PASS live request authorization: queued work opens no connection; blocked outputStream writes zero bytes")
    println("PASS real CouiApi fake connections: success, malformed, HTTP+stream failure, timeout, cancellation, queue rejection, privacy and no retry")
}
