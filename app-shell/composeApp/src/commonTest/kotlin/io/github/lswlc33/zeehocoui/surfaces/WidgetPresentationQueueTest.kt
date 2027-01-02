package io.github.lswlc33.zeehocoui.surfaces

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetPresentationQueueTest {
    private class Studio(val f: SyntheticSurfaceRepo) : PlatformSystemSurfaces by f.host {
        val controller = SystemSurfacesController(f.repository, this, f.appPlatform)
        val messages = mutableListOf<JsonObject>()
        var response = "local"
        var busy = false
        var revision = 0L
        var operation = "initial"
        var saved = f.host.configuration.getValue("settings").jsonObject

        override suspend fun synchronize(payload: String): String {
            if (busy && "readOnly" in payload) return """{"ok":false,"code":"snapshot_owner_unreadable"}"""
            return f.host.synchronize(payload)
        }

        override suspend fun presentation(payload: String): String {
            val request = Json.parseToJsonElement(payload).jsonObject
            messages += request
            val action = request.getValue("action").jsonPrimitive.content
            var status = response
            if (action == "commit") {
                delay(25)
                if (response == "stale") {
                    saved = JsonObject(saved + ("darkMode" to JsonPrimitive(1)))
                    revision++
                    response = "requested"
                } else if (response != "failed") {
                    assertEquals(revision, request.getValue("baseRevision").jsonPrimitive.long)
                    saved = request.getValue("settings").jsonObject
                    operation = request.getValue("operationID").jsonPrimitive.content
                    revision++
                }
            }
            if (action == "recover") status = "requested"
            return buildJsonObject {
                put("status", status); put("settings", saved); put("revision", revision); put("operationID", operation)
                if (action == "receipts") put("families", buildJsonArray { add("medium") })
            }.toString()
        }

        fun edit(patch: (SystemSurfacesState) -> SystemSurfacesState) {
            val state = f.repository.state.value
            controller.editPresentation(state.accountEpoch, state.vehicleEpoch, patch)
        }
    }

    private suspend fun TestScope.startStudio(): Studio {
        val f = SyntheticSurfaceRepo()
        f.repository.load()
        val studio = Studio(f)
        studio.controller.start(backgroundScope)
        runCurrent()
        assertTrue(studio.controller.state.value.canEditPresentation)
        f.host.payloads.clear()
        return studio
    }

    @Test fun offlineEditsCoalesceAndSurvivePageDisposalWithoutExportingCredentials() = runTest {
        val studio = startStudio()
        studio.controller.setStudioVisible(true)
        studio.edit { it.copy(darkMode = 1) }
        studio.edit { it.copy(mediumStats = listOf("soc")) }
        studio.edit { it.copy(darkMode = -1) }
        studio.edit { it.copy(design = it.design.copy(smallStat = "voltage")) }
        studio.controller.setStudioVisible(false)
        assertEquals("saving", studio.controller.state.value.presentationStatus)
        advanceTimeBy(130)
        val current = studio.controller.state.value
        assertEquals(-1, current.darkMode); assertEquals(listOf("soc"), current.mediumStats)
        assertEquals("voltage", current.design.smallStat)
        assertFalse(current.enabled); assertEquals("local", current.presentationStatus)
        assertEquals(1L, studio.revision)
        assertTrue(studio.f.host.payloads.isEmpty())
        assertTrue(studio.messages.none { "credential" in it || "snapshot" in it || "keepAliveMode" in it })
        studio.controller.stop()
        val next = SystemSurfacesController(studio.f.repository, studio, studio.f.appPlatform)
        assertTrue(next.synchronize().ok); assertEquals(listOf("soc"), next.state.value.mediumStats)
        assertEquals("voltage", next.state.value.design.smallStat)
    }

    @Test fun independentSwitchesSurviveFastEditsAndReopening() = runTest {
        val studio = startStudio()
        studio.controller.setStudioVisible(true)
        studio.edit { it.copy(design = it.design.copy(mediumArt = false)) }
        studio.edit { it.copy(design = it.design.copy(largeArt = true)) }
        studio.edit { it.copy(design = it.design.copy(mediumControls = false)) }
        studio.edit { it.copy(design = it.design.copy(mediumArt = true)) }
        studio.edit { it.copy(design = it.design.copy(largeControls = true)) }
        studio.edit { it.copy(design = it.design.copy(largeArt = false)) }
        studio.controller.setStudioVisible(false)
        advanceTimeBy(130)
        assertEquals(1L, studio.revision)
        studio.controller.stop()
        val reopened = SystemSurfacesController(studio.f.repository, studio, studio.f.appPlatform)
        assertTrue(reopened.synchronize().ok)
        val design = reopened.state.value.design
        assertTrue(design.mediumArt && !design.mediumControls)
        assertTrue(!design.largeArt && design.largeControls)
        assertFalse(design.smallControls)
        reopened.stop()
    }

    @Test fun failedPatchDoesNotUndoTheLaterEdit() = runTest {
        val studio = startStudio()
        studio.response = "failed"
        studio.edit { it.copy(mediumStats = listOf("soc")) }
        advanceTimeBy(110)
        studio.edit { it.copy(darkMode = 1) }
        advanceTimeBy(25)
        studio.response = "requested"
        advanceTimeBy(140)
        assertEquals(1, studio.controller.state.value.darkMode)
        assertTrue(studio.controller.state.value.mediumStats.isEmpty())
        assertEquals(1L, studio.revision)
    }

    @Test fun conflictRebasesOnlyChangedFieldsAndUnknownCommitIsReadBack() = runTest {
        val studio = startStudio()
        studio.response = "stale"
        studio.edit { it.copy(mediumStats = listOf("soc")) }
        advanceTimeBy(180)
        assertEquals(1, studio.controller.state.value.darkMode)
        assertEquals(listOf("soc"), studio.controller.state.value.mediumStats)
        studio.response = "unknown"
        studio.edit { it.copy(stats = listOf("voltage")) }
        advanceTimeBy(150)
        assertEquals("requested", studio.controller.state.value.presentationStatus)
        assertEquals("recover", studio.messages.last().getValue("action").jsonPrimitive.content)
        assertEquals(3L, studio.revision)
        assertEquals(listOf("voltage"), studio.controller.state.value.stats)
    }

    @Test fun receiptsAreBoundedAndStopWhenStudioCloses() = runTest {
        val studio = startStudio()
        studio.controller.setStudioVisible(true)
        studio.response = "requested"
        studio.edit { it.copy(darkMode = 1) }
        advanceTimeBy(11_000)
        assertEquals(setOf("medium"), studio.controller.state.value.generatedFamilies)
        assertEquals(3, studio.messages.count { it["action"] == JsonPrimitive("receipts") })
        studio.edit { it.copy(darkMode = 0) }
        advanceTimeBy(200); studio.controller.setStudioVisible(false); advanceTimeBy(11_000)
        assertEquals(3, studio.messages.count { it["action"] == JsonPrimitive("receipts") })
        assertTrue(studio.controller.state.value.generatedFamilies.isEmpty())
    }

    @Test fun vehicleSwitchRetiresUnsubmittedDraft() = runTest {
        val studio = startStudio()
        studio.edit { it.copy(darkMode = 1) }
        studio.f.repository.selectAccount(syntheticB.id)
        advanceTimeBy(250)
        assertEquals(0L, studio.revision)
        assertEquals(-1, studio.controller.state.value.darkMode)
    }

    @Test fun unreadableColdOwnerIsNotAFirstInstallOrLogout() = runTest {
        val f = SyntheticSurfaceRepo(); f.ready(); f.host.payloads.clear()
        val studio = Studio(f); studio.busy = true
        assertEquals("snapshot_owner_unreadable", studio.controller.synchronize().code)
        assertFalse(studio.controller.state.value.loaded)
        assertTrue(f.host.payloads.isEmpty()); assertNotNull(f.host.owner)
        studio.busy = false
        assertTrue(studio.controller.synchronize().ok)
        assertTrue(f.host.payloads.none { "clear" in it || "credential" in it })
    }

    @Test fun explicitDisableIsNotAutomaticFirstInstallAndRevokeNeedsNoFreshVehicle() = runTest {
        val f = SyntheticSurfaceRepo()
        f.repository.load(); f.repository.refresh()
        val c = SystemSurfacesController(f.repository, f.host, f.appPlatform,
            AppProtocolCredentials("synthetic_app", "synthetic_secret", "synthetic_h5", "synthetic_h5_secret"),
            syncWidgetsByDefault = true)
        assertTrue(c.synchronize().ok); assertTrue(c.state.value.backgroundRefresh)
        f.clock.now += 901_000
        assertTrue(c.setBackgroundRefresh(false).ok); assertFalse(c.state.value.backgroundRefresh)
        assertTrue(c.setEnabled(false).ok)
        f.host.payloads.clear(); f.repository.refresh()
        assertTrue(c.synchronize().ok); assertFalse(c.state.value.enabled)
        assertTrue(f.host.payloads.none { "credential" in it || "snapshot" in it })
    }

    @Test fun pendingAndExpiredCommandsNeverReplaceAReviewOrDispatch() = runTest {
        val f = SyntheticSurfaceRepo(); val c = f.ready(); val before = f.transport.requests.size
        f.host.action = f.command("horn")
        assertNotNull(c.consumePendingAction())
        val ticket = assertNotNull(c.pendingControl.value)
        f.host.action = f.command("loud", "other")
        assertNull(c.consumePendingAction()); assertEquals(ticket, c.pendingControl.value)
        assertEquals("CONTROL_PENDING", c.state.value.errorCode)
        f.clock.now += 30_000
        assertEquals("CONFIRMATION_EXPIRED", assertFailsWith<AppFailure> { f.repository.confirmControl(ticket.id) }.code)
        f.host.action = f.command("seat", "expired")
        f.clock.now += 60_000
        assertNull(c.consumePendingAction()); assertEquals(before, f.transport.requests.size)
    }
}
