package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.projection.ProjectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionPhase
import io.github.lswlc33.zeehocoui.projection.ProjectionRequest
import io.github.lswlc33.zeehocoui.projection.ProjectionSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    @Test
    fun acceptedNativeStartWithoutFrameRemainsWaiting() = runTest {
        val mediaState = MutableStateFlow(
            MediaHostSnapshot(
                cast = buildJsonObject {
                    put("phase", "active")
                    put("sessionActive", true)
                    put("wifiVerified", true)
                },
            ),
        )
        val media = object : MediaHostPort {
            override val capabilities: Set<MediaCapability> = setOf(MediaCapability.ScreenCast)
            override val snapshot = mediaState.asStateFlow()

            override suspend fun cast(
                identity: AppFeatureIdentity,
                action: String,
                home: JsonObject,
                tier: String,
                displayMode: String,
                fps: Int,
                bitrate: Int,
            ): Boolean {
                mediaState.value = mediaState.value.copy(
                    cast = buildJsonObject {
                        put("phase", "active")
                        put("sessionActive", true)
                        put("wifiVerified", true)
                    },
                )
                return action == "start"
            }
        }

        val host = MediaProjectionHostAdapter(media, NoIosCarPlayBridge)
        val result = host.start(request())

        assertFalse(result)
        assertEquals(ProjectionPhase.WaitingFirstFrame, host.snapshot.value.phase)
        assertFalse(host.snapshot.value.firstFrame)
        assertFalse(host.snapshot.value.previewAvailable)
        assertTrue(host.snapshot.value.phase != ProjectionPhase.Streaming)
        host.close()
    }
}
