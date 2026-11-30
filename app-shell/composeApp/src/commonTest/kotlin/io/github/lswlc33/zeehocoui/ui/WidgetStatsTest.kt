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
    @Test fun invalidSlotsAndFieldsCannotReachNativeConfiguration() {
        assertEquals(6, visibleWidgetStats(listOf("unknown", "soc", "soc")).size)
        assertFalse("unknown" in visibleWidgetStats(listOf("unknown")))
        assertFailsWith<IllegalArgumentException> { replaceWidgetStat(emptyList(), 6, "soc") }
        assertFailsWith<IllegalArgumentException> { replaceWidgetStat(emptyList(), 0, "unknown") }
    }
}
