package io.github.lswlc33.zeehocoui.data

import kotlin.test.*
import kotlinx.serialization.json.*

class AppFeatureWallpaperRequestTest {
    private val state = syntheticState()

    @Test fun useWallpaperRequiresNumericIdAndCapturedVin() {
        appFeatureValidateWrite("wallpaper_use", buildJsonObject {
            put("vinNo", SYNTHETIC_VEHICLE)
            put("wallpaperId", 1487302L)
        }, state)
        appFeatureValidateWrite("wallpaper_use", buildJsonObject {
            put("vinNo", SYNTHETIC_VEHICLE)
            put("wallpaperId", 0L)
        }, state)
        assertEquals("FEATURE_BODY_INVALID", assertFailsWith<AppFailure> {
            appFeatureValidateWrite("wallpaper_use", buildJsonObject {
                put("vinNo", SYNTHETIC_VEHICLE)
                put("wallpaperId", "1487302")
            }, state)
        }.code)
        assertEquals("FEATURE_BODY_INVALID", assertFailsWith<AppFailure> {
            appFeatureValidateWrite("wallpaper_use", buildJsonObject {
                put("vinNo", SYNTHETIC_VEHICLE)
                put("wallpaperId", -1L)
            }, state)
        }.code)
        assertEquals("FEATURE_BODY_INVALID", assertFailsWith<AppFailure> {
            appFeatureValidateWrite("wallpaper_use", buildJsonObject {
                put("vinNo", SYNTHETIC_VEHICLE)
                put("wallpaperId", 1487302.5)
            }, state)
        }.code)
        assertEquals("FEATURE_BODY_INVALID", assertFailsWith<AppFailure> {
            appFeatureValidateWrite("wallpaper_use", buildJsonObject {
                put("vinNo", "OTHER")
                put("wallpaperId", 1487302L)
            }, state)
        }.code)
    }

    @Test fun bluetoothReportRequiresJobIdBooleanSuccessAndSafeReason() {
        appFeatureValidateWrite("wallpaper_bt_report", buildJsonObject {
            put("jobId", "job-1")
            put("success", true)
            put("reason", "")
        }, state)
        assertFailsWith<AppFailure> {
            appFeatureValidateWrite("wallpaper_bt_report", buildJsonObject {
                put("jobId", "../bad")
                put("success", true)
            }, state)
        }
        assertFailsWith<AppFailure> {
            appFeatureValidateWrite("wallpaper_bt_report", buildJsonObject {
                put("jobId", "job-1")
                put("success", "true")
            }, state)
        }
        assertFailsWith<AppFailure> {
            appFeatureValidateWrite("wallpaper_bt_report", buildJsonObject {
                put("jobId", "job-1")
                put("success", true)
                put("reason", 1)
            }, state)
        }
    }
}
