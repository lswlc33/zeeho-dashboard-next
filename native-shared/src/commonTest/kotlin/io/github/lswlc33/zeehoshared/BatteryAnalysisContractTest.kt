package io.github.lswlc33.zeehoshared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BatteryAnalysisContractTest {
    private val fixture = """{"history":{"points":[{"t":1000,"soc":null,"v":72,"a":null,"w":null,"b":1},{"t":2000,"soc":55,"v":null,"a":6,"w":432,"b":3,"gap":true}],"summary":{"socMax":55,"socMin":55,"chargeKwh":0.0216,"chargeMin":3,"sampleCount":2},"degraded":"partial"},"capacity":{"ah":30},"health":{"reason":"estimate","percent":94.5},"ocv":{"confidence":"low","staticPoints":0,"dynamicPoints":2,"curve":[{"soc":55,"fitV":72},{"soc":70,"v":76}]},"nominal":{"src":"manual","series":20},"scale":2,"limited":true,"displaySummaries":{"session-1":{"durMin":3,"energy":{"totalKwh":0.0432}}},"sessions":[{"id":"session-1","fromMs":1000,"toMs":2000,"ended":true,"socStart":52,"socEnd":55,"minutes":3}]}"""

    @Test fun fixtureKeepsUnknownsGapsAndEvidenceSeparate() {
        val result = BatteryAnalysis.fromJson(fixture)
        assertEquals(30.0, result.capacityAh)
        assertEquals(94.5, result.healthPercent)
        assertEquals(BatteryHealthClassification.ESTIMATE, result.healthClassification)
        assertEquals(2, result.scale)
        assertTrue(result.limited)
        assertEquals(listOf(null, 55.0), result.historyPoints("soc").map { it.value })
        assertEquals(12.0, result.historyPoints("a")[1].value)
        assertTrue(result.historyPoints("a")[1].gapBefore)
        assertEquals(2, result.ocvCurve.size)
        assertEquals(72.0, result.ocvCurve.first().voltage)
        assertEquals(3.0, result.sessions.single().minutes)
        assertEquals(0.0432, (result.displaySummaries.getValue("session-1")["energy"] as kotlinx.serialization.json.JsonObject).batteryNumber("totalKwh"))
    }

    @Test fun reportOnlyUnknownResultsDoNotBecomeSocOrServerHealthEstimates() {
        val result = BatteryAnalysis.fromJson("""{"points":[{"t":1000,"soc":81,"v":null}],"summary":{},"serverSOH":99,"soc":81}""")
        assertNull(result.capacityAh)
        assertNull(result.healthPercent)
        assertEquals(BatteryHealthClassification.NO_DATA, result.healthClassification)
        assertNull(result.historyPoints("v").single().value)
        assertEquals(emptyList(), result.sessions)
    }

    @Test fun healthPercentRequiresEstimateReason() {
        val result = BatteryAnalysis.fromJson("""{"health":{"reason":"server","percent":99},"capacity":{"ah":42}}""")
        assertEquals(42.0, result.capacityAh)
        assertNull(result.healthPercent)
        assertEquals(BatteryHealthClassification.NO_DATA, result.healthClassification)
    }

    @Test fun referenceHealthUsesRatedCapacityAndKeepsEnergyUnavailable() {
        val result = BatteryAnalysis.fromJson("""{"health":{"classification":"reference","reason":"reference","percent":42.5,"fullEnergyWh":null,"soh":null}}""")
        assertEquals(BatteryHealthClassification.REFERENCE, result.healthClassification)
        assertEquals(42.5, result.healthPercent)
        assertNull(result.health?.batteryNumber("fullEnergyWh"))
        assertNull(result.health?.batteryNumber("soh"))
    }

    @Test fun noSpecReferenceKeepsHealthUnknown() {
        val result = BatteryAnalysis.fromJson("""{"health":{"classification":"reference","reason":"no-spec","percent":null},"capacity":{"ah":42}}""")
        assertEquals(BatteryHealthClassification.REFERENCE, result.healthClassification)
        assertEquals(42.0, result.capacityAh)
        assertNull(result.healthPercent)
    }
}
