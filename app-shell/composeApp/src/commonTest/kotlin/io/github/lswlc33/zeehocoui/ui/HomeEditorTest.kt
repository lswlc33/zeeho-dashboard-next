package io.github.lswlc33.zeehocoui.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class HomeEditorTest {
    @Test fun layoutRoundTrip() {
        val initial = homeOrder("default")
        assertEquals(listOf("vehicle_hero", "vehicle_controls", "external_device", "charging", "duo"), initial)
        val changed = (initial - "duo").moveHomeTile("charging", -20)
        assertEquals("charging", changed.first())
        assertEquals(changed, homeOrder(changed.joinToString(",")))
        assertEquals(listOf("duo", "vehicle_hero"),
            homeOrder("ride,duo,tire,unknown,duo,battery,vehicle_hero,links"))
        assertEquals(emptyList(), homeOrder(""))
        assertEquals(initial, initial.moveHomeTile("duo", 5))
    }
}
