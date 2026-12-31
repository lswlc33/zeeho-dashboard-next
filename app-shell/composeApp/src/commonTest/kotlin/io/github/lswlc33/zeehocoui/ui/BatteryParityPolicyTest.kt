package io.github.lswlc33.zeehocoui.ui

import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic data only; no accounts, vehicles, network, native writes, or captured readings. */
class BatteryParityPolicyTest {
    @Test fun chargeEnergyKeepsEstimatedAndMissingCoverageSeparateFromMeasuredTotal() {
        val session = buildJsonObject {
            put("kwh", 1.25)
            put("energy", buildJsonObject { put("totalKwh", 1.25); put("estimatedMin", 4.0); put("observedMin", 10.0); put("missingMin", 4.0) })
        }
        val energy = batteryChargeEnergy(session)
        assertEquals(1.25, energy.kwh)
        assertTrue(energy.estimated)
        assertEquals(10.0, energy.observedMinutes)
        assertEquals(4.0, energy.missingMinutes)
        assertFalse(batteryChargeEnergy(null).estimated)
        assertNull(batteryChargeEnergy(null).kwh)
    }

    @Test fun chargeReadoutsPreserveThousandthsAndRoundOnlyForDisplay() {
        val summary = buildJsonObject {
            put("kwh", 1.1)
            put("energy", buildJsonObject { put("totalKwh", 1.2344); put("complete", true) })
        }
        val energy = batteryChargeEnergy(summary)
        assertEquals(1.2344, energy.kwh)
        assertEquals("1.234", batteryChargeKwhText(energy.kwh))
        assertEquals("0.043", batteryChargeKwhText(0.0432))
        assertEquals("1.200", batteryChargeKwhText(1.2))
        assertEquals("2.000", batteryChargeKwhText(1.9999))
        assertEquals("0.000", batteryChargeKwhText(0.0))
        assertEquals("—", batteryChargeKwhText(null))
        assertEquals("—", batteryChargeKwhText(Double.NaN))
        assertFalse(energy.partial)
    }

    @Test fun incompleteChargeCannotMasqueradeAsWholeSessionEnergy() {
        val legacy = buildJsonObject { put("kwh", 0.42) }
        assertEquals(0.42, batteryChargeEnergy(legacy).kwh)
        assertNull(batteryChargeEnergy(legacy, truncated = true).kwh)
        for (invalid in listOf(JsonNull, JsonPrimitive(-0.5), JsonPrimitive("NaN"))) {
            val bad = buildJsonObject { put("kwh", 0.42); put("energy", buildJsonObject { put("totalKwh", invalid) }) }
            assertNull(batteryChargeEnergy(bad).kwh)
        }
        assertNull(batteryChargeEnergy(buildJsonObject { put("kwh", 0.42); put("energy", JsonNull) }).kwh)
        val partial = buildJsonObject { put("energy", buildJsonObject {
            put("totalKwh", 0.23); put("complete", false); put("missingMin", 8.0)
        }) }
        assertTrue(batteryChargeEnergy(partial).partial)
        assertEquals(0.23, batteryChargeEnergy(partial).kwh)
        val clipped = JsonObject(partial + ("truncated" to JsonPrimitive(true)))
        assertNull(batteryChargeEnergy(clipped).kwh)
        assertTrue(batteryChargeEnergy(clipped).partial)
    }

    @Test fun chargeAdapterMakesUnknownStateAndInvalidTimeHardBreaks() {
        val base = 1_900_000_000_000L
        val row = buildJsonObject { put("pts", buildJsonArray {
            add(buildJsonObject { put("t", base); put("soc", 40) })
            add(buildJsonObject { put("t", base + 60_000); put("soc", 41); put("gap", true); put("healthGap", true) })
            add(buildJsonObject { put("t", "invalid"); put("soc", 42) })
            add(buildJsonObject { put("t", base + 120_000); put("soc", 43) })
        }) }
        val points = androidRideSessionPoints(row, "soc")
        assertEquals(3, points.size)
        assertTrue(points[1].gapBefore && points[1].hardGapBefore)
        assertTrue(points[2].gapBefore && points[2].hardGapBefore)
        val segments = batteryChargeChartSegments(points)
        assertEquals(3, segments.size)
        assertEquals(listOf(40.0, 41.0, 43.0), segments.map { it.single().value })
    }

    @Test fun stableSampleGapRemainsAnExplicitSoftDisplayGap() {
        val base = 1_900_000_000_000L
        val row = buildJsonObject { put("pts", buildJsonArray {
            add(buildJsonObject { put("t", base); put("soc", 40) })
            add(buildJsonObject { put("t", base + 60_000); put("soc", 41); put("gap", true); put("gapReason", "sample-gap") })
        }) }
        val points = androidRideSessionPoints(row, "soc")
        assertTrue(points.last().gapBefore)
        assertFalse(points.last().hardGapBefore)
        assertEquals(1, batteryChargeChartSegments(points).size)
    }

    @Test fun hiddenSessionsCannotBecomeDefaultDetails() {
        val hidden = buildJsonObject { put("id", "hidden"); put("hidden", true) }
        val visible = buildJsonObject { put("id", "visible") }
        assertEquals(listOf(visible), batteryChargeVisibleSessions(listOf(hidden, visible)))
        assertNull(batteryChargeSelected(listOf(hidden, visible), "hidden"))
        assertSame(visible, batteryChargeSelected(listOf(hidden, visible), "visible"))
    }

    @Test fun rangePreferencesAreBoundedAndTelemetryWindowUsesObservedRowsOnly() {
        assertFalse(BatteryRangePreferences("custom", null).valid)
        assertFalse(BatteryRangePreferences("custom", 2000.1).valid)
        assertTrue(BatteryRangePreferences("custom", 180.0).valid)
        val now = 1_900_000_000_000L
        val rows = listOf(
            io.github.lswlc33.zeehocoui.data.AppHistorySample("a", "o", "v", now - 86_400_001, voltage = 60.0),
            io.github.lswlc33.zeehocoui.data.AppHistorySample("a", "o", "v", now - 1_000, temperatureC = 25.0),
            io.github.lswlc33.zeehocoui.data.AppHistorySample("a", "o", "v", now + 1, voltage = 61.0),
            io.github.lswlc33.zeehocoui.data.AppHistorySample("a", "o", "v", now - 2_000),
        )
        assertEquals(listOf(now - 1_000), batteryTelemetryWindow(rows, 1, now).map { it.timeMs })
    }

    @Test fun tireParserPreservesRawAndDisplayedValuesSeparately() {
        val points = androidDeviceTirePoints(buildJsonArray { add(buildJsonObject {
            put("time", 1_900_000_000L); put("value", 2.31); put("displayedValue", 231.0)
        }) })
        assertEquals(2.31, points.single().value)
        assertEquals(231.0, points.single().displayedValue)
    }
}
