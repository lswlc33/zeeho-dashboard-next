package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.platform.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

private class FeedbackDeviceHost : DeviceHostSession {
    override val state = MutableStateFlow(DeviceHostSnapshot())
    var reply: suspend () -> DeviceHostResult = { DeviceHostResult(acknowledged = true) }
    override suspend fun perform(command: DeviceHostCommand) = reply()
    override fun close() = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidDeviceFeedbackTest {
    private fun pairEvent(operation: Long, run: String = "synthetic-run", kind: String = "pair_request_started") = buildJsonObject {
        put("runid", run); put("event", kind)
        put("detail", buildJsonObject { put("operationId", operation); put("accepted", true) })
    }

    private fun pairSnapshot(operation: Long, vararg events: JsonObject) = buildJsonObject {
        put("operationId", operation); put("pairRequestStarted", true); put("requestRejected", true)
        put("events", JsonArray(events.toList()))
    }

    @Test fun pairingFeedbackRequiresTheRealCurrentRequestStartEvent() {
        assertNull(devicePairRequestEvent(pairSnapshot(7)))
        for (kind in listOf("bind_ack", "system_bond", "cloud_registered", "pair_request_complete", "operation_failed")) {
            assertNull(devicePairRequestEvent(pairSnapshot(7, pairEvent(7, kind = kind))))
        }
        assertNull(devicePairRequestEvent(pairSnapshot(8, pairEvent(7))))
        val event = assertNotNull(devicePairRequestEvent(pairSnapshot(7, pairEvent(7))))
        assertEquals("PAIR_REQUEST_STARTED", DevicePairRequestFeedback().consume(event))
    }

    @Test fun pairingSnapshotsDoNotReplayAndEachNewOperationCanNotifyOnce() {
        val first = assertNotNull(devicePairRequestEvent(pairSnapshot(7, pairEvent(7))))
        val feedback = DevicePairRequestFeedback(first)
        assertNull(feedback.consume(first), "Opening a page must not replay its existing result")
        val changedReadings = JsonObject(pairSnapshot(7, pairEvent(7)) + ("rssi" to JsonPrimitive(-60)))
        assertNull(feedback.consume(devicePairRequestEvent(changedReadings)))
        val next = assertNotNull(devicePairRequestEvent(pairSnapshot(8, pairEvent(7), pairEvent(8))))
        assertEquals("PAIR_REQUEST_STARTED", feedback.consume(next))
        assertNull(feedback.consume(next))
        assertNull(feedback.consume(first))
        assertNull(feedback.consume(next))
        val refreshedActor = assertNotNull(devicePairRequestEvent(pairSnapshot(1, pairEvent(1, run = "synthetic-next-run"))))
        assertEquals("PAIR_REQUEST_STARTED", feedback.consume(refreshedActor))
        assertNull(feedback.consume(refreshedActor))
    }

    @Test fun inactivePairingEventsAreDiscardedAcrossResumeAndNewIdentity() {
        val event = assertNotNull(devicePairRequestEvent(pairSnapshot(7, pairEvent(7))))
        val oldPage = DevicePairRequestFeedback()
        assertNull(oldPage.consume(event, active = false))
        assertNull(oldPage.consume(event, active = true))
        val newIdentity = DevicePairRequestFeedback(event)
        assertNull(newIdentity.consume(event))
        val newEvent = assertNotNull(devicePairRequestEvent(pairSnapshot(8, pairEvent(8))))
        assertEquals("PAIR_REQUEST_STARTED", newIdentity.consume(newEvent))
    }

    @Test fun hostCodesNotifyOncePerAttemptAndBlankPairAckDoesNotNotify() = runTest {
        val host = FeedbackDeviceHost()
        val notices = mutableListOf<String>()
        devicePageHostCommand(host, DeviceHostCommand(DeviceHostAction.InductivePair), { true }, notices::add)
        assertTrue(notices.isEmpty(), "Scheduling pairing is not the request-start signal")
        for (code in listOf("DEVICE_AUDIO_QUEUED", "DEVICE_AUDIO_QUEUED", "DEVICE_REQUEST_FAILED")) {
            host.reply = { DeviceHostResult(code, acknowledged = code == "DEVICE_AUDIO_QUEUED") }
            devicePageHostCommand(host, DeviceHostCommand(DeviceHostAction.MeterAudio), { true }, notices::add)
        }
        host.reply = { throw AppFailure("DEVICE_NOT_CONNECTED") }
        devicePageHostCommand(host, DeviceHostCommand(DeviceHostAction.MeterAudio), { true }, notices::add)
        assertEquals(listOf("DEVICE_AUDIO_QUEUED", "DEVICE_AUDIO_QUEUED", "DEVICE_REQUEST_FAILED", "DEVICE_NOT_CONNECTED"), notices)
    }

    @Test fun lateHostSuccessAndFailureCannotNotifyAfterIdentityChangeOrCancellation() = runTest {
        for (cancel in listOf(false, true)) for (fail in listOf(false, true)) {
            val host = FeedbackDeviceHost()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val notices = mutableListOf<String>()
            var active = true
            host.reply = {
                withContext(NonCancellable) { entered.complete(Unit); release.await() }
                if (fail) throw AppFailure("DEVICE_REQUEST_FAILED")
                DeviceHostResult("DEVICE_AUDIO_QUEUED", acknowledged = true)
            }
            val job = launch {
                devicePageHostCommand(host, DeviceHostCommand(DeviceHostAction.MeterAudio), { active }, notices::add)
            }
            entered.await()
            if (cancel) job.cancel() else active = false
            release.complete(Unit); job.join()
            assertTrue(notices.isEmpty())
        }
    }

    private fun firmwareInfo() = AppReply(ok = true, data = buildJsonObject {
        put("softwareVersion", "synthetic-installed"); put("otaVersion", "synthetic-target")
        put("fileInfo", buildJsonObject { put("fileName", "synthetic-instrument.pkg"); put("fileSize", 128) })
    })

    @Test fun firmwareTerminalsNotifyForEveryExplicitCheckAfterBusyIsReleased() = runTest {
        for ((answer, expected) in listOf(
            JsonPrimitive(true) to "DEVICE_FIRMWARE_AVAILABLE",
            JsonPrimitive(false) to "DEVICE_FIRMWARE_CURRENT",
            JsonNull to "DEVICE_FIRMWARE_UNKNOWN",
        )) {
            val notices = mutableListOf<String>()
            val calls = mutableListOf<String>()
            lateinit var check: DeviceFirmwareCheck
            check = DeviceFirmwareCheck({ true }, { endpoint, params ->
                calls += endpoint
                when (endpoint) {
                    "ota_info" -> firmwareInfo()
                    "ota_content" -> AppReply(ok = true, data = JsonArray(emptyList()))
                    else -> {
                        assertEquals(mapOf("targetVersion" to "synthetic-installed"), params)
                        AppReply(ok = true, data = answer)
                    }
                }
            }, { code -> assertFalse(check.busy); notices += code })
            repeat(2) { check.check() }
            assertEquals(listOf(expected, expected), notices)
            assertEquals(2, calls.count { it == "ota_check_version" })
            assertEquals("synthetic-installed", (check.metadata?.info?.get("softwareVersion") as? JsonPrimitive)?.content)
            assertEquals("synthetic-instrument.pkg", check.metadata?.instrumentPackages?.single()?.name)
            assertFalse(check.busy)
        }
    }

    @Test fun missingFirmwareVersionIsUnknownAndMetadataFailuresAreNeverCurrent() = runTest {
        for (infoFails in listOf(false, true)) {
            val notices = mutableListOf<String>()
            val calls = mutableListOf<String>()
            val check = DeviceFirmwareCheck({ true }, { endpoint, _ ->
                calls += endpoint
                if (endpoint == "ota_info" && !infoFails) AppReply(ok = true, data = JsonObject(emptyMap()))
                else throw AppFailure("DEVICE_REQUEST_FAILED")
            }, notices::add)
            check.check()
            assertEquals(listOf(if (infoFails) "DEVICE_FIRMWARE_FAILED" else "DEVICE_FIRMWARE_UNKNOWN"), notices)
            assertFalse("ota_check_version" in calls)
            assertEquals(infoFails, check.metadata?.infoFailed)
            assertEquals(true, check.metadata?.contentFailed)
            assertFalse(check.busy)
        }
    }

    @Test fun failedVersionChecksKeepOneExistingErrorNoticeAndPartialMetadata() = runTest {
        for (failure in listOf(AppFailure("DEVICE_REQUEST_FAILED"), IllegalStateException("synthetic failure"))) {
            val notices = mutableListOf<String>()
            val check = DeviceFirmwareCheck({ true }, { endpoint, _ ->
                when (endpoint) {
                    "ota_info" -> firmwareInfo()
                    "ota_content" -> throw AppFailure("DEVICE_REQUEST_FAILED")
                    else -> throw failure
                }
            }, notices::add)
            check.check()
            assertEquals(listOf("DEVICE_REQUEST_FAILED"), notices)
            assertEquals(true, check.metadata?.contentFailed)
            assertNotNull(check.metadata?.info)
            assertFalse(check.busy)
        }
    }

    @Test fun firmwareCheckRejectsConcurrentClicksButAllowsTheSameResultOnRetry() = runTest {
        val release = CompletableDeferred<Unit>(); val entered = CompletableDeferred<Unit>()
        val notices = mutableListOf<String>()
        var checks = 0
        val check = DeviceFirmwareCheck({ true }, { endpoint, _ ->
            when (endpoint) {
                "ota_info" -> firmwareInfo()
                "ota_content" -> AppReply(ok = true, data = JsonArray(emptyList()))
                else -> { checks++; entered.complete(Unit); release.await(); AppReply(ok = true, data = JsonPrimitive(false)) }
            }
        }, notices::add)
        val first = launch { check.check() }
        entered.await(); assertTrue(check.busy)
        check.check()
        assertEquals(1, checks); assertTrue(notices.isEmpty())
        release.complete(Unit); first.join()
        assertFalse(check.busy)
        check.check()
        assertEquals(2, checks)
        assertEquals(listOf("DEVICE_FIRMWARE_CURRENT", "DEVICE_FIRMWARE_CURRENT"), notices)
    }

    @Test fun lateFirmwareResponsesAndExceptionsCannotNotifyRetiredIdentityOrCancelledPage() = runTest {
        for (cancel in listOf(false, true)) for (fail in listOf(false, true)) {
            val release = CompletableDeferred<Unit>(); val entered = CompletableDeferred<Unit>()
            val notices = mutableListOf<String>()
            var active = true
            val check = DeviceFirmwareCheck({ active }, { endpoint, _ ->
                when (endpoint) {
                    "ota_info" -> firmwareInfo()
                    "ota_content" -> AppReply(ok = true, data = JsonArray(emptyList()))
                    else -> {
                        withContext(NonCancellable) { entered.complete(Unit); release.await() }
                        if (fail) throw AppFailure("DEVICE_REQUEST_FAILED")
                        AppReply(ok = true, data = JsonPrimitive(true))
                    }
                }
            }, notices::add)
            val job = launch { check.check() }
            entered.await()
            if (cancel) job.cancel() else active = false
            release.complete(Unit); job.join()
            assertTrue(notices.isEmpty()); assertFalse(check.busy)
        }
    }

    @Test fun staleFirmwareMetadataAndCancellationNeverBecomeFailureNotices() = runTest {
        for (failure in listOf(AppFailure("STALE_RESULT"), CancellationException("synthetic cancellation"))) {
            val notices = mutableListOf<String>()
            val check = DeviceFirmwareCheck({ true }, { _, _ -> throw failure }, notices::add)
            try { check.check() } catch (_: CancellationException) { }
            assertTrue(notices.isEmpty()); assertNull(check.metadata); assertFalse(check.busy)
        }
    }
}
