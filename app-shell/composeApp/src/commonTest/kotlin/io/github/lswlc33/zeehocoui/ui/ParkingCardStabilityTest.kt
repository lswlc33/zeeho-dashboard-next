package io.github.lswlc33.zeehocoui.ui

import androidx.compose.ui.text.style.TextAlign
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParkingCardStabilityTest {
    @Test
    fun addressLineIsSingleLineEndAlignedAndFadesOnlyWhenItOverflows() {
        val fitting = parkingAddressPresentation(hasVisualOverflow = false)
        assertEquals(1, fitting.maxLines)
        assertEquals(TextAlign.End, fitting.textAlign)
        assertFalse(fitting.softWrap)
        assertFalse(fitting.leadingFade)

        val overflowing = parkingAddressPresentation(hasVisualOverflow = true)
        assertEquals(1, overflowing.maxLines)
        assertEquals(TextAlign.End, overflowing.textAlign)
        assertFalse(overflowing.softWrap)
        assertTrue(overflowing.leadingFade)
    }

    @Test
    fun leadingFadeWidthStaysInsideTheAddressLine() {
        assertEquals(0f, parkingAddressLeadingFadeWidth(0f, 18f))
        assertEquals(0f, parkingAddressLeadingFadeWidth(80f, 0f))
        assertEquals(18f, parkingAddressLeadingFadeWidth(80f, 18f))
        assertEquals(12f, parkingAddressLeadingFadeWidth(12f, 18f))
        assertEquals(0f, parkingAddressLeadingFadeWidth(Float.NaN, 18f))
        assertEquals(0f, parkingAddressLeadingFadeWidth(80f, Float.POSITIVE_INFINITY))
    }

    @Test
    fun addressLineReservesStableHeight() {
        assertEquals(24f, PARKING_ADDRESS_LINE_MIN_HEIGHT_DP)
    }
}
