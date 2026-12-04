package io.github.lswlc33.zeehocoui.data

import io.github.lswlc33.zeehocoui.vehicle.settings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Repository-boundary checks use only synthetic accounts and vehicle memberships. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppVehicleSettingsPortTest {
    private class Fixture(scope: CoroutineScope, twoAccounts: Boolean = true, shared: Boolean = false, model: String = "AE3", homeModel: String? = null, wrongHomeVin: Boolean = false) {
        val platform = SyntheticPlatform()
        val store = SyntheticStore(AppSnapshotCodec.encode(syntheticState(twoAccounts)))
        val wire = SyntheticTransport(platform)
        val repo = AppRepository(store, platform, wire)
        val opened = mutableListOf<String>()
        val port = repo.vehicleSettingsPort(scope) { opened += it }
        val info = buildJsonObject {
            put("maximumSpeed", 0); put("maximumSpeedLimit", 10); put("powerMode", 0)
            put("cruiseControlHold", 0); put("lowPower", 20)
            put("soundEffectSetting", buildJsonObject { put("soundSize", 20) })
            put("withdrawalStartTime", "07:00:00"); put("withdrawalEndTime", "21:00:00")
        }
        init {
            wire.handler = { request -> when (request.endpointId) {
                "vehicle_list" -> wire.reply(request).copy(data = buildJsonArray { add(buildJsonObject {
                    put("vinNo", SYNTHETIC_VEHICLE); put("vehicleName", "Synthetic vehicle")
                    if (model.isNotEmpty()) put("model", model)
                    if (shared) put("sharedFlag", 1)
                }) })
                "vehicle_set_info" -> wire.reply(request).copy(data = info)
                "vehicle_home" -> if (homeModel == null) wire.reply(request) else wire.reply(request).copy(data = buildJsonObject {
                    put("vinNo", if (wrongHomeVin) "SYNTHETIC_WRONG_VEHICLE" else SYNTHETIC_VEHICLE)
                    put("vehicleType", homeModel)
                })
                else -> wire.reply(request)
            } }
        }
        fun property(value: String = "1"): JsonObject = CouiVehicleSettingActions.requests(
            CouiVehicleSettingCatalog.settings.first { it.key == "cruiseControlHold" }, value,
            SYNTHETIC_VEHICLE, info).single().body
    }

    private suspend fun TestScope.verified(twoAccounts: Boolean = true, shared: Boolean = false, model: String = "AE3", homeModel: String? = null, wrongHomeVin: Boolean = false): Fixture {
        val fixture = Fixture(backgroundScope, twoAccounts, shared, model, homeModel, wrongHomeVin)
        fixture.repo.load(); fixture.repo.refresh(); runCurrent()
        fixture.wire.requests.clear()
        return fixture
    }

    @Test fun creationAndLoadOnlyProjectLocalStateAndEmptyPreviewCannotWrite() = runTest {
        val platform = SyntheticPlatform(); val wire = SyntheticTransport(platform); val store = SyntheticStore()
        val repo = AppRepository(store, platform, wire)
        val port = repo.vehicleSettingsPort(backgroundScope) {}
        assertFalse(port.state.value.accountsLoaded); assertFalse(port.state.value.preview)
        repo.load(); runCurrent()
        assertTrue(port.state.value.accountsLoaded); assertTrue(port.state.value.preview)
        assertTrue(port.state.value.noVehicleConfirmed); assertEquals("", port.state.value.model)
        assertFalse(port.state.value.demo); assertNull(port.captureReceipt(port.state.value.identity))
        val accountFixture = verified(twoAccounts = false)
        assertFalse(accountFixture.port.state.value.preview); assertFalse(accountFixture.port.state.value.noVehicleConfirmed)
        assertEquals("NO_ACCOUNT", assertFailsWith<AppFailure> {
            port.call("vehicle_set_info", port.state.value.identity, null)
        }.code)
        assertTrue(wire.requests.isEmpty()); assertEquals(0, store.writes)
    }

    @Test fun cachedMembershipIsNotVerificationAndModelComesOnlyFromConfirmedRawModel() = runTest {
        val f = Fixture(backgroundScope, model = "AE3")
        f.repo.load(); runCurrent()
        assertFalse(f.port.state.value.preview); assertEquals("", f.port.state.value.model)
        assertNull(f.port.captureReceipt(f.port.state.value.identity)); assertTrue(f.wire.requests.isEmpty())
        f.repo.refresh(); runCurrent()
        assertEquals("AE3", f.port.state.value.model); assertNotNull(f.port.captureReceipt(f.port.state.value.identity))
        val unknown = verified(twoAccounts = false, model = "")
        assertEquals("", unknown.port.state.value.model)
        val homeEvidence = verified(twoAccounts = false, model = "", homeModel = "AE7")
        assertEquals("AE7", homeEvidence.port.state.value.model)
        val mismatchedHome = verified(twoAccounts = false, model = "AE4 MY25", homeModel = "AE7", wrongHomeVin = true)
        assertEquals("AE4 MY25", mismatchedHome.port.state.value.model)
        val nameIsNotModel = Fixture(backgroundScope, twoAccounts = false, model = "")
        nameIsNotModel.repo.load(); nameIsNotModel.repo.refresh(); runCurrent()
        assertEquals("", nameIsNotModel.port.state.value.model)
        val shared = verified(twoAccounts = false, shared = true)
        assertTrue(shared.port.state.value.shared); assertNotNull(shared.port.captureReceipt(shared.port.state.value.identity))
    }

    @Test fun ordinarySharedCloudWriteUsesVerifiedMembershipOwnerAndRequiresReceipt() = runTest {
        val f = verified(shared = true)
        f.repo.selectVehicle(syntheticB.id, SYNTHETIC_VEHICLE); runCurrent()
        val identity = f.port.state.value.identity
        assertTrue(f.port.state.value.shared)
        assertEquals(syntheticA.id, identity.accountId); assertEquals(syntheticB.id, identity.ownerId)
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        assertTrue(f.port.validReceipt(identity, receipt))
        f.port.call("vehicle_set_info", identity, null)
        f.wire.requests.clear()
        assertTrue(f.port.call("set_property", identity, receipt, body = f.property()).ok)
        assertEquals(SYNTHETIC_TOKEN_B, f.wire.requests.single().token)
        assertEquals("CONFIRMATION_REQUIRED", assertFailsWith<AppFailure> {
            f.port.call("set_property", identity, null, body = f.property())
        }.code)
        assertEquals(1, f.wire.requests.size)
    }

    @Test fun productionOwnerOnlySpeedRejectsSharedRoleDespiteValidReadbackAndCapability() = runTest {
        val speed = CouiVehicleSettingCatalog.settings.first { it.bodyKind == "speed:eco" }
        for (shared in listOf(false, true)) {
            val f = verified(twoAccounts = false, shared = shared, model = "AE3")
            val identity = f.port.state.value.identity
            val receipt = assertNotNull(f.port.captureReceipt(identity))
            val info = JsonObject(f.info + ("ecoMaxSpeed" to JsonPrimitive(60)))
            f.wire.handler = { request -> when (request.endpointId) {
                "vehicle_set_info" -> f.wire.reply(request).copy(data = info)
                "vehicle_set_items" -> f.wire.reply(request).copy(data = buildJsonArray {
                    add(buildJsonObject { put("functionCode", "CUSTOMIZE_MAX_SPEED"); put("isSupport", true); put("isSupportSetting", true) })
                })
                else -> f.wire.reply(request)
            } }
            f.port.call("vehicle_set_info", identity, null)
            f.port.call("vehicle_set_items", identity, null)
            f.wire.requests.clear()
            val request = CouiVehicleSettingActions.requests(speed, "65", SYNTHETIC_VEHICLE, info).single()
            if (shared) {
                assertEquals("SETTING_BODY_INVALID", assertFailsWith<AppFailure> {
                    f.port.call(request.endpoint, identity, receipt, body = request.body)
                }.code)
                assertTrue(f.wire.requests.isEmpty())
            } else {
                assertTrue(f.port.call(request.endpoint, identity, receipt, body = request.body).ok)
                assertEquals(1, f.wire.requests.size)
            }
        }
    }

    @Test fun trustedHomeModelAndWrongVinUseTheSameWriteGateAsPortState() = runTest {
        val f = verified(twoAccounts = false, model = "", homeModel = "AE7")
        val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        val spec = CouiVehicleSettingCatalog.settings.first { it.rowKey == "dualPower" }
        val body = CouiVehicleSettingActions.requests(spec, "1", SYNTHETIC_VEHICLE, f.info).single().body
        assertTrue(f.port.call("set_property", identity, receipt, body = body).ok)
        val wrong = verified(twoAccounts = false, model = "", homeModel = "AE7", wrongHomeVin = true)
        val wrongIdentity = wrong.port.state.value.identity
        val wrongReceipt = assertNotNull(wrong.port.captureReceipt(wrongIdentity))
        assertEquals("", wrong.port.state.value.model)
        assertEquals("SETTING_BODY_INVALID", assertFailsWith<AppFailure> {
            wrong.port.call("set_property", wrongIdentity, wrongReceipt, body = body)
        }.code)
        assertTrue(wrong.wire.requests.isEmpty())
    }

    @Test fun settingsQueriesAreCanonicalAndUseSelectedOwnerCredentials() = runTest {
        val f = verified()
        f.repo.selectVehicle(syntheticB.id, SYNTHETIC_VEHICLE); runCurrent()
        val identity = f.port.state.value.identity
        assertEquals(syntheticA.id, identity.accountId); assertEquals(syntheticB.id, identity.ownerId)
        f.port.call("vehicle_set_items", identity, null)
        f.port.call("charge_power_options", identity, null, mapOf("flag" to "0"))
        assertEquals(listOf(SYNTHETIC_TOKEN_B, SYNTHETIC_TOKEN_B), f.wire.requests.map { it.token })
        assertEquals("/v1.0/app/cfmotoserverapp/vehicleSet/items", f.wire.requests[0].path)
        assertEquals(mapOf("homepageInvoke" to "1", "vinNo" to SYNTHETIC_VEHICLE), f.wire.requests[0].query)
        assertEquals("/v1.0/app/cfmotoserverapp/vehicleSet/chargePower/options", f.wire.requests[1].path)
        assertEquals(mapOf("flag" to "0", "vinNo" to SYNTHETIC_VEHICLE), f.wire.requests[1].query)
        for (values in listOf(mapOf("vinNo" to "SYNTHETIC_OTHER_VEHICLE"), mapOf("flag" to "1"))) {
            assertEquals("SETTING_REQUEST_INVALID", assertFailsWith<AppFailure> {
                f.port.call("charge_power_options", identity, null, values)
            }.code)
        }
        assertEquals(2, f.wire.requests.size)
    }

    @Test fun receiptsRejectForgeryCrossRepositoryExpiryAndClockRewind() = runTest {
        val f = verified(); val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        assertTrue(f.port.validReceipt(identity, receipt))
        assertEquals("VehicleSettingsReceipt(redacted)", receipt.toString())
        assertFalse(f.port.validReceipt(identity, object : VehicleSettingsReceipt {}))
        val other = verified()
        assertFalse(other.port.validReceipt(other.port.state.value.identity, receipt))
        f.platform.now += 30_000
        assertFalse(f.port.validReceipt(identity, receipt))
        assertFailsWith<AppFailure> { f.port.call("set_property", identity, receipt, body = f.property()) }
        f.platform.now -= 30_001
        assertFalse(f.port.validReceipt(identity, receipt)); assertTrue(f.wire.requests.isEmpty())
    }

    @Test fun sameVinOwnerChangeAndAccountChangeInvalidateFrozenReceipts() = runTest {
        val f = verified(); val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        f.repo.selectVehicle(syntheticB.id, SYNTHETIC_VEHICLE)
        assertFalse(f.port.validReceipt(identity, receipt)); runCurrent()
        val switched = f.port.state.value.identity
        assertEquals(identity.vin, switched.vin); assertNotEquals(identity.ownerId, switched.ownerId)
        assertNotEquals(identity.vehicleEpoch, switched.vehicleEpoch)
        val ownerReceipt = assertNotNull(f.port.captureReceipt(switched))
        f.repo.selectAccount(syntheticB.id)
        assertFalse(f.port.validReceipt(switched, ownerReceipt))
        assertTrue(f.wire.requests.isEmpty())
    }

    @Test fun refreshedCredentialsAndAuthenticationFailureInvalidateReceipts() = runTest {
        val f = verified(); val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        val normal = f.wire.handler
        f.wire.handler = { request -> if (request.endpointId.startsWith("account_uid"))
            f.wire.reply(request).copy(data = buildJsonObject {
                put("ps0004_01_004_VO", buildJsonObject { put("id", SYNTHETIC_UID_A) })
            }) else normal!!.invoke(request) }
        f.repo.addToken("SYNTHETIC_ONLY_ROTATED_TOKEN")
        assertFalse(f.port.validReceipt(identity, receipt)); runCurrent()
        val refreshed = f.port.state.value.identity
        assertNotEquals(identity.accountRevision, refreshed.accountRevision)
        assertNotEquals(identity.ownerRevision, refreshed.ownerRevision)
        val refreshedReceipt = assertNotNull(f.port.captureReceipt(refreshed))
        f.wire.requests.clear()
        f.wire.handler = { AppReply(code = "AUTH_EXPIRED", auth = true, http = 401) }
        assertTrue(f.port.call("vehicle_set_info", refreshed, null).auth)
        assertFalse(f.port.validReceipt(refreshed, refreshedReceipt))
        assertNull(f.port.captureReceipt(refreshed))
        assertEquals(1, f.wire.requests.size)
    }

    @Test fun productionBodyIsAcceptedButWrongVinTypesExtraFieldsAndOtherControlsNeverSend() = runTest {
        val f = verified(); val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity)); val body = f.property()
        assertTrue(f.port.call("set_property", identity, receipt, body = body).ok)
        val sent = f.wire.requests.single()
        assertEquals("PUT", sent.method); assertEquals("/v1.0/app/cfmotoserverapp/vehicleSet/propertyOne/one", sent.path)
        assertEquals(body, sent.body)
        val malformed = listOf(
            JsonObject(body + ("vcu" to JsonPrimitive("SYNTHETIC_OTHER_VEHICLE"))),
            JsonObject(body + ("commond" to JsonPrimitive(64))),
            JsonObject(body + ("commondParam" to JsonPrimitive(1))),
            JsonObject(body + ("unexpected" to JsonPrimitive(true))),
            JsonObject(body + ("version" to JsonPrimitive("unregistered"))),
        )
        for (bad in malformed) assertEquals("SETTING_BODY_INVALID", assertFailsWith<AppFailure> {
            f.port.call("set_property", identity, receipt, body = bad)
        }.code)
        assertFailsWith<AppFailure> { f.port.call("car_cmd", identity, receipt, body = body) }
        assertFailsWith<AppFailure> { f.port.call("set_property", identity, null, body = body) }
        assertEquals(1, f.wire.requests.size)
    }

    @Test fun dedicatedProductionBodiesPreserveNumericAndStringWireTypes() = runTest {
        val f = verified(); val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        val cases = listOf("volume" to "30", "lowpower" to "20", "phoneReminder" to "1")
        for ((kind, value) in cases) {
            val spec = CouiVehicleSettingCatalog.settings.first { it.bodyKind == kind }
            val request = CouiVehicleSettingActions.requests(spec, value, SYNTHETIC_VEHICLE, f.info).single()
            assertTrue(f.port.call(request.endpoint, identity, receipt, body = request.body).ok)
        }
        assertEquals(listOf("set_sound_size", "set_lowpower", "set_low_power_phone_remind"), f.wire.requests.map { it.endpointId })
        assertFalse((f.wire.requests[0].body!!["size"] as JsonPrimitive).isString)
        assertTrue((f.wire.requests[1].body!!["value"] as JsonPrimitive).isString)
        assertEquals("POST", f.wire.requests[2].method)
        assertEquals("PUT", AppEndpoints.all.getValue("set_motoPlay").method)
        // Removed production rows are not revived by an otherwise registered transport endpoint.
        if (CouiVehicleSettingCatalog.settings.none { it.bodyKind == "motoplay" }) {
            assertFailsWith<AppFailure> { f.port.call("set_motoPlay", identity, receipt, body = buildJsonObject {
                put("vinNo", SYNTHETIC_VEHICLE); put("motoPlay", 1)
            }) }
        }
    }

    @Test fun inactivePageAndStaleInFlightRepliesAreDiscarded() = runTest {
        val f = verified(); val identity = f.port.state.value.identity
        assertEquals("STALE_RESULT", assertFailsWith<AppFailure> {
            f.port.call("vehicle_set_info", identity, null, isCurrent = { false })
        }.code)
        assertTrue(f.wire.requests.isEmpty())
        var current = true
        f.wire.handler = { request -> current = false; f.wire.reply(request).copy(data = buildJsonObject { put("late", true) }) }
        assertEquals("STALE_RESULT", assertFailsWith<AppFailure> {
            f.port.call("vehicle_set_info", identity, null, isCurrent = { current })
        }.code)
        assertNull((f.repo.state.value.responses["vehicle_set_info"]?.data as? JsonObject)?.get("late"))
        assertEquals(1, f.wire.requests.size)
    }

    @Test fun expiryAndIdentitySwitchDuringWriteDoNotRetryOrPublishReadback() = runTest {
        val f = verified(); val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        f.wire.handler = { request -> f.platform.now += 30_000; f.wire.reply(request) }
        assertEquals("CONFIRMATION_EXPIRED", assertFailsWith<AppFailure> {
            f.port.call("set_property", identity, receipt, body = f.property())
        }.code)
        assertEquals(1, f.wire.requests.size); assertNull(f.repo.state.value.responses["set_property"])
        val nextReceipt = assertNotNull(f.port.captureReceipt(identity))
        f.wire.handler = { request -> f.repo.selectVehicle(syntheticB.id, SYNTHETIC_VEHICLE); f.wire.reply(request) }
        assertEquals("STALE_RESULT", assertFailsWith<AppFailure> {
            f.port.call("set_property", identity, nextReceipt, body = f.property())
        }.code)
        assertEquals(2, f.wire.requests.size); assertTrue(f.repo.state.value.responses.isEmpty())
    }

    @Test fun cancellationBeforeAndDuringSendNeverRetriesOrRollsBack() = runTest {
        val f = verified(); val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        val stopped = launch(start = CoroutineStart.LAZY) { f.port.call("set_property", identity, receipt, body = f.property()) }
        stopped.cancel(); stopped.join(); assertTrue(f.wire.requests.isEmpty())
        val started = CompletableDeferred<Unit>()
        f.wire.handler = { started.complete(Unit); awaitCancellation() }
        val running = launch { f.port.call("set_property", identity, receipt, body = f.property()) }
        started.await(); running.cancelAndJoin()
        assertTrue(running.isCancelled); assertEquals(1, f.wire.requests.size)
        assertNull(f.repo.state.value.responses["set_property"])
        assertTrue(f.port.validReceipt(identity, receipt))
    }

    @Test fun everyStepOfProductionPlansRechecksTheSameReceiptAndStopsAfterExpiry() = runTest {
        val f = verified(); val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        val spec = CouiVehicleSettingCatalog.settings.first { it.bodyKind == "maxspeed" }
        val plan = CouiVehicleSettingActions.requests(spec, "15", SYNTHETIC_VEHICLE, f.info)
        assertEquals(2, plan.size)
        assertTrue(f.port.call(plan[0].endpoint, identity, receipt, body = plan[0].body).ok)
        assertTrue(f.port.call(plan[1].endpoint, identity, receipt, body = plan[1].body).ok)
        assertEquals(listOf("71", "69"), f.wire.requests.map { it.body!!.getValue("commond").jsonPrimitive.content })
        f.platform.now += 30_000
        assertFailsWith<AppFailure> { f.port.call(plan[1].endpoint, identity, receipt, body = plan[1].body) }
        assertEquals(2, f.wire.requests.size)
        f.wire.requests.clear()
        val freshReceipt = assertNotNull(f.port.captureReceipt(identity))
        f.wire.handler = { throw IllegalStateException("synthetic transport exception") }
        val failure = f.port.call(plan[0].endpoint, identity, freshReceipt, body = plan[0].body)
        assertFalse(failure.ok); assertEquals("NETWORK", failure.message)
        assertEquals(1, f.wire.requests.size); assertNull(f.repo.state.value.responses["set_property"])
    }

    @Test fun productionResolverRejectsUnknownCurrentStateAndExplicitCapabilityDenial() = runTest {
        val f = verified(); val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        f.wire.handler = { request -> f.wire.reply(request).copy(data = buildJsonArray {
            add(buildJsonObject { put("functionCode", "CRUISE_CONTROL_HOLD"); put("isSupport", false) })
        }) }
        assertTrue(f.port.call("vehicle_set_items", identity, null).ok)
        assertEquals("SETTING_BODY_INVALID", assertFailsWith<AppFailure> {
            f.port.call("set_property", identity, receipt, body = f.property())
        }.code)
        f.wire.handler = { request -> f.wire.reply(request).copy(data = JsonObject(emptyMap())) }
        assertTrue(f.port.call("vehicle_set_info", identity, null).ok)
        assertEquals("SETTING_BODY_INVALID", assertFailsWith<AppFailure> {
            f.port.call("set_property", identity, receipt, body = f.property())
        }.code)
        assertEquals(2, f.wire.requests.size)
    }

    @Test fun failedMembershipCommitCannotAuthorizeRestoredOrRevokedMemberships() = runTest {
        val f = verified(twoAccounts = false)
        val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity))
        f.store.failWrite = true
        f.wire.handler = { request -> if (request.endpointId == "vehicle_list")
            f.wire.reply(request).copy(data = JsonArray(emptyList())) else f.wire.reply(request) }
        assertEquals("STORAGE_WRITE", assertFailsWith<AppFailure> { f.repo.refresh() }.code)
        runCurrent()
        assertEquals(SYNTHETIC_VEHICLE, f.repo.state.value.vehicle?.vin)
        assertFalse(f.port.validReceipt(identity, receipt)); assertNull(f.port.captureReceipt(identity))
        assertEquals("", f.port.state.value.model)
        f.wire.requests.clear()
        assertFailsWith<AppFailure> { f.port.call("set_property", identity, receipt, body = f.property()) }
        assertTrue(f.wire.requests.isEmpty())
    }

    @Test fun unsupportedLocalPersistenceReturnsFalseAndCannotFakeSavedPreferences() = runTest {
        val f = verified(); val identity = f.port.state.value.identity
        val receipt = assertNotNull(f.port.captureReceipt(identity)); val writes = f.store.writes
        assertEquals("unsupported", f.port.state.value.local["capability.localPreferences"])
        assertFalse(f.port.setLocal("ck_mode", "1", identity, receipt))
        assertEquals(writes, f.store.writes); assertNull(f.port.state.value.local["ck_mode"])
        f.port.open("SYNTHETIC_UNKNOWN_DESTINATION"); assertTrue(f.opened.isEmpty())
        f.port.open("vehicle_nfc"); assertEquals(listOf("vehicle_nfc"), f.opened)
        assertTrue(f.wire.requests.isEmpty())
    }
}
