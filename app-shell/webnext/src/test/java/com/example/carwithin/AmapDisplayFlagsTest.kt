package com.example.carwithin

import kotlin.test.Test
import kotlin.test.assertEquals

class AmapDisplayFlagsTest {
    // Android virtual display flags: PUBLIC, OWN_CONTENT_ONLY, AUTO_MIRROR, OWN_DISPLAY_GROUP, ALWAYS_UNLOCKED.
    private val modeMask = 1 or 8 or 16 or (1 shl 11) or (1 shl 12)

    @Test
    fun authorizedMapIsPrivateAndIndependentOfPhoneLock() {
        for (sdk in 33..37) {
            val flags = amapDisplayFlags(sdk, true)
            assertEquals(8 or (1 shl 11) or (1 shl 12), flags and modeMask)
            assertEquals(sdk >= 34, flags and (1 shl 14) != 0)
        }
    }

    @Test
    fun olderSystemsAndDeniedPermissionKeepScreenOnProjection() {
        for (sdk in 29..37) {
            assertEquals(1 or 8, amapDisplayFlags(sdk, false) and modeMask)
            if (sdk < 33) assertEquals(amapDisplayFlags(sdk, false), amapDisplayFlags(sdk, true))
        }
    }
}
