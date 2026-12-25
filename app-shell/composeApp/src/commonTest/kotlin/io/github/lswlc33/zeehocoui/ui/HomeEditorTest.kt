package io.github.lswlc33.zeehocoui.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class HomeEditorTest {
    @Test fun layoutRoundTrip() {
        val initial = homeOrder("default")
        assertEquals("links", initial.last())
        val changed = (initial - "duo" + "ride").moveHomeTile("ride", -20)
        assertEquals("ride", changed.first())
        assertEquals(changed, homeOrder(changed.joinToString(",")))
        assertEquals(listOf("ride", "duo"), homeOrder("ride,unknown,ride,duo"))
        assertEquals(emptyList(), homeOrder(""))
        assertEquals(initial, initial.moveHomeTile("links", 5))
    }
}
