package io.github.lswlc33.zeehocoui.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** All values below are synthetic; a real pairing text is a one-time credential. */
class CastPairingTest {
    // v=1, action=9 (Wi-Fi Direct mirroring), modelId, ssid, pwd (8..63), mac, sn.
    private val valid = "v=1&action=9&modelId=SYNTH-01&ssid=SYNTHETIC-METER&pwd=synthetic-pass-1&mac=aa-bb-cc-dd-ee-ff&sn=SN0001"

    @Test
    fun parsesCompletePairingText() {
        val pairing = CastPairing.parse(valid)
        assertNotNull(pairing)
        assertTrue(pairing.valid)
        assertEquals("SYNTH-01", pairing.modelId)
        assertEquals("SYNTHETIC-METER", pairing.ssid)
        assertEquals("AA:BB:CC:DD:EE:FF", pairing.p2pMac)
        assertEquals("SN0001", pairing.serial)
        assertEquals(36, pairing.channel)
    }

    @Test
    fun acceptsUrlFormAndAlternateKeys() {
        val text = "https://example.invalid/pair?version=1&mode=9&channel=SYNTH-02&ssid=NET&password=12345678&p2p_mac=a1:b2:c3:d4:e5:f6"
        val pairing = CastPairing.parse(text)
        assertNotNull(pairing)
        assertEquals("SYNTH-02", pairing.modelId)
        assertEquals("A1:B2:C3:D4:E5:F6", pairing.p2pMac)
    }

    @Test
    fun decodesPercentEscapesAndPlusAsSpace() {
        val text = "v=1&action=9&modelId=M&ssid=Net+Work&pwd=12345678&mac=aa:bb:cc:dd:ee:ff&sn=A%20B"
        val pairing = CastPairing.parse(text)
        assertNotNull(pairing)
        assertEquals("Net Work", pairing.ssid)
        assertEquals("A B", pairing.serial)
    }

    @Test
    fun rejectsWrongVersionAndMode() {
        assertNull(CastPairing.parse(valid.replace("v=1", "v=2")))
        assertNull(CastPairing.parse(valid.replace("action=9", "action=7")))
    }

    @Test
    fun rejectsMissingOrMalformedFields() {
        assertNull(CastPairing.parse(valid.replace("&pwd=synthetic-pass-1", "")), "missing password")
        assertNull(CastPairing.parse(valid.replace("synthetic-pass-1", "short")), "password below 8 chars")
        assertNull(CastPairing.parse(valid.replace("synthetic-pass-1", "x".repeat(64))), "password above 63 chars")
        assertNull(CastPairing.parse(valid.replace("&mac=aa-bb-cc-dd-ee-ff", "")), "missing p2p address")
        assertNull(CastPairing.parse(valid.replace("aa-bb-cc-dd-ee-ff", "zz-bb-cc-dd-ee-ff")), "non-hex address")
        assertNull(CastPairing.parse(valid.replace("SYNTHETIC-METER", "S".repeat(33))), "ssid above 32 chars")
        assertNull(CastPairing.parse(valid.replace("SYNTH-01", "bad id!")), "model id with invalid characters")
    }

    @Test
    fun rejectsBlankAndOversizedInput() {
        assertNull(CastPairing.parse(null))
        assertNull(CastPairing.parse("   "))
        assertNull(CastPairing.parse("x".repeat(CastPairing.QR_MAX_CHARS + 1)))
    }

    @Test
    fun lenientSsidReadsNameEvenWhenIncomplete() {
        assertEquals("SYNTHETIC-METER", CastPairing.ssidOf("action=7&ssid=SYNTHETIC-METER"))
        assertEquals("", CastPairing.ssidOf("v=1&action=9"))
    }

    @Test
    fun maskNeverRevealsWholeValue() {
        assertEquals("****", CastPairing.mask("abcd"))
        assertEquals("**cd", CastPairing.mask("abcd", keep = 2))
        assertEquals("", CastPairing.mask(""))
        assertFalse(CastPairing.mask("secret-pass").contains("secret-pass"))
    }
}
