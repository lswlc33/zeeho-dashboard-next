package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.projection.AMAP_PROTOCOL
import io.github.lswlc33.zeehocoui.projection.AmapAccess
import io.github.lswlc33.zeehocoui.projection.ProjectionCatalog
import io.github.lswlc33.zeehocoui.projection.ProjectionConnectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionLinkHost
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionPhase
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.projection.ProjectionSettings
import io.github.lswlc33.zeehocoui.projection.ProjectionStep
import io.github.lswlc33.zeehocoui.projection.protocolHosts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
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
        assertEquals(
            listOf(ProjectionLinkHost("CARPLAY", "CarPlay", installed = true)),
            host.catalog().protocolHosts(supportsAmap = false, autoLabel = "Auto"),
        )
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
    fun explicitLinkProtocolSurvivesHostRecreationWithoutStartingAProjection() {
        val saved = mutableMapOf<String, String>()
        val media = object : MediaHostPort {
            override val capabilities = setOf(MediaCapability.CarLife)
            override val snapshot = MutableStateFlow(MediaHostSnapshot(carLife = buildJsonObject {
                put("hostMode", "XIAOMI")
            }))
            override fun castSettings() = saved
            override fun saveCastSettings(options: Map<String, String>) { saved.putAll(options) }
        }
        val host = MediaProjectionHostAdapter(media)
        assertEquals("XIAOMI", host.settings().protocol)
        for ((legacy, access) in listOf("AMAP_SHIZUKU" to AmapAccess.Shizuku, "AMAP_ROOT" to AmapAccess.Root)) {
            saved.clear()
            saved["protocol"] = legacy
            assertEquals(AMAP_PROTOCOL, host.settings().protocol)
            assertEquals(access, host.settings().amapAccess)
            host.saveSettings(host.settings())
            assertEquals(AMAP_PROTOCOL, saved["protocol"])
            val reopened = MediaProjectionHostAdapter(media)
            assertEquals(AMAP_PROTOCOL, reopened.settings().protocol)
            assertEquals(access, reopened.settings().amapAccess)
            assertEquals(ProjectionPhase.Idle, reopened.snapshot.value.phase)
            reopened.close()
        }
        host.saveSettings(host.settings().copy(protocol = "OPPO"))
        assertEquals("OPPO", host.settings().protocol)
        host.close()
    }

    @Test
    fun amapOptionsRequirePlatformSupportAndInstallationAndAreNeverTheDefault() {
        val normal = ProjectionLinkHost("XIAOMI", "CarWith", installed = true)
        val amap = ProjectionLinkHost(AMAP_PROTOCOL, "AMap Auto · Privileged", installed = true)
        val catalog = ProjectionCatalog(linkHosts = listOf(amap, normal))
        assertEquals(listOf(normal), catalog.protocolHosts(false, "Auto"))
        assertEquals(listOf(normal, amap), catalog.protocolHosts(true, "Auto"))
        for (installed in listOf(amap)) {
            val single = catalog.copy(linkHosts = catalog.linkHosts.map { it.copy(installed = it == normal || it == installed) })
            assertEquals(listOf(normal, installed), single.protocolHosts(true, "Auto"))
        }
        val unavailable = catalog.copy(linkHosts = listOf(amap.copy(installed = false), normal))
        assertEquals(listOf(normal), unavailable.protocolHosts(true, "Auto"))
        val onlyAmap = catalog.copy(linkHosts = listOf(amap))
        assertEquals(listOf("AUTO", amap.id), onlyAmap.protocolHosts(true, "Auto").map { it.id })
    }

    @Test
    fun amapShortcutWaitsForPreviewAndRetriesOutputWithoutRelaunching() =
        verifyAmapShortcut(AMAP_PROTOCOL, "OTHER")

    private fun verifyAmapShortcut(protocol: String, other: String) = runTest {
        val link = request(ProjectionMode.CarLink).copy(
            content = ProjectionContent.LocalCarLink(protocol, AmapAccess.Root),
            settings = ProjectionSettings(targetModel = "ZEEHO_AE5I", protocol = protocol, amapAccess = AmapAccess.Root),
        )
        val actions = mutableListOf<String>()
        val media = object : MediaHostPort {
            override val capabilities = setOf(MediaCapability.ScreenCast, MediaCapability.CarLife)
            override val snapshot = MutableStateFlow(MediaHostSnapshot())

            override suspend fun configureProjection(identity: AppFeatureIdentity, key: String, args: JsonObject): Boolean {
                if (key == "host") actions += "configure-host"
                if (key == "model") {
                    assertEquals(buildJsonObject { put("model", link.settings.targetModel) }, args)
                    modelApplied = true
                }
                return true
            }

            var modelApplied = false

            fun publish(ready: Boolean, connected: Boolean = false, sending: Boolean = false, error: String = "") {
                snapshot.value = MediaHostSnapshot(carLife = buildJsonObject {
                    put("amapProtocol", protocol)
                    put("amapAccess", AmapAccess.Root.name)
                    put("carLifeRunning", ready)
                    put("connected", connected)
                    put("outputRunning", sending)
                    put("outputError", error)
                })
            }

            override suspend fun connectProjection(identity: AppFeatureIdentity, manual: Boolean): Boolean {
                actions += "connect"
                publish(ready = true, connected = true)
                return true
            }

            override suspend fun project(
                identity: AppFeatureIdentity, action: String, content: ProjectionContent?, args: JsonObject,
            ): Boolean {
                if (action == "status") return true
                actions += action
                when (action) {
                    "start-source" -> {
                        assertTrue(modelApplied)
                        assertEquals(ProjectionContent.LocalCarLink(protocol, AmapAccess.Root), content)
                        publish(ready = false)
                    }
                    "start" -> {
                        assertEquals(link.content, content)
                        publish(ready = true, connected = true, sending = true)
                    }
                    "stop" -> snapshot.value = MediaHostSnapshot()
                }
                return true
            }
        }
        val host = MediaProjectionHostAdapter(media, NoIosCarPlayBridge)
        try {
            val cancelled = async(start = CoroutineStart.UNDISPATCHED) { host.startAmapOneTap(link) }
            assertEquals(ProjectionPhase.SourceStarting, host.snapshot.value.phase)
            assertTrue(host.stop())
            assertFalse(cancelled.await())
            assertEquals(listOf("start-source", "stop"), actions)
            actions.clear()

            host.saveSettings(link.settings)
            val launch = async(start = CoroutineStart.UNDISPATCHED) { host.startAmapOneTap(link) }
            assertEquals(listOf("start-source"), actions)
            media.publish(ready = true)
            assertFalse(launch.await())
            assertEquals(listOf("start-source", "connect", "start"), actions)
            assertEquals(ProjectionPhase.WaitingFirstFrame, host.snapshot.value.phase)
            assertFalse(host.snapshot.value.firstFrame)
            media.publish(ready = true, connected = true, error = "Handshake failed")
            val failed = host.snapshot.first { it.phase == ProjectionPhase.Failed }
            assertEquals("Handshake failed", failed.message)
            assertTrue(failed.previewAvailable)
            assertFalse(host.startAmapOneTap(link.copy(
                content = ProjectionContent.LocalCarLink(other, AmapAccess.Root),
                settings = link.settings.copy(protocol = other),
            )))
            assertEquals(link, host.snapshot.value.request)
            assertFalse(host.startAmapOneTap(link.copy(
                content = ProjectionContent.LocalCarLink(protocol, AmapAccess.Shizuku),
                settings = link.settings.copy(amapAccess = AmapAccess.Shizuku),
            )))
            assertEquals(ProjectionPhase.Failed, host.snapshot.value.phase)
            assertFalse(host.startAmapOneTap(link.copy()))
            assertEquals(listOf("start-source", "connect", "start", "start"), actions)
            assertEquals(ProjectionPhase.WaitingFirstFrame, host.snapshot.value.phase)
            assertFalse(host.snapshot.value.firstFrame)
        } finally {
            host.close()
        }
    }

    @Test
    fun dynamicTestRequiresItsOwnSentFrameAndRetriesAfterOutputOrRouteLoss() = runTest {
        val media = object : MediaHostPort {
            override val capabilities = setOf(MediaCapability.CarLife)
            override val snapshot = MutableStateFlow(MediaHostSnapshot())
            var accept = true

            fun publish(test: Boolean = true, sent: Boolean = false, connected: Boolean = true, error: String = "") {
                snapshot.value = MediaHostSnapshot(carLife = buildJsonObject {
                    put("connected", connected)
                    put("testPattern", test)
                    put("outputRunning", test)
                    put("outputError", error)
                    put("previewAvailable", true)
                    put("firstFrame", sent)
                })
            }

            override suspend fun project(
                identity: AppFeatureIdentity, action: String, content: ProjectionContent?, args: JsonObject,
            ): Boolean {
                if (action != "test") return action == "status"
                publish(sent = !accept)
                return accept
            }
        }
        val host = MediaProjectionHostAdapter(media)
        val test = request(ProjectionMode.CarLink).copy(requestId = "projection-settings-test")
        try {
            media.publish(test = false, sent = true)
            assertFalse(host.runDynamicTest(test))
            val waiting = host.snapshot.value
            assertEquals(ProjectionPhase.WaitingFirstFrame, waiting.phase)
            assertFalse(waiting.firstFrame || waiting.previewAvailable)
            assertTrue(waiting.completedSteps.isEmpty())

            media.publish(test = false, error = "output failed")
            assertFalse(host.snapshot.first { it.phase == ProjectionPhase.Failed }.active)
            assertFalse(host.runDynamicTest(test.copy()))
            media.publish(sent = true)
            val live = host.snapshot.first { it.phase == ProjectionPhase.Streaming }
            assertTrue(live.firstFrame && live.connected)
            assertTrue(ProjectionStep.VehicleOutput in live.completedSteps)

            media.publish(test = false)
            val ended = host.snapshot.first { it.phase == ProjectionPhase.Failed }
            assertFalse(ended.active || ended.connected || ended.firstFrame || ended.previewAvailable)
            assertTrue(ended.completedSteps.isEmpty())
            assertFalse(host.runDynamicTest(test.copy()))
            assertEquals(ProjectionPhase.WaitingFirstFrame, host.snapshot.value.phase)
            media.publish(sent = true, connected = false)
            assertFalse(host.snapshot.first { it.phase == ProjectionPhase.Failed }.firstFrame)

            media.publish(test = false)
            media.accept = false
            assertFalse(host.runDynamicTest(test.copy()))
            assertEquals(ProjectionPhase.Failed, host.snapshot.value.phase)
            assertFalse(host.snapshot.value.firstFrame)
        } finally {
            host.close()
        }
    }

    @Test
    fun stoppedDynamicTestIgnoresALateVehicleConnection() = runTest {
        val connected = CompletableDeferred<Unit>()
        val actions = mutableListOf<String>()
        val media = object : MediaHostPort {
            override val capabilities = setOf(MediaCapability.CarLife)
            override val snapshot = MutableStateFlow(MediaHostSnapshot())

            override suspend fun connectProjection(identity: AppFeatureIdentity, manual: Boolean): Boolean {
                actions += "connect"
                connected.await()
                snapshot.value = MediaHostSnapshot(carLife = buildJsonObject { put("connected", true) })
                return true
            }

            override suspend fun project(
                identity: AppFeatureIdentity, action: String, content: ProjectionContent?, args: JsonObject,
            ): Boolean {
                if (action != "status") actions += action
                return true
            }
        }
        val host = MediaProjectionHostAdapter(media)
        try {
            val link = request(ProjectionMode.CarLink)
            val test = link.copy(requestId = "projection-settings-test")
            val pending = async(start = CoroutineStart.UNDISPATCHED) { host.runDynamicTest(test) }
            assertEquals(ProjectionPhase.Connecting, host.snapshot.value.phase)
            assertFalse(host.start(link))
            assertTrue(host.stop())
            connected.complete(Unit)
            assertFalse(pending.await())
            assertEquals(listOf("connect", "stop"), actions)
            assertEquals(ProjectionPhase.Idle, host.snapshot.value.phase)
            assertEquals(null, host.snapshot.value.request)
        } finally {
            host.close()
        }
    }

    @Test
    fun androidMirrorPreviewCanStopBeforeOutputAndRetryARejectedStop() = runTest {
        val media = object : MediaHostPort {
            override val capabilities = setOf(MediaCapability.ScreenCast, MediaCapability.CarLife)
            override val snapshot = MutableStateFlow(MediaHostSnapshot())
            var acceptStop = false
            val actions = mutableListOf<String>()

            override suspend fun project(
                identity: AppFeatureIdentity, action: String, content: ProjectionContent?, args: JsonObject,
            ): Boolean {
                actions += action
                if (action == "request-permission") snapshot.value = MediaHostSnapshot(carLife = buildJsonObject {
                    put("localScreenRunning", true)
                    put("previewAvailable", true)
                })
                if (action != "stop") return true
                if (acceptStop) snapshot.value = MediaHostSnapshot()
                return acceptStop
            }
        }
        val host = MediaProjectionHostAdapter(media)
        try {
            val mirror = request()
            assertTrue(host.requestScreenCapturePermission(mirror))
            val preview = host.snapshot.value
            assertEquals(ProjectionPhase.SourceReady, preview.phase)
            assertTrue(preview.active && preview.previewAvailable && !preview.firstFrame)
            assertFalse(host.stop())
            assertEquals(preview, host.snapshot.value)
            assertFalse(host.start(request(ProjectionMode.CarLink)))
            media.acceptStop = true
            assertTrue(host.stop())
            assertEquals(ProjectionPhase.Idle, host.snapshot.value.phase)
            assertEquals(null, host.snapshot.value.request)
            assertEquals(listOf("request-permission", "status", "stop", "stop"), media.actions)
        } finally {
            host.close()
        }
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
