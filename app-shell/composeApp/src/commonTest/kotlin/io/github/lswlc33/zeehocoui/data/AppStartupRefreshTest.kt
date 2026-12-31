package io.github.lswlc33.zeehocoui.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic startup/read ordering only; never contacts a real account or vehicle. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppStartupRefreshTest {
    @Test fun unrelatedAccountDoesNotBlockVerifiedHomeOrPrematurelyFinishStartup() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val other = CompletableDeferred<Unit>()
        val events = mutableListOf<StartupTiming.Stage>()
        val trace = object : StartupTiming() {
            override fun mark(stage: Stage) { events += stage }
        }
        wire.handler = { request ->
            if (request.endpointId == "vehicle_list" && request.token == syntheticB.token) {
                other.await()
                AppReply(code = "TIMEOUT")
            } else wire.reply(request)
        }
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState()))
        val repo = AppRepository(store, clock, wire)
        val loading = async(trace) { repo.loadAndRefresh() }
        runCurrent()
        val early = repo.state.value
        assertEquals(125.5, early.status?.mileageKm)
        assertEquals(73.25, early.status?.voltage)
        assertTrue(early.vehicleListRefreshing)
        assertFalse(loading.isCompleted)
        assertTrue(StartupTiming.Stage.HOME_PUBLISHED in events)
        assertFalse(StartupTiming.Stage.ALL_LISTS in events)
        // The owner was freshly verified in the early garage commit: seat and lock must work
        // even while another account's list and the rest of startup are still in flight.
        val seat = repo.prepareControlForUser("seat")
        assertEquals("ACKNOWLEDGED", repo.confirmControl(seat.id).phase)
        val lock = repo.prepareControlForUser("lock")
        assertEquals("ACKNOWLEDGED", repo.confirmControl(lock.id).phase)
        assertFalse(loading.isCompleted)
        assertEquals(2, wire.requests.count { it.endpointId == "vehicle_list" })
        other.complete(Unit)
        loading.await()
        val final = repo.state.value
        assertTrue(StartupTiming.Stage.ALL_LISTS in events)
        assertFalse(final.vehicleListRefreshing)
        assertEquals(setOf(syntheticB.id), final.failedAccountIds)
        assertEquals(early.status, final.status)
        assertTrue(final.responses.getValue("vehicle_home").live)
        assertTrue(final.vehicles.single { it.ownerAccountId == syntheticB.id }.stale)
        assertTrue(AppSnapshotCodec.decode(checkNotNull(store.value)).vehicles.single { it.ownerAccountId == syntheticB.id }.retained)
        assertEquals(2, wire.requests.count { it.endpointId == "vehicle_list" })
        assertEquals(1, wire.requests.count { it.endpointId == "vehicle_home" })
    }

    @Test fun slowCurrentOwnerCannotBeReplacedByTheSameVinFromAnotherAccount() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val owner = CompletableDeferred<Unit>()
        wire.handler = { request ->
            if (request.endpointId == "vehicle_list" && request.token == syntheticA.token) {
                owner.await()
                AppReply(code = "TIMEOUT")
            } else wire.reply(request)
        }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())), clock, wire)
        val loading = async { repo.loadAndRefresh() }
        runCurrent()
        assertNull(repo.state.value.responses["vehicle_home"])
        owner.complete(Unit)
        loading.await()
        assertNull(repo.state.value.responses["vehicle_home"])
        assertNull(repo.state.value.status)
        assertTrue(repo.state.value.vehicle?.stale == true)
    }

    @Test fun switchingAccountsWhileAnotherListIsPendingDropsItsLateResponse() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val other = CompletableDeferred<Unit>()
        wire.handler = { request ->
            if (request.endpointId == "vehicle_list" && request.token == syntheticB.token) other.await()
            wire.reply(request)
        }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())), clock, wire)
        val loading = async { runCatching { repo.loadAndRefresh() } }
        runCurrent()
        assertTrue(repo.state.value.responses.getValue("vehicle_home").live)
        repo.selectAccount(syntheticB.id)
        other.complete(Unit)
        assertEquals("STALE_RESULT", (loading.await().exceptionOrNull() as? AppFailure)?.code)
        assertEquals(syntheticB.id, repo.state.value.currentAccountId)
        assertNull(repo.state.value.status)
        assertTrue(repo.state.value.responses.isEmpty())
        assertFalse(repo.state.value.vehicleListRefreshing)
    }

    @Test fun homeAndBatteryReadyDuringGarageWriteShareOneHistoryCommit() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val homeRelease = CompletableDeferred<Unit>()
        val batteryRelease = CompletableDeferred<Unit>()
        wire.handler = { request ->
            when (request.endpointId) {
                "vehicle_home" -> homeRelease.await()
                "battery_info" -> batteryRelease.await()
            }
            val offset = when (request.endpointId) {
                "vehicle_home" -> 1_000L
                "battery_info" -> 2_000L
                else -> 0L
            }
            val base = wire.reply(request)
            val reply = if (request.endpointId == "vehicle_home") base.copy(data = buildJsonObject {
                put("totalRideMile", 125.5); put("bmssoc", 54); put("bmsVoltage", 72.0); put("batteryTemp", 25.0)
            }) else base
            reply.copy(receivedAt = clock.now + offset)
        }
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repository = AppRepository(store, clock, wire)
        repository.load()
        val garageWriting = CompletableDeferred<Unit>()
        val allowGarageWrite = CompletableDeferred<Unit>()
        store.beforeWrite = {
            if (store.writes == 0) {
                garageWriting.complete(Unit)
                allowGarageWrite.await()
            }
        }
        val refresh = async { repository.loadAndRefresh() }
        garageWriting.await()
        homeRelease.complete(Unit)
        batteryRelease.complete(Unit)
        runCurrent()
        assertNull(repository.state.value.responses["vehicle_home"])
        assertNull(repository.state.value.responses["battery_info"])
        allowGarageWrite.complete(Unit)
        refresh.await()
        val done = repository.state.value
        assertTrue(done.responses["vehicle_home"]?.live == true)
        assertTrue(done.responses["battery_info"]?.live == true)
        assertEquals(2, done.history.size)
        assertEquals(2, store.writes, "Garage verification and one combined history write")
    }

    @Test fun promptCoreRepliesCoalesceIntoTheGarageVerificationWrite() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        wire.handler = { request ->
            when (request.endpointId) {
                "vehicle_home" -> {
                    delay(40)
                    wire.reply(request).copy(receivedAt = clock.now + 1_000, data = buildJsonObject {
                        put("bmssoc", 54); put("bmsVoltage", 72.0); put("batteryTemp", 25.0); put("totalRideMile", 125.5)
                    })
                }
                "battery_info" -> {
                    delay(60)
                    wire.reply(request).copy(receivedAt = clock.now + 2_000)
                }
                else -> wire.reply(request)
            }
        }
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repository = AppRepository(store, clock, wire)
        repository.load()
        repository.loadAndRefresh()
        assertEquals(1, store.writes, "Prompt core observations share the garage verification write")
        assertEquals(2, repository.state.value.history.size)
        assertTrue(repository.state.value.responses["vehicle_home"]?.live == true)
        assertTrue(repository.state.value.responses["battery_info"]?.live == true)
    }

    @Test fun promptCoreRepliesThatFollowTheListShareTheGarageWrite() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val listServed = CompletableDeferred<Unit>()
        wire.handler = { request ->
            when (request.endpointId) {
                "vehicle_list" -> {
                    delay(300)
                    val reply = wire.reply(request)
                    listServed.complete(Unit)
                    reply
                }
                "vehicle_home" -> {
                    listServed.await()
                    delay(40)
                    wire.reply(request).copy(receivedAt = clock.now + 1_000, data = buildJsonObject {
                        put("bmssoc", 54); put("bmsVoltage", 72.0); put("batteryTemp", 25.0); put("totalRideMile", 125.5)
                    })
                }
                "battery_info" -> {
                    listServed.await()
                    delay(60)
                    wire.reply(request).copy(receivedAt = clock.now + 2_000)
                }
                else -> wire.reply(request)
            }
        }
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repository = AppRepository(store, clock, wire)
        repository.load()
        repository.loadAndRefresh()
        assertEquals(1, store.writes, "List-then-core replies share the garage verification write")
        assertEquals(2, repository.state.value.history.size)
        assertTrue(repository.state.value.responses["vehicle_home"]?.live == true)
        assertTrue(repository.state.value.responses["battery_info"]?.live == true)
    }

    @Test fun verifiedCoreIsShownBeforeDurableWriteWithoutUnsavedHistory() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        wire.handler = { request ->
            val offset = when (request.endpointId) {
                "vehicle_home" -> 1_000L
                "battery_info" -> 2_000L
                else -> 0L
            }
            val base = wire.reply(request)
            val reply = if (request.endpointId == "vehicle_home") base.copy(data = buildJsonObject {
                put("totalRideMile", 125.5); put("bmssoc", 54); put("bmsVoltage", 72.0); put("batteryTemp", 25.0)
            }) else base
            reply.copy(receivedAt = clock.now + offset)
        }
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repository = AppRepository(store, clock, wire)
        repository.load()
        val writing = CompletableDeferred<Unit>()
        val allow = CompletableDeferred<Unit>()
        store.beforeWrite = { if (store.writes == 0) { writing.complete(Unit); allow.await() } }
        val refresh = async { repository.loadAndRefresh() }
        writing.await()
        runCurrent()
        assertTrue(repository.state.value.responses["vehicle_home"]?.live == true)
        assertTrue(repository.state.value.responses["battery_info"]?.live == true)
        assertTrue(repository.state.value.history.isEmpty(), "New history is not shown before its save returns")
        allow.complete(Unit)
        refresh.await()
        assertEquals(2, repository.state.value.history.size)
        assertEquals(1, store.writes)
    }

    @Test fun failedGarageWriteRemovesTheOptimisticLivePreview() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        wire.handler = { request ->
            val base = wire.reply(request)
            when (request.endpointId) {
                "vehicle_home" -> base.copy(data = buildJsonObject {
                    put("totalRideMile", 125.5); put("bmssoc", 54); put("bmsVoltage", 72.0); put("batteryTemp", 25.0)
                })
                "battery_info" -> base.copy(receivedAt = clock.now + 2_000)
                else -> base
            }
        }
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))).also { it.failWrite = true }
        val repository = AppRepository(store, clock, wire)
        repository.load()
        assertEquals("STORAGE_WRITE", assertFailsWith<AppFailure> { repository.loadAndRefresh() }.code)
        val state = repository.state.value
        assertNull(state.responses["vehicle_home"])
        assertNull(state.responses["battery_info"])
        assertTrue(state.history.isEmpty())
        assertNull(state.status)
        assertEquals("STORAGE_WRITE", state.error)
        assertFalse(state.busy)
        assertEquals(0, store.writes)
    }

    @Test fun verifiedHomeArrivesWhileSlowBatteryAndInitialRefreshRemainPending() = runTest {
        val clock = SyntheticPlatform()
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val wire = SyntheticTransport(clock)
        val batteryEntered = CompletableDeferred<Unit>()
        val batteryRelease = CompletableDeferred<Unit>()
        wire.handler = { request ->
            when (request.endpointId) {
                "battery_info" -> { batteryEntered.complete(Unit); batteryRelease.await(); wire.reply(request) }
                "vehicle_home" -> wire.reply(request).copy(data = buildJsonObject {
                    put("bmssoc", 54); put("totalRideMile", 321.0)
                })
                else -> wire.reply(request)
            }
        }
        val repository = AppRepository(store, clock, wire)
        repository.load()
        val firstRequest = async { repository.loadAndRefresh() }
        batteryEntered.await()
        advanceTimeBy(201)
        runCurrent()

        assertTrue(wire.requests.any { it.endpointId == "vehicle_list" })
        assertTrue(repository.state.value.responses["vehicle_home"]?.live == true)
        assertEquals(54.0, repository.state.value.status?.soc)
        assertTrue(repository.state.value.busy)
        assertFalse(firstRequest.isCompleted, "Full first request remains pending until battery and secondary cards finish")

        batteryRelease.complete(Unit)
        firstRequest.await()
        assertTrue(repository.state.value.responses["battery_info"]?.live == true)
        assertFalse(repository.state.value.busy)
        assertEquals(1, wire.requests.count { it.endpointId == "vehicle_home" })
        assertEquals(1, wire.requests.count { it.endpointId == "battery_info" })
        assertTrue(store.writes <= 2, "Startup combines garage verification with completed home data and avoids per-card writes")
    }

    @Test fun prefetchedCoreRepliesStayHiddenUntilTheGarageConfirmsTheirOwner() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val listEntered = CompletableDeferred<Unit>()
        val listRelease = CompletableDeferred<Unit>()
        wire.handler = { request ->
            if (request.endpointId == "vehicle_list") { listEntered.complete(Unit); listRelease.await() }
            wire.reply(request)
        }
        val repository = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        repository.load()
        val refresh = launch { repository.refresh() }
        listEntered.await()
        runCurrent()

        assertTrue(wire.requests.any { it.endpointId == "vehicle_home" })
        assertTrue(wire.requests.any { it.endpointId == "battery_info" })
        assertNull(repository.state.value.responses["vehicle_home"])
        assertNull(repository.state.value.responses["battery_info"])
        assertTrue(repository.state.value.vehicleListRefreshing)

        listRelease.complete(Unit)
        refresh.join()
        assertTrue(repository.state.value.responses["vehicle_home"]?.live == true)
        assertTrue(repository.state.value.responses["battery_info"]?.live == true)
    }

    @Test fun fullFirstRequestWaitsForSecondaryReadsAfterCoreBusyClears() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val secondaryEntered = CompletableDeferred<Unit>()
        val secondaryRelease = CompletableDeferred<Unit>()
        wire.handler = { request ->
            if (request.endpointId == "user_info") { secondaryEntered.complete(Unit); secondaryRelease.await() }
            wire.reply(request)
        }
        val repository = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        repository.load()
        val firstRequest = async { repository.loadAndRefresh() }
        secondaryEntered.await()
        runCurrent()

        assertNotNull(repository.state.value.responses["vehicle_home"])
        assertNotNull(repository.state.value.responses["battery_info"])
        assertFalse(repository.state.value.busy, "Core refresh may finish while the UI's full-request signal is still busy")
        assertFalse(firstRequest.isCompleted)

        secondaryRelease.complete(Unit)
        firstRequest.await()
        assertNotNull(repository.state.value.responses["user_info"])
    }

    @Test fun restoredReadingsMatchAccountAndVehicleOwnerAndStayDisplayOnly() = runTest {
        val clock = SyntheticPlatform()
        val initial = syntheticState().copy(history = listOf(
            AppHistorySample(syntheticA.id, syntheticA.id, SYNTHETIC_VEHICLE, clock.now - 2_000, voltage = 71.0, soc = 41.0),
            AppHistorySample(syntheticA.id, syntheticB.id, SYNTHETIC_VEHICLE, clock.now - 1_000, voltage = 79.0, soc = 83.0),
        ))
        val repository = AppRepository(SyntheticStore(AppSnapshotCodec.encode(initial)), clock, SyntheticTransport(clock))
        repository.load()

        assertEquals(41.0, repository.state.value.status?.soc)
        assertEquals(71.0, repository.state.value.status?.voltage)
        assertTrue(repository.state.value.status?.stale == true)
        assertTrue(repository.state.value.updatedAt > 0)
        assertTrue(repository.state.value.responses.isEmpty(), "A persisted observation never becomes a live reply")
        assertNull(repository.state.value.responses["battery_info"])

        repository.selectVehicle(syntheticB.id, SYNTHETIC_VEHICLE)
        assertEquals(83.0, repository.state.value.status?.soc)
        assertEquals(79.0, repository.state.value.status?.voltage)
        assertTrue(repository.state.value.status?.stale == true)
        assertTrue(repository.state.value.responses.isEmpty())
    }

    @Test fun switchingOwnerAfterHomePublicationDiscardsTheOutstandingBattery() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val battery = CompletableDeferred<Unit>()
        wire.handler = { request ->
            if (request.endpointId == "battery_info") battery.await()
            wire.reply(request)
        }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())), clock, wire)
        val first = async { runCatching { repo.loadAndRefresh() } }
        advanceTimeBy(201)
        runCurrent()
        assertEquals(125.5, repo.state.value.status?.mileageKm)
        assertFalse(first.isCompleted)
        repo.selectVehicle(syntheticB.id, SYNTHETIC_VEHICLE)
        battery.complete(Unit)
        assertEquals("STALE_RESULT", (first.await().exceptionOrNull() as? AppFailure)?.code)
        val current = repo.state.value
        assertEquals(syntheticB.id, current.selectedVehicleAccountId)
        assertNull(current.status)
        assertTrue(current.responses.isEmpty())
        assertTrue(current.history.isEmpty())
        assertEquals(0L, current.updatedAt)
        assertEquals("", current.error)
    }

    @Test fun aVehicleListSuccessCannotRestoreARejectedOwnerWithinTheSameRefresh() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val listEntered = CompletableDeferred<Unit>()
        val listRelease = CompletableDeferred<Unit>()
        wire.handler = { request ->
            if (request.endpointId == "vehicle_list") { listEntered.complete(Unit); listRelease.await() }
            if (request.endpointId == "battery_info") AppReply(code = "AUTH_EXPIRED", auth = true, http = 401,
                requestAt = clock.now, receivedAt = clock.now) else wire.reply(request)
        }
        val repository = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        repository.load()
        val refresh = launch { repository.refresh() }
        listEntered.await()
        runCurrent()
        listRelease.complete(Unit)
        refresh.join()

        assertEquals("AUTH_EXPIRED", repository.state.value.error)
        assertEquals(setOf(syntheticA.id), repository.state.value.failedAccountIds)
        assertTrue(repository.state.value.vehicle?.stale == true)
        assertNull(repository.state.value.responses["vehicle_home"])
        assertEquals("VEHICLE_VERIFICATION_REQUIRED", assertFailsWith<AppFailure> { repository.prepareControl("seat") }.code)
    }

    @Test fun failedBackgroundRefreshKeepsVerifiedLockAndSeatAvailable() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val repository = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        repository.loadAndRefresh()
        wire.requests.clear()
        wire.handler = { request ->
            if (request.endpointId == "vehicle_list") AppReply(code = "NETWORK")
            else wire.reply(request)
        }
        repository.refresh()
        assertEquals("VEHICLE_LIST_FAILED", repository.state.value.error)
        val seat = repository.prepareControlForUser("seat")
        assertEquals("ACKNOWLEDGED", repository.confirmControl(seat.id).phase)
        val lock = repository.prepareControlForUser("lock")
        assertEquals("ACKNOWLEDGED", repository.confirmControl(lock.id).phase)
        assertEquals(1, wire.requests.count { it.endpointId == "vehicle_list" })
    }

    @Test fun deniedLocalPrepareDoesNotReleaseAnActiveRefresh() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val gate = CompletableDeferred<Unit>()
        wire.handler = { request ->
            if (request.endpointId == "vehicle_list") gate.await()
            wire.reply(request)
        }
        val repository = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        repository.load()
        val refresh = launch { repository.refresh() }
        runCurrent()
        assertTrue(repository.state.value.busy)
        assertTrue(repository.state.value.vehicleListRefreshing)
        assertEquals("VEHICLE_VERIFICATION_REQUIRED", assertFailsWith<AppFailure> { repository.prepareControl("seat") }.code)
        assertTrue(repository.state.value.busy)
        assertTrue(repository.state.value.vehicleListRefreshing)
        gate.complete(Unit)
        refresh.join()
    }
}