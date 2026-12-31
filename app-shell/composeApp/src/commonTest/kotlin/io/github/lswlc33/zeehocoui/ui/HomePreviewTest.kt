package io.github.lswlc33.zeehocoui.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class HomePreviewTest {
    @Test
    fun firstRunPreviewIsOnlyForLoadedEmptyAccounts() {
        assertEquals(CouiPreviewMode.None, couiPreviewMode(accountsLoaded = false, accountCount = 0))
        assertEquals(CouiPreviewMode.FirstRun, couiPreviewMode(accountsLoaded = true, accountCount = 0))
        assertEquals(CouiPreviewMode.None, couiPreviewMode(accountsLoaded = true, accountCount = 1))
    }

    @Test
    fun firstRunPreviewUsesFixedReadOnlyDisplayValues() {
        val preview = firstRunPreviewDisplay()
        assertEquals("1", preview.onlineStatus)
        assertEquals("1", preview.chargeState)
        assertEquals("1", preview.headLock)
        assertEquals("1", preview.seatLock)
        assertEquals(72.0, preview.soc)
        assertEquals(71.6, preview.voltage)
        assertEquals(1286.4, preview.mileageKm)
        assertEquals(30.5, preview.temperatureC)
    }
}
