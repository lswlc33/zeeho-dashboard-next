package io.github.lswlc33.zeehowebnext

import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

// Synthetic identities only. Production CouiModels and extracted production helpers are compiled
// unchanged beside this file. No Android, Compose runtime, network, location or real account is used.
private class QueuedDispatcher : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()
    val pendingCount: Int get() = queue.size
    override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
    fun drain() {
        var turns = 0
        while (queue.isNotEmpty()) {
            check(++turns < 1000) { "Synthetic dispatcher did not settle" }
            queue.removeFirst().run()
        }
    }
}

private val failures = mutableListOf<String>()
private fun expect(ok: Boolean, label: String) { if (!ok) failures += label }
private fun report(label: String, before: Int) {
    println((if (failures.size == before) "PASS " else "FAIL ") + label)
}

private fun syntheticState(): CouiState {
    val accounts = listOf(
        CouiAccount("synthetic-current-a", "synthetic-token-a", "synthetic-uid-a"),
        CouiAccount("synthetic-current-b", "synthetic-token-b", "synthetic-uid-b"),
        CouiAccount("synthetic-owner", "synthetic-owner-token", "synthetic-owner-uid"),
    )
    val vehicles = listOf(
        CouiVehicle("synthetic-vin-a", "", "synthetic-owner"),
        CouiVehicle("synthetic-vin-b", "", "synthetic-owner"),
    )
    return CouiState(accounts = accounts, currentAccountId = accounts[0].id,
        vehicles = vehicles, selectedVin = vehicles[0].vin, selectedVehicleAccountId = accounts[2].id,
        accountEpoch = 41L, vehicleEpoch = 73L, updatedAt = 1L)
}

/**
 * Real MutableStateFlow conflation: A1 is collected and synthetic async work has suspended.
 * Publish B then A2 without running the collector again. The collector must see exactly A1,A2.
 * The suspended work uses the same captured-key/current-state equality as production callbacks.
 * This executes helper equality and scheduling; it does not execute Compose remember/effects.
 * Visibility/track expansion is already authorized and stays so throughout this identity test.
 */
private fun conflatedAba(label: String, key: (CouiState) -> List<String>, account: Boolean) {
    val before = failures.size
    val a1 = syntheticState()
    val b = if (account) a1.copy(currentAccountId = "synthetic-current-b", accountEpoch = 42L, vehicleEpoch = 74L)
        else a1.copy(selectedVin = "synthetic-vin-b", vehicleEpoch = 74L)
    val a2 = if (account) a1.copy(accountEpoch = 43L, vehicleEpoch = 75L)
        else a1.copy(vehicleEpoch = 75L)
    val dispatcher = QueuedDispatcher()
    val scope = CoroutineScope(SupervisorJob() + dispatcher)
    val flow = MutableStateFlow(a1)
    val observed = mutableListOf<CouiState>()
    val keys = mutableListOf<List<String>>()
    val captured = key(a1)
    val release = CompletableDeferred<Unit>()
    var started = false
    var accepted: Boolean? = null
    try {
        scope.launch { flow.collect { observed += it; keys += key(it) } }
        dispatcher.drain()
        scope.launch {
            started = true
            release.await()
            accepted = key(flow.value) == captured
        }
        dispatcher.drain()
        expect(started && accepted == null, label + ": A1 work must suspend before switching")
        expect(key(b) != captured, label + ": B must be a distinct string identity")
        flow.value = b
        flow.value = a2
        expect(observed == listOf(a1) && dispatcher.pendingCount > 0,
            label + ": collector must remain queued during B/A2 publication")
        expect(flow.value == a2, label + ": current snapshot must already be A2")
        expect(key(flow.value) != captured, label + ": A1 captured current predicate must reject A2 before collector resumes")
        release.complete(Unit)
        dispatcher.drain()
        expect(observed == listOf(a1, a2), label + ": real StateFlow must conflate B and deliver exactly A1,A2")
        expect(keys.size == 2 && keys[0] != keys[1], label + ": observed session keys must change across ABA")
        expect(accepted == false, label + ": delayed synthetic A1 completion must be rejected")
    } finally {
        scope.cancel()
        dispatcher.drain()
    }
    report(label + " (real StateFlow A1,A2 only; captured current and delayed completion)", before)
}

