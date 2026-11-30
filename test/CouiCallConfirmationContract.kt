package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex

// Synthetic accounts/posts only. Production Repository/transport contract; no real network or UI claims.
private val accountA = CouiAccount("confirmation_a", "synthetic_confirmation_token_a", "synthetic_uid_a")
private val accountB = CouiAccount("confirmation_b", "synthetic_confirmation_token_b", "synthetic_uid_b")
private val accepted = CouiReply(ok = true, data = true)
private val post = mapOf("postId" to "synthetic_confirmation_post")
private fun field(name: String) = CouiRepository::class.java.getDeclaredField(name).apply { isAccessible = true }
private data class Identity(val epoch: Long, val id: String?, val token: String?, val uid: String?)
private fun identity(state: CouiState) = Identity(state.accountEpoch, state.account?.id, state.account?.token, state.account?.userid)
private data class Fixture(
    val repository: CouiRepository,
    val state: MutableStateFlow<CouiState>,
    val mutex: Mutex,
    val calls: MutableList<CouiApi.Request>,
) {
    // Called only while holding the actual repository mutex; publishes synthetic session transitions.
    fun publish(next: CouiState) {
        field("accountEpoch").setLong(repository, next.accountEpoch)
        field("vehicleEpoch").setLong(repository, next.vehicleEpoch)
        state.value = next
    }
}
private fun fixture(root: File, name: String,
    response: suspend (CouiApi.Request) -> CouiReply = { accepted }): Fixture {
    val calls = mutableListOf<CouiApi.Request>()
    val context = Context(File(root, name))
    val accounts = listOf(accountA, accountB)
    CouiAccountStorage(context).save(CouiAccountStorage.Snapshot(accounts, accountA.id, "",
        proofs = accounts.map { CouiAccountRetention.verified(it, emptyList()) }))
    val repository = CouiRepository(context, CouiTransport { request ->
        calls += request
        response(request)
    })
    field("initialized").setBoolean(repository, true)
    @Suppress("UNCHECKED_CAST")
    val state = field("mutableState").get(repository) as MutableStateFlow<CouiState>
    val mutex = field("mutex").get(repository) as Mutex
    val result = Fixture(repository, state, mutex, calls)
    result.publish(CouiState(accounts = listOf(accountA, accountB), currentAccountId = accountA.id,
        accountEpoch = 7L, vehicleEpoch = 11L))
    return result
}
private fun drained(fixture: Fixture) {
    for (name in listOf("requests", "messageWrites")) {
        check((field(name).get(fixture.repository) as Map<*, *>).isEmpty()) { "$name leaked" }
    }
}
private fun stale(reply: CouiReply) { check(!reply.ok && reply.code == "STALE") { "expected STALE, got " + reply.code + "/" + reply.ok } }
private suspend fun delete(fixture: Fixture, isCurrent: () -> Boolean) = fixture.repository.call("post_delete", post, isCurrent = isCurrent)

// Map copying happens inside production call(), after its initial mutex-protected frame capture.
// Revoking at that input boundary deterministically distinguishes initial-only from forwarded guards.
private class RevokingValues(private val source: Map<String, String>, private val revoke: () -> Unit) : Map<String, String> by source {
    var copied = false
        private set
    override val entries: Set<Map.Entry<String, String>>
        get() { copied = true; revoke(); return source.entries }
}

