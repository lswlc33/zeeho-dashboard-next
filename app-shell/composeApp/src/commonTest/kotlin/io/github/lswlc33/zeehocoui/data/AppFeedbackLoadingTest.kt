package io.github.lswlc33.zeehocoui.data

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic observations and commands only; no live credentials or vehicle writes. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppFeedbackLoadingTest {
    @Test fun profileReadsUseViewerAndOwnerAndAnExplicitMonth() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val initial = syntheticState().copy(selectedVehicleAccountId = syntheticB.id)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(initial)), clock, wire)
        repo.load(); repo.refreshProfile("2026-12")
        val viewerReads = setOf("user_info", "account_uid_like", "integral_total", "signin_count",
            "user_growth_level", "user_growth_equity", "user_growth_statistic", "user_growth_badge_list")
        assertEquals(viewerReads + setOf("vehicle_home", "service_recharge", "analyse"), wire.requests.map { it.endpointId }.toSet())
        assertTrue(wire.requests.filter { it.endpointId in viewerReads }.all { it.token == SYNTHETIC_TOKEN_A })
        assertTrue(wire.requests.filter { it.endpointId in setOf("vehicle_home", "service_recharge", "analyse") }.all { it.token == SYNTHETIC_TOKEN_B })
        assertEquals(mapOf("vinNo" to SYNTHETIC_VEHICLE, "month" to "2026.12"), wire.requests.single { it.endpointId == "analyse" }.query)
        assertEquals(mapOf("vinNo" to SYNTHETIC_VEHICLE), wire.requests.single { it.endpointId == "service_recharge" }.query)
        assertTrue(repo.state.value.responses.getValue("profile:analyse:2026-12").ok)
        assertFalse("analyse" in repo.state.value.responses)
        assertFalse(repo.state.value.busy)
        repo.refresh()
        assertTrue(repo.state.value.responses.getValue("profile:analyse:2026-12").ok)
    }

    @Test fun profileUsesViewerCalendarOnlyWhenCountIsMissing() = runTest {
        val clock = SyntheticPlatform()
        val wire = SyntheticTransport(clock)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())), clock, wire)
        wire.handler = { request -> when (request.endpointId) {
            "signin_count" -> AppReply(ok = true, data = buildJsonObject { put("signStatus", 1) })
            "signin_info" -> AppReply(ok = true, data = buildJsonObject { put("signCount", 12) })
            else -> wire.reply(request)
        } }
        repo.load()
        repo.refreshProfile("2026-12")
        val detail = wire.requests.single { it.endpointId == "signin_info" }
        assertEquals(SYNTHETIC_TOKEN_A, detail.token)
        assertEquals("2026-12", detail.query["month"])
        assertEquals("12", repo.state.value.profileSignDays())
        wire.handler = { AppReply(code = "TIMEOUT") }
        repo.refreshProfile("2026-12")
        assertEquals("12", repo.state.value.profileSignDays())
        wire.handler = { AppReply(auth = true) }
        repo.refreshProfile("2026-12")
        assertEquals("—", repo.state.value.profileSignDays())
    }

    @Test fun transientProfileFailureRetainsAcceptedSummaryAndSuccessfulRetryReplacesIt() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        var phase = 0
        wire.handler = { request -> if (request.endpointId == "integral_total") {
            if (phase == 1) AppReply(code = "TIMEOUT")
            else wire.reply(request).copy(data = buildJsonObject { put("total", if (phase == 0) 12 else 34) })
        } else wire.reply(request) }
        repo.load(); repo.refreshProfile("2026-12")
        val accepted = repo.state.value.responses.getValue("profile:integral_total")
        assertTrue(accepted.ok)
        phase = 1; repo.refreshProfile("2026-12")
        assertSame(accepted, repo.state.value.responses["profile:integral_total"])
        phase = 2; repo.refreshProfile("2026-12")
        assertEquals(JsonPrimitive(34), repo.state.value.responses.getValue("profile:integral_total").obj()["total"])
    }

    @Test fun firstProfileFailureRemainsUnknownInsteadOfManufacturingSuccess() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        wire.handler = { request -> if (request.endpointId == "integral_total") AppReply(code = "TIMEOUT") else wire.reply(request) }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        repo.load(); repo.refreshProfile("2026-12")
        val failed = repo.state.value.responses.getValue("profile:integral_total")
        assertFalse(failed.ok); assertNull(failed.data)
    }

    @Test fun slowProfileMetricDoesNotDelayOtherCardsOrBlockHome() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val release = CompletableDeferred<Unit>()
        wire.handler = { request -> if (request.endpointId == "signin_count") release.await(); wire.reply(request) }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        repo.load()
        val work = launch { repo.refreshProfile("2026-12") }; runCurrent()
        assertNotNull(repo.state.value.responses["profile:service_recharge"])
        assertNotNull(repo.state.value.responses["profile:analyse:2026-12"])
        assertNull(repo.state.value.responses["profile:signin_count"])
        assertFalse(repo.state.value.busy)
        release.complete(Unit); work.join()
        assertNotNull(repo.state.value.responses["profile:signin_count"])
    }

    @Test fun lateProfileReplyCannotReachChangedAccount() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        wire.handler = { request -> if (request.endpointId == "signin_count") { entered.complete(Unit); release.await() }; wire.reply(request) }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())), clock, wire)
        repo.load(); val work = async { runCatching { repo.refreshProfile("2026-12") } }; entered.await()
        repo.selectAccount(syntheticB.id); release.complete(Unit); work.await()
        assertTrue(repo.state.value.responses.keys.none { it.startsWith("profile:") })
        assertEquals(syntheticB.id, repo.state.value.currentAccountId)
    }

    @Test fun controlClickVerifiesOnlySelectedOwnerAndNeverSendsBeforeConfirmation() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        repo.load()
        val ticket = repo.prepareControlForUser("seat")
        assertEquals(listOf("vehicle_list"), wire.requests.map { it.endpointId })
        assertEquals(syntheticA.id, ticket.ownerAccountId)
        assertEquals("PREPARED", repo.state.value.control?.phase)
        assertTrue(wire.requests.none { AppEndpoints.all[it.endpointId]?.write == true })
    }

    @Test fun verifiedControlDoesNotWaitForSlowBackgroundDetails() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        repo.load(); repo.refresh()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        wire.handler = { request -> if (request.endpointId == "user_info") { entered.complete(Unit); release.await() }; wire.reply(request) }
        val background = launch { repo.refresh() }; entered.await()
        // Repository busy clears with core data; the initial page task still covers secondary reads.
        assertTrue(background.isActive)
        val before = wire.requests.size
        assertNotNull(repo.prepareControlForUser("seat"))
        assertEquals(before, wire.requests.size)
        release.complete(Unit); background.join()
    }

    @Test fun missingSelectedMembershipStillRejectsControl() = runTest {
        val clock = SyntheticPlatform(); val wire = SyntheticTransport(clock)
        wire.handler = { request -> if (request.endpointId == "vehicle_list") AppReply(true, "10000", data = JsonArray(emptyList()), http = 200) else wire.reply(request) }
        val repo = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(false))), clock, wire)
        repo.load()
        assertEquals("VEHICLE_VERIFICATION_REQUIRED", assertFailsWith<AppFailure> { repo.prepareControlForUser("seat") }.code)
        assertNull(repo.state.value.control)
        assertTrue(wire.requests.all { it.endpointId == "vehicle_list" })
    }
}
