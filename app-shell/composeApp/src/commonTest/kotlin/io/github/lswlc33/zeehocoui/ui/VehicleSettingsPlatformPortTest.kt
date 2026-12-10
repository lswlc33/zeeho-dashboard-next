package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.vehicle.settings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic services only. No instrument, permission, account or vehicle is accessed. */
@OptIn(ExperimentalCoroutinesApi::class)
class VehicleSettingsPlatformPortTest {
    private class Session(override val identity: VehicleSettingsIdentity) : VehicleSettingsPlatformSession {
        override val state = MutableStateFlow(VehicleSettingsPlatformSnapshot(identity = identity,
            local = mapOf("ck_mode" to "independent", "local-seat-visibility" to "off"),
            localPreferencesSupported = true, seatEditable = true))
        var persist = true
        var readback = true
        var calls = 0
        var beforeSave: suspend () -> Unit = {}
        override suspend fun refresh() {}
        override suspend fun refreshMeterBattery() {}
        override suspend fun setLocal(key: String, value: String, isCurrent: () -> Boolean): Boolean {
            calls++
            beforeSave()
            if (!isCurrent()) return false
            if (persist && readback) state.value = state.value.copy(local = state.value.local + (key to value))
            return persist
        }
        override suspend fun saveTireBands(expected: VehicleSettingsTireDraft, bands: Map<String, VehicleSettingsPressureBand>) = VehicleSettingsPlatformResult.ReadOnly
        override suspend fun saveMeterBattery(expected: VehicleSettingsMeterBattery, volts: Int?, ampHours: Int?, restoreOem: Boolean) = VehicleSettingsPlatformResult.ReadOnly
        override fun close() {}
    }
    private class Fixture(scope: CoroutineScope, shared: Boolean) {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repository = AppRepository(store, clock, wire)
        val port = repository.vehicleSettingsPort(scope) {}
        init {
            if (shared) wire.handler = { request -> if (request.endpointId == "vehicle_list") wire.reply(request).copy(data = buildJsonArray {
                add(buildJsonObject { put("vinNo", SYNTHETIC_VEHICLE); put("vehicleName", "Synthetic shared"); put("sharedFlag", 1) })
            }) else wire.reply(request) }
        }
    }
    private suspend fun TestScope.fixture(shared: Boolean = false): Fixture = Fixture(backgroundScope, shared).also {
        it.repository.load(); it.repository.refresh(); runCurrent(); it.wire.requests.clear()
    }

    @Test fun durableLocalReadbackPublishesWithoutCloudWrite() = runTest {
        val f = fixture(); val identity = f.port.state.value.identity; val session = Session(identity)
        val writes = f.store.writes
        f.port.attachPlatform(session); runCurrent()
        assertEquals("supported", f.port.state.value.local["capability.localPreferences"])
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        assertTrue(f.port.setLocal("ck_mode", "combo", identity, receipt)); runCurrent()
        assertEquals("combo", f.port.state.value.local["ck_mode"])
        assertEquals(writes, f.store.writes); assertTrue(f.wire.requests.isEmpty())
    }

    @Test fun failedPersistenceAndMissingReadbackCannotReportSaved() = runTest {
        val f = fixture(); val identity = f.port.state.value.identity; val session = Session(identity)
        f.port.attachPlatform(session); runCurrent()
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        session.persist = false
        assertFalse(f.port.setLocal("ck_mode", "combo", identity, receipt))
        session.persist = true; session.readback = false
        assertFalse(f.port.setLocal("ck_mode", "combo", identity, receipt)); runCurrent()
        assertEquals("independent", f.port.state.value.local["ck_mode"])
    }

    @Test fun sharedVehicleSeatVisibilityUsesLocalReceiptAndProductionCatalogKey() = runTest {
        val f = fixture(shared = true); val identity = f.port.state.value.identity; val session = Session(identity)
        f.port.attachPlatform(session); runCurrent()
        assertTrue(f.port.state.value.shared)
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        assertTrue(f.port.setLocal("local-seat-visibility", "status", identity, receipt))
        assertFalse(f.port.setLocal("unregistered-local-setting", "1", identity, receipt))
        assertEquals(1, session.calls); assertTrue(f.wire.requests.isEmpty())
    }

    @Test fun detachedSessionCannotPublishLateReadbackOrCompleteSave() = runTest {
        val f = fixture(); val identity = f.port.state.value.identity; val session = Session(identity)
        f.port.attachPlatform(session); runCurrent()
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        session.beforeSave = { f.port.detachPlatform(session) }
        assertFalse(f.port.setLocal("ck_mode", "combo", identity, receipt))
        session.state.value = session.state.value.copy(local = mapOf("ck_mode" to "combo")); runCurrent()
        assertEquals("unsupported", f.port.state.value.local["capability.localPreferences"])
        assertNull(f.port.state.value.local["ck_mode"])
        assertEquals("independent", f.port.cachedPlatformReadback(identity).local["ck_mode"])
        assertTrue(f.port.cachedPlatformReadback(identity.copy(vehicleEpoch = identity.vehicleEpoch + 1)).local.isEmpty())
    }

    @Test fun mismatchedIdentityCannotAttachAndEpochsDiscardAllPlatformEvidence() = runTest {
        val f = fixture(); val identity = f.port.state.value.identity
        val wrong = Session(identity.copy(ownerId = "other-synthetic-owner"))
        f.port.attachPlatform(wrong); runCurrent()
        assertEquals("unsupported", f.port.state.value.local["capability.localPreferences"])
        val current = Session(identity)
        assertFalse(current.state.value.currentFor(identity.copy(vehicleEpoch = identity.vehicleEpoch + 1)).localPreferencesSupported)
        assertTrue(current.state.value.currentFor(identity.copy(accountEpoch = identity.accountEpoch + 1)).local.isEmpty())
        assertFalse(current.state.value.currentFor(identity.copy(ownerId = "other-synthetic-owner")).seatEditable)
    }

    @Test fun expiredRepositoryReceiptStopsBeforeNativeAdapter() = runTest {
        val f = fixture(); val identity = f.port.state.value.identity; val session = Session(identity)
        f.port.attachPlatform(session); runCurrent()
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        f.clock.now += 30_000
        assertFalse(f.port.setLocal("ck_mode", "combo", identity, receipt))
        assertEquals(0, session.calls)
    }
}
