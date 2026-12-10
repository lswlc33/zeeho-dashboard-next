package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSnapshot
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsIdentity
import io.github.lswlc33.zeehocoui.vehicle.settings.optionalVehicleSettingsSummary
import io.github.lswlc33.zeehocoui.vehicle.settings.vehicleSettingsDisplaySnapshot
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic readback only; no service, permission, ROOT, account, device, or vehicle operation. */
class BackgroundFactsFeedbackTest {
    @Test
    fun scheduleSupervisorHeartbeatAndSuccessfulUpdateRemainIndependent() {
        val facts = backgroundProtectionFacts(buildJsonObject {
            put("background", true)
            put("running", true)
            put("configured", true)
            put("scheduled", true)
            put("scheduleReadError", false)
            put("heartbeat", 80_000)
            put("lastSuccess", 50_000)
            put("observedAt", 90_000)
            put("root", buildJsonObject {
                put("rootGranted", false)
                put("running", false)
                put("active", false)
            })
        })

        assertEquals(BackgroundSyncState.EnabledServiceRunning, facts.syncState)
        assertEquals(BackgroundRootState.NotGranted, facts.rootSummary)
        assertFalse(facts.supervisorConnected == true)
        assertFalse(facts.rootWatching == true)
        assertEquals(true, facts.scheduled)
        assertEquals(80_000L, facts.heartbeat)
        assertEquals(50_000L, facts.lastSuccess)
    }

    @Test
    fun scheduleReadFailureIsNotMisreportedAsAnUnscheduledJob() {
        val facts = backgroundProtectionFacts(buildJsonObject {
            put("background", true)
            put("running", false)
            put("scheduled", JsonNull)
            put("scheduleReadError", true)
        })

        assertNull(facts.scheduled)
        assertTrue(facts.scheduledReadError)
        assertEquals(BackgroundSyncState.EnabledServiceStopped, facts.syncState)
    }

    @Test
    fun failedSupervisorReadIsDistinctFromNoRootAuthorization() {
        val unread = backgroundProtectionFacts(buildJsonObject {
            put("rootReadError", true)
            put("root", buildJsonObject { })
        })
        val notGranted = backgroundProtectionFacts(buildJsonObject {
            put("root", buildJsonObject { put("rootGranted", false); put("running", false); put("active", false) })
        })

        assertEquals(BackgroundRootState.ReadError, unread.rootSummary)
        assertEquals(BackgroundRootState.NotGranted, notGranted.rootSummary)
    }

    @Test
    fun detachedPlatformReadbackRetainsOnlyTheCapturedIdentity() {
        val identity = VehicleSettingsIdentity(accountId = "account-a", ownerId = "owner-a", vin = "vehicle-a",
            accountEpoch = 2, vehicleEpoch = 3)
        val retained = VehicleSettingsPlatformSnapshot(identity = identity,
            local = mapOf("inductiveDistance" to "3"), localPreferencesSupported = true)

        val pendingRead = VehicleSettingsPlatformSnapshot(identity = identity)
        assertEquals(retained, vehicleSettingsDisplaySnapshot(pendingRead, retained, identity, liveReadComplete = false))
        assertEquals("3", vehicleSettingsDisplaySnapshot(retained, VehicleSettingsPlatformSnapshot(), identity,
            liveReadComplete = true).local["inductiveDistance"])
        assertEquals(emptyMap(), vehicleSettingsDisplaySnapshot(pendingRead, retained, identity, liveReadComplete = true).local)
        val switched = identity.copy(vin = "vehicle-b", vehicleEpoch = 4)
        assertTrue(vehicleSettingsDisplaySnapshot(VehicleSettingsPlatformSnapshot(), retained, switched, liveReadComplete = false).local.isEmpty())
    }

    @Test
    fun blankOptionalSettingSummaryIsOmitted() {
        assertNull(optionalVehicleSettingsSummary(null))
        assertNull(optionalVehicleSettingsSummary(""))
        assertNull(optionalVehicleSettingsSummary("  \t\n"))
        assertEquals("A real hint", optionalVehicleSettingsSummary("A real hint"))
    }
}
