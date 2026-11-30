package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLStreamHandler
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

private val account = CouiAccount("stability_fixture", "synthetic_token", "synthetic_uid")
private val ok = CouiReply(ok = true, data = JSONObject())
private val unauthorized = CouiReply(code = "401", http = 401, auth = true)

private fun fixture(root: File, name: String, deadline: Long = 2_000,
    call: suspend (CouiApi.Request) -> CouiReply?): CouiRepository {
    val context = Context(File(root, name))
    CouiAccountStorage(context).save(CouiAccountStorage.Snapshot(listOf(account), account.id, "",
        proofs = listOf(CouiAccountRetention.verified(account, emptyList()))))
    val repo = CouiRepository(context, CouiTransport { request ->
        call(request) ?: if (request.endpoint.id == "vehicle_list") CouiReply(ok = true, data = JSONArray()) else ok
    }, deadline)
    CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repo, true)
    @Suppress("UNCHECKED_CAST")
    val state = CouiRepository::class.java.getDeclaredField("mutableState").apply { isAccessible = true }
        .get(repo) as MutableStateFlow<CouiState>
    state.value = CouiState(accounts = listOf(account), currentAccountId = account.id)
    return repo
}

fun main(args: Array<String>) = runBlocking {
    val root = File(args.single())
    withTimeout(10_000) {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val repo = fixture(root, "overlap") { request ->
            if (request.endpoint.id == "msg_unread" && calls.incrementAndGet() == 1) {
                started.complete(Unit)
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            } else null
        }
        val old = launch { repo.refresh() }
        started.await()
        check(repo.state.value.busy)
        repo.refresh(silent = true)
        check(repo.state.value.busy && calls.get() == 1)
        repo.refresh()
        check(repo.state.value.updatedAt > 0 && !repo.state.value.busy)
        cancelled.await(); old.join()
        println("PASS superseded refresh releases UI, and silent refresh does not preempt foreground")

        val timeoutRepo = fixture(root, "deadline", 140) { request ->
            if (request.endpoint.id == "msg_unread") awaitCancellation() else null
        }
        timeoutRepo.refresh()
        check(!timeoutRepo.state.value.busy && timeoutRepo.state.value.error.contains("超时"))
        println("PASS refresh deadline releases UI with retryable error")

        val first = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val authCalls = AtomicInteger()
        val authRepo = fixture(root, "auth") { request ->
            if (request.endpoint.id != "msg_unread") null else when (authCalls.incrementAndGet()) {
                1 -> { first.complete(Unit); release.await(); unauthorized }
                3 -> unauthorized
                else -> ok
            }
        }
        val oldAuth = async { authRepo.call("msg_unread") }
        first.await()
        check(authRepo.call("msg_unread").ok)
        release.complete(Unit)
        check(!oldAuth.await().auth)
        check(authRepo.call("msg_unread").auth && authCalls.get() == 3)
        check(authRepo.call("msg_unread").code == "AUTH_REQUIRED" && authCalls.get() == 3)
        println("PASS newer success rejects old 401; current 401 still invalidates credentials")

        val oldStarted = CompletableDeferred<Unit>()
        val newStarted = CompletableDeferred<Unit>()
        val finishOld = CompletableDeferred<Unit>()
        val finishNew = CompletableDeferred<Unit>()
        val recoveredRepo = fixture(root, "auth-recovery") { request ->
            when (request.endpoint.id) {
                "msg_unread" -> { oldStarted.complete(Unit); finishOld.await(); unauthorized }
                "integral_total" -> { newStarted.complete(Unit); finishNew.await(); ok }
                else -> null
            }
        }
        val early401 = async { recoveredRepo.call("msg_unread") }
        oldStarted.await()
        val newerSuccess = async { recoveredRepo.call("integral_total") }
        newStarted.await()
        finishOld.complete(Unit)
        check(early401.await().auth && recoveredRepo.call("integral_total").code == "AUTH_REQUIRED")
        finishNew.complete(Unit)
        check(newerSuccess.await().ok && recoveredRepo.call("integral_total").ok)
        check(recoveredRepo.state.value.error.isEmpty())
        println("PASS a newer successful request recovers credentials from an earlier 401")

        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val writes = AtomicInteger()
        val writeRepo = fixture(root, "single-flight") { request ->
            if (request.endpoint.id != "msg_read_all") null else {
                writes.incrementAndGet(); entered.complete(Unit); finish.await(); ok
            }
        }
        val write = async { writeRepo.call("msg_read_all") }
        entered.await()
        val joined = async(start = CoroutineStart.UNDISPATCHED) { writeRepo.call("msg_read_all") }
        writeRepo.refresh()
        finish.complete(Unit)
        check(write.await().ok && joined.await().ok && writes.get() == 1)
        println("PASS duplicate read-all shares one write, and refresh does not cancel it")
    }

    val mode = AtomicInteger()
    val entered = CountDownLatch(1)
    val disconnectStarted = CountDownLatch(1)
    val disconnectRelease = CountDownLatch(1)
    val dripCleanup = CountDownLatch(1)
    val calls = AtomicInteger()
    URL.setURLStreamHandlerFactory { scheme ->
        if (scheme != "https") null else object : URLStreamHandler() {
            override fun openConnection(url: URL): HttpURLConnection {
                val blocking = mode.get() == 1
                calls.incrementAndGet()
                return object : HttpURLConnection(url) {
                    override fun usingProxy() = false
                    override fun connect() = Unit
                    override fun disconnect() {
                        if (blocking) {
                            disconnectStarted.countDown()
                            disconnectRelease.await(4, TimeUnit.SECONDS)
                        } else dripCleanup.countDown()
                    }
                    override fun getResponseCode() = 200
                    override fun getInputStream() = object : InputStream() {
                        override fun read(): Int { Thread.sleep(40); return 65 }
                        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                            if (blocking) {
                                entered.countDown()
                                disconnectRelease.await(4, TimeUnit.SECONDS)
                                return -1
                            }
                            bytes[offset] = read().toByte()
                            return 1
                        }
                    }
                }
            }
        }
    }
    val endpoint = CouiEndpoints.byId.getValue("msg_unread")
    val request = CouiApi.Request(endpoint, endpoint.path, emptyMap(), account.token)
    lateinit var reply: CouiReply
    val elapsed = measureTimeMillis { withTimeout(8_000) { reply = CouiApi(1_250).execute(request) } }
    check(!reply.ok && reply.message == "请求超时") { "Expected one-shot timeout, got $reply at $elapsed ms" }
    check(dripCleanup.await(4, TimeUnit.SECONDS) && calls.get() == 1) { "The streaming request did not close exactly once" }
    println("PASS continuous response hits total HTTP deadline ($elapsed ms), without retry")

    mode.set(1)
    val worker = launch(start = CoroutineStart.UNDISPATCHED) {
        CouiApi(5_000).execute(request)
        error("cancelled work did not fall through")
    }
    check(entered.await(2, TimeUnit.SECONDS))
    try {
        val cancelMs = measureTimeMillis { worker.cancel() }
        check(cancelMs < 1_500 && disconnectStarted.await(2, TimeUnit.SECONDS))
        println("PASS caller cancellation returns while disconnect is blocked ($cancelMs ms)")
    } finally { disconnectRelease.countDown() }
    worker.join()
}
