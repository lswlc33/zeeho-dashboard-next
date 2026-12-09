package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

private class SyntheticDeviceClient : AndroidDeviceFeatureClient {
    override var identity = AppFeatureIdentity("synthetic-viewer", "synthetic-owner", "synthetic-vehicle", 4, 9)
    var current = true
    var attached = true
    val calls = mutableListOf<Triple<String, JsonObject?, Boolean>>()
    var reply: suspend (String, JsonObject?) -> AppReply = { _, _ -> AppReply(ok = true, data = JsonArray(emptyList())) }
    override fun isCurrent() = current
    override fun isActive() = current && attached
    private fun requireValid(cleanup: Boolean = false) { if (!current || !attached && !cleanup) throw AppFailure("STALE_RESULT") }
    override suspend fun read(endpoint: String, params: Map<String, String>): AppReply {
        requireValid(); calls += Triple(endpoint, null, false)
        val value = reply(endpoint, null); currentCoroutineContext().ensureActive(); requireValid(); return value
    }
    override suspend fun write(endpoint: String, body: JsonObject?, params: Map<String, String>, cleanup: Boolean): AppReply {
        requireValid(cleanup)
        if (cleanup) check(endpoint == "set_property" && body?.text("commond") == "91" && body.text("commondParam") == "1")
        calls += Triple(endpoint, body, cleanup)
        val value = reply(endpoint, body); requireValid(cleanup); return value
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidDeviceCloudTest {
    @Test fun shareSavePreservesPermissionsAndReturnsServerReadback() = runTest {
        val client = SyntheticDeviceClient()
        client.reply = { endpoint, _ -> AppReply(ok = true, data = if (endpoint == "car_share_list") buildJsonArray {
            add(buildJsonObject { put("id", "synthetic-share"); put("sharePhone", "10000000000"); put("positioning", "0"); put("rideHistory", "1") })
        } else JsonPrimitive(true)) }
        val next = AndroidDeviceShareAccess(client).save(AndroidDeviceShareRow("synthetic-share", "10000000000", "synthetic-recipient", "", true, false, true, 12.5))
        assertEquals(listOf("car_share_save", "car_share_list"), client.calls.map { it.first })
        val sent = client.calls.first().second!!
        assertEquals("1", sent.text("positioning")); assertEquals("0", sent.text("rideHistory")); assertEquals("1", sent.text("abnormalRideStatus"))
        assertEquals("12.5", sent.text("scalingRatio")); assertEquals(client.identity.vin, sent.text("vinNo"))
        assertFalse(next.single().positioning); assertTrue(next.single().rideHistory)
    }
    @Test fun failedReadbackNeverReturnsOptimisticSharePermissions() = runTest {
        val client = SyntheticDeviceClient()
        client.reply = { endpoint, _ -> if (endpoint == "car_share_list") AppReply(code = "synthetic-failure") else AppReply(ok = true, data = JsonPrimitive(true)) }
        assertFailsWith<AppFailure> { AndroidDeviceShareAccess(client).save(AndroidDeviceShareRow("", "10000000000", "", "", true, true)) }
        assertEquals(2, client.calls.size)
    }
    @Test fun lateNonCooperativeReadCannotPublishAfterCancellationOrIdentityChange() = runTest {
        for (identityChanged in listOf(false, true)) {
            val client = SyntheticDeviceClient(); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            client.reply = { _, _ -> withContext(NonCancellable) { entered.complete(Unit); release.await(); AppReply(ok = true, data = JsonArray(emptyList())) } }
            var adopted = false
            val job = launch {
                try { AndroidDeviceShareAccess(client).load(); adopted = true }
                catch (_: AppFailure) { }
            }
            entered.await()
            if (identityChanged) client.current = false else job.cancel()
            release.complete(Unit); job.join()
            assertFalse(adopted)
        }
    }
    @Test fun malformedOrForeignListsRemainUnknown() {
        assertFailsWith<AppFailure> { deviceRows(AppReply(ok = true, data = JsonObject(emptyMap())), "synthetic-vehicle") }
        assertFailsWith<AppFailure> { deviceRows(AppReply(ok = true, data = buildJsonArray { add(buildJsonObject { put("vinNo", "foreign-vehicle") }) }), "synthetic-vehicle") }
        assertEquals(emptyList(), deviceRows(AppReply(ok = true, data = JsonArray(emptyList())), "synthetic-vehicle"))
    }
    @Test fun learningExitsBeforeDefaultNamingThenReadsTheList() = runTest {
        val client = SyntheticDeviceClient()
        var poll = 0
        client.reply = { endpoint, body -> AppReply(ok = true, data = when (endpoint) {
            "nfc_write_status" -> buildJsonObject { put("status", if (++poll == 1) 2 else 0); if (poll > 1) { put("nfcId", "synthetic-card"); put("nfcNo", "3") } }
            "nfc_list" -> buildJsonArray { add(buildJsonObject { put("id", "synthetic-card"); put("nfcNo", "3"); put("nfcName", "Synthetic key 3") }) }
            else -> JsonPrimitive(true)
        }) }
        val nfc = AndroidDeviceNfcAccess(client, pollMs = 1)
        assertTrue(nfc.learn({ "Synthetic key $it" }, {})); assertFalse(nfc.needsCleanup)
        assertEquals("Synthetic key 3", nfc.load().single().name)
        val writes = client.calls.filter { it.second != null }
        assertEquals(listOf("0", "1"), writes.filter { it.first == "set_property" }.map { it.second!!.text("commondParam") })
        assertTrue(writes[1].third); assertEquals("nfc_rename", writes[2].first)
        assertEquals("synthetic-card", writes[2].second!!.text("nfcId"))
    }
    @Test fun cancellationAndLeavingStillRunBoundedExitButNeverName() = runTest {
        val client = SyntheticDeviceClient()
        val polling = CompletableDeferred<Unit>()
        client.reply = { endpoint, _ -> if (endpoint == "nfc_write_status") { polling.complete(Unit); awaitCancellation() }
            else AppReply(ok = true, data = JsonPrimitive(true)) }
        val nfc = AndroidDeviceNfcAccess(client)
        val learning = launch { nfc.learn({ "Synthetic" }, {}) }
        polling.await(); client.attached = false; learning.cancelAndJoin()
        assertFalse(nfc.needsCleanup)
        assertEquals("1", client.calls.last().second!!.text("commondParam")); assertTrue(client.calls.last().third)
        assertFalse(client.calls.any { it.first == "nfc_rename" })
    }
    @Test fun changedIdentityCannotSendCleanupThroughTheNewVehicle() = runTest {
        val client = SyntheticDeviceClient(); val polling = CompletableDeferred<Unit>()
        client.reply = { endpoint, _ -> if (endpoint == "nfc_write_status") { polling.complete(Unit); awaitCancellation() }
            else AppReply(ok = true, data = JsonPrimitive(true)) }
        val nfc = AndroidDeviceNfcAccess(client)
        val learning = launch { nfc.learn({ "Synthetic" }, {}) }
        polling.await(); client.current = false; learning.cancelAndJoin()
        assertTrue(nfc.needsCleanup); assertFalse(client.calls.any { it.third }); assertFalse(nfc.stopLearning())
    }
    @Test fun timeoutStopsLearningAndFailedExitBlocksAnotherWrite() = runTest {
        val client = SyntheticDeviceClient()
        client.reply = { endpoint, body -> when {
            endpoint == "nfc_write_status" -> AppReply(ok = true, data = buildJsonObject { put("status", 2) })
            body?.text("commondParam") == "1" -> AppReply(code = "synthetic-exit-failure")
            else -> AppReply(ok = true, data = JsonPrimitive(true))
        } }
        val nfc = AndroidDeviceNfcAccess(client, pollMs = 5, timeoutMs = 10, cleanupTimeoutMs = 20)
        assertFailsWith<AppFailure> { nfc.learn({ "Synthetic" }, {}) }
        assertTrue(nfc.needsCleanup); assertEquals(2, client.calls.count { it.third })
        assertFailsWith<IllegalStateException> { nfc.rename(AndroidDeviceNfcRow("synthetic", "1", "", ""), "Synthetic") }
    }
    @Test fun deletionUsesTheSlotAndInvalidDraftsNeverSend() = runTest {
        val client = SyntheticDeviceClient()
        client.reply = { _, _ -> AppReply(ok = true, data = JsonArray(emptyList())) }
        val nfc = AndroidDeviceNfcAccess(client)
        nfc.remove(AndroidDeviceNfcRow("synthetic-card-id", "4", "", ""))
        assertEquals("92", client.calls.first().second!!.text("commond")); assertEquals("4", client.calls.first().second!!.text("commondParam"))
        client.calls.clear()
        assertFailsWith<AppFailure> { nfc.remove(AndroidDeviceNfcRow("synthetic", "", "", "")) }
        assertFailsWith<AppFailure> { AndroidDeviceShareAccess(client).cancel(AndroidDeviceShareRow("id", "10000000000", "", "", false, false)) }
        assertTrue(client.calls.isEmpty())
    }
    @Test fun tireCurrentAndHistoryKeepMissingValuesUnknownAndRejectForeignVin() {
        val monitor = buildJsonObject { put("realTimeData", buildJsonArray { add(buildJsonObject { put("sensorPosition", 1); put("tirePressure", 2.3) }) }) }
        val current = androidDeviceTireWheels(null, monitor, "synthetic-vehicle").single()
        assertEquals(2.3, current.pressureBar); assertNull(current.temperatureC); assertTrue(current.pressures.isEmpty())
        val points = androidDeviceTirePoints(buildJsonArray {
            add(buildJsonObject { put("time", 1700000000); put("value", 2.2) }); add(buildJsonObject { put("time", 1700000000); put("displayedValue", 2.4) })
            add(buildJsonObject { put("time", 1700000001) }); add(buildJsonObject { put("time", 1); put("value", 99) })
        })
        assertEquals(2, points.size)
        // A display-only replacement must not invent a raw sample at the same timestamp.
        assertNull(points.first().value); assertEquals(2.4, points.first().displayedValue)
        assertNull(points.last().value); assertNull(points.last().displayedValue)
        assertFailsWith<AppFailure> { androidDeviceTireWheels(null, buildJsonObject { put("vinNo", "foreign-vehicle") }, "synthetic-vehicle") }
    }
    @Test fun deviceEntryRequiresTheExactAccountOwnerVinAndBothEpochs() {
        val identity = AppFeatureIdentity("synthetic-viewer", "synthetic-owner", "synthetic-vehicle", 4, 9)
        val viewer = AppAccount(identity.accountId, "synthetic-token", "synthetic-uid")
        val owner = AppAccount(identity.ownerAccountId, "synthetic-owner-token", "synthetic-owner-uid")
        val state = AppState(accounts = listOf(viewer, owner), accountsLoaded = true, currentAccountId = viewer.id,
            vehicles = listOf(AppVehicle(identity.vin, "Synthetic", owner.id)), selectedVin = identity.vin,
            selectedVehicleAccountId = owner.id, accountEpoch = 4, vehicleEpoch = 9)
        assertTrue(androidDeviceIdentityAvailable(state, identity)); assertFalse(androidDeviceIdentityAvailable(AppState(), identity))
        listOf(identity.copy(accountId = "other"), identity.copy(ownerAccountId = "other"), identity.copy(vin = "other"),
            identity.copy(accountEpoch = 5), identity.copy(vehicleEpoch = 10)).forEach { assertFalse(androidDeviceIdentityAvailable(state, it)) }
        assertFalse(androidDeviceIdentityAvailable(state.copy(accounts = listOf(viewer)), identity))
    }
}
