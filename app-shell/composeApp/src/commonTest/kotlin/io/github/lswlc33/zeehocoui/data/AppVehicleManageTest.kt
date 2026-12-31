package io.github.lswlc33.zeehocoui.data

import io.github.lswlc33.zeehocoui.ui.vehicleManageMaskIdNumber
import io.github.lswlc33.zeehocoui.ui.vehicleManageMaskName
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic-only contract for the vehicle bind/unbind management path.
 * No real VIN, ID number, account or transport is used; both identifiers below are reserved synthetic values. */
private const val SYNTHETIC_FRAME = "SYNTHETICFRAME017"
private const val SYNTHETIC_SHARED_VIN = "SYNTHETIC_SHARED_CAR"
private const val SYNTHETIC_NAME = "Synthetic Name"
private const val SYNTHETIC_ID = "990000199001011239"

/** Store double that also exposes the per-vehicle settings cache, so unbind cleanup is observable. */
private class ManageStore(snapshot: String) : SecureAppStore, VehicleSettingsDiskCache {
    private var value: String? = snapshot
    val cache = linkedMapOf<String, String>()
    override suspend fun read(): String? = value
    override suspend fun write(value: String) { this.value = value }
    override fun readVehicleSettingsCache(key: String): String? = cache[key]
    override fun writeVehicleSettingsCache(key: String, value: String) { cache[key] = value }
    override fun removeVehicleSettingsCache(ownerAccountId: String, vin: String) {
        val prefix = "vs_" + ownerAccountId + "_" + vin + "_"
        cache.keys.filter { it.startsWith(prefix) }.forEach(cache::remove)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppVehicleManageTest {
    private fun reply(p: SyntheticPlatform, data: JsonElement?, ok: Boolean = true) =
        AppReply(ok = ok, code = if (ok) "10000" else "SYNTHETIC_FAILURE", data = data,
            http = if (ok) 200 else 400, requestAt = p.now, receivedAt = p.now)

    private fun emptyGarage(): String = AppSnapshotCodec.encode(
        AppState(accounts = listOf(syntheticA), currentAccountId = syntheticA.id, accountsLoaded = true))

    private fun ownVehicle() = AppVehicle(SYNTHETIC_VEHICLE, "Synthetic vehicle", syntheticA.id, buildJsonObject {
        put("vinNo", SYNTHETIC_VEHICLE); put("vehicleName", "Synthetic vehicle")
    })

    @Test fun bindSubmitsTheOfficialBodyAndSelectsOnlyWhatTheGarageReadsBack() = runTest {
        val p = SyntheticPlatform()
        val wire = SyntheticTransport(p)
        val repo = AppRepository(ManageStore(emptyGarage()), p, wire)
        repo.load()
        var bindBody: JsonObject? = null
        wire.handler = { request ->
            if (request.endpointId == "bind_vehicle") {
                bindBody = request.body
                reply(p, buildJsonObject {
                    put("frameNo", SYNTHETIC_FRAME); put("result", true)
                    put("vehicleTypeName", "Synthetic type"); put("phone", "synthetic-only-phone")
                })
            } else if (request.endpointId == "vehicle_list") {
                reply(p, buildJsonArray { add(buildJsonObject {
                    put("vinNo", SYNTHETIC_FRAME); put("vehicleName", "Synthetic scooter")
                }) })
            } else reply(p, buildJsonObject { })
        }
        val result = repo.bindVehicle(SYNTHETIC_FRAME.lowercase(), SYNTHETIC_NAME, SYNTHETIC_ID, updateUserInfo = true)
        assertTrue(result.reply.ok); assertTrue(result.accepted); assertTrue(result.listed)
        val request = wire.requests.first { it.endpointId == "bind_vehicle" }
        assertEquals("POST", request.method)
        assertEquals("/v1.0/app/cfmotoserverapp/bindCar_v3", request.path)
        assertEquals(SYNTHETIC_TOKEN_A, request.token)
        assertEquals(setOf("frameNo", "realName", "idNumber", "isUpdateUserInfo"), bindBody!!.keys)
        assertEquals(SYNTHETIC_FRAME, bindBody!!.text("frameNo"))
        assertEquals(SYNTHETIC_NAME, bindBody!!.text("realName"))
        assertEquals("1", bindBody!!.text("isUpdateUserInfo"))
        assertEquals(SYNTHETIC_FRAME, repo.state.value.selectedVin)
        assertEquals(syntheticA.id, repo.state.value.selectedVehicleAccountId)
    }

    @Test fun bindRejectionAndUnknownResultAreNeverSuccess() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val repo = AppRepository(ManageStore(emptyGarage()), p, wire); repo.load()
        wire.handler = { request -> when (request.endpointId) {
            "bind_vehicle" -> reply(p, buildJsonObject { put("frameNo", SYNTHETIC_FRAME); put("result", false) })
            "vehicle_list" -> reply(p, buildJsonArray { })
            else -> reply(p, buildJsonObject { })
        } }
        val rejected = repo.bindVehicle(SYNTHETIC_FRAME, SYNTHETIC_NAME, SYNTHETIC_ID, updateUserInfo = false)
        assertFalse(rejected.accepted); assertFalse(rejected.listed)
        assertTrue(repo.state.value.vehicles.isEmpty()); assertEquals("", repo.state.value.selectedVin)

        wire.handler = { request -> if (request.endpointId == "bind_vehicle") reply(p, null) else reply(p, buildJsonObject { }) }
        assertEquals("BIND_RESULT_UNKNOWN",
            assertFailsWith<AppFailure> { repo.bindVehicle(SYNTHETIC_FRAME, SYNTHETIC_NAME, SYNTHETIC_ID, false) }.code)
        assertTrue(repo.state.value.vehicles.isEmpty())
    }

    @Test fun bindValidationRejectsBadFramesNamesAndIdsBeforeAnyRequest() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val repo = AppRepository(ManageStore(emptyGarage()), p, wire); repo.load()
        assertEquals("FEATURE_FRAME_NO_INVALID",
            assertFailsWith<AppFailure> { repo.bindVehicle("SHORT", SYNTHETIC_NAME, SYNTHETIC_ID, false) }.code)
        assertEquals("FEATURE_REAL_NAME_INVALID",
            assertFailsWith<AppFailure> { repo.bindVehicle(SYNTHETIC_FRAME, "A1", SYNTHETIC_ID, false) }.code)
        assertEquals("FEATURE_ID_NUMBER_INVALID",
            assertFailsWith<AppFailure> { repo.bindVehicle(SYNTHETIC_FRAME, SYNTHETIC_NAME, "990000199001011238", false) }.code)
        assertTrue(wire.requests.isEmpty(), "A rejected form never reaches the network")
    }

