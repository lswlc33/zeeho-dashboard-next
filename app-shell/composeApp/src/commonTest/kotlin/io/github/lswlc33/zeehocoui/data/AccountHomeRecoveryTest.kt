package io.github.lswlc33.zeehocoui.data

import io.github.lswlc33.zeehocoui.ui.HOME_DATA_STALE_AFTER_MS
import io.github.lswlc33.zeehocoui.ui.homeVehicleDisplay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic accounts sharing a VIN exercise the real repository and its display projection. */
class AccountHomeRecoveryTest {
    private val clock = SyntheticPlatform()
    private val wire = SyntheticTransport(clock)
    private val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())), clock, wire)

    @Test fun partialForegroundReadsRetireOnlyTheFailedSource() = runTest {
        var failed = ""
        var soc = 80
        wire.handler = { request ->
            val reply = wire.reply(request)
            when (request.endpointId) {
                failed -> AppReply(code = "SERVER_REJECTED")
                "vehicle_home" -> reply.copy(data = buildJsonObject {
                    put("bmssoc", soc); put("headLock", 1); put("seatLockState", 1)
                })
                "battery_info" -> reply.copy(data = buildJsonObject { put("soc", soc) })
                else -> reply
            }
        }
        repo.refresh()
        val initial = repo.state.value
        assertEquals(80.0, initial.status?.soc)
        assertNull(homeVehicleDisplay(initial, clock.now + HOME_DATA_STALE_AFTER_MS).headLock)
        failed = "vehicle_home"; soc = 60; clock.now += 30_000
        repo.refreshForeground()
        val partial = repo.state.value
        val display = homeVehicleDisplay(partial, clock.now)
        assertEquals(60.0, display.soc)
        assertNull(display.headLock); assertNull(display.seatLock)
        assertTrue(partial.responses.getValue(failed).stale)
        assertEquals(initial.updatedAt, partial.responses.getValue(failed).receivedAt)
        assertEquals(60.0, partial.history.last().soc)
        failed = "battery_info"; soc = 42; clock.now += 30_000
        repo.refreshForeground()
        val recovered = homeVehicleDisplay(repo.state.value, clock.now)
        assertEquals(42.0, recovered.soc)
        assertEquals("1", recovered.headLock); assertEquals("1", recovered.seatLock)
        assertTrue(repo.state.value.responses.getValue(failed).stale)
        assertEquals("", repo.state.value.error)
    }

    @Test fun newerValidBatterySocOutranksLiveHomeButInvalidValuesDoNot() = runTest {
        var soc = 61
        wire.handler = { request ->
            val reply = wire.reply(request)
            when (request.endpointId) {
                "vehicle_home" -> reply.copy(data = buildJsonObject { put("bmssoc", 80) })
                "battery_info" -> reply.copy(receivedAt = clock.now + 1, data = buildJsonObject { put("soc", soc) })
                else -> reply
            }
        }
        repo.refresh()
        assertEquals(61.0, repo.state.value.status?.soc)
        clock.now += 30_000; soc = 150
        repo.refreshForeground()
        assertEquals(80.0, repo.state.value.status?.soc)
    }

    @Test fun switchedAccountRefreshIsUniqueAndCannotPublishAfterAnotherSwitch() = runTest {
        repo.refresh()
        wire.requests.clear()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        wire.handler = { request ->
            if (request.endpointId == "vehicle_home" && request.token == syntheticB.token) {
                entered.complete(Unit); release.await()
            }
            wire.reply(request)
        }
        repo.selectAccount(syntheticB.id)
        val epoch = repo.state.value.accountEpoch
        assertTrue(repo.state.value.accountRefreshPending)
        val late = async { runCatching { repo.refreshAfterAccountSwitch(epoch) } }
        entered.await()
        repo.refreshAfterAccountSwitch(epoch)
        assertEquals(1, wire.requests.count { it.endpointId == "vehicle_home" })
        repo.selectAccount(syntheticA.id)
        repo.refreshAfterAccountSwitch(epoch)
        assertTrue(repo.state.value.accountRefreshPending)
        repo.refreshAfterAccountSwitch(repo.state.value.accountEpoch)
        val fresh = repo.state.value
        assertEquals(syntheticA.id, fresh.selectedVehicleAccountId)
        assertTrue(fresh.responses.getValue("vehicle_home").live)
        assertFalse(fresh.accountRefreshPending)
        release.complete(Unit); late.await()
        assertEquals(fresh, repo.state.value)
        wire.requests.clear()
        repo.refreshForeground()
        assertTrue(wire.requests.isNotEmpty() && wire.requests.all { it.token == syntheticA.token })
    }

    @Test fun garageFailureCauseIsPerAccountAndAuthRequiresPositiveRecovery() = runTest {
        var failure = AppReply(code = "NETWORK")
        wire.handler = { request ->
            if (request.endpointId == "vehicle_list" && request.token == syntheticA.token) failure else wire.reply(request)
        }
        repo.refresh()
        assertEquals(mapOf(syntheticA.id to AccountFailure.Network), repo.state.value.accountFailures)
        assertTrue(repo.state.value.vehicle?.retained == true)
        failure = AppReply(ok = true, data = buildJsonArray { add(buildJsonObject {}) })
        repo.refresh()
        assertEquals(mapOf(syntheticA.id to AccountFailure.InvalidData), repo.state.value.accountFailures)
        failure = AppReply(code = "AUTH_EXPIRED", auth = true, http = 401)
        repo.refresh()
        failure = AppReply(code = "NETWORK_TIMEOUT")
        repo.refresh()
        assertEquals(mapOf(syntheticA.id to AccountFailure.AuthExpired), repo.state.value.accountFailures)
        wire.handler = null
        repo.refresh()
        assertTrue(repo.state.value.accountFailures.isEmpty())
        assertTrue(repo.state.value.responses.getValue("vehicle_home").live)
    }
}
