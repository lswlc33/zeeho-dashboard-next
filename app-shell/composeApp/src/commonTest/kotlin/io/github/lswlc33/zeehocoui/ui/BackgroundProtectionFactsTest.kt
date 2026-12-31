package io.github.lswlc33.zeehocoui.ui

import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic readback only; no service, permission, ROOT, account or device operations. */
class BackgroundProtectionFactsTest {
    @Test fun absentAndMalformedFactsStayUnknown() {
        val empty = backgroundProtectionFacts(JsonObject(emptyMap()))
        assertNull(empty.enabled)
        assertNull(empty.running)
        assertNull(empty.rootGranted)
        assertNull(empty.heartbeat)
        assertEquals(BackgroundSyncState.Unknown, empty.syncState)
        assertEquals(BackgroundRootState.Unknown, empty.rootSummary)
        assertFalse(empty.showSystemItems)
        val malformed = backgroundProtectionFacts(buildJsonObject {
            put("background", "true"); put("running", 1); put("heartbeat", -1)
            put("scheduled", JsonNull)
        })
        assertNull(malformed.enabled)
        assertNull(malformed.running)
        assertNull(malformed.heartbeat)
        assertNull(malformed.scheduled)
    }

    @Test fun disabledAndFailedToRunRemainDifferentEvenWithRootAndHeartbeat() {
        for (root in listOf(false, true)) for (plan in listOf(false, true)) {
            val facts = BackgroundProtectionFacts(enabled = false, running = false, configured = true,
                rootGranted = root, supervisorConnected = root, rootWatching = root,
                scheduled = plan, heartbeat = 1_000, lastSuccess = 0)
            assertEquals(BackgroundSyncState.Disabled, facts.syncState)
            assertFalse(facts.canRetryService)
            assertEquals(BackgroundSyncState.EnabledServiceStopped, facts.copy(enabled = true).syncState)
            assertTrue(facts.copy(enabled = true).canRetryService)
            assertEquals(BackgroundSyncState.DisabledServiceRunning, facts.copy(running = true).syncState)
        }
    }

    @Test fun noRootDoesNotBlockDailySyncOrRequestOptionalPermissions() {
        val basic = BackgroundProtectionFacts(enabled = true, running = true, foreground = true,
            configured = true, scheduled = true, batteryIgnoring = true,
            notificationsAllowed = true, serviceNotificationsAllowed = true,
            overlayEnabled = false, overlayGranted = false, rootGranted = false)
        assertEquals(BackgroundSyncState.EnabledServiceRunning, basic.syncState)
        assertEquals(BackgroundRootState.NotGranted, basic.rootSummary)
        assertFalse(basic.canRetryService)
        assertFalse(basic.showSystemItems)
    }

    @Test fun permissionAndWindowAttachmentNeverStandInForServiceOrSuccess() {
        val facts = backgroundProtectionFacts(buildJsonObject {
            put("background", true); put("running", false); put("configured", true)
            put("overlay", true); put("overlayGranted", true); put("overlayAttached", true)
            put("batteryIgnoring", true); put("notificationsAllowed", true)
            put("heartbeat", 50_000); put("lastSuccess", 0)
            put("root", buildJsonObject {
                put("rootGranted", true); put("running", true); put("active", true)
            })
        })
        assertEquals(BackgroundSyncState.EnabledServiceStopped, facts.syncState)
        assertTrue(facts.canRetryService)
        assertEquals(50_000L, facts.heartbeat)
        assertEquals(0L, facts.lastSuccess)
        assertTrue(facts.overlayAttached == true)
        assertEquals(BackgroundRootState.Watching, facts.rootSummary)
    }

    @Test fun systemItemsOnlyAppearForSelectedOrRelevantFeatures() {
        val disabled = BackgroundProtectionFacts(enabled = false, running = false, configured = true,
            batteryIgnoring = false, notificationsAllowed = false, overlayEnabled = false)
        assertFalse(disabled.showSystemItems)
        assertTrue(disabled.copy(overlayEnabled = true).showOverlay)
        assertFalse(disabled.copy(overlayEnabled = true).showBattery)
        val active = disabled.copy(enabled = true, running = true)
        assertTrue(active.showBattery)
        assertTrue(active.showNotifications)
        assertFalse(active.showOverlay)
        assertTrue(active.copy(running = false).showOverlay)
        assertTrue(active.copy(running = false).showSystemHelp)
        assertFalse(active.copy(running = false, configured = false).showSystemHelp)
        assertTrue(active.copy(notificationsAllowed = true, serviceNotificationsAllowed = false).showNotifications)
    }

    @Test fun configuredAccountProblemsRemainVisibleSeparatelyFromServiceState() {
        val noTarget = BackgroundProtectionFacts(enabled = true, running = false, configured = false)
        assertEquals(BackgroundSyncState.NeedsAccount, noTarget.syncState)
        assertTrue(noTarget.needsAccount)
        assertFalse(noTarget.canRetryService)
        val failedLogin = BackgroundProtectionFacts(enabled = true, running = true, configured = true,
            authenticationRequired = 1, retrying = 2)
        assertEquals(BackgroundSyncState.EnabledServiceRunning, failedLogin.syncState)
        assertTrue(failedLogin.needsAccount)
        assertEquals(2L, failedLogin.retrying)
    }

    @Test fun rootGrantVerifiedConnectionWatchAndCooldownStayIndependent() {
        val granted = BackgroundProtectionFacts(rootGranted = true, supervisorConnected = false, rootWatching = false)
        assertEquals(BackgroundRootState.Disconnected, granted.rootSummary)
        assertEquals(BackgroundRootState.Paused, granted.copy(supervisorConnected = true).rootSummary)
        assertEquals(BackgroundRootState.Watching, granted.copy(supervisorConnected = true, rootWatching = true).rootSummary)
        assertEquals(BackgroundRootState.CoolingDown,
            granted.copy(supervisorConnected = true, rootWatching = true, rootCoolingDown = true).rootSummary)
        assertEquals(BackgroundRootState.Checking, granted.copy(rootState = "checking").rootSummary)
        assertEquals(BackgroundRootState.NotGranted, granted.copy(rootGranted = false).rootSummary)
    }

    @Test fun scheduledWorkAndSuccessfulDataDoNotInventAHeartbeat() {
        val facts = backgroundProtectionFacts(buildJsonObject {
            put("background", true); put("running", false); put("scheduled", true)
            put("lastSuccess", 2_000); put("observedAt", 3_000)
        })
        assertNull(facts.heartbeat)
        assertEquals(2_000L, facts.lastSuccess)
        assertTrue(facts.scheduled == true)
        assertEquals(BackgroundSyncState.EnabledServiceStopped, facts.syncState)
    }
}
