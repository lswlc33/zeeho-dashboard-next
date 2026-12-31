package io.github.lswlc33.zeehocoui.ui

import kotlin.test.*

class WidgetStatsTest {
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
}
