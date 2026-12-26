package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingResolver
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsContext
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsSnapshot
import kotlin.test.Test
import kotlin.test.assertFalse

class VehicleLinkVehicleSettingTest {
    @Test
    fun projectionEntriesAreNotDuplicatedInMeterSettings() {
        val page = CouiVehicleSettingResolver.resolvePage(
            VehicleSettingsContext(showUnavailable = true, vehicleLinkAvailable = true),
            VehicleSettingsSnapshot(),
        ) { _, _ -> "" }
        val meterIds = page.groups.values.flatten().map { it.definition.id }
        assertFalse("action-cast" in meterIds)
        assertFalse("action-carlife" in meterIds)
        assertFalse("action-navigation" in meterIds)
    }
}