private fun stableSession(label: String, key: (CouiState) -> List<String>) {
    val before = failures.size
    val a1 = syntheticState()
    val a2 = a1.copy(updatedAt = 2L, busy = true, error = "synthetic-refresh")
    val dispatcher = QueuedDispatcher()
    val scope = CoroutineScope(SupervisorJob() + dispatcher)
    val flow = MutableStateFlow(a1)
    val observed = mutableListOf<List<String>>()
    val captured = key(a1)
    val release = CompletableDeferred<Unit>()
    var accepted: Boolean? = null
    try {
        scope.launch { flow.collect { observed += key(it) } }
        scope.launch { release.await(); accepted = key(flow.value) == captured }
        dispatcher.drain()
        flow.value = a2
        release.complete(Unit)
        dispatcher.drain()
        expect(observed == listOf(captured, captured), label + ": ordinary refresh must keep session key stable")
        expect(accepted == true, label + ": same-session delayed completion must remain current")
    } finally {
        scope.cancel()
        dispatcher.drain()
    }
    report(label + " stable current session", before)
}

private fun ownerCredentialChange(label: String, key: (CouiState) -> List<String>, token: Boolean) {
    val before = failures.size
    val a1 = syntheticState()
    val a2 = a1.copy(accounts = a1.accounts.map {
        if (it.id != a1.vehicle?.ownerAccountId) it
        else if (token) it.copy(token = "synthetic-owner-rotated-token")
        else it.copy(userid = "synthetic-owner-rotated-userid")
    })
    val dispatcher = QueuedDispatcher()
    val scope = CoroutineScope(SupervisorJob() + dispatcher)
    val flow = MutableStateFlow(a1)
    val observed = mutableListOf<List<String>>()
    val captured = key(a1)
    val release = CompletableDeferred<Unit>()
    var accepted: Boolean? = null
    try {
        scope.launch { flow.collect { observed += key(it) } }
        scope.launch { release.await(); accepted = key(flow.value) == captured }
        dispatcher.drain()
        flow.value = a2
        expect(observed == listOf(captured) && dispatcher.pendingCount > 0,
            label + ": credential publication must precede subscriber redispatch")
        expect(key(flow.value) != captured, label + ": credential rotation must reject captured current without an epoch change")
        release.complete(Unit)
        dispatcher.drain()
        expect(observed == listOf(captured, key(a2)) && observed[0] != observed[1],
            label + ": subscriber must receive the new owner credential key")
        expect(accepted == false, label + ": prior-owner delayed completion must be rejected")
    } finally {
        scope.cancel()
        dispatcher.drain()
    }
    report(label + " owner credential change (real StateFlow, epochs stable)", before)
}

private fun identityFields(label: String, key: (CouiState) -> List<String>) {
    val before = failures.size
    val state = syntheticState()
    val original = key(state)
    fun changed(next: CouiState, field: String) = expect(key(next) != original, label + ": " + field + " must change identity")
    changed(state.copy(accountEpoch = state.accountEpoch + 1L), "account epoch alone")
    changed(state.copy(vehicleEpoch = state.vehicleEpoch + 1L), "vehicle epoch alone")
    changed(state.copy(accountEpoch = Long.MAX_VALUE), "full-width account epoch")
    changed(state.copy(vehicleEpoch = Long.MAX_VALUE), "full-width vehicle epoch")
    val owner = state.accounts.single { it.id == state.vehicle?.ownerAccountId }
    changed(state.copy(accounts = state.accounts.map { if (it.id == owner.id) it.copy(token = "synthetic-owner-token-new") else it }), "owner token without epoch change")
    changed(state.copy(accounts = state.accounts.map { if (it.id == owner.id) it.copy(userid = "synthetic-owner-uid-new") else it }), "owner userid without epoch change")
    changed(state.copy(accounts = state.accounts.map { if (it.id == state.currentAccountId) it.copy(token = "synthetic-current-token-new") else it }), "current token")
    changed(state.copy(accounts = state.accounts.map { if (it.id == state.currentAccountId) it.copy(userid = "synthetic-current-uid-new") else it }), "current userid")
    expect(key(state.copy(accounts = state.accounts.map { it.copy(name = "synthetic display refresh") })) == original,
        label + ": display-name updates must not replace session")
    report(label + " independent epochs and current/owner credential fields", before)
}

fun main() {
    val helpers = listOf<Pair<String, (CouiState) -> List<String>>>(
        "mapIdentity" to ::mapSessionIdentity,
        "rideDetailIdentity" to ::rideSessionIdentity,
        "homeIdentity reference" to ::homeSessionIdentity,
    )
    for ((label, key) in helpers) {
        conflatedAba(label + " account ABA", key, account = true)
        conflatedAba(label + " vehicle ABA", key, account = false)
        stableSession(label, key)
        ownerCredentialChange(label + " owner token", key, token = true)
        ownerCredentialChange(label + " owner userid", key, token = false)
        identityFields(label, key)
    }
    if (failures.isNotEmpty()) {
        failures.forEach { System.err.println("ASSERT " + it) }
        error("Map session identity contract failed: " + failures.size + " assertions")
    }
    println("PASS offline production helpers + production models + real MutableStateFlow; Compose behavior is source-wiring inference only")
}
