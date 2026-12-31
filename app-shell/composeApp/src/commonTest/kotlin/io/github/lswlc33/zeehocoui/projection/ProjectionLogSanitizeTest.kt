package io.github.lswlc33.zeehocoui.projection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** All values are synthetic; they only exercise the redaction rules. */
class ProjectionLogSanitizeTest {
    @Test
    fun redactsInstrumentMacAndLinkAddresses() {
        val line = sanitizeProjectionLog("身份已核对：aa:bb:cc:dd:ee:ff，wlan0 192.168.49.10 → 192.168.49.1")
        assertFalse(line.contains("aa:bb:cc:dd:ee:ff", ignoreCase = true))
        assertFalse(line.contains("192.168.49"))
        assertTrue(line.contains("<redacted>"))
        // The readable cause is kept; only the identifiers disappear.
        assertTrue(line.contains("身份已核对"))
    }

    @Test
    fun redactsCredentialsAndKeepsTheEvent() {
        val line = sanitizeProjectionLog("connect ssid=SYNTHETIC-NET password=synthetic-pass-1")
        assertFalse(line.contains("SYNTHETIC-NET"))
        assertFalse(line.contains("synthetic-pass-1"))
        assertTrue(line.contains("ssid=<redacted>"))
        assertTrue(line.contains("password=<redacted>"))
    }

    @Test
    fun redactsCoordinates() {
        val line = sanitizeProjectionLog("route 31.2304,121.4737 ready")
        assertFalse(line.contains("31.2304"))
        assertFalse(line.contains("121.4737"))
    }

    @Test
    fun keepsPlainEventsAndNormalisesBlank() {
        assertEquals("首帧已送达仪表", sanitizeProjectionLog("首帧已送达仪表"))
        assertEquals("事件", sanitizeProjectionLog("   "))
        assertEquals("a b", sanitizeProjectionLog("a\n\tb"))
    }

    @Test
    fun doesNotEatVersionNumbersOrFrameRates() {
        // Dotted numbers with a single-digit group are not IPv4 addresses.
        assertEquals("codec 4.1 fps 30", sanitizeProjectionLog("codec 4.1 fps 30"))
    }
}
