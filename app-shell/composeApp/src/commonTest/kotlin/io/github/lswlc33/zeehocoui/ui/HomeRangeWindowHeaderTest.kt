package io.github.lswlc33.zeehocoui.ui.home

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.ui.BatteryRangePreferences
import io.github.lswlc33.zeehocoui.ui.BatteryRangeReadout
import io.github.lswlc33.zeehocoui.ui.homeRangeKmForHero
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pure Home contracts use synthetic identities and measurements only. */
class HomeRangeWindowHeaderTest {
    private val identity = AppFeatureIdentity("account-a", "owner-b", "vin-c", 7L, 11L)

    @Test fun compactHeaderUsesAvailableWindowAndMeasuredActions() {
        assertEquals(210, homeVehicleHeaderTitleWidthPx(360, 360, 120, 22, 8))
        assertEquals(50, homeVehicleHeaderTitleWidthPx(240, 240, 160, 22, 8))
        assertEquals(130, homeVehicleHeaderTitleWidthPx(480, 320, 160, 22, 8))
        assertEquals(210, homeVehicleHeaderTitleWidthPx(360, 0, 120, 22, 8))
        assertEquals(0, homeVehicleHeaderTitleWidthPx(200, 200, 300, 22, 8))
    }

    @Test fun tirePressureAndArtworkLoadingNeverChangeHeroGeometry() {
        for (fontScale in listOf(1f, 1.2f, 1.5f, 2f)) {
            val noPressure = HomeDashboardLayout.hero(hasTires = false, fontScale = fontScale)
            val pressurePresent = HomeDashboardLayout.hero(hasTires = true, fontScale = fontScale)
            assertEquals(noPressure.readoutHeight, pressurePresent.readoutHeight)
            assertEquals(noPressure.artHeight, pressurePresent.artHeight)
            assertEquals(noPressure.stageHeight, pressurePresent.stageHeight)
            assertEquals(0f, pressurePresent.tireReserve)
            assertEquals(noPressure.contentGap, pressurePresent.contentGap)
            assertEquals(6f, pressurePresent.contentGap)
            assertEquals(2f, HomeDashboardLayout.locationTextGap)
        }
    }

    @Test fun heroRangeUsesValidSelectedSourceAndSameIdentityReadout() {
        for ((mode, fullKm) in listOf("default" to null, "custom" to 180.0, "estimated" to null)) {
            val readout = BatteryRangeReadout(identity, BatteryRangePreferences(mode, fullKm), remainingKm = 42.5)
            assertEquals(42.5, homeRangeKmForHero(readout, identity), mode)
        }
        assertNull(homeRangeKmForHero(null, identity))
        assertNull(homeRangeKmForHero(BatteryRangeReadout(identity, BatteryRangePreferences("custom"), remainingKm = 42.5), identity))
        assertNull(homeRangeKmForHero(BatteryRangeReadout(identity, BatteryRangePreferences("unknown"), remainingKm = 42.5), identity))
        for (invalid in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(homeRangeKmForHero(BatteryRangeReadout(identity, BatteryRangePreferences(), remainingKm = invalid), identity))
        }
        for (other in listOf(identity.copy(accountId = "other-account"), identity.copy(ownerAccountId = "other-owner"),
            identity.copy(vin = "other-vin"), identity.copy(accountEpoch = 8L), identity.copy(vehicleEpoch = 12L))) {
            assertNull(homeRangeKmForHero(BatteryRangeReadout(other, BatteryRangePreferences(), remainingKm = 42.5), identity))
        }
        assertNull(homeRangeKmForHero(BatteryRangeReadout(identity, BatteryRangePreferences(), remainingKm = null), identity))
        assertEquals(0.0, homeRangeKmForHero(BatteryRangeReadout(identity, BatteryRangePreferences(), remainingKm = 0.0), identity))
    }

    @Test fun artworkOpensGaugeOnlyOnDoubleTapForCurrentActiveIdentity() {
        fun allowed(
            doubleTap: Boolean,
            current: AppFeatureIdentity? = identity,
            active: Boolean = true,
            busy: Boolean = false,
            currentBusy: Boolean = false,
            demo: Boolean = false,
            readOnly: Boolean = false,
        ) = homeGaugeArtDoubleTapAllowed(doubleTap, identity, current, active, busy, currentBusy, demo, readOnly)

        assertFalse(allowed(doubleTap = false), "A single tap does not navigate")
        assertTrue(allowed(doubleTap = true), "A current same-account/owner/VIN/epoch double tap opens Gauge")
        assertFalse(allowed(true, current = identity.copy(accountId = "other-account")))
        assertFalse(allowed(true, current = identity.copy(ownerAccountId = "other-owner")))
        assertFalse(allowed(true, current = identity.copy(vin = "other-vin")))
        assertFalse(allowed(true, current = identity.copy(accountEpoch = 8L)))
        assertFalse(allowed(true, current = identity.copy(vehicleEpoch = 12L)))
        assertFalse(allowed(true, active = false))
        assertFalse(allowed(true, busy = true))
        assertFalse(allowed(true, currentBusy = true))
        assertFalse(allowed(true, demo = true))
        assertFalse(allowed(true, readOnly = true))
    }
}
