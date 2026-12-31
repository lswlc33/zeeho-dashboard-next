package io.github.lswlc33.zeehocoui.platform

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IosHistoryHostPortTest {
    @Test
    fun chargeStateAcceptsNestedFullAndTextStates() {
        assertEquals(2, iosHistoryChargeState(Json.parseToJsonElement("{\"chargeState\":2}").jsonObject))
        assertEquals(1, iosHistoryChargeState(Json.parseToJsonElement("{\"chargeStateStr\":\"Charging\"}").jsonObject))
        assertEquals(2, iosHistoryChargeState(Json.parseToJsonElement("{\"chargeText\":\"已充满\"}").jsonObject))
        assertNull(iosHistoryChargeState(Json.parseToJsonElement("{}").jsonObject))
    }

    @Test
    fun declaredPowerRepairsMissingOrConflictingCurrent() {
        assertEquals(10.0, iosHistoryCorrectedCurrent(72.0, null, 720.0))
        assertEquals(10.0, iosHistoryCorrectedCurrent(72.0, 4.0, 720.0))
        assertEquals(4.0, iosHistoryCorrectedCurrent(72.0, 4.0, 300.0))
    }

    @Test
    fun chargeElapsedMinutesUsesVehicleHomeFormat() {
        assertEquals(114, iosHistoryChargedMinutes("1h54min"))
        assertEquals(7, iosHistoryChargedMinutes("7 min"))
        assertNull(iosHistoryChargedMinutes("charging"))
    }
}
