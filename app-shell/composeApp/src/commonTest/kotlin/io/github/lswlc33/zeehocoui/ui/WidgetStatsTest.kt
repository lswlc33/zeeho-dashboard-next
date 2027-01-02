package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.platform.AppHostCapabilities
import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioPolicy
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfaceDesign
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesState
import kotlin.test.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class WidgetStatsTest {
    private fun visibleWidgetStats(stats: List<String>) = SystemSurfacesState(stats = stats)
        .widgetStats(WidgetStatSize.Large, false)
    private fun visibleMediumStats(stats: List<String>) = SystemSurfacesState(mediumStats = stats)
        .widgetStats(WidgetStatSize.Medium, false)
    private fun visibleChargingStats(plugged: List<String>, daily: List<String>) =
        SystemSurfacesState(stats = daily, chargingStats = plugged).widgetStats(WidgetStatSize.Large, true)
    private fun visibleMediumChargingStats(plugged: List<String>, daily: List<String>) =
        SystemSurfacesState(mediumStats = daily, mediumChargingStats = plugged).widgetStats(WidgetStatSize.Medium, true)
    private fun replaceWidgetStat(stats: List<String>, slot: Int, selected: String) =
        replaceWidgetField(visibleWidgetStats(stats), slot, selected, android = false)
    private fun replaceMediumWidgetStat(stats: List<String>, slot: Int, selected: String) =
        replaceWidgetField(visibleMediumStats(stats), slot, selected, android = false)

    @Test fun switchesNeverChangeTheOtherOptionOrStatistics() {
        val sizes = listOf("2x2", "4x2", "4x4")
        val flags = listOf(false, true)
        for (size in WidgetStatSize.entries) for (controls in flags) {
            val small = size == WidgetStatSize.Small
            val capacity = listOf(1, 2, 6)[size.ordinal]
            for (hidden in flags) for (art in flags) {
                val design = SystemSurfaceDesign(smallControls = controls, mediumControls = controls,
                    largeControls = controls, mediumArt = art, largeArt = art, tripKm = 35, reserveKm = 5)
                val layout = size.layout(design, hidden)
                assertEquals(if (hidden) 0 else capacity, layout.slots)
                assertEquals(size.ordinal + 1, layout.columns)
                assertEquals(!small && art, layout.art)
                assertEquals(controls, layout.controls)
                val native = WidgetStudioPolicy.layout(sizes[size.ordinal], art, controls, hidden)
                assertEquals(layout.copy(controls = !small && controls), native)
                for (android in flags) for (charging in flags) {
                    val state = SystemSurfacesState(androidWidget = android, design = design, statsHidden = hidden)
                    val fields = state.widgetStats(size, charging)
                    assertEquals(layout.slots, fields.distinct().size)
                    assertTrue(fields.all { WidgetStudioPolicy.selectable(it, android) })
                    assertEquals(40, state.design.targetKm)
                }
            }
        }
    }

    @Test fun oldPreferencesSeedSwitchesOnlyUntilOverridden() {
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val legacy = json.decodeFromString<SystemSurfaceDesign>(
            """{"mediumStyle":"garage","largeStyle":"line","smallStyle":"controls","showArt":false}""")
        assertTrue(legacy.mediumControls && legacy.smallControls)
        assertFalse(legacy.largeControls || legacy.mediumArt || legacy.largeArt)
        val edited = legacy.copy(mediumArt = true, largeControls = true)
        val saved = json.decodeFromString<SystemSurfaceDesign>(json.encodeToString(edited))
        assertTrue(saved.mediumArt && saved.mediumControls && saved.largeControls)
        assertFalse(saved.largeArt)
        assertTrue(saved.copy(largeArt = true).copy(largeControls = false).largeArt)
    }

    @Test fun androidSlotsPreserveExtendedFieldsAndLegacyRangeWithoutLeakingToApple() {
        val state = SystemSurfacesState(androidWidget = true, mediumStats = listOf("monthMile", "remaining"),
            stats = listOf("fans", "remaining", "range", "batteryTemp", "online", "carbon", "perAh", "chargeCount"))
        val edited = WidgetStatSlot(WidgetStatSize.Medium, false, 0).replace(state, "range")
        assertEquals(listOf("range", "monthMile"), edited.mediumStats)
        assertEquals(listOf("power", "fullMin"), edited.widgetStats(WidgetStatSize.Medium, true))
        assertEquals(listOf("fans", "range", "batteryTemp", "carbon", "perAh", "chargeCount"),
            edited.widgetStats(WidgetStatSize.Large, false))
        assertEquals(listOf("remaining", "monthMile"), WidgetStudioPolicy.androidFields(edited.mediumStats, 2, false))
        assertEquals(listOf("fullMin"), edited.widgetStats(WidgetStatSize.Small, true))
        val slot = WidgetStatSlot(WidgetStatSize.Small, true, 0)
        assertEquals("charged", slot.replace(edited, "charged").design.smallChargingStat)
        assertFailsWith<IllegalArgumentException> { slot.replace(edited, "unread") }
        assertFailsWith<IllegalArgumentException> { slot.replace(edited.copy(androidWidget = false), "monthDays") }
        val hidden = edited.copy(statsHidden = true)
        assertEquals(hidden, slot.replace(hidden, "power"))
        assertEquals(edited, hidden.copy(statsHidden = false))
    }

    @Test fun miniatureAndPlatformSpecificControlsNeverExposeUnavailableOptions() {
        val mini = AppHostCapabilities(androidSystem = true).widgetStudio("1x1", 0, 0)
        assertTrue(mini.android && mini.mini)
        assertFalse(mini.live || mini.variants || mini.art || mini.goal || mini.interactions)
        val layout = WidgetStudioPolicy.layout("1x1", true, true, false)
        assertFalse(layout.header || layout.controls || layout.art)
        assertEquals(0, layout.slots)
        assertFalse(AppHostCapabilities().widgetStudio("small", 16, 1).interactions)
        assertTrue(AppHostCapabilities().widgetStudio("small", 17, 0).interactions)
        for (mode in -1..3) assertEquals(mode < 2, WidgetStudioPolicy.customAccent(mode))
        assertEquals(0xFFC2FC74.toInt(), WidgetStudioPolicy.accentArgb(true, "auto", true))
        assertEquals(0xFF006F64.toInt(), WidgetStudioPolicy.accentArgb(false, "auto", false))
        assertEquals(0xFF174F9A.toInt(), WidgetStudioPolicy.accentArgb(false, "blue", true))
        assertNull(WidgetStudioPolicy.targetKm(0, 10))
        assertEquals(300, WidgetStudioPolicy.targetKm(200, 100))
    }

    @Test fun defaultsAreSixUniqueKnownFields() {
        val defaults = visibleWidgetStats(emptyList())
        assertEquals(listOf("total", "tireFront", "tireRear", "voltage", "integral", "range"), defaults)
        assertEquals(6, defaults.distinct().size)
    }
    @Test fun selectingOccupiedFieldSwapsRatherThanDuplicating() {
        val result = replaceWidgetStat(emptyList(), 0, "range")
        assertEquals("range", result[0])
        assertEquals("total", result[5])
        assertEquals(6, result.distinct().size)
    }
    @Test fun mediumDefaultsMatchNativeTwoSlotOrder() {
        assertEquals(listOf("total", "tirePair"), visibleMediumStats(emptyList()))
        assertEquals(2, visibleMediumStats(listOf("unknown", "soc", "soc")).size)
    }
    @Test fun mediumSwapStaysInsideTwoSlotsAndNeverTouchesLargeList() {
        val next = replaceMediumWidgetStat(listOf("total", "tirePair"), 0, "tirePair")
        assertEquals(listOf("tirePair", "total"), next)
        assertFailsWith<IllegalArgumentException> { replaceMediumWidgetStat(emptyList(), 2, "soc") }
    }
    @Test fun unconfiguredChargingFollowsDailySlotsOfTheSameSize() {
        val large = listOf("soc", "today", "last", "range", "power", "chargeState")
        val medium = listOf("unread", "integral")
        assertEquals(large, visibleChargingStats(emptyList(), large))
        assertEquals(medium, visibleMediumChargingStats(emptyList(), medium))
        assertEquals(visibleWidgetStats(emptyList()), visibleChargingStats(emptyList(), emptyList()))
        assertEquals(visibleMediumStats(emptyList()), visibleMediumChargingStats(emptyList(), emptyList()))
    }
    @Test fun editingChargingSwapsInheritedSlotsAndDecouplesThemFromDailyChanges() {
        val daily = listOf("soc", "today", "last", "range", "power", "chargeState")
        val dailyMedium = listOf("unread", "integral")
        val charging = replaceWidgetStat(visibleChargingStats(emptyList(), daily), 0, "chargeState")
        val chargingMedium = replaceMediumWidgetStat(visibleMediumChargingStats(emptyList(), dailyMedium), 1, "unread")
        assertEquals("soc", daily.first())
        assertEquals("unread", dailyMedium.first())
        assertEquals(listOf("chargeState", "today", "last", "range", "power", "soc"),
            visibleChargingStats(charging, listOf("current")))
        assertEquals(listOf("integral", "unread"), visibleMediumChargingStats(chargingMedium, listOf("voltage")))
    }
    @Test fun partialChargingSelectionsFillFromNativeSizeDefaultsNotDailyFields() {
        assertEquals(visibleWidgetStats(listOf("power")), visibleChargingStats(listOf("power"), listOf("soc")))
        assertEquals(listOf("current", "total"), visibleMediumChargingStats(listOf("current"), listOf("soc")))
    }
    @Test fun invalidSlotsAndFieldsCannotReachNativeConfiguration() {
        assertEquals(6, visibleWidgetStats(listOf("unknown", "soc", "soc")).size)
        assertFalse("unknown" in visibleWidgetStats(listOf("unknown")))
        assertFailsWith<IllegalArgumentException> { replaceWidgetStat(emptyList(), 6, "soc") }
        assertFailsWith<IllegalArgumentException> { replaceWidgetStat(emptyList(), 0, "unknown") }
    }

    @Test fun studioTimeDoesNotFollowAnUnrelatedUpdate() {
        val data = buildJsonObject {
            put("socUpdatedAt", 10L); put("charging", false); put("chargingUpdatedAt", 11L)
            put("chargeProgressPercent", 42); put("chargeProgressUpdatedAt", 12L)
            put("statsUpdatedAt", 13L); put("updatedAt", 15L)
        }
        assertEquals(11L, data.widgetPreviewSourceTime())
        assertEquals(12L, buildJsonObject {
            data.forEach { (key, value) -> put(key, value) }
            put("charging", true)
        }.widgetPreviewSourceTime())
        assertEquals(13L, buildJsonObject { put("statsUpdatedAt", 13L) }.widgetPreviewSourceTime())
        assertNull(buildJsonObject { put("updatedAt", 15L) }.widgetPreviewSourceTime())
    }

    @Test fun slotBindingSurvivesChangesToEditingSizeGroupAndDesign() {
        val initial = SystemSurfacesState(design = SystemSurfaceDesign(smallStat = "range"))
        val edited = WidgetStatSlot(WidgetStatSize.Small, true, 0).replace(initial, "power")
        val next = WidgetStatSlot(WidgetStatSize.Medium, false, 1).replace(edited, "voltage")
        val final = WidgetStatSlot(WidgetStatSize.Large, true, 0).replace(next, "range")
        assertEquals(listOf("range"), final.widgetStats(WidgetStatSize.Small, false))
        assertEquals(listOf("power"), final.widgetStats(WidgetStatSize.Small, true))
        assertEquals(listOf("total", "voltage"), final.widgetStats(WidgetStatSize.Medium, true))
        assertEquals("range", final.chargingStats.first())
        assertTrue(final.stats.isEmpty())
        val hidden = final.copy(statsHidden = true)
        WidgetStatSize.entries.forEach { assertTrue(hidden.widgetStats(it, true).isEmpty()) }
        assertEquals(final, hidden.copy(statsHidden = false))
    }

    @Test fun noNewPermanentUnknownsButOldSlotsRemainReplaceable() {
        for (legacy in listOf("fullAt", "charged")) {
            val initial = SystemSurfacesState(design = SystemSurfaceDesign(smallStat = legacy),
                mediumStats = listOf(legacy), stats = listOf(legacy))
            for (size in WidgetStatSize.entries) {
                val slot = WidgetStatSlot(size, false, 0)
                assertEquals(legacy, initial.widgetStats(size, false).first())
                val updated = slot.replace(initial, "current")
                assertEquals("current", updated.widgetStats(size, false).first())
                assertFailsWith<IllegalArgumentException> { slot.replace(updated, legacy) }
            }
        }
    }

    @Test fun smallControlNeverSubstitutesAnUnavailableAction() {
        val state = SystemSurfacesState(iosMajor = 17, design = SystemSurfaceDesign(
            smallControls = true, smallAction = "loud", smallStat = "current"))
        val size = WidgetStatSize.Small
        assertEquals(listOf("current"), state.widgetStats(size, false))
        assertTrue(state.previewActions(size, listOf("horn", "seat")).isEmpty())
        assertEquals(listOf("loud"), state.previewActions(size, listOf("seat", "loud")))
        assertTrue(state.copy(iosMajor = 16).previewActions(size, listOf("loud")).isEmpty())
        val withoutControls = state.copy(design = state.design.copy(smallControls = false))
        assertEquals(listOf("current"), withoutControls.widgetStats(size, true))
        assertTrue(withoutControls.previewActions(size, listOf("loud")).isEmpty())
        assertFalse(state.copy(iosMajor = 16, iosMinor = 0).supportsStudioActivity)
        assertTrue(state.copy(iosMajor = 16, iosMinor = 1).supportsStudioActivity)
    }
}
