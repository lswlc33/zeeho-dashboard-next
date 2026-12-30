package io.github.lswlc33.zeehocoui.projection

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProjectionOrchestratorTest {
    private class Driver : ProjectionDriver {
        var permission = true
        var source = true
        var output = ProjectionDriverResult(connected = true, firstFrame = true, previewAvailable = true)
        var stopped = 0
        var vehicleConnected = true
        var connectionAttempts = 0
        var sourceStarts = 0
        var outputStarts = 0

        override suspend fun prepare(request: ProjectionRequest): ProjectionDriverResult =
            ProjectionDriverResult(permissionGranted = permission, sourceReady = source, mapReady = true, previewAvailable = true, connected = vehicleConnected)

        override suspend fun connectVehicle(request: ProjectionRequest): ProjectionDriverResult {
            connectionAttempts++
            return ProjectionDriverResult(connected = true)
        }

        override suspend fun requestScreenCapturePermission(request: ProjectionRequest): ProjectionDriverResult =
            ProjectionDriverResult(permissionGranted = permission)

        override suspend fun startLocalSource(request: ProjectionRequest): ProjectionDriverResult {
            sourceStarts++
            // A real engine keeps the source alive once started; later status reads report it.
            source = true
            return ProjectionDriverResult(sourceReady = true)
        }

        override suspend fun startVehicleOutput(request: ProjectionRequest): ProjectionDriverResult {
            outputStarts++
            return output
        }

        override suspend fun stop(): Boolean { stopped++; return true }
    }

    @Test
    fun oneClickUsesModeSpecificSteps() = runTest {
        val driver = Driver()
        val orchestrator = ProjectionOrchestrator(driver)
        assertTrue(orchestrator.start(ProjectionRequest(ProjectionMode.Mirror, ProjectionContent.FullScreenMirror, ProjectionSettings())))
        assertEquals(ProjectionPhase.Streaming, orchestrator.snapshot.value.phase)
        assertTrue(ProjectionStep.Permission in orchestrator.snapshot.value.completedSteps)
        assertTrue(ProjectionStep.VehicleOutput in orchestrator.snapshot.value.completedSteps)

        orchestrator.stop()
        assertTrue(orchestrator.start(ProjectionRequest(ProjectionMode.CarLink, ProjectionContent.LocalCarLink("CARWITH"), ProjectionSettings(protocol = "CARWITH"))))
        assertEquals(ProjectionPhase.Streaming, orchestrator.snapshot.value.phase)
        assertTrue(ProjectionStep.LocalSource in orchestrator.snapshot.value.completedSteps)
    }

    @Test
    fun missingPermissionDoesNotPretendToStream() = runTest {
        val driver = Driver().apply { permission = false }
        val orchestrator = ProjectionOrchestrator(driver)
        assertFalse(orchestrator.start(ProjectionRequest(ProjectionMode.Mirror, ProjectionContent.FullScreenMirror, ProjectionSettings())))
        assertEquals(ProjectionPhase.AwaitingPermission, orchestrator.snapshot.value.phase)
        assertFalse(orchestrator.snapshot.value.firstFrame)
    }

    @Test
    fun carLinkStepOneOnlyStartsTheLocalSource() = runTest {
        val driver = Driver().apply { source = false }
        val orchestrator = ProjectionOrchestrator(driver)
        val request = ProjectionRequest(ProjectionMode.CarLink, ProjectionContent.LocalCarLink("CARWITH"), ProjectionSettings(protocol = "CARWITH"))
        assertTrue(orchestrator.startLocalSource(request))
        assertEquals(ProjectionPhase.SourceReady, orchestrator.snapshot.value.phase)
        assertTrue(ProjectionStep.LocalSource in orchestrator.snapshot.value.completedSteps)
        assertEquals(1, driver.sourceStarts)
        assertEquals(0, driver.outputStarts, "step 1 must not start the instrument output")

        // Step 2 (one-tap / start) reuses the ready source and starts only the output.
        assertTrue(orchestrator.start(request))
        assertEquals(1, driver.outputStarts)
        assertEquals(ProjectionPhase.Streaming, orchestrator.snapshot.value.phase)
    }

    @Test
    fun onlyExplicitAmapPreviewsSkipVehicleConnection() = runTest {
        for (protocol in listOf("AMAP_SHIZUKU", "AMAP_ROOT", "CARWITH", "AMAP_AUTO")) {
            val driver = Driver().apply {
                vehicleConnected = false
                source = false
                output = ProjectionDriverResult(connected = true, previewAvailable = true)
            }
            val orchestrator = ProjectionOrchestrator(driver)
            val request = ProjectionRequest(
                ProjectionMode.CarLink, ProjectionContent.LocalCarLink(protocol), ProjectionSettings(protocol = protocol),
            )
            val offline = protocol == "AMAP_SHIZUKU" || protocol == "AMAP_ROOT"
            if (offline) {
                assertFalse(orchestrator.start(request), "output must not request authorization")
                assertEquals(0, driver.sourceStarts)
            }
            assertTrue(orchestrator.startLocalSource(request))
            assertEquals(if (offline) 0 else 1, driver.connectionAttempts)
            assertEquals(0, driver.outputStarts)
            assertFalse(orchestrator.snapshot.value.firstFrame)
            if (!offline) continue
            assertTrue(orchestrator.snapshot.value.previewAvailable)
            assertFalse(orchestrator.start(request))
            assertEquals(1, driver.connectionAttempts)
            assertEquals(1, driver.outputStarts)
            assertEquals(ProjectionPhase.WaitingFirstFrame, orchestrator.snapshot.value.phase)
            assertFalse(orchestrator.snapshot.value.firstFrame)
            assertTrue(orchestrator.snapshot.value.previewAvailable)

            val sent = ProjectionDriverResult(sourceReady = true, connected = true, firstFrame = true)
            orchestrator.observeAmap(request, sent, outputRunning = true)
            assertEquals(ProjectionPhase.Streaming, orchestrator.snapshot.value.phase)
            assertTrue(orchestrator.snapshot.value.firstFrame)
            orchestrator.observeAmap(request, sent.copy(connected = false), outputRunning = false)
            assertEquals(ProjectionPhase.Failed, orchestrator.snapshot.value.phase)
            assertEquals("amap · link-lost", orchestrator.snapshot.value.message)
            assertFalse(orchestrator.snapshot.value.firstFrame)
            assertTrue(orchestrator.snapshot.value.previewAvailable)
            orchestrator.observeAmap(request, ProjectionDriverResult(accepted = false), outputRunning = false)
            assertFalse(orchestrator.snapshot.value.previewAvailable)
            assertTrue(orchestrator.stop())
            orchestrator.observeAmap(request, sent, outputRunning = true)
            assertEquals(ProjectionPhase.Idle, orchestrator.snapshot.value.phase)
        }
    }

    @Test
    fun stopIsIdempotentAndLogsAreTimestampedAndRedacted() = runTest {
        val driver = Driver()
        val orchestrator = ProjectionOrchestrator(driver)
        orchestrator.start(ProjectionRequest(ProjectionMode.Navigation, ProjectionContent.NavigationMap(ProjectionMapKind.Driving, routeReady = true), ProjectionSettings()))
        assertTrue(orchestrator.copyableLogs().contains(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}")))
        val entry = ProjectionLogEntry(0L, "ssid=secret vin=VIN123 lat=31.123456,121.123456")
        assertFalse(entry.format().contains("secret"))
        assertFalse(entry.format().contains("VIN123"))
        assertFalse(entry.format().contains("31.123456"))
        assertTrue(orchestrator.stop())
        assertTrue(orchestrator.stop())
        assertEquals(1, driver.stopped)
    }
}
