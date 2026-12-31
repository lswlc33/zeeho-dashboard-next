package io.github.lswlc33.zeehocoui.ui
import io.github.lswlc33.zeehocoui.vehicle.settings.vehicleSettingsPageSessionActive
import kotlin.test.*
class VehicleSettingsPageLifecycleTest {
    @Test fun inactivePagerCannotUseASettingsSession() {
        assertFalse(vehicleSettingsPageSessionActive(true, false, false, true, false))
        assertTrue(vehicleSettingsPageSessionActive(true, false, false, true, true))
    }
    @Test fun focusAndVehicleAndPreviewRequirementsAreIndependent() {
        assertFalse(vehicleSettingsPageSessionActive(true, false, false, false, true))
        assertFalse(vehicleSettingsPageSessionActive(false, false, false, true, true))
        assertFalse(vehicleSettingsPageSessionActive(true, true, false, true, true))
        assertFalse(vehicleSettingsPageSessionActive(true, false, true, true, true))
    }
}
