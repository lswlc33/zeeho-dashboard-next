package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

// Synthetic accounts and vehicles only; no network, credential store, or real vehicle.
private val active = CouiAccount("active_fixture", "synthetic_active", "active_uid")
private val shared = CouiAccount("shared_fixture", "synthetic_shared", "shared_uid")
private fun home() = JSONObject().put("onlineStatus", "ONLINE").put("supportNetworkUnlock", 1).put("supportUnlock", 0)
private fun capability(code: String, supported: Any = true) = JSONObject().put("functionCode", code)
    .put("isSupport", supported).put("isSupportSetting", false)
private fun capabilities() = JSONArray().put(capability("LOUDLY_SEARCH_CAR", "1"))
    .put(capability("OPEN_CUSHION", 1)).put(capability("ON_AND_OFF"))
private fun state(sharedVehicle: Boolean = true, vin: String = "SYNTHETIC_CONTROL_VIN"): CouiState {
    val route = if (sharedVehicle) shared else active
    val vehicle = CouiVehicle(vin, "synthetic", route.id, JSONObject().put("sharedFlag", if (sharedVehicle) "1" else "0"))
    return CouiState(accounts = listOf(active, shared), currentAccountId = active.id,
        vehicles = listOf(vehicle), selectedVin = vehicle.vin,
        responses = mapOf("vehicle_home" to CouiReply(ok = true, data = home()), "vehicle_set_items" to CouiReply(ok = true, data = capabilities())))
}
private val actions = listOf("horn", "loud", "lock", "unlock", "seat")
private fun request(vin: String, action: String) = checkNotNull(CouiRemoteControlPolicy.request(vin, action))
private val waiting get() = request("SYNTHETIC_CONTROL_VIN", "horn")

private fun policies() {
    val available = CouiRemoteControlPolicy.Availability()
    check(available.horn && available.lock && available.seat)
    check(!available.allows("unregistered"))
    for (action in actions) {
        val mapped = request("SYNTHETIC_CONTROL_VIN", action)
        check(mapped.vin == "SYNTHETIC_CONTROL_VIN")
        check(!CouiRemoteControlPolicy.evaluate("SYNTHETIC_CONTROL_VIN", setOf(mapped)).allows(action))
    }
    check(request("SYNTHETIC_CONTROL_VIN", "horn") == request("SYNTHETIC_CONTROL_VIN", "loud"))
    check(request("SYNTHETIC_CONTROL_VIN", "lock") == request("SYNTHETIC_CONTROL_VIN", "unlock"))
    check(request("SYNTHETIC_CONTROL_VIN", "horn") != request("OTHER_SYNTHETIC_VIN", "horn"))
    check(CouiRemoteControlPolicy.request("SYNTHETIC_CONTROL_VIN", "unknown") == null)
    println("PASS button policy defaults enabled and maps only exact VIN/button pending keys")
}

private data class Fixture(val repository: CouiRepository, val state: MutableStateFlow<CouiState>, val calls: MutableList<CouiApi.Request>)
private fun fixture(root: File, name: String, sharedVehicle: Boolean = true,
    controlDeadlineMs: Long = 25_000,
    response: suspend (CouiApi.Request) -> CouiReply = { CouiReply(ok = true, data = true) }): Fixture {
    val calls = mutableListOf<CouiApi.Request>()
    val repo = CouiRepository(Context(File(root, name)), CouiTransport { request -> calls += request; response(request) },
        controlDeadlineMs = controlDeadlineMs)
    CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repo, true)
    @Suppress("UNCHECKED_CAST")
    val mutable = CouiRepository::class.java.getDeclaredField("mutableState").apply { isAccessible = true }.get(repo) as MutableStateFlow<CouiState>
    mutable.value = state(sharedVehicle)
    return Fixture(repo, mutable, calls)
}
private fun mark(repo: CouiRepository, field: String) {
    @Suppress("UNCHECKED_CAST")
    val set = CouiRepository::class.java.getDeclaredField(field).apply { isAccessible = true }.get(repo) as MutableSet<String>
    set += shared.id
}
private suspend fun awaitWaiting(repo: CouiRepository, key: CouiRemoteControlPolicy.Request) {
    withTimeout(2_000) { repo.controlRequests.first { key in it } }
}

