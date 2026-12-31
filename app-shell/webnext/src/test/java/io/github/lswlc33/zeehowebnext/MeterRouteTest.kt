package io.github.lswlc33.zeehowebnext

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MeterRouteTest {
    private fun candidate(phone: String, prefix: Int = 24, dhcp: String? = null, gateway: String? = null) =
        meterWifiCandidate(InetAddress.getByName(phone), prefix, dhcp?.let(InetAddress::getByName),
            gateway?.let(InetAddress::getByName))?.hostAddress

    @Test
    fun usesOneLocalServerWithoutAssumingAParticularSubnetOrHostNumber() {
        assertEquals("192.168.1.254", candidate("192.168.1.42", gateway = "192.168.1.254"))
        assertEquals("10.4.7.8", candidate("10.4.9.2", 16, dhcp = "10.4.7.8"))
        assertEquals("172.19.3.2", candidate("172.19.3.1", 30, "172.19.3.2", "172.19.3.2"))
        assertEquals("192.168.7.129", candidate("192.168.7.148", 25))
    }

    @Test
    fun showsUnusableWifiWithoutChoosingItAsATarget() {
        val phone = InetAddress.getByName("192.168.1.42")
        val online = MeterWifi(null, phone, "ordinary", needsCheck = true, online = true)
        val candidate = MeterWifi(MeterRoute(InetAddress.getByName("192.168.1.1"), null), phone, "test", needsCheck = true)
        assertEquals(online, selectMeterWifi(listOf(online)))
        assertNull(selectMeterWifi(listOf(online))?.route)
        assertEquals(candidate, selectMeterWifi(listOf(online, candidate)))
        val known = candidate.copy(ssid = "ZEEHO-Fixture", needsCheck = false)
        assertEquals(known, selectMeterWifi(listOf(candidate, known)))
        assertNull(selectMeterWifi(listOf(known, known.copy(ssid = "ZEEHO-other"))))
        assertNull(selectMeterWifi(listOf(candidate, candidate.copy(ssid = "other"))))
    }

    @Test
    fun temporarySsidRedactionKeepsOnlyTheSameRoute() {
        val phone = InetAddress.getByName("192.168.0.42")
        val route = MeterRoute(InetAddress.getByName("192.168.0.1"), null)
        val known = MeterWifi(route, phone, "ZEEHO-Fixture", needsCheck = false)
        val hidden = known.copy(ssid = null, needsCheck = true)
        assertEquals(known, hidden.keepIdentity(known))
        for (changed in listOf(hidden.copy(phone = InetAddress.getByName("192.168.0.43")),
            hidden.copy(route = null), hidden.copy(online = true), hidden.copy(ssid = "other"),
            hidden.copy(route = route.copy(address = InetAddress.getByName("192.168.0.2"))))) {
            assertEquals(changed, changed.keepIdentity(known))
        }
    }

    @Test
    fun rejectsAmbiguousOrUnsafeAddressesRatherThanTryingAnotherHost() {
        val phone = "192.168.1.42"
        assertNull(candidate(phone, dhcp = "192.168.1.2", gateway = "192.168.1.1"))
        for (invalid in listOf(phone, "192.168.1.0", "192.168.1.255", "192.168.2.1", "::1")) {
            assertNull(candidate(phone, gateway = invalid), invalid)
        }
        assertNull(candidate("192.168.1.1"))
        assertNull(candidate("203.0.113.7"))
        assertNull(candidate("fe80::a"))
        assertNull(candidate(phone, 15))
        assertNull(candidate(phone, 31))
    }
}