fun main(args: Array<String>) = runBlocking {
    val root = File(args.single())
    val failures = mutableListOf<String>()
    var cases = 0
    suspend fun scenario(name: String, block: suspend CoroutineScope.() -> Unit) {
        cases += 1
        try {
            withTimeout(5_000) { supervisorScope(block) }
            println("PASS $name")
        } catch (failure: Throwable) {
            if (failure is CancellationException && !currentCoroutineContext().isActive) throw failure
            failures += name + ": " + (failure.message ?: failure.javaClass.simpleName)
            println("FAIL " + failures.last())
        }
    }

    scenario("stable confirmation sends exactly once with the captured account and post") {
        val f = fixture(root, "stable")
        val captured = identity(f.state.value)
        check(delete(f) { identity(f.state.value) == captured }.ok)
        val sent = f.calls.single()
        check(sent.endpoint.id == "post_delete" && sent.endpoint.method == "DELETE")
        check(sent.token == accountA.token && sent.query["articleId"] == post.getValue("postId"))
        check(f.state.value.responses["post_delete"]?.ok == true)
        drained(f)
    }
    scenario("revocation before entry sends zero requests") {
        val f = fixture(root, "revoked-before-entry")
        stale(delete(f) { false })
        check(f.calls.isEmpty())
        drained(f)
    }
    for (switchAccount in listOf(true, false)) scenario("queued old confirmation rejects " + if (switchAccount) "new account" else "same-account epoch advance") {
        val f = fixture(root, "queued-$switchAccount")
        val captured = identity(f.state.value)
        f.mutex.lock()
        val task = async(start = CoroutineStart.UNDISPATCHED) { delete(f) { identity(f.state.value) == captured } }
        try {
            check(!task.isCompleted && f.calls.isEmpty()) { "confirmation did not wait for repository mutex" }
            f.publish(f.state.value.copy(currentAccountId = if (switchAccount) accountB.id else accountA.id,
                accountEpoch = f.state.value.accountEpoch + 1, vehicleEpoch = f.state.value.vehicleEpoch + 1))
        } finally { f.mutex.unlock() }
        stale(task.await())
        check(f.calls.isEmpty()) { "old confirmation rebound to a later session" }
        drained(f)
    }
    for (endpoint in listOf("post_delete", "mine_article")) scenario("$endpoint revoked after frame capture sends zero requests") {
        val f = fixture(root, "snapshot-$endpoint")
        val captured = identity(f.state.value)
        var confirmed = true
        var observedInitialGuard = false
        val values = RevokingValues(if (endpoint == "post_delete") post else mapOf("page" to "1")) {
            check(observedInitialGuard) { "snapshot seam ran before capture guard" }
            confirmed = false
        }
        val reply = f.repository.call(endpoint, values, isCurrent = {
            observedInitialGuard = true
            confirmed && identity(f.state.value) == captured
        })
        check(values.copied && identity(f.state.value) == captured)
        check(f.calls.isEmpty()) { "revoked $endpoint was sent after frame capture" }
        stale(reply)
        drained(f)
    }
    for (remote in listOf(accepted, CouiReply(code = "REMOTE_DENIED"), CouiReply(code = "401", auth = true))) {
        scenario("sent delete remains sent but revoked " + remote.code.ifEmpty { "success" } + " reply is STALE") {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val f = fixture(root, "late-" + remote.code.ifEmpty { "success" }) { entered.complete(Unit); release.await(); remote }
            val captured = identity(f.state.value)
            var confirmed = true
            val task = async { delete(f) { confirmed && identity(f.state.value) == captured } }
            entered.await()
            confirmed = false
            release.complete(Unit)
            val reply = task.await()
            check(f.calls.size == 1) { "revocation must not claim to recall an already sent request" }
            stale(reply)
            check("post_delete" !in f.state.value.responses) { "revoked reply entered current cache" }
            check((field("failedCredentials").get(f.repository) as Set<*>).isEmpty()) { "revoked auth reply poisoned credentials" }
            check(identity(f.state.value) == captured)
            drained(f)
        }
    }
    for (switchAccount in listOf(true, false)) scenario("late reply cannot update " + if (switchAccount) "new account" else "new same-account epoch") {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val f = fixture(root, "late-session-$switchAccount") { entered.complete(Unit); release.await(); accepted }
        val captured = identity(f.state.value)
        val task = async { delete(f) { identity(f.state.value) == captured } }
        entered.await()
        f.mutex.lock()
        try {
            f.publish(f.state.value.copy(currentAccountId = if (switchAccount) accountB.id else accountA.id,
                accountEpoch = f.state.value.accountEpoch + 1, vehicleEpoch = f.state.value.vehicleEpoch + 1))
        } finally { f.mutex.unlock() }
        release.complete(Unit)
        stale(task.await())
        check(f.calls.size == 1 && "post_delete" !in f.state.value.responses)
        drained(f)
    }
    scenario("remote failure stays failure and leaves the next confirmed attempt usable") {
        var fail = true
        val f = fixture(root, "remote-failure") { if (fail) CouiReply(code = "REMOTE_FAILURE") else accepted }
        val reply = delete(f) { true }
        check(!reply.ok && reply.code == "REMOTE_FAILURE")
        drained(f)
        fail = false
        check(delete(f) { true }.ok && f.calls.size == 2)
        drained(f)
    }
    scenario("transport exception clears the request registry before retry") {
        var fail = true
        val f = fixture(root, "transport-exception") { if (fail) throw IOException("synthetic transport failure") else accepted }
        check(runCatching { delete(f) { true } }.exceptionOrNull() is IOException)
        drained(f)
        fail = false
        check(delete(f) { true }.ok && f.calls.size == 2)
        drained(f)
    }
    scenario("cancellation while awaiting the capture mutex sends nothing and permits retry") {
        val f = fixture(root, "cancel-before-send")
        f.mutex.lock()
        val task = async(start = CoroutineStart.UNDISPATCHED) { delete(f) { true } }
        try { task.cancelAndJoin() } finally { f.mutex.unlock() }
        check(task.isCancelled && f.calls.isEmpty())
        drained(f)
        check(delete(f) { true }.ok && f.calls.size == 1)
        drained(f)
    }
    for (endpoint in listOf("post_delete", "msg_read_all")) scenario("$endpoint sent cancellation clears pending state and permits retry") {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var wait = true
        val f = fixture(root, "cancel-sent-$endpoint") { if (wait) { entered.complete(Unit); release.await() }; accepted }
        val task = async { f.repository.call(endpoint, if (endpoint == "post_delete") post else emptyMap(), isCurrent = { true }) }
        entered.await()
        task.cancelAndJoin()
        check(task.isCancelled && f.calls.size == 1)
        drained(f)
        wait = false
        check(f.repository.call(endpoint, if (endpoint == "post_delete") post else emptyMap(), isCurrent = { true }).ok)
        check(f.calls.size == 2)
        drained(f)
    }
    scenario("message read-all still coalesces confirmed duplicate calls into one request") {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val f = fixture(root, "message-single-flight") { entered.complete(Unit); release.await(); accepted }
        val first = async { f.repository.call("msg_read_all", isCurrent = { true }) }
        entered.await()
        val joined = async(start = CoroutineStart.UNDISPATCHED) { f.repository.call("msg_read_all", isCurrent = { true }) }
        check(!joined.isCompleted && f.calls.size == 1)
        release.complete(Unit)
        check(first.await().ok && joined.await().ok && f.calls.size == 1)
        drained(f)
    }
    check(failures.isEmpty()) { "Call confirmation contract failed: " + failures.size + "/$cases scenarios; " + failures.joinToString("; ") }
    println("PASS call confirmation contract: $cases deterministic production-repository scenarios")
}
