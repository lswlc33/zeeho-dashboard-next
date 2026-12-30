package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

/** Synthetic host and responses. No Android services, cloud or physical devices. */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaConnectionRegressionTest {
    private class Host : MediaHostPort by NoMediaHostPort {
        override fun createResourceClient(): io.ktor.client.HttpClient? = null
        override val snapshot = MutableStateFlow(MediaHostSnapshot())
        val actions = mutableListOf<String>()
        var connection = "ready"
        var linkPolls = 0
        var transferStarted = false
        var manualApply = false

        override suspend fun wallpaper(identity: AppFeatureIdentity, action: String, spec: JsonObject,
            main: MediaAsset?, speed: MediaAsset?, manual: Boolean): Boolean {
            actions += action
            if (action == "apply") { transferStarted = true; manualApply = manual }
            val status = when {
                transferStarted -> mediaJson("status" to "done", "ticket" to "job")
                action == "poll" && ++linkPolls >= 2 -> when (connection) {
                    "lost" -> mediaJson("status" to "error", "error" to "connection_failed", "ticket" to "job")
                    "replaced" -> mediaJson("status" to "ready", "connected" to true, "ticket" to "other")
                    else -> mediaJson("status" to "ready", "connected" to true, "ticket" to "job")
                }
                else -> mediaJson("busy" to true, "ticket" to "job", "packageReady" to true)
            }
            snapshot.value = MediaHostSnapshot(wallpaper = status)
            return true
        }
    }

    @Test fun stopCancelsTheConnectionBeforeSendingAndAllowsRestart() = runTest {
        val actions = ProjectionActions(backgroundScope)
        val connected = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        actions.start {
            try { connected.await() } finally { events += "connection-ended" }
            events += "sent"
        }
        runCurrent()
        assertTrue(actions.busy)
        actions.stop { events += "stop" }
        actions.stop { events += "duplicate" }
        runCurrent()
        connected.complete(Unit)
        actions.start { events += "restart" }
        runCurrent()
        assertFalse(actions.busy)
        assertEquals(listOf("connection-ended", "stop", "restart"), events)
    }

    @Test fun navigationStopCancelsOnlyThePendingStart() = runTest {
        val session = AndroidMediaSession(null, Host(), backgroundScope)
        val connected = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        try {
            session.launch("navigation-start") { connected.await(); events += "sent" }
            runCurrent()
            assertTrue(session.isBusy("navigation-start"))
            session.launch("navigation-stop") {
                cancelOperation("navigation-start")
                events += "stop"
            }
            runCurrent()
            connected.complete(Unit)
            runCurrent()
            assertEquals(listOf("stop"), events)
            assertFalse(session.busy)
        } finally {
            session.close()
        }
    }

    @Test fun oldMeterWaitsForConnectionOnSameTicketAndNeverSendsAfterFailure() = runTest {
        val platform = SyntheticPlatform()
        val wire = SyntheticTransport(platform)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), platform, wire)
        repo.load()
        for (result in listOf("ready", "lost", "replaced", "manual")) {
            val host = Host().apply { connection = result }
            val session = AndroidMediaSession(repo, host, backgroundScope)
            try {
                session.offerWallpaperSend("test", "sample", mediaJson("fileName" to "local-wallpaper.zip"), manual = result == "manual")
                assertTrue(host.actions.isEmpty())
                session.confirmReview()
                runCurrent()
                if (result != "manual") {
                    assertEquals(listOf("confirm-preparation", "connect", "poll"), host.actions)
                    assertFalse(host.transferStarted)
                    testScheduler.advanceTimeBy(201)
                    runCurrent()
                    assertEquals(2, host.linkPolls)
                } else {
                    assertFalse("connect" in host.actions)
                    assertTrue(host.manualApply)
                }
                assertEquals(if (result == "ready" || result == "manual") 1 else 0, host.actions.count { it == "apply" })
                assertFalse(session.busy)
                assertTrue(wire.requests.isEmpty())
            } finally { session.close() }
        }
    }

    @Test fun onlyVerifiedTargetEnablesStartAndActiveSessionBlocksReconnect() {
        fun stage(phase: String, verified: Boolean, active: Boolean) = mediaCastStage(mediaJson(
            "profileAvailable" to true, "phase" to phase, "wifiVerified" to verified,
            "sessionActive" to active, "vehicleConnected" to true))
        assertEquals(MediaCastStage.Disconnected, stage("wifi-ready", false, false))
        assertFalse(stage("provisioning", false, false).canConnect)
        assertTrue(stage("failed", false, false).canConnect)
        val ready = stage("wifi-ready", true, false)
        assertTrue(ready.canStart)
        assertFalse(ready.canConnect)
        for (phase in listOf("provisioning", "handshaking", "ready", "casting", "adapting", "stopping")) {
            val active = stage(phase, true, true)
            assertFalse(active.canConnect || active.canStart)
        }
        assertEquals(MediaCastStage.Waiting, stage("ready", false, true))
        assertEquals(MediaCastStage.Casting, stage("casting", false, true))
    }

    @Test fun audioActionsNeverOverwriteTheFullListDuringLoadingOrReadback() = runTest {
        val platform = SyntheticPlatform()
        val wire = SyntheticTransport(platform)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), platform, wire)
        repo.load()
        val session = AndroidMediaSession(repo, Host(), backgroundScope)
        val actions = listOf("1", "2", "3", "4")
        val full = mediaJson("actions" to JsonArray(actions.map { mediaJson("code" to it) }),
            "audioList" to JsonArray(listOf(mediaJson("id" to "8"), mediaJson("id" to "9"))))
        fun intact() {
            assertEquals(full, session.records["custom_audio_list"])
            assertEquals(full, repo.state.value.responses["custom_audio_list"]?.data)
        }
        wire.handler = { request ->
            val action = request.query["vehicleAction"]
            val data = when {
                request.endpointId != "custom_audio_list" -> mediaJson("commond" to "101", "settingFlag" to "1")
                action.isNullOrEmpty() -> full
                else -> {
                    intact()
                    mediaJson("actions" to JsonArray(listOf(mediaJson("code" to action))),
                        "audioList" to JsonArray(listOf(mediaJson("id" to "0", "name" to action))))
                }
            }
            wire.reply(request).copy(data = data)
        }
        try {
            val options = session.loadAudio()
            intact()
            assertEquals(actions, options.keys.toList())
            for (action in actions) assertEquals(action, options.getValue(action).single().text("name"))
            assertEquals(1, wire.requests.count { it.endpointId == "custom_audio_list" && it.query["vehicleAction"].isNullOrEmpty() })
            session.read("custom_audio_list", mapOf("vehicleAction" to "2"))
            intact()
        } finally { session.close() }
    }
}
