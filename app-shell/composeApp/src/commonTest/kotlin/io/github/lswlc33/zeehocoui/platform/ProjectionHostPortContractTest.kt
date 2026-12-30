package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.projection.ProjectionConnectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionPhase
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.projection.ProjectionSettings
import io.github.lswlc33.zeehocoui.projection.ProjectionStep
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProjectionHostPortContractTest {
    private val identity = AppFeatureIdentity("account", "owner", "VIN-SYNTHETIC", 1L, 1L)

    private fun request(mode: ProjectionMode = ProjectionMode.Mirror) = ProjectionRequest(
        mode = mode,
        content = when (mode) {
            ProjectionMode.Mirror -> ProjectionContent.FullScreenMirror
            ProjectionMode.CarLink -> ProjectionContent.LocalCarLink("CARLIFE")
            ProjectionMode.Navigation -> ProjectionContent.NavigationMap(
                mapKind = io.github.lswlc33.zeehocoui.projection.ProjectionMapKind.Driving,
                routeReady = true,
            )
        },
        settings = ProjectionSettings(),
        identity = identity,
        requestId = "contract-${mode.name.lowercase()}",
    )

    @Test
    fun noOpReportsUnsupportedInsteadOfStreaming() = runTest {
        val host = NoProjectionHostPort
        val mirror = request()

        assertTrue(host.capabilities.isEmpty())
        assertEquals(ProjectionPhase.Idle, host.snapshot.value.phase)
        assertFalse(host.requestScreenCapturePermission(mirror))
        assertEquals(ProjectionPhase.Failed, host.snapshot.value.phase)
        assertEquals("projection_host_unsupported", host.snapshot.value.message)
        assertFalse(host.start(mirror))
        assertFalse(host.runDynamicTest(mirror))
        assertTrue(host.stop())
        assertFalse(host.enterLandscapeViewer())
        assertFalse(host.exitLandscapeViewer())
    }

    private class IosMedia : MediaHostPort {
        override val capabilities = setOf(MediaCapability.ScreenCast)
        override val usesSystemScreenCastPicker = true
        override val snapshot = MutableStateFlow(MediaHostSnapshot())
        val actions = mutableListOf<String>()
        var stopAccepted = true

        override suspend fun project(
            identity: AppFeatureIdentity,
            action: String,
            content: ProjectionContent?,
            args: JsonObject,
        ): Boolean {
            actions += action
            return action != "stop" || stopAccepted
        }

        fun cast(phase: String, preview: Boolean = false, pull: Boolean = false, start: Boolean = false, sent: Boolean = false) {
            snapshot.value = MediaHostSnapshot(cast = buildJsonObject {
                put("phase", phase)
                put("sessionActive", phase == "active")
                put("previewReady", preview)
                put("wifiVerified", true)
                put("outputListening", phase == "active")
                put("outputConnected", pull)
                put("outputStarted", start)
                put("firstFrame", sent)
                put("ssid", "synthetic-vehicle")
                put("password", "synthetic-vehicle-pass")
                put("channel", "44")
            })
        }
    }

    private class CarPlay : IosCarPlayBridge {
        override val available = true
        override val state = MutableStateFlow(IosCarPlayState())
        override val projectionSettingsState = MutableStateFlow(emptyMap<String, String>())
        override fun projectionSettings() = projectionSettingsState.value
        override fun wifiPassword(ssid: String) = "synthetic-keychain-$ssid"
        val starts = mutableListOf<Map<String, String>>()
        val actions = mutableListOf<String>()
        override fun start(options: Map<String, String>): Boolean {
            starts += options
            state.value = IosCarPlayState(phase = IosCarPlayPhase.Connected, previewReady = true)
            return true
        }
        override fun action(action: String): Boolean = actions.add(action)
        override fun stop(): Boolean {
            state.value = IosCarPlayState()
            return true
        }
    }

    @Test
    fun persistedManualWifiDoesNotRevertToAutomatic() {
        assertEquals(ProjectionConnectionMode.ManualWifi, projectionConnectionMode(ProjectionConnectionMode.ManualWifi.name))
        assertEquals(ProjectionConnectionMode.AutomaticP2p, projectionConnectionMode(null))
    }

    @Test
    fun rejectedMirrorStopRetainsTheOwnerAndCanBeRetried() = runTest {
        val media = IosMedia().apply {
            cast("active", pull = true, start = true, sent = true)
            stopAccepted = false
        }
        val host = MediaProjectionHostAdapter(media)
        assertTrue(host.start(request()))
        assertFalse(host.stop())
        assertEquals(ProjectionPhase.Streaming, host.snapshot.value.phase)
        assertEquals(identity, host.snapshot.value.request?.identity)
        assertFalse(host.start(request().copy(identity = identity.copy(vehicleEpoch = 2L))))
        media.stopAccepted = true
        assertTrue(host.stop())
        assertEquals(listOf("status", "stop", "stop"), media.actions)
        assertEquals(ProjectionPhase.Idle, host.snapshot.value.phase)
        host.close()
    }

    @Test
    fun pickerPreparationAndWifiCannotGrantCaptureOrHideFirstFailure() = runTest {
        val media = IosMedia().apply { cast("idle") }
        val host = MediaProjectionHostAdapter(media)
        assertFalse(host.start(request()))
        assertEquals(listOf("start"), media.actions)
        assertEquals(ProjectionPhase.AwaitingPermission, host.snapshot.value.phase)
        assertTrue(host.snapshot.value.wifi.vehicleConnected)
        assertFalse(host.snapshot.value.connected)
        assertTrue(host.snapshot.value.completedSteps.isEmpty())
        media.cast("failed")
        assertFalse(host.snapshot.first { it.phase == ProjectionPhase.Failed }.firstFrame)
        host.close()
    }

    @Test
    fun replayKitRequiresPullStartAndSendAndClearsStaleOutputOnDisconnect() = runTest {
        val media = IosMedia().apply { cast("active", preview = true) }
        val host = MediaProjectionHostAdapter(media)
        assertFalse(host.start(request()))
        assertTrue(host.snapshot.value.previewAvailable)
        assertFalse(host.snapshot.value.connected)
        assertFalse(host.snapshot.value.firstFrame)
        media.cast("active", preview = true, pull = true)
        assertFalse(host.snapshot.first { it.phase == ProjectionPhase.Handshaking }.firstFrame)
        media.cast("active", preview = true, pull = true, start = true)
        assertFalse(host.snapshot.first { it.phase == ProjectionPhase.WaitingFirstFrame }.firstFrame)
        media.cast("active", pull = true, start = true, sent = true)
        assertFalse(host.snapshot.first { it.phase == ProjectionPhase.Streaming }.previewAvailable)
        media.cast("active", preview = true, start = true, sent = true)
        val disconnected = host.snapshot.first { !it.connected }
        assertTrue(disconnected.previewAvailable)
        assertFalse(disconnected.firstFrame)
        assertFalse(ProjectionStep.VehicleOutput in disconnected.completedSteps)
        media.cast("active", pull = true, start = true, sent = true)
        assertTrue(host.snapshot.first { it.firstFrame }.connected)
        media.cast("stopped")
        assertFalse(host.snapshot.first { it.phase == ProjectionPhase.Idle }.firstFrame)
        host.close()
    }

    @Test
    fun carPlayStartsLocalSourceOnceAndOnlyQueuesOutputForStepTwoOrOneTap() = runTest {
        val media = IosMedia().apply { cast("idle") }
        val bridge = CarPlay()
        val host = MediaProjectionHostAdapter(media, bridge)
        val link = request(ProjectionMode.CarLink)
        assertFalse(host.startLocalSource(link))
        assertTrue(bridge.actions.isEmpty())
        assertEquals("synthetic-vehicle", bridge.starts.single()["ssid"])
        assertEquals("synthetic-vehicle-pass", bridge.starts.single()["password"])
        assertEquals("44", bridge.starts.single()["channel"])
        assertFalse(host.snapshot.value.sourceReady)
        assertFalse(host.snapshot.value.connected)
        bridge.state.value = bridge.state.value.copy(phase = IosCarPlayPhase.Streaming)
        assertTrue(host.snapshot.first { it.sourceReady }.previewAvailable)
        assertFalse(host.start(link.copy()))
        assertEquals(1, bridge.starts.size)
        assertEquals(listOf("start-output"), bridge.actions)
        assertFalse(host.snapshot.value.firstFrame)
        bridge.state.value = bridge.state.value.copy(outputStarted = true)
        assertFalse(host.snapshot.first { it.phase == ProjectionPhase.Connecting }.connected)
        bridge.state.value = bridge.state.value.copy(outputConnected = true, firstFrame = true)
        assertTrue(host.snapshot.first { it.firstFrame }.connected)
        bridge.state.value = bridge.state.value.copy(outputFailed = true)
        val failed = host.snapshot.first { !it.firstFrame }
        assertTrue(failed.previewAvailable)
        assertFalse(failed.connected)
        assertFalse(host.copyLogs().contains("synthetic-vehicle"))
        assertTrue(host.stop())

        bridge.projectionSettingsState.value = mapOf("wifiMode" to "custom", "customSsid" to "custom", "customChannel" to "11")
        assertFalse(host.start(link))
        assertEquals(2, bridge.actions.size)
        assertEquals("synthetic-keychain-custom", bridge.starts.last()["password"])
        assertEquals("11", bridge.starts.last()["channel"])
        assertFalse(host.snapshot.value.firstFrame)
        host.close()
    }

    @Test
    fun acceptedNativeStartWithoutFrameRemainsWaiting() = runTest {
        // The engine reports the route up and the output session running, but has not sent
        // a frame yet. The host must stay in WaitingFirstFrame and never claim Streaming.
        val snapshot = MutableStateFlow(
            MediaHostSnapshot(
                carLife = buildJsonObject {
                    put("connected", true)
                    put("localScreenRunning", true)
                    put("outputRunning", true)
                    put("firstFrame", false)
                    put("previewAvailable", false)
                    put("profileAvailable", true)
                },
            ),
        )
        val media = object : MediaHostPort {
            override val capabilities: Set<MediaCapability> = setOf(MediaCapability.ScreenCast, MediaCapability.CarLife)
            override val snapshot = snapshot.asStateFlow()

            override suspend fun connectProjection(identity: AppFeatureIdentity, manual: Boolean): Boolean = true

            override suspend fun project(
                identity: AppFeatureIdentity,
                action: String,
                content: ProjectionContent?,
                args: JsonObject,
            ): Boolean = action == "start" || action == "status"
        }

        val host = MediaProjectionHostAdapter(media, NoIosCarPlayBridge)
        val result = host.start(request())

        assertFalse(result)
        assertEquals(ProjectionPhase.WaitingFirstFrame, host.snapshot.value.phase)
        assertFalse(host.snapshot.value.firstFrame)
        assertTrue(host.snapshot.value.phase != ProjectionPhase.Streaming)
        host.close()
    }
}
