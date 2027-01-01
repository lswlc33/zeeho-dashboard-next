package io.github.lswlc33.zeehocoui.data

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.coroutines.CoroutineContext
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AppForegroundRefreshTest {
    @Test fun sameTimeHistoryKeepsOtherOwnersAndMergesOnlyPresentFields() = runTest {
        val p = SyntheticPlatform()
        val wire = SyntheticTransport(p)
        val sample = AppHistorySample(syntheticA.id, syntheticA.id, SYNTHETIC_VEHICLE, p.now, 71.0, 21.0, 50.0)
        val other = sample.copy(ownerAccountId = syntheticB.id)
        val earlier = sample.copy(timeMs = p.now - 5000)
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState().copy(history = listOf(other, sample, earlier))))
        val repo = AppRepository(store, p, wire)
        wire.handler = { request -> when (request.endpointId) {
            "battery_info" -> AppReply(ok = true, code = "10000", receivedAt = p.now,
                data = kotlinx.serialization.json.Json.parseToJsonElement("{\"soc\":42}"))
            else -> wire.reply(request)
        } }
        repo.loadAndRefresh()
        assertEquals(listOf(earlier, other, sample.copy(soc = 42.0)), repo.state.value.history)
        assertEquals(repo.state.value.history, AppSnapshotCodec.decode(store.value!!).history)
    }

    @Test fun transientForegroundRepliesDoNotRewriteTheSnapshot() = runTest {
        val p = SyntheticPlatform()
        val wire = SyntheticTransport(p)
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repo = AppRepository(store, p, wire)
        repo.loadAndRefresh()
        val writes = store.writes
        p.now += 30_000
        wire.handler = { request -> when (request.endpointId) {
            "vehicle_home", "battery_info" -> AppReply(ok = false, code = "TIMEOUT")
            else -> wire.reply(request)
        } }
        repo.refreshForeground()
        assertEquals(p.now, repo.state.value.responses.getValue("tire_monitor").receivedAt)
        assertEquals(writes, store.writes)
    }

    @Test fun foregroundTickReadsOnlyLiveVehicleObservationsWithoutRecheckingGarage() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), p, wire)
        repo.load(); repo.refresh(); val before = repo.state.value
        wire.requests.clear(); p.now += 30_000
        repo.refreshForeground()
        assertEquals(setOf("vehicle_home", "battery_info", "tire_monitor", "ride_home"), wire.requests.map { it.endpointId }.toSet())
        assertFalse(repo.state.value.busy); assertFalse(repo.state.value.vehicleListRefreshing)
        assertEquals(before.vehicleEpoch, repo.state.value.vehicleEpoch)
        assertEquals(before.accountEpoch, repo.state.value.accountEpoch)
        assertEquals(before.error, repo.state.value.error)
    }
    @Test fun failedSilentReadsRetainLastStateAndNeverCreateLoadingOrError() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), p, wire)
        repo.load(); repo.refresh(); val before = repo.state.value
        wire.handler = { AppReply(ok = false, code = "TIMEOUT") }
        repo.refreshForeground()
        assertEquals(before, repo.state.value)
    }
    @Test fun liveTickDoesNotTurnProfileLoadingIntoAnotherFullRefresh() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), p, wire)
        repo.load(); wire.requests.clear(); repo.refreshForeground()
        assertTrue(wire.requests.isEmpty()) // restored membership is not a current session proof
    }
    @Test fun datedHomeMonthCacheSurvivesSilentTicksUntilItsExpiry() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), p, wire)
        repo.load(); repo.refresh(); wire.requests.clear()
        repo.refreshHomeRideMonths("2026-12-10")
        assertEquals(1, wire.requests.count { it.endpointId == "ride_month" })
        p.now += 30_000; repo.refreshForeground(); repo.refreshHomeRideMonths("2026-12-10")
        assertEquals(1, wire.requests.count { it.endpointId == "ride_month" })
        p.now += 300_000; repo.refreshHomeRideMonths("2026-12-10")
        assertEquals(2, wire.requests.count { it.endpointId == "ride_month" })
    }
    @Test fun transientFullRefreshFailureKeepsLastKnownParkingPositionAndTimestamp() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false).copy(mapVisible = true))), p, wire)
        repo.load(); repo.refresh()
        wire.handler = { request ->
            if (request.endpointId == "vehicle_home") AppReply(ok=true,code="10000",http=200,requestAt=p.now,receivedAt=p.now,
                data=kotlinx.serialization.json.buildJsonObject { put("location",kotlinx.serialization.json.buildJsonObject { put("longitude",kotlinx.serialization.json.JsonPrimitive(120.0)); put("latitude",kotlinx.serialization.json.JsonPrimitive(31.0)) }) })
            else wire.reply(request)
        }
        repo.refresh()
        val before = repo.state.value
        assertTrue(before.responses["vehicle_home"]?.ok == true)
        assertTrue(io.github.lswlc33.zeehocoui.ui.parkingPositionForDisplay(true,before.responses["vehicle_home"]?.obj()) != null)
        val acceptedAt = before.updatedAt
        val acceptedStatus = before.status
        wire.handler = { request ->
            if (request.endpointId == "vehicle_home" || request.endpointId == "battery_info") AppReply(ok=false,code="TIMEOUT",receivedAt=p.now)
            else wire.reply(request)
        }
        p.now += 30_000
        repo.refresh()
        val after = repo.state.value
        // Keep the payload and its timestamps, but never let retained data count as a live observation.
        for (id in listOf("vehicle_home", "battery_info")) {
            val accepted = assertNotNull(before.responses[id])
            assertTrue(accepted.live)
            val retained = assertNotNull(after.responses[id])
            assertEquals(accepted.copy(retained = true, stale = true), retained)
            assertFalse(retained.live)
        }
        assertTrue(io.github.lswlc33.zeehocoui.ui.parkingPositionForDisplay(true,after.responses["vehicle_home"]?.obj()) != null)
        assertEquals(acceptedAt,after.updatedAt)
        assertEquals(acceptedStatus,after.status)
        assertEquals("TIMEOUT",after.error)
    }

    @Test fun delayedForegroundBatchCannotOverwriteNewerParkingObservation() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false).copy(mapVisible = true))), p, wire)
        repo.load(); repo.refresh()
        val blocked = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val oldAt = p.now + 1_000; val newerAt = oldAt + 2_000
        var homes = 0
        wire.handler = { request ->
            when (request.endpointId) {
                "vehicle_home" -> {
                    homes++
                    val sampleAt = if (homes == 1) oldAt else newerAt
                    AppReply(ok = true, code = "10000", http = 200, requestAt = sampleAt, receivedAt = sampleAt + 100,
                        data = kotlinx.serialization.json.buildJsonObject { put("bmssoc", kotlinx.serialization.json.JsonPrimitive(if (homes == 1) 50 else 60)) })
                }
                "battery_info" -> { blocked.complete(Unit); release.await(); AppReply(ok = false, code = "TIMEOUT") }
                else -> AppReply(ok = false, code = "TIMEOUT")
            }
        }
        val tick = launch { repo.refreshForeground() }; blocked.await()
        val id = repo.captureFeatureIdentity()
        repo.refreshParkingPosition(id, repo.parkingMapVisit(id) { true })
        val accepted = repo.state.value
        assertEquals(60.0, accepted.status?.soc)
        release.complete(Unit); tick.join()
        assertEquals(accepted.responses["vehicle_home"], repo.state.value.responses["vehicle_home"])
        assertEquals(accepted.status, repo.state.value.status)
        assertEquals(accepted.updatedAt, repo.state.value.updatedAt)
        assertEquals(accepted.history, repo.state.value.history)
    }

    @Test fun cancellingBeforeWorkerEncodingNeverCommitsPartialSnapshot() = runTest {
        val p = SyntheticPlatform(); val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val queue = ArrayDeque<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
        }
        val repo = AppRepository(store, p, SyntheticTransport(p), snapshotDispatcher = dispatcher)
        val load = launch(start = CoroutineStart.UNDISPATCHED) { repo.load() }
        queue.removeFirst().run()
        load.join()
        val before = repo.state.value
        assertTrue(before.accountsLoaded)
        val change = launch { repo.setMapVisible(true) }; runCurrent()
        assertTrue(queue.isNotEmpty()); assertEquals(before, repo.state.value)
        change.cancel()
        while (queue.isNotEmpty()) queue.removeFirst().run()
        change.join()
        assertEquals(before.copy(error = "CANCELLED"), repo.state.value)
        assertEquals(0, store.writes)
        assertEquals(AppSnapshotCodec.encode(syntheticState(false)), store.value)
    }
}
