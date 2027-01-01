package io.github.lswlc33.zeehocoui.surfaces

import io.github.lswlc33.zeehocoui.data.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class SystemSurfacesControllerTest {
    @Test fun lockedStorageDoesNotPreventLiveSamplingOrWriteTheGarage() = runTest {
        val clock = SyntheticPlatform()
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState()))
        val transport = SyntheticTransport(clock)
        val repository = AppRepository(store, clock, transport)
        repository.load(); repository.refresh()
        val writes = store.writes
        store.failRead = true; store.failWrite = true
        transport.requests.clear(); clock.now += 60_000
        assertEquals(clock.now, repository.refreshBackground())
        assertEquals(listOf("battery_info", "vehicle_home"), transport.requests.map { it.endpointId }.sorted())
        assertEquals(writes, store.writes)
        assertEquals(clock.now, repository.state.value.status?.observedAt)
        val sample = clock.now
        clock.now += 60_000
        transport.handler = { transport.reply(it).copy(data = buildJsonObject { put("chargeState", "unknown") }) }
        assertEquals("READ_FAILED", assertFailsWith<AppFailure> { repository.refreshBackground() }.code)
        assertEquals(sample, repository.state.value.status?.observedAt)
    }

    @Test fun backgroundTickUpdatesHeartbeatOnlyOnceAndOnlyOnSuccess() = runTest {
        val f = SyntheticSurfaceRepo(); val controller = f.ready()
        f.host.configuration = JsonObject(f.host.configuration + ("keepAliveMode" to JsonPrimitive("always")))
        assertTrue(controller.setKeepAliveMode("always").ok)
        fun tick(id: String) = JsonObject(Json.parseToJsonElement(f.command("background_refresh", id, false)).jsonObject +
            ("epoch" to f.host.owner!!.getValue("scopeID"))).toString()
        f.clock.now += 60_000
        val first = tick("one")
        f.host.action = first
        assertNotNull(controller.consumePendingAction())
        val last = f.clock.now
        assertEquals(last, controller.state.value.lastBackgroundSampleAt)
        f.host.action = first
        assertNull(controller.consumePendingAction())
        f.clock.now += 60_000
        f.transport.handler = { f.transport.reply(it).copy(ok = false) }
        f.host.action = tick("two")
        assertNull(controller.consumePendingAction())
        assertTrue(controller.state.value.backgroundSampleFailed)
        assertEquals(last, controller.state.value.lastBackgroundSampleAt)
        f.transport.handler = null
        f.host.action = tick("three")
        assertNotNull(controller.consumePendingAction())
        assertFalse(controller.state.value.backgroundSampleFailed)
        assertEquals(f.clock.now, controller.state.value.lastBackgroundSampleAt)
    }

    @Test fun unloadedAccountsNeverRevokeOrPublish() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.controller()
        assertFalse(c.synchronize().ok);assertTrue(f.host.payloads.isEmpty());assertFalse(c.state.value.loaded)
    }
    @Test fun firstAttachmentStaysDisabledAndNeverExportsCredentials() = runTest {
        val f=SyntheticSurfaceRepo();f.repository.load();val c=f.controller()
        assertTrue(c.synchronize().ok);assertFalse(c.state.value.enabled)
        // 2026-12-13 起首次接管由 clear 撤销旧所有权并清 Keychain 凭据（原生 clear 内含 revoke），
        // 不再单独发 revokeCredential；冷启动保留同户配置的需求见 sameOwnerRestartPreservesPresentationAndIndependentRefresh。
        assertTrue(f.host.payloads.any { it["clear"]!=null })
        assertTrue(f.host.payloads.none { it["revokeCredential"]!=null })
        assertTrue(f.host.payloads.none { it["credential"]!=null })
        assertTrue(f.host.payloads.none { it["configuration"]!=null })
    }
    @Test fun defaultWidgetSyncRespectsHiddenStatsAndIndependentRefreshOptOut() = runTest {
        val f = SyntheticSurfaceRepo()
        f.repository.load()
        val controller = SystemSurfacesController(f.repository, f.host, f.appPlatform, AppProtocolCredentials("synthetic_app", "synthetic_secret", "synthetic_h5", "synthetic_h5_secret"), syncWidgetsByDefault = true)
        assertTrue(controller.synchronize().ok)
        assertNull(f.host.owner)
        f.repository.refresh()
        assertTrue(controller.synchronize().ok)
        assertTrue(controller.state.value.enabled)
        assertNotNull(f.host.owner)
        val design = SystemSurfaceDesign(mediumStyle = "line", tripKm = 32, reserveKm = 10,
            showArt = false, lockPrivacy = true, autoCompact = false, accent = "mint")
        assertNull(SystemSurfaceDesign().targetKm)
        assertEquals(42, design.targetKm)
        assertTrue(controller.setPresentation(true, false, true, true, 1, listOf("soc"), true, design = design).ok)
        assertTrue(f.host.payloads.any { it["credential"] != null && it["credentialApproved"]?.jsonPrimitive?.boolean == true })
        assertTrue(controller.setBackgroundRefresh(false).ok)
        f.host.payloads.clear()
        val restarted = SystemSurfacesController(f.repository, f.host, f.appPlatform, AppProtocolCredentials("synthetic_app", "synthetic_secret", "synthetic_h5", "synthetic_h5_secret"), syncWidgetsByDefault = true)
        assertTrue(restarted.synchronize().ok)
        assertTrue(restarted.state.value.statsHidden)
        assertEquals(design, restarted.state.value.design)
        assertFalse(restarted.state.value.backgroundRefresh)
        assertEquals(listOf("soc"), restarted.state.value.stats)
        assertFalse(restarted.state.value.liveCharging)
        assertTrue(f.host.payloads.none { it["credential"] != null })
    }
    @Test fun gaugeEventsAreOptInFreshOwnerBoundAndNeverRepublishTheVehicle() = runTest {
        val f = SyntheticSurfaceRepo()
        val controller = f.ready()
        val identity = f.repository.captureFeatureIdentity()
        val time = f.appPlatform.nowMillis()
        f.host.payloads.clear()
        controller.publishGauge(identity, "session", "ble", 24.5, time)
        assertTrue(f.host.payloads.isEmpty())
        assertTrue(controller.setPresentation(true, true, true, true, -1, emptyList(), false,
            design = SystemSurfaceDesign(liveGauge = true)).ok)
        f.host.payloads.clear()
        controller.publishGauge(identity, "session", "gps", 23.0, time - 10_000)
        controller.publishGauge(identity, "session", "ble", 24.5, time)
        val sample = f.host.payloads.single()
        assertEquals(setOf("ownerID", "gaugeSession", "gauge"), sample.keys)
        assertEquals(24.5, sample.getValue("gauge").jsonObject.getValue("speedKph").jsonPrimitive.double)
        controller.stopGauge(identity, "session")
        assertEquals(setOf("ownerID", "gaugeSession"), f.host.payloads.last().keys)
        f.repository.selectAccount(syntheticB.id)
        controller.publishGauge(identity, "session", "ble", 12.0, time)
        assertEquals(2, f.host.payloads.size)
    }
    @Test fun sameOwnerRestartPreservesPresentationAndIndependentRefresh() = runTest {
        val f=SyntheticSurfaceRepo();val first=f.ready()
        assertTrue(first.setPresentation(true,true,false,false,1,listOf("soc","voltage"),true).ok)
        assertTrue(first.setBackgroundRefresh(true,true).ok)
        val previousOwner=f.host.owner;f.host.payloads.clear()
        val second=f.controller();assertTrue(second.synchronize().ok)
        assertEquals(previousOwner,f.host.owner);assertTrue(second.state.value.enabled)
        assertTrue(second.state.value.liveVehicle);assertTrue(second.state.value.liveCharging)
        assertFalse(second.state.value.showName);assertFalse(second.state.value.showTime)
        assertEquals(1,second.state.value.darkMode);assertTrue(second.state.value.statsHidden)
        assertEquals(listOf("soc","voltage"),second.state.value.stats)
        // 同户重启保留独立刷新状态；默认同步会在当前凭据可用时重放授权。
        assertTrue(second.state.value.backgroundRefresh)
        assertTrue(f.host.payloads.none { it["clear"]!=null || it["credential"]!=null })
    }
    @Test fun mediumAndLargeStatsPersistSeparately() = runTest {
        val f=SyntheticSurfaceRepo();val first=f.ready()
        assertTrue(first.setPresentation(true,true,true,true,-1,
            listOf("soc","voltage","power","current","range","total"),false,
            mediumStats=listOf("integral","unread")).ok)
        // 改大号不能覆盖已经设好的中号两格。
        assertTrue(first.setPresentation(true,true,true,true,-1,
            listOf("range","soc","voltage","current","power","total"),false,
            mediumStats=first.state.value.mediumStats).ok)
        assertEquals(listOf("integral","unread"),first.state.value.mediumStats)
        val second=f.controller();assertTrue(second.synchronize().ok)
        assertEquals(listOf("range","soc","voltage","current","power","total"),second.state.value.stats)
        assertEquals(listOf("integral","unread"),second.state.value.mediumStats)
    }
    @Test fun changedOwnerDoesNotAdoptPriorSharing() = runTest {
        val f=SyntheticSurfaceRepo();f.ready();f.repository.selectAccount(syntheticB.id)
        val next=f.controller();assertTrue(next.synchronize().ok)
        assertFalse(next.state.value.enabled);assertNull(f.host.owner)
    }
    @Test fun foreignOwnerIsClearedBeforeCredentialOnlyCleanupCanFail() = runTest {
        val f=SyntheticSurfaceRepo();f.ready();f.repository.selectAccount(syntheticB.id)
        f.host.failRevoke=true;f.host.payloads.clear()
        val next=f.controller();assertTrue(next.synchronize().ok)
        assertNull(f.host.owner);assertFalse(next.state.value.enabled)
        assertTrue(f.host.payloads.any { it["clear"]!=null })
        assertTrue(f.host.payloads.none { it["revokeCredential"]!=null })
    }
    @Test fun independentRefreshNeedsSeparateExplicitApproval() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready();f.host.payloads.clear()
        assertFalse(c.setBackgroundRefresh(true).ok)
        assertTrue(f.host.payloads.none { it["credential"]!=null })
        assertTrue(c.setBackgroundRefresh(true,true).ok)
        assertTrue(c.state.value.backgroundRefresh)
        val approved=f.host.payloads.single { it["credential"]!=null }
        assertEquals(true,approved.getValue("credentialApproved").jsonPrimitive.boolean)
        f.host.payloads.clear();assertTrue(c.synchronize().ok)
        assertTrue(f.host.payloads.none { it["credential"]!=null })
    }
    @Test fun staleSharingConsentCannotAuthorizeAnotherAccount() = runTest {
        val f=SyntheticSurfaceRepo();f.repository.load();val c=f.controller()
        val old=f.repository.state.value;f.repository.selectAccount(syntheticB.id)
        val result=c.setEnabled(true,old.accountEpoch,old.vehicleEpoch)
        assertFalse(result.ok);assertEquals("STALE_RESULT",result.code);assertTrue(f.host.payloads.isEmpty())
    }
    @Test fun staleCredentialConsentCannotExportAnotherAccountToken() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready();val old=f.repository.state.value
        f.repository.selectAccount(syntheticB.id);f.host.payloads.clear()
        val result=c.setBackgroundRefresh(true,true,old.accountEpoch,old.vehicleEpoch)
        assertEquals("STALE_RESULT",result.code);assertTrue(f.host.payloads.isEmpty())
    }
    @Test fun failedNativeClearDoesNotClaimDisabled() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready();f.host.failClear=true
        val result=c.setEnabled(false)
        assertFalse(result.ok);assertEquals("clear_failed",result.code);assertTrue(c.state.value.enabled)
    }
    @Test fun failedCredentialCleanupDoesNotFinishBootstrap() = runTest {
        // 首次接管的凭据清理失败必须让整次事务失败且不宣告可用；宿主机恢复后重试成功。
        val f=SyntheticSurfaceRepo();f.repository.load();f.host.failClear=true
        val c=f.controller();val first=c.synchronize()
        assertFalse(first.ok);assertEquals("clear_failed",first.code)
        assertEquals("clear_failed",c.state.value.errorCode);assertFalse(c.state.value.enabled)
        assertTrue(f.host.payloads.none { it["configuration"]!=null || it["credential"]!=null })
        f.host.failClear=false;assertTrue(c.synchronize().ok);assertFalse(c.state.value.enabled)
    }
    @Test fun chargeLinkIsReadOnlySingleUseAndCannotFollowAnAccountSwitch() = runTest {
        val f = SyntheticSurfaceRepo()
        val c = f.ready()
        val sent = f.transport.requests.size
        fun link(id: String) = f.command("charge_history", id, requiresConfirmation = false)
        f.host.action = link("first")
        val request = assertNotNull(c.consumePendingAction())
        assertEquals(request, c.pendingChargeHistory.value)
        assertTrue(c.takeChargeHistory(request))
        assertFalse(c.takeChargeHistory(request))
        assertNull(c.pendingControl.value)
        f.host.action = f.command("horn", requiresConfirmation = false)
        assertNull(c.consumePendingAction())
        assertNull(c.pendingControl.value)
        assertEquals(sent, f.transport.requests.size)
        f.host.action = link("second")
        val stale = assertNotNull(c.consumePendingAction())
        f.repository.selectAccount(syntheticB.id)
        assertFalse(c.takeChargeHistory(stale))
    }
    @Test fun mailboxControlOnlyPreparesOneUseConfirmationTicket() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready();val sent=f.transport.requests.size
        f.host.action=f.command("horn")
        assertNotNull(c.consumePendingAction());assertNotNull(c.pendingControl.value)
        assertEquals("horn",c.pendingControl.value?.action);assertEquals(sent,f.transport.requests.size)
        assertNull(c.consumePendingAction());c.dismissPendingControl();assertNull(c.pendingControl.value)
    }
    @Test fun unsupportedMailboxCommandHasVisibleFailureAndNoRequest() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready();val sent=f.transport.requests.size
        f.host.action=f.command("unlock")
        assertNull(c.consumePendingAction());assertEquals("SURFACE_ACTION_UNSUPPORTED",c.state.value.errorCode)
        assertEquals(sent,f.transport.requests.size);assertNull(c.pendingControl.value)
    }
    @Test fun mailboxFromAnotherOwnerNeverPreparesControl() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready()
        val wrong=Json.parseToJsonElement(f.command("horn")).jsonObject
        f.host.action=JsonObject(wrong.toMutableMap().apply { put("ownerID",JsonPrimitive("synthetic_foreign_owner")) }).toString()
        assertNull(c.consumePendingAction());assertNull(c.pendingControl.value)
    }
    @Test fun alreadyRunningHostPollsMailboxWithoutRepositoryChanges() = runTest {
        val f=SyntheticSurfaceRepo();val c=f.ready()
        c.start(backgroundScope);runCurrent()
        f.host.action=f.command("unlock")
        advanceTimeBy(901);runCurrent()
        assertEquals("SURFACE_ACTION_UNSUPPORTED",c.state.value.errorCode)
        c.stop()
    }
    @Test fun removingLastAccountRevokesKeepAliveButOffNeedsNoOwner() = runTest {
        val f = SyntheticSurfaceRepo(); val controller = f.ready()
        controller.start(backgroundScope); runCurrent()
        f.host.configuration = JsonObject(f.host.configuration + ("keepAliveMode" to JsonPrimitive("always")))
        assertTrue(controller.setKeepAliveMode("always").ok)
        assertEquals("always", controller.state.value.keepAliveMode)
        val start = f.host.payloads.last()
        assertEquals(Json.parseToJsonElement(f.command("refresh")).jsonObject["ownerID"], start["ownerID"])
        assertEquals("always", start.getValue("keepAliveMode").jsonPrimitive.content)
        f.host.payloads.clear()
        f.repository.removeAccount(syntheticB.id)
        f.repository.removeAccount(syntheticA.id)
        runCurrent()
        assertTrue(f.host.payloads.any { it["clear"] == JsonPrimitive(true) })
        assertNull(f.host.owner)
        assertFalse(controller.state.value.enabled)
        assertEquals("off", controller.state.value.keepAliveMode)
        f.host.payloads.clear()
        assertFalse(controller.setKeepAliveMode("charging").ok)
        assertTrue(controller.setKeepAliveMode("off").ok)
        assertEquals(buildJsonObject { put("keepAliveMode", "off") }, f.host.payloads.single())
        controller.stop()
    }

    @Test fun stalePresentationAndKeepAliveSelectionsNeverReachAnotherAccount() = runTest {
        val f = SyntheticSurfaceRepo(); val controller = f.ready()
        val old = f.repository.state.value
        f.repository.selectAccount(syntheticB.id); f.host.payloads.clear()
        assertEquals("STALE_RESULT", controller.setKeepAliveMode("always", old.accountEpoch, old.vehicleEpoch).code)
        assertEquals("STALE_RESULT", controller.setPresentation(true, false, true, true, -1, emptyList(), false,
            expectedAccountEpoch = old.accountEpoch, expectedVehicleEpoch = old.vehicleEpoch).code)
        assertTrue(f.host.payloads.isEmpty())
    }

    @Test fun runtimeReadbackAcceptsOnlyTheCurrentOwnerAndGenerationWithoutPublishing() = runTest {
        val f = SyntheticSurfaceRepo(); f.repository.load(); f.repository.refresh()
        var generation = 8L
        var nativeSampleAt: Long? = null
        var outcome = "queued"
        var switchDuringRead = false
        val host = object : PlatformSystemSurfaces by f.host {
            override suspend fun synchronize(payload: String): String {
                val reply = Json.parseToJsonElement(f.host.synchronize(payload)).jsonObject
                if (switchDuringRead) f.repository.selectAccount(syntheticB.id)
                return buildJsonObject {
                    reply.forEach { (key, value) -> put(key, value) }
                    put("runtime", buildJsonObject {
                        put("liveActivityGeneration", generation)
                        nativeSampleAt?.let { put("backgroundSampleAt", it) }
                        put("liveActivityOutcome", outcome)
                        put("liveActivityAuthorized", true); put("appGroupAvailable", true)
                        put("keepAliveMode", "always"); put("keepAliveStatus", "system_error")
                        put("keepAliveError", "synthetic_location_error")
                    })
                }.toString()
            }
        }
        val controller = SystemSurfacesController(f.repository, host, f.appPlatform)
        assertTrue(controller.setEnabled(true).ok)
        assertEquals("queued", controller.state.value.liveActivityOutcome)
        f.host.payloads.clear()
        val owner = assertNotNull(f.host.owner)
        f.host.owner = JsonObject(owner + ("scopeID" to JsonPrimitive("synthetic_other_scope")))
        outcome = "started"; controller.readRuntime()
        assertEquals("queued", controller.state.value.liveActivityOutcome)
        f.host.owner = owner
        generation = 7L; controller.readRuntime()
        assertEquals("queued", controller.state.value.liveActivityOutcome)
        generation = 8L; outcome = "request_failed"; controller.readRuntime()
        assertEquals("request_failed", controller.state.value.liveActivityOutcome)
        assertEquals("synthetic_location_error", controller.state.value.keepAliveError)
        outcome = "queued"; controller.readRuntime()
        assertEquals("request_failed", controller.state.value.liveActivityOutcome)
        generation = 9L; nativeSampleAt = f.clock.now; outcome = "request_failed"
        controller.readRuntime()
        assertEquals(9L, controller.state.value.liveActivityGeneration)
        assertEquals(nativeSampleAt, controller.state.value.lastBackgroundSampleAt)
        switchDuringRead = true; outcome = "updated"; controller.readRuntime()
        assertEquals("request_failed", controller.state.value.liveActivityOutcome)
        assertEquals("", controller.state.value.errorCode)
        assertEquals(List(6) { buildJsonObject { put("readOnly", true) } }, f.host.payloads)
        controller.readRuntime()
        assertEquals(6, f.host.payloads.size)
    }

    @Test fun dailyAndChargingStatsRemainFourIndependentGroups() = runTest {
        val f = SyntheticSurfaceRepo(); val first = f.ready()
        val dailyLarge = listOf("soc", "voltage", "power", "current", "range", "total")
        val dailyMedium = listOf("integral", "unread")
        val chargingLarge = listOf("chargeState", "fullAt", "charged", "voltage", "current", "power")
        val chargingMedium = listOf("charged", "soc")
        assertTrue(first.setPresentation(
            true, true, true, true, -1, dailyLarge, false,
            chargingStats = chargingLarge,
            mediumStats = dailyMedium,
            mediumChargingStats = chargingMedium,
        ).ok)
        assertEquals(dailyLarge, first.state.value.stats)
        assertEquals(dailyMedium, first.state.value.mediumStats)
        assertEquals(chargingLarge, first.state.value.chargingStats)
        assertEquals(chargingMedium, first.state.value.mediumChargingStats)

        // Updating the default large group must preserve both charging groups.
        val updatedDailyLarge = listOf("range", "soc", "voltage", "current", "power", "total")
        assertTrue(first.setPresentation(
            true, true, true, true, -1, updatedDailyLarge, false,
        ).ok)
        assertEquals(updatedDailyLarge, first.state.value.stats)
        assertEquals(dailyMedium, first.state.value.mediumStats)
        assertEquals(chargingLarge, first.state.value.chargingStats)
        assertEquals(chargingMedium, first.state.value.mediumChargingStats)

        // Updating the charging medium group must preserve the default groups.
        val updatedChargingMedium = listOf("soc", "charged")
        assertTrue(first.setPresentation(
            true, true, true, true, -1, updatedDailyLarge, false,
            mediumChargingStats = updatedChargingMedium,
        ).ok)
        assertEquals(updatedDailyLarge, first.state.value.stats)
        assertEquals(dailyMedium, first.state.value.mediumStats)
        assertEquals(chargingLarge, first.state.value.chargingStats)
        assertEquals(updatedChargingMedium, first.state.value.mediumChargingStats)

        val second = f.controller(); assertTrue(second.synchronize().ok)
        assertEquals(updatedDailyLarge, second.state.value.stats)
        assertEquals(dailyMedium, second.state.value.mediumStats)
        assertEquals(chargingLarge, second.state.value.chargingStats)
        assertEquals(updatedChargingMedium, second.state.value.mediumChargingStats)
    }
}
