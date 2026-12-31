package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.CustomDriveModePolicy
import io.github.lswlc33.zeehocoui.data.CustomDriveModePolicy.DrivingModeCode
import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingPolicy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CustomDriveModeModelPolicyTest {
    @Test
    fun onlyKnownNonIModelsExposeCustomDriveMode() {
        listOf("AE2", "AE3", "AE4 MY25", "AE5 Pro", "AE6", "AE7", "SEPLUS").forEach {
            assertTrue(CouiVehicleSettingPolicy.customDriveModeSupported(it), it)
        }
        listOf("", "unknown", "ZEEHO", "AE5i Pro", "AE4i", "ae 4 i").forEach {
            assertFalse(CouiVehicleSettingPolicy.customDriveModeSupported(it), it)
        }
    }

    @Test
    fun missingModesAndPartialParametersStayUnknown() {
        val reported = CustomDriveModePolicy.parseModes(buildJsonArray {
            add(buildJsonObject {
                put("drivingMode", "ECO")
                put("drivingModeSwitch", 1)
            })
            add(buildJsonObject {
                put("drivingMode", "CUSTOM_M2")
                put("drivingModeSwitch", 0)
                put("appCustomDrivingModeParamVO", buildJsonObject { put("modeName", "M2") })
            })
        })
        val rows = CustomDriveModePolicy.displayModes(reported)
        assertEquals(listOf("ECO", "STREET", "SPORT", "CUSTOM_M1", "CUSTOM_M2"), rows.map { it.mode.wire })
        assertTrue(rows.first().canToggle)
        assertFalse(rows.single { it.mode == DrivingModeCode.CUSTOM_M1 }.switchReported)
        for (row in rows.drop(1)) {
            assertNull(row.param)
            assertFalse(row.canToggle)
            assertFailsWith<IllegalArgumentException> { CustomDriveModePolicy.enableBody("fixture", row, true) }
        }
        assertTrue(CustomDriveModePolicy.parseModeSpeeds(null).isEmpty())
    }

    @Test
    fun reportedParametersWithoutSwitchOrToggleExtrasCanOnlySaveSettings() {
        val params = buildJsonObject {
            put("modeName", "My mode")
            put("maxSpeed", 49)
            put("energyRecLevel", 1)
            put("throttleSen", 3)
            put("eleBrake", 1)
            put("eleTcs", 0)
            put("powerCurve", buildJsonArray {
                for (n in 1..10) add(buildJsonObject { put("throttle", n); put("output", n * 9) })
            })
        }
        fun readMode(fields: JsonObject, switch: Int? = null) = CustomDriveModePolicy.parseModes(
            JsonArray(listOf(buildJsonObject {
                put("drivingMode", "CUSTOM_M1")
                put("appCustomDrivingModeParamVO", fields)
                if (switch != null) put("drivingModeSwitch", switch)
            })),
        ).single()
        val item = readMode(params)
        val param = assertNotNull(item.param)
        assertFalse(item.switchReported)
        assertFalse(readMode(params, 1).canToggle)
        val body = CustomDriveModePolicy.settingBody("fixture", item, param)
        assertFalse("drivingModeSwitch" in body)
        assertTrue(CustomDriveModePolicy.validSettingBody(body, "fixture"))
        assertFalse(CustomDriveModePolicy.validSettingBody(body, "another"))
        for (key in params.keys) assertNull(readMode(JsonObject(params - key)).param, key)
        val complete = readMode(buildJsonObject {
            params.forEach { (key, value) -> put(key, value) }
            put("maxSpeedPercent", 90)
            put("tcs", 1)
            put("abs", 0)
        }, 1)
        assertTrue(complete.canToggle)
        val toggle = CustomDriveModePolicy.enableBody("fixture", complete, false)
        assertTrue(CustomDriveModePolicy.validEnableBody(toggle, "fixture"))
    }
}