fun main(args: Array<String>) = runBlocking {
    policies()
    val root = File(args.single())
    val expected = mapOf("horn" to listOf("car_cmd", "car_horn"), "loud" to listOf("car_ctrl_v2"),
        "lock" to listOf("car_cmd", "net_unlock"), "unlock" to listOf("car_cmd", "net_unlock"), "seat" to listOf("set_property2"))
    for (isShared in listOf(false, true)) for (action in actions) {
        val f = fixture(root, "success-$isShared-$action", isShared)
        check(f.repository.control(action).ok)
        check(f.calls.map { it.endpoint.id } == expected.getValue(action))
        check(f.calls.all { it.token == if (isShared) shared.token else active.token })
        check(f.repository.controlRequests.value.isEmpty())
        if (action == "seat") check(f.calls.single().body?.let { it.optString("commond") == "28" && it.optString("commondParam") == "1" && it.optString("vcu") == f.state.value.selectedVin } == true)
        if (action == "loud") check(f.calls.single().body?.optString("param") == "4")
    }
    println("PASS all five actions preserve owner/shared routes, payloads, and endpoint sequence")

    // Revoke the foreground confirmation after capture, before any transport step.
    for (isShared in listOf(false, true)) for (action in actions) {
        val f = fixture(root, "before-send-$isShared-$action", isShared)
        var checks = 0
        val reply = f.repository.control(action, isCurrent = { ++checks == 1 })
        check(!reply.ok && reply.code == "STALE" && f.calls.isEmpty()) { "$action sent after foreground confirmation was revoked" }
        check(f.repository.controlRequests.value.isEmpty())
    }
    println("PASS all five owner/shared controls stop revoked confirmations before transport")

    // A revoked confirmation must stop unsent steps without changing the captured identity.
    val guardFailures = mutableListOf<String>()
    for (isShared in listOf(false, true)) for (action in listOf("horn", "lock", "unlock")) {
        for (revoke in listOf(false, true)) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val current = MutableStateFlow(true)
            val f = fixture(root, "confirmation-$isShared-$action-$revoke", isShared) { apiRequest ->
                if (apiRequest.endpoint.id == "car_cmd") { entered.complete(Unit); release.await() }
                CouiReply(ok = true, data = true)
            }
            val captured = f.state.value
            val pending = async { f.repository.control(action, isCurrent = { current.value }) }
            withTimeout(2_000) { entered.await() }
            awaitWaiting(f.repository, request(captured.selectedVin, action))
            check(f.calls.map { it.endpoint.id } == listOf("car_cmd"))
            current.value = !revoke
            release.complete(Unit)
            val reply = withTimeout(2_000) { pending.await() }
            val now = f.state.value
            check(now.currentAccountId == captured.currentAccountId && now.selectedVin == captured.selectedVin &&
                now.accountEpoch == captured.accountEpoch && now.vehicleEpoch == captured.vehicleEpoch &&
                now.accounts == captured.accounts && now.vehicles == captured.vehicles)
            check(f.repository.controlRequests.value.isEmpty()) { "$action left a pending key after confirmation change" }
            val ids = f.calls.map { it.endpoint.id }
            val expectedIds = if (revoke) listOf("car_cmd") else expected.getValue(action)
            val validReply = if (revoke) !reply.ok && reply.code == "STALE" else reply.ok
            if (ids != expectedIds || !validReply) {
                guardFailures += "$action shared=$isShared revoked=$revoke calls=$ids reply=${reply.code}"
            }
        }
    }
    check(guardFailures.isEmpty()) { "Confirmation guard failures: ${guardFailures.joinToString("; ")}" }
    println("PASS 12 owner/shared two-step confirmation cases stop revoked steps and release pending keys")

    // Same VIN/button requests are single-flight; separate buttons and vehicles do not block one another.
    val firstEntered = CompletableDeferred<Unit>()
    val releaseFirst = CompletableDeferred<Unit>()
    val f = fixture(root, "same-button-pending") { firstEntered.complete(Unit); releaseFirst.await(); CouiReply(ok = true, data = true) }
    val first = async { f.repository.control("horn") }
    withTimeout(2_000) { firstEntered.await() }
    awaitWaiting(f.repository, waiting)
    val duplicate = f.repository.control("loud")
    check(duplicate.code == "CONTROL_PENDING")
    check(f.calls.size == 1)
    releaseFirst.complete(Unit)
    check(withTimeout(2_000) { first.await() }.ok)
    check(f.repository.controlRequests.value.isEmpty())

    val lockEntered = CompletableDeferred<Unit>()
    val releaseLock = CompletableDeferred<Unit>()
    val lockGroup = fixture(root, "lock-alias-pending") { lockEntered.complete(Unit); releaseLock.await(); CouiReply(ok = true, data = true) }
    val lock = async { lockGroup.repository.control("lock") }
    withTimeout(2_000) { lockEntered.await() }
    awaitWaiting(lockGroup.repository, request("SYNTHETIC_CONTROL_VIN", "lock"))
    check(lockGroup.repository.control("unlock").code == "CONTROL_PENDING")
    check(lockGroup.calls.size == 1)
    releaseLock.complete(Unit)
    check(withTimeout(2_000) { lock.await() }.ok)
    check(lockGroup.repository.controlRequests.value.isEmpty())

    val gateHorn = CompletableDeferred<Unit>()
    val gateLoud = CompletableDeferred<Unit>()
    val enteredHorn = CompletableDeferred<Unit>()
    val enteredSeat = CompletableDeferred<Unit>()
    val independent = fixture(root, "independent-buttons") { apiRequest ->
        when (apiRequest.endpoint.id) {
            "car_cmd" -> { enteredHorn.complete(Unit); gateHorn.await() }
            "set_property2" -> { enteredSeat.complete(Unit); gateLoud.await() }
        }
        CouiReply(ok = true, data = true)
    }
    val horn = async { independent.repository.control("horn") }
    withTimeout(2_000) { enteredHorn.await() }
    val seat = async { independent.repository.control("seat") }
    withTimeout(2_000) { enteredSeat.await() }
    val expectedPending = setOf(waiting, request("SYNTHETIC_CONTROL_VIN", "seat"))
    withTimeout(2_000) { independent.repository.controlRequests.first { it == expectedPending } }
    gateLoud.complete(Unit); gateHorn.complete(Unit)
    check(withTimeout(2_000) { horn.await() }.ok && withTimeout(2_000) { seat.await() }.ok)
    check(independent.repository.controlRequests.value.isEmpty())

    val vinGate = CompletableDeferred<Unit>()
    val vinEntered = CompletableDeferred<Unit>()
    val byVin = fixture(root, "vehicle-isolation") { vinEntered.complete(Unit); vinGate.await(); CouiReply(ok = true, data = true) }
    val oldVinRequest = async { byVin.repository.control("horn") }
    withTimeout(2_000) { vinEntered.await() }
    byVin.state.value = byVin.state.value.copy(selectedVin = "SYNTHETIC_OTHER_VIN", vehicleEpoch = 1)
    val newVinRequest = request("SYNTHETIC_OTHER_VIN", "horn")
    check(CouiRemoteControlPolicy.evaluate("SYNTHETIC_OTHER_VIN", byVin.repository.controlRequests.value).horn)
    vinGate.complete(Unit)
    check(!withTimeout(2_000) { oldVinRequest.await() }.ok)
    check(byVin.repository.controlRequests.value.isEmpty())
    check(byVin.calls.map { it.endpoint.id } == listOf("car_cmd"))
    check(newVinRequest !in byVin.repository.controlRequests.value)
    println("PASS single-flight, independent controls, VIN isolation, and stale second-step suppression")

    // Pending key must clear on each terminal path.
    val failed = fixture(root, "failed-cleanup") { CouiReply(ok = false, code = "FORBIDDEN", message = "synthetic denial") }
    check(failed.repository.control("seat").code == "FORBIDDEN" && failed.repository.controlRequests.value.isEmpty())

    val exceptionEntered = CompletableDeferred<Unit>()
    val throwing = fixture(root, "exception-cleanup") { exceptionEntered.complete(Unit); throw IllegalStateException("synthetic transport exception") }
    val thrown = async { runCatching { throwing.repository.control("seat") }.exceptionOrNull() }
    withTimeout(2_000) { exceptionEntered.await() }
    check(withTimeout(2_000) { thrown.await() } is Exception)
    check(throwing.repository.controlRequests.value.isEmpty())

    val timeoutEntered = CompletableDeferred<Unit>()
    val timed = fixture(root, "timeout-cleanup", controlDeadlineMs = 50) { timeoutEntered.complete(Unit); awaitCancellation() }
    check(timed.repository.control("seat").code == "CONTROL_TIMEOUT")
    check(timeoutEntered.isCompleted && timed.repository.controlRequests.value.isEmpty())

    val cancelEntered = CompletableDeferred<Unit>()
    val cancelled = fixture(root, "cancel-cleanup") { cancelEntered.complete(Unit); awaitCancellation() }
    val job = launch { cancelled.repository.control("seat") }
    withTimeout(2_000) { cancelEntered.await() }
    awaitWaiting(cancelled.repository, request("SYNTHETIC_CONTROL_VIN", "seat"))
    job.cancelAndJoin()
    check(cancelled.repository.controlRequests.value.isEmpty())
    println("PASS pending key cleanup on reply failure, exception, timeout, and cancellation")

    // Preserve the existing route, owner-credential, authentication, and stale-identity coverage.
    for (action in actions) for (failedStep in expected.getValue(action).indices) {
        var step = 0
        val f = fixture(root, "denied-$action-$failedStep") { if (step++ == failedStep) CouiReply(ok = true, data = false) else CouiReply(ok = true) }
        val reply = f.repository.control(action)
        check(!reply.ok && reply.data == false)
        check(f.calls.size == failedStep + 1)
        check(f.repository.controlRequests.value.isEmpty())
    }
    for (action in actions) {
        val f = fixture(root, "forbidden-$action") { CouiReply(ok = false, code = "FORBIDDEN", message = "synthetic denial") }
        check(f.repository.control(action).code == "FORBIDDEN" && f.calls.size == 1)
        val auth = fixture(root, "auth-$action")
        mark(auth.repository, "failedCredentials")
        check(auth.repository.control(action).code == "AUTH_REQUIRED" && auth.calls.isEmpty())
        val unavailable = fixture(root, "unavailable-$action")
        mark(unavailable.repository, "unavailableRoutes")
        check(unavailable.repository.control(action).code == "ROUTE_UNAVAILABLE" && unavailable.calls.isEmpty())
        val stale = fixture(root, "cancelled-$action")
        check(!stale.repository.control(action, isCurrent = { false }).ok && stale.calls.isEmpty())
        check(stale.repository.controlRequests.value.isEmpty())
    }
    for (switch in listOf("account", "vehicle", "credentials")) {
        lateinit var f: Fixture
        f = fixture(root, "switch-$switch") {
            f.state.value = when (switch) {
                "account" -> f.state.value.copy(currentAccountId = shared.id, accountEpoch = 1)
                "vehicle" -> f.state.value.copy(selectedVin = "OTHER_SYNTHETIC_VIN", vehicleEpoch = 1)
                else -> f.state.value.copy(accounts = listOf(active, shared.copy(token = "replacement_synthetic")))
            }
            CouiReply(ok = true, data = true)
        }
        check(!f.repository.control("horn").ok && f.calls.size == 1)
        check(f.repository.controlRequests.value.isEmpty())
    }
    println("PASS all five routes retain auth/owner/stale checks and stop late multi-step requests")
}
