package io.github.lswlc33.zeehocoui.ui

import kotlin.test.*
import kotlinx.serialization.json.*

class AndroidMediaWallpaperPolicyTest {
    private fun jsonObject(vararg pairs: Pair<String, JsonElement>) = JsonObject(linkedMapOf(*pairs))

    @Test fun useWallpaperBodyUsesOfficialNumericId() {
        val body = androidMediaWallpaperUseBody("SYNTHETIC_VIN", 1487302L)
        val id = body.getValue("wallpaperId").jsonPrimitive
        assertFalse(id.isString)
        assertEquals("1487302", id.content)
        assertEquals("SYNTHETIC_VIN", body.getValue("vinNo").jsonPrimitive.content)
        val fromText = androidMediaWallpaperUseBody("SYNTHETIC_VIN", "1487302")
        assertEquals("1487302", fromText.getValue("wallpaperId").jsonPrimitive.content)
        assertFalse(fromText.getValue("wallpaperId").jsonPrimitive.isString)
        assertFailsWith<IllegalStateException> { androidMediaWallpaperUseBody("SYNTHETIC_VIN", "abc") }
        assertEquals("0", androidMediaWallpaperUseBody("SYNTHETIC_VIN", 0L).getValue("wallpaperId").jsonPrimitive.content)
    }

    @Test fun reportBodyCarriesJobIdSuccessAndReason() {
        val body = androidMediaWallpaperReportBody("20261102000355597", true)
        assertEquals("20261102000355597", body.getValue("jobId").jsonPrimitive.content)
        assertTrue(body.getValue("success").jsonPrimitive.boolean)
        assertEquals("", body.getValue("reason").jsonPrimitive.content)
    }

    @Test fun inUseMarkerUsesOfficialUseStateAndTopLevelFlag() {
        val usingItem = jsonObject("useState" to JsonPrimitive(1))
        val idleItem = jsonObject("useState" to JsonPrimitive(0))
        assertTrue(androidMediaWallpaperRowInUse(usingItem))
        assertFalse(androidMediaWallpaperRowInUse(idleItem))
        assertTrue(androidMediaWallpaperRowInUse(jsonObject("useState" to JsonPrimitive("1"))))
        assertTrue(androidMediaWallpaperRowInUse(jsonObject("isUse" to JsonPrimitive(true))))

        val pageUsing = jsonObject(
            "isUsingWallpaper" to JsonPrimitive(true),
            "list" to buildJsonArray { add(usingItem); add(idleItem) },
        )
        assertTrue(androidMediaWallpaperListUsing(pageUsing) == true)
        assertTrue(androidMediaWallpaperListInUse(pageUsing) == true)
        val pageDefault = jsonObject("isUsingWallpaper" to JsonPrimitive(false))
        assertTrue(androidMediaWallpaperListUsing(pageDefault) == false)
        assertTrue(androidMediaWallpaperListInUse(pageDefault) == false)
        // Top-level true does not identify which item is current; the list marker stays authoritative.
        val stale = jsonObject(
            "isUsingWallpaper" to JsonPrimitive(true),
            "list" to buildJsonArray { add(idleItem) },
        )
        assertTrue(androidMediaWallpaperListUsing(stale) == true)
        assertFalse(androidMediaWallpaperRowInUse(idleItem))
        assertNull(androidMediaWallpaperTargetInUse(pageUsing, "missing-wallpaper"))
        val targetPage = jsonObject("isUsingWallpaper" to JsonPrimitive(true), "list" to buildJsonArray {
            add(jsonObject("id" to JsonPrimitive("1487302"), "useState" to JsonPrimitive(1)))
            add(jsonObject("id" to JsonPrimitive("1487303"), "useState" to JsonPrimitive(0)))
        })
        assertTrue(androidMediaWallpaperTargetInUse(targetPage, "1487302") == true)
        assertTrue(androidMediaWallpaperTargetInUse(targetPage, "1487303") == false)
        assertNull(androidMediaWallpaperTargetInUse(targetPage, "1487304"))
    }

    @Test fun slotsComeFromSubjectConfigAndFallBackToMainAndSpeed() {
        // 只有两个槽位：服务端就算下发 3/4 也要忽略。
        val config = """[{"type":"2","name":"主图"},{"type":"1"},{"type":"3"},{"type":"4"}]"""
        val home = jsonObject("subjectWallpaperConfig" to JsonPrimitive(config))
        val slots = androidMediaWallpaperSlots(home)
        assertEquals(listOf("2", "1"), slots.map { it.type })
        assertEquals("主图", slots.first().name)
        val fallback = androidMediaWallpaperSlots(jsonObject())
        assertEquals(listOf("2", "1"), fallback.map { it.type })
        val malformed = androidMediaWallpaperSlots(jsonObject("subjectWallpaperConfig" to JsonPrimitive("{]")))
        assertEquals(listOf("2", "1"), malformed.map { it.type })
    }

    @Test fun rasterFollowsOfficialMmiConfigAndCropConstants() {
        val mmi1 = jsonObject("mmiConfigId" to JsonPrimitive(1))
        val mmi4 = jsonObject("mmiConfigId" to JsonPrimitive(4), "wallpaperResolutionWidth" to JsonPrimitive(1440), "wallpaperResolutionHeight" to JsonPrimitive(720))
        val mmi2 = jsonObject("mmiConfigId" to JsonPrimitive(2))
        assertEquals(AndroidMediaWallpaperRaster(307, 460), androidMediaWallpaperRaster("1", mmi1))
        assertEquals(AndroidMediaWallpaperRaster(274, 392, rounded = true), androidMediaWallpaperRaster("1", mmi2))
        // 3/4 槽位不再支持：请求它们必须失败而不是静默使用别的尺寸。
        assertFailsWith<IllegalArgumentException> { androidMediaWallpaperRaster("3", mmi2) }
        assertFailsWith<IllegalArgumentException> { androidMediaWallpaperRaster("4", mmi4) }
        assertEquals(AndroidMediaWallpaperRaster(1440, 720), androidMediaWallpaperRaster("2", mmi4))
        assertEquals(AndroidMediaWallpaperRaster(1280, 672), androidMediaWallpaperRaster("2", jsonObject("mmiConfigId" to JsonPrimitive(4))))
        assertEquals(AndroidMediaWallpaperRaster(1024, 600), androidMediaWallpaperRaster("2", mmi2, AndroidMediaWallpaperCanvas(1024, 600)))
        assertFailsWith<IllegalArgumentException> { androidMediaWallpaperRaster("5", mmi2) }
    }

    @Test fun themeConflictOnlyWhenDashThemeUseFlagIsOne() {
        assertTrue(androidMediaWallpaperThemeConflict(jsonObject("dashThemeUseFlag" to JsonPrimitive(1))))
        assertTrue(androidMediaWallpaperThemeConflict(jsonObject("dashThemeUseFlag" to JsonPrimitive("1"))))
        assertFalse(androidMediaWallpaperThemeConflict(jsonObject("dashThemeUseFlag" to JsonPrimitive(0))))
        assertFalse(androidMediaWallpaperThemeConflict(jsonObject()))
        assertFalse(androidMediaWallpaperThemeConflict(null))
    }
}
