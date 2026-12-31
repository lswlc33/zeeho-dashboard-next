package io.github.lswlc33.zeehocoui.navigation

import io.github.lswlc33.zeehocoui.platform.AppHostCapabilities
import io.github.lswlc33.zeehocoui.platform.AppHostPlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VehicleLinkRouteCapabilityTest {
    @Test
    fun vehicleLinkRouteHasSharedIdentityAndExplicitPlatformMetadata() {
        assertEquals(CouiRoute.VehicleLink, parseCouiRoute("vehicle_link"))
        assertEquals(CouiRoute.VehicleLinkSettings, parseCouiRoute("vehicle_link/settings"))
        assertTrue(couiRouteMetadata("vehicle_link").isIosOnly.not())
        assertTrue(couiRouteMetadata("vehicle_link").isAndroidOnly.not())
        assertTrue(couiRouteMetadata("carplay").isIosOnly)
        assertTrue(couiRouteMetadata("carlife").isAndroidOnly)
        assertTrue(couiRouteMetadata("carlife").isLegacyAlias)
        assertTrue(couiRouteMetadata("carplay").isLegacyAlias)
        assertTrue(AppHostCapabilities(carPlay = true, platform = AppHostPlatform.Ios).allowsRoute("carplay"))
        assertTrue(AppHostCapabilities(carWithin = true, platform = AppHostPlatform.Android).allowsRoute("carlife"))
        assertFalse(AppHostCapabilities(carWithin = true, platform = AppHostPlatform.Android).allowsRoute("carplay"))
        assertFalse(AppHostCapabilities(carPlay = true, platform = AppHostPlatform.Ios).allowsRoute("carlife"))
    }

    @Test
    fun vehicleLinkRequiresCarWithinOrCarPlayHost() {
        assertFalse(AppHostCapabilities(platform = AppHostPlatform.Android).allowsRoute("vehicle_link"))
        assertTrue(AppHostCapabilities(carWithin = true, platform = AppHostPlatform.Android).allowsRoute("vehicle_link"))
        assertTrue(AppHostCapabilities(carPlay = true, platform = AppHostPlatform.Ios).allowsRoute("vehicle_link"))
        assertFalse(AppHostCapabilities(diagnostics = true, platform = AppHostPlatform.Ios).allowsRoute("vehicle_link"))
    }

    @Test
    fun otherPlatformRendersVehicleLinkForItsAvailableNativePort() {
        assertFalse(AppHostCapabilities(platform = AppHostPlatform.Other).allowsRoute("vehicle_link"))
        assertTrue(AppHostCapabilities(carWithin = true, platform = AppHostPlatform.Other).allowsRoute("vehicle_link"))
        assertTrue(AppHostCapabilities(carPlay = true, platform = AppHostPlatform.Other).allowsRoute("vehicle_link"))
    }

    @Test
    fun diagnosticsAloneDoesNotGrantNativeCastCapability() {
        val diagnosticsHost = AppHostCapabilities(diagnostics = true)
        assertFalse(diagnosticsHost.allowsRoute("cast"))
        assertFalse(diagnosticsHost.androidProjection)
    }
}
