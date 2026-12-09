package io.github.lswlc33.zeehocoui.ui

import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic measurements only; no account, vehicle, platform IO or injected app data. */
class BatteryChargeReadingsTest {
    @Test fun missingPowerUsesRawVoltageAndCurrentBeforeOneDualProjection() {
        val home = row("voltage" to 72.0, "chargeTimeString" to "1h54min")
        val battery = row("current" to 10.0)
        val single = batteryChargeReadings(home, battery)
        val dual = batteryChargeReadings(home, battery, scale = 2)
        assertEquals(720.0, single.powerW)
        assertEquals(10.0, single.currentA)
        assertEquals(1440.0, dual.powerW)
        assertEquals(20.0, dual.currentA)
        assertEquals(114.0, dual.chargedMinutes)
        assertNull(dual.temperatureC)
    }

    @Test fun declaredPowerWinsAndCorrectsMismatchedCurrentBeforeScaling() {
        val home = row("voltage" to 72.0, "batteryPower" to 900.0)
        val declared = batteryChargeReadings(home, row("current" to 20.0, "power" to 720.0), scale = 2)
        assertEquals(1440.0, declared.powerW)
        assertEquals(20.0, declared.currentA)
        val missingCurrent = batteryChargeReadings(home, row("power" to 720.0))
        assertEquals(10.0, missingCurrent.currentA)
        val tolerated = batteryChargeReadings(row("voltage" to 10.0), row("power" to 100.0, "current" to 12.0))
        assertEquals(12.0, tolerated.currentA) // Exactly 20% keeps the measured current, as native does.
    }

    @Test fun unavailableMeasurementsStayUnknownAndUntrustedVoltageCannotCreatePower() {
        assertEquals(BatteryChargeReadings(null, null, null, null), batteryChargeReadings(null, null, scale = 2))
        val noVoltage = batteryChargeReadings(row("voltage" to 0.0), row("current" to 7.0, "power" to 0.0))
        assertNull(noVoltage.powerW)
        assertEquals(7.0, noVoltage.currentA)
        val invalid = batteryChargeReadings(row("voltage" to -72.0), row("current" to "NaN", "power" to "Infinity"))
        assertNull(invalid.powerW)
        assertNull(invalid.currentA)
        assertEquals(700.0, batteryChargeReadings(null, row("power" to 700.0)).powerW)
        assertNull(batteryChargeReadings(null, row("power" to 700.0)).currentA)
    }

    @Test fun temperatureMatchesNativeTopLevelFirstEntryAndZeroHiddenPolicy() {
        val nested = buildJsonObject {
            put("batteryInfoList", buildJsonArray { add(row("batteryTemp" to 26.5)) })
        }
        assertEquals(26.5, batteryChargeReadings(null, nested, scale = 2).temperatureC)
        val top = JsonObject(nested + row("batteryTemp" to 31.0))
        assertEquals(31.0, batteryChargeReadings(null, top).temperatureC)
        val zero = JsonObject(nested + row("batteryTemp" to 0.0, "temp" to 0.0))
        assertNull(batteryChargeReadings(null, zero).temperatureC)
        assertEquals(24.0, batteryChargeReadings(row("batteryTemp" to 24.0), zero).temperatureC)
        assertNull(batteryChargeReadings(null, row("batteryTemp" to 151.0, "temp" to 0.0)).temperatureC)
    }

    @Test fun elapsedTimeAcceptsOnlyNativeReportedFormatAndKeepsUnknown() {
        assertEquals(114.0, batteryChargeElapsedMinutes("1h54min"))
        assertEquals(46.0, batteryChargeElapsedMinutes(" 46 MIN "))
        assertEquals(61.0, batteryChargeElapsedMinutes("1 h 1 min"))
        listOf(null, "", "0min", "1h", "-1min", "46", "1小时46分").forEach {
            assertNull(batteryChargeElapsedMinutes(it))
        }
        assertEquals("4m", batteryChargeDurationShort(4.9))
        assertEquals("1h54m", batteryChargeDurationShort(114.0))
    }

    @Test fun etaRequiresTheFreshCurrentLocalSessionAndHostEstimate() {
        val now = 1_900_000_000_000L
        fun history(time: Long = now, at: Long = now + 3_600_000, stalled: Boolean = false, ended: Boolean = false) =
            buildJsonObject { put("current", buildJsonObject {
                put("ended", ended)
                put("pts", buildJsonArray { add(row("t" to time, "soc" to 50)) })
                put("eta", buildJsonObject { put("at", at); put("stalled", stalled) })
            }) }
        assertEquals(now + 3_600_000, batteryChargeEtaAt(history(), now))
        assertNull(batteryChargeEtaAt(history(time = now - 300_001), now))
        assertNull(batteryChargeEtaAt(history(time = now + 1), now))
        assertNull(batteryChargeEtaAt(history(at = now - 1), now))
        assertNull(batteryChargeEtaAt(history(at = now + 43_200_001), now))
        assertNull(batteryChargeEtaAt(history(stalled = true), now))
        assertNull(batteryChargeEtaAt(history(ended = true), now))
        assertNull(batteryChargeEtaAt(row("soc" to 99), now))
    }

    private fun row(vararg values: Pair<String, Any>): JsonObject = buildJsonObject {
        values.forEach { (key, value) -> when (value) {
            is Number -> put(key, value)
            is Boolean -> put(key, value)
            else -> put(key, value.toString())
        } }
    }
}
