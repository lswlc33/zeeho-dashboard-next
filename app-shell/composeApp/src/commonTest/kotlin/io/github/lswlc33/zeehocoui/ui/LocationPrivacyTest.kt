package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppVehicleStatus
import kotlinx.serialization.json.*
import kotlin.test.*

class LocationPrivacyTest {
    @Test fun hiddenAddressIsNotExposed() {
        val status = AppVehicleStatus(1, raw = buildJsonObject { put("address", "SYNTHETIC ADDRESS") })
        assertNull(serverAddressForDisplay(false, status))
        assertEquals("SYNTHETIC ADDRESS", serverAddressForDisplay(true, status))
    }
    @Test fun supportsTheExistingNestedAddressContractOnlyWhenEnabled() {
        val status = AppVehicleStatus(1, raw = buildJsonObject { put("location", buildJsonObject { put("addressName", "SYNTHETIC NESTED ADDRESS") }) })
        assertNull(serverAddressForDisplay(false, status))
        assertEquals("SYNTHETIC NESTED ADDRESS", serverAddressForDisplay(true, status))
    }
    @Test fun coordinatesAreNotInventedIntoAnAddress() {
        val status = AppVehicleStatus(1, raw = buildJsonObject { put("location", buildJsonObject { put("latitude", 1); put("longitude", 1) }) })
        assertNull(serverAddressForDisplay(true, status))
        assertNull(serverAddressForDisplay(true, null))
    }
}
