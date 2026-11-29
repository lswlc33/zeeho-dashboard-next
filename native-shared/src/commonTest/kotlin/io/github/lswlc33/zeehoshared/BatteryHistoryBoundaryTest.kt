package io.github.lswlc33.zeehoshared

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** All records and identities are synthetic; no Android storage or vehicle is used. */
class BatteryHistoryBoundaryTest {
    private fun record(at: Long, watts: Double = 360.0) =
        BatteryRecord(at, 72.0, 5.0, watts, 50, state = 1, powered = 0)

    @Test fun exhaustedRevisionRejectsBeforeRetentionOrClearChanges() {
        val history = BatteryHistory()
        val original = record(1000)
        history.restore(listOf(original), 1000, Long.MAX_VALUE)
        val later = BatteryHistory.RETENTION_MS + 151000
        val failure = assertFailsWith<IllegalArgumentException> { history.accept(record(later), later) }
        assertEquals("revision_overflow", failure.message)
        assertEquals(listOf(original), history.all(), "rejected accept must not prune retained state")
        assertEquals(Long.MAX_VALUE, history.revision)
        assertEquals("revision_overflow", assertFailsWith<IllegalArgumentException> { history.clear() }.message)
        assertEquals(listOf(original), history.all())
        assertEquals(Long.MAX_VALUE, history.revision)
    }

    @Test fun finalRevisionIsUsableButNeverWraps() {
        val history = BatteryHistory()
        history.restore(emptyList(), 1000, Long.MAX_VALUE - 1)
        assertEquals("accepted", history.accept(record(1000), 1000))
        assertEquals(Long.MAX_VALUE, history.revision)
        assertFailsWith<IllegalArgumentException> { history.accept(record(151000), 151000) }
        assertEquals(listOf(record(1000)), history.all())
        assertEquals("out_of_order", history.accept(record(1000), 151000))
        assertEquals(Long.MAX_VALUE, history.revision)
    }

    @Test fun facadeOverflowLeavesItsOwnSnapshotRestorable() {
        val facade = SharedBattery()
        val input = buildJsonObject {
            put("version", 4); put("vin", "SYNTHETIC-REVISION-VIN"); put("revision", Long.MAX_VALUE)
            put("records", JsonArray(listOf(record(1000).point())))
        }.toString()
        assertEquals("true", jsonObject(facade.restoreJSON(input, 1000)).text("ok"))
        val before = facade.snapshotJSON()
        val sample = buildJsonObject {
            put("vin", "SYNTHETIC-REVISION-VIN"); put("batteryAt", 151000); put("vehicleAt", 151000); put("lock", 1)
            put("sample", buildJsonObject {
                put("batteryAt", 151000); put("vehicleAt", 151000); put("soc", 50)
                put("voltage", 72); put("current", 5); put("power", 360)
                put("charging", 1); put("chargeSource", "vehicle"); put("chargeCode", "1")
            })
        }.toString()
        val rejected = jsonObject(facade.acceptSampleJSON(sample, 151000))
        assertEquals("false", rejected.text("ok")); assertEquals("revision_overflow", rejected.text("error"))
        assertEquals(before, facade.snapshotJSON())
        assertFailsWith<IllegalArgumentException> { facade.clear() }
        assertEquals(before, facade.snapshotJSON())
        assertEquals("true", jsonObject(SharedBattery().restoreJSON(facade.snapshotJSON(), 151000)).text("ok"))
    }

    @Test fun finitePowerDoesNotOverflowDuringAverageOrRounding() {
        fun checkReport(records: List<BatteryRecord>, expected: Double) {
            val report = BatteryHistory.buildReport(records, "24h", records.last().t)
            val summary = report["summary"] as JsonObject
            val last = report["lastCharge"] as JsonObject
            for (actual in listOf(summary.number("chargeKwh"), last.number("kwh"))) {
                assertTrue(actual.isFinite(), "finite integral must stay a finite JSON number")
                assertTrue(abs(actual / expected - 1.0) < 1e-12)
            }
            val text = report.toString()
            assertFalse(text.contains("NaN") || text.contains("Infinity"))
            assertEquals(JsonNull, last["peakW"], "a peak outside the integer field must stay unknown instead of saturating")
        }
        checkReport(listOf(record(1000, 1e308), record(151000, 1e308)), 1e308 * (150000.0 / 3600000000.0))
        checkReport((0..288).map { record(1000 + it * 300000L, Double.MAX_VALUE) },
            Double.MAX_VALUE * (86400000.0 / 3600000000.0))
    }

    @Test fun ordinaryHalfCentRoundingKeepsLegacyEvaluationOrder() {
        for ((watts, expected) in listOf(4740.0 to 0.40, 5460.0 to 0.46)) {
            val report = BatteryHistory.buildReport(listOf(record(1000, watts), record(301000, watts)), "24h", 301000)
            assertEquals(expected, (report["summary"] as JsonObject).number("chargeKwh"))
            assertEquals(expected, (report["lastCharge"] as JsonObject).number("kwh"))
        }
    }

    @Test fun normalEnergyRoundingAndRepresentablePeaksStayCompatible() {
        val report = BatteryHistory.buildReport(listOf(record(1000), record(151000)), "24h", 151000)
        assertEquals(0.02, (report["summary"] as JsonObject).number("chargeKwh"))
        assertEquals(0.02, (report["lastCharge"] as JsonObject).number("kwh"))
        assertEquals(360, (report["lastCharge"] as JsonObject).long("peakW"))
        val nearLimit = Long.MAX_VALUE.toDouble() - 2048.0
        val large = BatteryHistory.buildReport(listOf(record(1000, nearLimit)), "24h", 1000)
        assertEquals(nearLimit.toLong(), (large["lastCharge"] as JsonObject).long("peakW"))
    }
}
