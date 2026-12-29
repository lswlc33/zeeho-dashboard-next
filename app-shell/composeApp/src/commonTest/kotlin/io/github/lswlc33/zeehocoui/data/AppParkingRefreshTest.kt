package io.github.lswlc33.zeehocoui.data

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AppParkingRefreshTest {
    @Test fun parkingPollReadsOnlyPositionWithoutBusyOrErrorAndPreservesOtherData() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false).copy(mapVisible = true))), clock, wire)
        repo.load(); val identity = repo.captureFeatureIdentity(); val before = repo.state.value
        wire.handler = { request -> AppReply(ok = true, code = "10000", receivedAt = clock.now,
            data = buildJsonObject { put("bmssoc", 52); put("location", buildJsonObject { put("latitude", 31.0); put("longitude", 120.0) }) }) }
        repo.refreshParkingPosition(identity)
        assertEquals(listOf("vehicle_home"), wire.requests.map { it.endpointId })
        assertFalse(repo.state.value.busy); assertEquals(before.error, repo.state.value.error)
        assertEquals(before.currentAccountId, repo.state.value.currentAccountId)
        assertEquals(before.selectedVin, repo.state.value.selectedVin)
        assertEquals(52.0, repo.state.value.status?.soc)
    }
    @Test fun parkingFailureRetainsPreviousPointAndShowsNoBanner() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false).copy(mapVisible = true))), clock, wire)
        repo.load(); val id = repo.captureFeatureIdentity(); repo.refreshParkingPosition(id)
        val before = repo.state.value
        wire.handler = { AppReply(ok = false, code = "TIMEOUT", http = 0) }
        repo.refreshParkingPosition(id)
        assertEquals(before, repo.state.value)
    }
    @Test fun hiddenOrChangedIdentityNeverDispatchesParkingRequests() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false).copy(mapVisible = false))), clock, wire)
        repo.load(); val id = repo.captureFeatureIdentity()
        repo.refreshParkingPosition(id)
        assertTrue(wire.requests.isEmpty())
        repo.setMapVisible(true)
        repo.refreshParkingPosition(id.copy(vehicleEpoch = id.vehicleEpoch + 1))
        assertTrue(wire.requests.isEmpty())
    }
    @Test fun longPressAllowsOnlyTheCurrentVisitWithoutChangingHomeVisibility() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState()))
        val repo = AppRepository(store, clock, wire)
        repo.load()
        val id = repo.captureFeatureIdentity()
        var active: ParkingMapVisit? = null
        val visit = repo.parkingMapVisit(id) { it === active }
        active = visit
        assertTrue(visit.allows(id))
        assertFalse(visit.allows(id.copy(ownerAccountId = syntheticB.id)))
        assertFalse(visit.allows(id.copy(vehicleEpoch = id.vehicleEpoch + 1)))
        repo.refreshParkingPosition(id, visit)
        assertEquals(listOf("vehicle_home"), wire.requests.map { it.endpointId })
        assertFalse(repo.state.value.mapVisible)
        val restored = AppRepository(store, clock, wire)
        restored.load()
        assertFalse(restored.state.value.mapVisible)
        active = null
        assertFalse(visit.allows(id))
        repo.refreshParkingPosition(id, visit)
        assertEquals(1, wire.requests.size)
        val nextVisit = repo.parkingMapVisit(id) { it === active }
        active = nextVisit
        assertFalse(visit.allows(id))
        repo.selectVehicle(syntheticB.id, SYNTHETIC_VEHICLE)
        assertFalse(nextVisit.allows(id))
    }

    @Test fun leavingHiddenMapDiscardsLateRefresh() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        repo.load()
        val id = repo.captureFeatureIdentity()
        var active = true
        val visit = repo.parkingMapVisit(id) { active }
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        wire.handler = { request -> entered.complete(Unit); release.await(); wire.reply(request) }
        val before = repo.state.value
        val work = launch { repo.refreshParkingPosition(id, visit) }
        entered.await()
        active = false
        release.complete(Unit); work.join()
        assertEquals(before, repo.state.value)
    }

    @Test fun hiddenDuringRequestCannotPublishLatePosition() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false).copy(mapVisible = true))), clock, wire)
        repo.load(); val id = repo.captureFeatureIdentity()
        wire.handler = { request -> entered.complete(Unit); release.await(); wire.reply(request) }
        val work = launch { repo.refreshParkingPosition(id) }; entered.await()
        repo.setMapVisible(false); val before = repo.state.value
        release.complete(Unit); work.join()
        assertEquals(before, repo.state.value)
    }
}
