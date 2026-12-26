package io.github.lswlc33.zeehocoui.navigation

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.platform.AppHostCapabilities
import io.github.lswlc33.zeehocoui.platform.MediaCapability
import io.github.lswlc33.zeehocoui.platform.NoMediaHostPort
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CastRouteCapabilityTest {
    @Test
    fun castDiagnosticsRouteRemainsReachableWithoutNativeProjection() {
        val iosWithoutReplayKitOrWifiTransport = AppHostCapabilities(diagnostics = true)

        assertFalse(iosWithoutReplayKitOrWifiTransport.allowsRoute("cast"))
        assertFalse(iosWithoutReplayKitOrWifiTransport.allowsRoute("cast?source=vehicle-settings"))
        assertFalse(iosWithoutReplayKitOrWifiTransport.androidProjection)
        assertFalse(AppHostCapabilities().allowsRoute("cast"))
    }

    @Test
    fun castEntryAndDeepLinkResolveToTheSharedCastRoute() {
        assertEquals(CouiRoute.Cast, parseCouiRoute("cast"))
    }

    @Test
    fun unavailableNativeCastHostCannotReportStartSuccess() = runTest {
        val syntheticIdentity = AppFeatureIdentity("synthetic-account", "synthetic-owner", "synthetic-vin", 1, 1)

        assertFalse(MediaCapability.ScreenCast in NoMediaHostPort.capabilities)
        assertFalse(NoMediaHostPort.project(syntheticIdentity, "start"))
    }

    @Test
    fun carLifeStillRequiresAnImplementedHostCapability() {
        assertFalse(AppHostCapabilities().allowsRoute("carlife"))
        assertTrue(AppHostCapabilities(carWithin = true).allowsRoute("carlife"))
        assertFalse(AppHostCapabilities(androidProjection = true).allowsRoute("carlife"))
    }

}