    @Test fun unbindSendsOneDeleteAndDropsOnlyThatMembershipLocally() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val store = ManageStore(AppSnapshotCodec.encode(syntheticState(true)))
        store.cache["vs_" + syntheticA.id + "_" + SYNTHETIC_VEHICLE + "_ae5i"] = "{}"
        store.cache["vs_" + syntheticB.id + "_" + SYNTHETIC_VEHICLE + "_ae5i"] = "{}"
        val repo = AppRepository(store, p, wire)
        repo.load(); repo.refresh()
        // Local history for both owners of the same synthetic VIN.
        repo.callFeature(repo.captureFeatureIdentity(), "battery_info")
        repo.selectVehicle(syntheticB.id, SYNTHETIC_VEHICLE)
        repo.callFeature(repo.captureFeatureIdentity(), "battery_info")
        repo.selectVehicle(syntheticA.id, SYNTHETIC_VEHICLE)
        wire.requests.clear()
        wire.handler = { request ->
            when {
                request.endpointId == "car_unbind" -> reply(p, JsonPrimitive(true))
                request.endpointId == "vehicle_list" && request.token == SYNTHETIC_TOKEN_A -> reply(p, buildJsonArray { })
                else -> wire.reply(request)
            }
        }
        val unbind = repo.unbindVehicle(syntheticA.id, SYNTHETIC_VEHICLE)
        assertTrue(unbind.ok)
        val delete = wire.requests.single { it.endpointId == "car_unbind" }
        assertEquals("DELETE", delete.method)
        assertEquals("/v1.0/app/cfmotoserverapp/carSet/" + SYNTHETIC_VEHICLE, delete.path)
        assertNull(delete.body)
        val state = repo.state.value
        assertTrue(state.vehicles.none { it.ownerAccountId == syntheticA.id })
        assertTrue(state.vehicles.any { it.ownerAccountId == syntheticB.id }, "The other owner keeps its membership")
        assertEquals("", state.selectedVin)
        assertEquals("", state.selectedVehicleAccountId)
        assertTrue(state.history.none { it.ownerAccountId == syntheticA.id })
        assertTrue(state.history.any { it.ownerAccountId == syntheticB.id }, "Owner-scoped history survives")
        assertFalse(store.cache.keys.any { it.startsWith("vs_" + syntheticA.id + "_") })
        assertTrue(store.cache.keys.any { it.startsWith("vs_" + syntheticB.id + "_") })
    }

    @Test fun unbindWithoutAConfirmedRemovalKeepsEveryLocalValue() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val repo = AppRepository(ManageStore(AppSnapshotCodec.encode(syntheticState(false))), p, wire)
        repo.load(); repo.refresh(); wire.requests.clear()
        wire.handler = { request ->
            if (request.endpointId == "car_unbind") reply(p, JsonPrimitive(false)) else wire.reply(request)
        }
        assertEquals("UNBIND_NOT_APPLIED",
            assertFailsWith<AppFailure> { repo.unbindVehicle(syntheticA.id, SYNTHETIC_VEHICLE) }.code)
        assertTrue(repo.state.value.vehicles.any { it.ownerAccountId == syntheticA.id })
        assertEquals(SYNTHETIC_VEHICLE, repo.state.value.selectedVin)

        wire.handler = { request -> if (request.endpointId == "car_unbind") reply(p, null) else wire.reply(request) }
        assertEquals("UNBIND_RESULT_UNKNOWN",
            assertFailsWith<AppFailure> { repo.unbindVehicle(syntheticA.id, SYNTHETIC_VEHICLE) }.code)
        assertTrue(repo.state.value.vehicles.any { it.ownerAccountId == syntheticA.id })
    }

    @Test fun unbindRequiresTheCurrentOwnMembershipAndRefusesSharedVehicles() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val sharedRaw = buildJsonObject {
            put("vinNo", SYNTHETIC_SHARED_VIN); put("vehicleName", "Synthetic shared"); put("sharedFlag", "1")
        }
        val state = AppState(accounts = listOf(syntheticA, syntheticB), currentAccountId = syntheticA.id,
            vehicles = listOf(ownVehicle(), AppVehicle(SYNTHETIC_SHARED_VIN, "Synthetic shared", syntheticA.id, sharedRaw)),
            selectedVin = SYNTHETIC_VEHICLE, selectedVehicleAccountId = syntheticA.id, accountsLoaded = true)
        val repo = AppRepository(ManageStore(AppSnapshotCodec.encode(state)), p, wire)
        repo.load()
        wire.handler = { request -> if (request.endpointId == "vehicle_list") reply(p, buildJsonArray {
            add(buildJsonObject { put("vinNo", SYNTHETIC_VEHICLE); put("vehicleName", "Synthetic vehicle") })
            add(sharedRaw)
        }) else wire.reply(request) }
        repo.refresh(); wire.requests.clear()
        // A membership that is not the current selection cannot be unbound by this screen.
        assertEquals("VEHICLE_NOT_CURRENT",
            assertFailsWith<AppFailure> { repo.unbindVehicle(syntheticB.id, SYNTHETIC_VEHICLE) }.code)
        // The shared membership must be selected first, and then it is refused as shared.
        repo.selectVehicle(syntheticA.id, SYNTHETIC_SHARED_VIN)
        assertEquals("SHARED_VEHICLE_UNBIND",
            assertFailsWith<AppFailure> { repo.unbindVehicle(syntheticA.id, SYNTHETIC_SHARED_VIN) }.code)
        assertTrue(wire.requests.isEmpty(), "Neither refusal sends a request")
    }

    @Test fun aliasUpdatePostsTheOfficialCarSetBodyAndPreservesThePlate() = runTest {
        val p = SyntheticPlatform(); val wire = SyntheticTransport(p)
        val raw = buildJsonObject {
            put("vinNo", SYNTHETIC_VEHICLE); put("vehicleName", "Synthetic vehicle")
            put("licensePlate", "SYN-1234")
        }
        val state = AppState(accounts = listOf(syntheticA), currentAccountId = syntheticA.id,
            vehicles = listOf(AppVehicle(SYNTHETIC_VEHICLE, "Synthetic vehicle", syntheticA.id, raw)),
            selectedVin = SYNTHETIC_VEHICLE, selectedVehicleAccountId = syntheticA.id, accountsLoaded = true)
        val repo = AppRepository(ManageStore(AppSnapshotCodec.encode(state)), p, wire)
        repo.load()
        // The garage read keeps the plate, which the alias update must resend unchanged.
        wire.handler = { request -> when (request.endpointId) {
            "vehicle_list" -> reply(p, buildJsonArray { add(raw) })
            "car_set_save" -> reply(p, JsonPrimitive(true))
            else -> wire.reply(request)
        } }
        repo.refresh(); wire.requests.clear()
        val update = repo.updateVehicleAlias(syntheticA.id, SYNTHETIC_VEHICLE, "Synthetic alias")
        assertTrue(update.ok)
        val post = wire.requests.first { it.endpointId == "car_set_save" }
        assertEquals("POST", post.method)
        assertEquals("/v1.0/app/cfmotoserverapp/carSet", post.path)
        assertEquals(setOf("vinNo", "vehicleName", "licensePlate"), post.body!!.keys)
        assertEquals("Synthetic alias", post.body!!.text("vehicleName"))
        assertEquals("SYN-1234", post.body!!.text("licensePlate"))
        assertEquals("VEHICLE_NOT_CURRENT",
            assertFailsWith<AppFailure> { repo.updateVehicleAlias(syntheticB.id, SYNTHETIC_VEHICLE, "x2") }.code)
    }

    @Test fun identityFieldsAreMaskedForDisplayAndValidatedStrictly() {
        assertEquals("S" + "*".repeat(SYNTHETIC_NAME.length - 1), vehicleManageMaskName(SYNTHETIC_NAME))
        assertEquals("*".repeat(14) + "1239", vehicleManageMaskIdNumber(SYNTHETIC_ID))
        assertTrue(appFeatureValidIdNumber(SYNTHETIC_ID))
        assertFalse(appFeatureValidIdNumber("990000199001011238"), "A wrong check digit is rejected")
        assertFalse(appFeatureValidIdNumber("990000199013011239"), "An impossible month is rejected")
        assertTrue(appFeatureValidFrameNo(SYNTHETIC_FRAME))
        assertTrue(appFeatureValidFrameNo("SYNTHETICFRAME0"), "15-character frames are accepted")
        assertFalse(appFeatureValidFrameNo("SYNTHETICFRAME0188"), "Longer frames are rejected")
        assertFalse(appFeatureValidRealName("Synthetic 2"), "Digits are refused in a real name")
        assertTrue(appFeatureValidRealName(SYNTHETIC_NAME))
    }
}
