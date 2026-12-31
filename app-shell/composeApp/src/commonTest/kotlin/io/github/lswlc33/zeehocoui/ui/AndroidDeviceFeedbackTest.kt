package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.platform.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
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
    @Test fun firmwareDownloadRejectsTruncationRedirectAndOversizeWithoutCredentials() = runTest {
        withContext(Dispatchers.Default) {
            val client = HttpClient(MockEngine { request ->
                assertNull(request.headers[HttpHeaders.Authorization])
                assertNull(request.headers[HttpHeaders.Cookie])
                if (request.url.encodedPath == "/redirect") respond("", HttpStatusCode.Found)
                else respond("test")
            }) { followRedirects = false }
            try {
                val url = "https://example.org/firmware"
                var count = 0
                client.fetchFirmware(url, 4, 4) { _, n -> count += n }
                assertEquals(4, count)
                assertFailsWith<IllegalArgumentException> { client.fetchFirmware(url, 5, 5) { _, _ -> } }
                assertFailsWith<IllegalArgumentException> { client.fetchFirmware(url, null, 3) { _, _ -> } }
                assertFailsWith<IllegalArgumentException> { client.fetchFirmware("https://example.org/redirect", null, 4) { _, _ -> } }
            } finally { client.close() }
        }
    }

    @Test fun subscriptionRequiresMatchingModelAndBoundedVerifiedDownload() {
        val digest = "a".repeat(64)
        val feed = """{"name":"Synthetic OTA","packages":[{"model":"AE5I","version":"SW.1.10.0","fileName":"dash.bin","fileSize":128,"fileUrl":"https://example.org/dash.bin?token=private","sha256":"$digest"}]}"""
        val pkg = firmwareFeed(feed, "AE5I").packages.single()
        val version = pkg.version
        assertEquals(FirmwareVersionStatus.New, firmwareVersionStatus(version, "SW.1.9.99"))
        assertEquals(FirmwareVersionStatus.Current, firmwareVersionStatus(version, "SW.1.010.0"))
        assertEquals(FirmwareVersionStatus.Available, firmwareVersionStatus(version, "WS.1.0.0"))
        assertFalse(pkg.toString().contains("private"))
        assertTrue(firmwareFeed(feed, "AE5").packages.isEmpty())
        assertFails { firmwareFeed(feed.replace(digest, "bad"), "AE5I") }
        assertFails { firmwareFeed(feed.replace("128", "536870913"), "AE5I") }
        assertFails { firmwareFeed(feed.replace("https:", "http:"), "AE5I") }
        assertNull(firmwareHost("https://user:secret@example.org/feed"))
        assertNull(firmwareHost("https://127.0.0.1/feed"))
    }

    @Test fun stockFirmwareIsScopedToTheMeterAndKeepsVerificationOnlyAfterMerge() {
        val feed = """{"name":"Stock","packages":[
            {"models":["AE3","AE3PRO"],"version":"SW.1.0.1","name":"DASH.zip","size":128,"url":"https://example.org/3","sha256":"${"a".repeat(64)}","localOnly":true},
            {"models":["AE4MAXMY25"],"version":"SW.1.0.2","name":"ae4.bin","size":256,"url":"https://example.org/4","sha256":"${"b".repeat(64)}"},
            {"models":["AE5","AE5I"],"version":"SW.1.0.3","name":"ae5.bin","size":512,"url":"https://example.org/5","sha256":"${"c".repeat(64)}"}
        ]}"""
        val archive = firmwareFeed(feed, "AE3PRO").packages.single()
        val official = archive.copy(name = "official.zip", localOnly = false)
        assertTrue(mergeOfficialFirmware(listOf(official), listOf(archive), "AE3PRO").single().localOnly)
        assertEquals("ae4.bin", firmwareFeed(feed, "AE4MAXMY25").packages.single().name)
        assertFalse(firmwareFeed(feed, "AE5I").packages.single().localOnly)
        assertTrue(firmwareFeed(feed, "AE4MAX2").packages.isEmpty())
        assertEquals(official, mergeOfficialFirmware(listOf(official), emptyList(), "AE7").single().copy(models = official.models))
    }

    @Test fun firmwareOfficialMergeUsesDigestThenExactFingerprintAndPreservesArchiveFallback() {
        val stock = AndroidDeviceFirmwarePackage(
            "dash.bin", 128, "https://mirror.example.org/dash.bin", "a".repeat(64), "SW.1.01.15",
        )
        val official = stock.copy(url = "https://official.example.org/dash.bin", sha256 = "", version = "SW1.1.15")
        val merged = mergeOfficialFirmware(listOf(official), listOf(stock), "AE5I").single()
        assertEquals(official.url, merged.url)
        assertEquals(listOf(stock.url), merged.mirrors)
        assertEquals(stock.sha256, merged.sha256)
        assertFalse(merged.archive)
        assertTrue(mergeOfficialFirmware(emptyList(), listOf(stock), "AE5I").single().archive)
        assertEquals(stock.url, mergeOfficialFirmware(listOf(official.copy(url = "http://example.org/dash.bin")), listOf(stock), "AE5I").single().url)
        assertEquals(2, mergeOfficialFirmware(listOf(official.copy(sha256 = "b".repeat(64))), listOf(stock), "AE5I").size)
        assertEquals(2, mergeOfficialFirmware(listOf(official.copy(sizeBytes = 129)), listOf(stock), "AE5I").size)
        assertEquals(1, mergeOfficialFirmware(listOf(official.copy(sha256 = stock.sha256, name = "renamed.bin")), listOf(stock), "AE5I").size)
        assertEquals(FirmwareVersionStatus.History, firmwareVersionStatus(stock.version, "SW.1.01.16"))
        assertEquals("SW.1.01.15", firmwareVersionIn("GEMINI_PACK_SW.1.01.15.BIN"))
    }

    @Test fun subscriptionsKeepDisabledSourcesAndMigrateLegacyUrls() {
        val url = "https://example.org/firmware.json"
        assertEquals(listOf(FirmwareSource(url, "example.org")), storedFirmwareSources("$url\n$url"))
        assertFalse(storedFirmwareSources("""[{"url":"$url","name":"Dev","enabled":false}]""").single().enabled)
        assertTrue(storedFirmwareSources(stockFeedUrl).isEmpty())
        val old = "https://zeeho-firmware.pages.dev/subscriptions"
        assertTrue(storedFirmwareSources("$old/stock.json").isEmpty())
        assertEquals(listOf(FirmwareSource(wsFeedUrl, "My WS", false, false)),
            storedFirmwareSources("""[{"url":"$old/ws.json","name":"My WS","enabled":false,"useFeedName":false}]"""))
        assertEquals(listOf(wsFeedUrl), storedFirmwareSources("$old/ws.json\n$wsFeedUrl").map { it.url })
    }

    @Test fun defaultWsSourceCanBeDeletedPermanently() {
        assertEquals(FirmwareSource(wsFeedUrl, "WS 固件"), storedFirmwareSources("").single())
        assertTrue(storedFirmwareSources("[]").isEmpty())
    }

    private class SourceFiles : PlatformFileExchange {
        override var firmwareSources = ""
        override suspend fun importJson(): String? = null
        override suspend fun exportJson(suggestedName: String, json: String) = false
    }

    @Test fun editSubscriptionPreservesOrderAndStateAtCapacityAndDropsOldFeeds() {
        val files = SourceFiles()
        val center = FirmwareCenter(files) { "ota_settings" }
        val original = List(8) { FirmwareSource("https://example.org/$it", "Feed $it", enabled = it != 2) }
        center.saveSources(original)
        val old = original[2]
        val next = "https://example.org/new"
        val feed = FirmwareFeed(old.name, emptyList())
        for (model in listOf("AE3", "AE5I")) center.recordFeed(model, old.url, feed)
        center.recordFeed("AE3", stockFeedUrl, feed)
        assertNull(center.saveSource(null, next, "Ninth"))
        for (url in listOf(stockFeedUrl, original.first().url, "http://example.org/no", "bad")) {
            assertNull(center.saveSource(old.url, url, "Invalid"))
        }
        assertEquals(original, storedFirmwareSources(files.firmwareSources))
        assertEquals(old, center.saveSource(old.url, old.url, old.name))
        assertEquals(feed, center.feeds["AE3" to old.url])
        val updated = FirmwareSource(next, "Custom", enabled = false, useFeedName = false)
        assertEquals(updated, center.saveSource(old.url, " $next ", " Custom "))
        center.recordFeed("AE3", old.url, feed)
        assertEquals(setOf("AE3" to stockFeedUrl), center.feeds.keys.toSet())
        assertEquals(original.map { if (it == old) updated else it }, FirmwareCenter(files) { "ota" }.sources)
        assertNull(center.saveSource(old.url, old.url, "Gone"))
        assertTrue(checkNotNull(center.saveSource(next, next, "")).useFeedName)
        center.recordFeed("AE5I", next, feed)
        assertEquals(old.name, storedFirmwareSources(files.firmwareSources)[2].name)
    }

    @Test fun customTabNameSurvivesPersistenceAndFeedRefresh() {
        val url = "https://example.org/ws.json"
        val files = SourceFiles()
        val center = FirmwareCenter(files) { "ota_settings" }
        center.saveSources(emptyList())
        assertEquals("example.org", center.saveSource(null, url, "")?.name)
        assertEquals("My WS", center.saveSource(url, url, "My WS")?.name)
        center.recordFeed("AE5I", url, null)
        assertEquals("My WS", storedFirmwareSources(files.firmwareSources).single().name)
        val restored = FirmwareCenter(files) { "ota" }
        val feed = FirmwareFeed("Manifest WS", emptyList())
        restored.recordFeed("AE5I", url, feed)
        assertEquals("My WS", restored.sources.single().name)
        restored.saveSources(listOf(FirmwareSource(url, "example.org")))
        restored.recordFeed("AE5I", url, feed)
        assertEquals("Manifest WS", storedFirmwareSources(files.firmwareSources).single().name)
    }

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

    @Test fun firmwareResultsAreReportedOnlyAfterExplicitChecks() = runTest {
        for ((answer, expected) in listOf(
            JsonPrimitive(true) to "DEVICE_FIRMWARE_AVAILABLE",
            JsonPrimitive(false) to "DEVICE_FIRMWARE_CURRENT",
            JsonNull to "DEVICE_FIRMWARE_UNKNOWN",
        )) {
            val results = mutableListOf<String>()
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
            }, { code -> assertFalse(check.busy); results += code })
            assertTrue(calls.isEmpty()); assertTrue(results.isEmpty())
            repeat(2) { check.check() }
            assertEquals(listOf(expected, expected), results)
            assertEquals(2, calls.count { it == "ota_check_version" })
            assertEquals("synthetic-installed", (check.metadata?.info?.get("softwareVersion") as? JsonPrimitive)?.content)
            assertEquals("synthetic-instrument.pkg", check.metadata?.instrumentPackages?.single()?.name)
            assertFalse(check.busy)
        }
    }

    @Test fun missingFirmwareVersionIsUnknownAndMetadataFailuresAreNeverCurrent() = runTest {
        for (infoFails in listOf(false, true)) {
            val results = mutableListOf<String>()
            val calls = mutableListOf<String>()
            val check = DeviceFirmwareCheck({ true }, { endpoint, _ ->
                calls += endpoint
                if (endpoint == "ota_info" && !infoFails) AppReply(ok = true, data = JsonObject(emptyMap()))
                else throw AppFailure("DEVICE_REQUEST_FAILED")
            }, results::add)
            check.check()
            assertEquals(listOf(if (infoFails) "DEVICE_FIRMWARE_FAILED" else "DEVICE_FIRMWARE_UNKNOWN"), results)
            assertFalse("ota_check_version" in calls)
            assertEquals(infoFails, check.metadata?.infoFailed)
            assertEquals(true, check.metadata?.contentFailed)
            assertFalse(check.busy)
        }
    }

    @Test fun failedVersionChecksKeepPartialMetadata() = runTest {
        for (failure in listOf(AppFailure("DEVICE_REQUEST_FAILED"), IllegalStateException("synthetic failure"))) {
            val results = mutableListOf<String>()
            val check = DeviceFirmwareCheck({ true }, { endpoint, _ ->
                when (endpoint) {
                    "ota_info" -> firmwareInfo()
                    "ota_content" -> throw AppFailure("DEVICE_REQUEST_FAILED")
                    else -> throw failure
                }
            }, results::add)
            check.check()
            assertEquals(listOf("DEVICE_REQUEST_FAILED"), results)
            assertEquals(true, check.metadata?.contentFailed)
            assertNotNull(check.metadata?.info)
            assertFalse(check.busy)
        }
    }

    @Test fun firmwareCheckRejectsConcurrentClicksButAllowsTheSameResultOnRetry() = runTest {
        val release = CompletableDeferred<Unit>(); val entered = CompletableDeferred<Unit>()
        val results = mutableListOf<String>()
        var checks = 0
        val check = DeviceFirmwareCheck({ true }, { endpoint, _ ->
            when (endpoint) {
                "ota_info" -> firmwareInfo()
                "ota_content" -> AppReply(ok = true, data = JsonArray(emptyList()))
                else -> { checks++; entered.complete(Unit); release.await(); AppReply(ok = true, data = JsonPrimitive(false)) }
            }
        }, results::add)
        val first = launch { check.check() }
        entered.await(); assertTrue(check.busy)
        check.check()
        assertEquals(1, checks); assertTrue(results.isEmpty())
        release.complete(Unit); first.join()
        assertFalse(check.busy)
        check.check()
        assertEquals(2, checks)
        assertEquals(listOf("DEVICE_FIRMWARE_CURRENT", "DEVICE_FIRMWARE_CURRENT"), results)
    }

    @Test fun lateFirmwareResponsesAndExceptionsCannotNotifyRetiredIdentityOrCancelledPage() = runTest {
        for (cancel in listOf(false, true)) for (fail in listOf(false, true)) {
            val release = CompletableDeferred<Unit>(); val entered = CompletableDeferred<Unit>()
            val results = mutableListOf<String>()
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
            }, results::add)
            val job = launch { check.check() }
            entered.await()
            if (cancel) job.cancel() else active = false
            release.complete(Unit); job.join()
            assertTrue(results.isEmpty()); assertFalse(check.busy)
        }
    }

    @Test fun staleFirmwareMetadataAndCancellationNeverBecomeFailureNotices() = runTest {
        for (failure in listOf(AppFailure("STALE_RESULT"), CancellationException("synthetic cancellation"))) {
            val results = mutableListOf<String>()
            val check = DeviceFirmwareCheck({ true }, { _, _ -> throw failure }, results::add)
            try { check.check() } catch (_: CancellationException) { }
            assertTrue(results.isEmpty()); assertNull(check.metadata); assertFalse(check.busy)
        }
    }
}
