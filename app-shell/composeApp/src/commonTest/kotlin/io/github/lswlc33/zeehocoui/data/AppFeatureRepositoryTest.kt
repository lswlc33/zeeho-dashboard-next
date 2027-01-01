package io.github.lswlc33.zeehocoui.data

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class AppFeatureRepositoryTest {
    private fun repository(p: SyntheticPlatform, wire: SyntheticTransport, two: Boolean = true) =
        AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState(two))),p,wire)
    private fun nfcBody(vin: String) = buildJsonObject { put("vinNo",vin); put("nfcId","synthetic-card"); put("nfcName","Synthetic card") }

    @Test fun accountAndVehicleEndpointsUseTheirOwnCapturedCredentialsAndExactSignatures() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val repo=repository(p,wire)
        repo.load(); repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE)
        val identity=repo.captureFeatureIdentity()
        assertEquals(syntheticA.id,identity.accountId); assertEquals(syntheticB.id,identity.ownerAccountId)
        assertEquals(SYNTHETIC_VEHICLE,identity.vin)
        repo.callFeature(identity,"ride_month",mapOf("month" to "2026-12"))
        assertEquals(SYNTHETIC_TOKEN_B,wire.requests.last().token)
        assertEquals(mapOf("month" to "2026.12","vinNo" to SYNTHETIC_VEHICLE),wire.requests.last().query)
        repo.callFeature(identity,"ride_track",mapOf("startDateTime" to "2026-11-20","startTime" to "2026-11","page" to "2","pageSize" to "10"))
        assertEquals("2026-11-20",wire.requests.last().query["startDateTime"])
        assertEquals("2026-11",wire.requests.last().query["startTime"]); assertEquals("2",wire.requests.last().query["page"])
        repo.callFeature(identity,"user_growth_task_catalog")
        assertEquals(SYNTHETIC_TOKEN_A,wire.requests.last().token)
        assertEquals(mapOf("userId" to SYNTHETIC_UID_A),wire.requests.last().query)
        repo.callFeature(identity,"msg_list",mapOf("page" to "3"))
        assertEquals(SYNTHETIC_TOKEN_A,wire.requests.last().token); assertEquals(SYNTHETIC_UID_A,wire.requests.last().query["userId"])
        repo.callFeature(identity,"tire_stats_7d")
        assertTrue(wire.requests.last().h5); assertEquals("2",wire.requests.last().query["timePeriodType"])
        repo.callFeature(identity,"ota_status",mapOf("recordId" to "synthetic-record"))
        assertEquals(mapOf("recordId" to "synthetic-record"),wire.requests.last().query)
    }

    @Test fun unknownUrlIdentityOverridesAndPathTraversalNeverDispatch() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val repo=repository(p,wire); repo.load()
        val id=repo.captureFeatureIdentity()
        assertEquals("ENDPOINT_UNKNOWN",assertFailsWith<AppFailure> { repo.callFeature(id,"https://example.invalid") }.code)
        assertEquals("FEATURE_IDENTITY_MISMATCH",assertFailsWith<AppFailure> { repo.callFeature(id,"ride_month",mapOf("vinNo" to "synthetic-other")) }.code)
        assertEquals("FEATURE_IDENTITY_MISMATCH",assertFailsWith<AppFailure> { repo.callFeature(id,"msg_list",mapOf("userId" to SYNTHETIC_UID_B)) }.code)
        assertEquals("FEATURE_PARAMS_INVALID",assertFailsWith<AppFailure> { repo.callFeature(id,"vehicle_home",mapOf("url" to "https://example.invalid")) }.code)
        assertEquals("FEATURE_PATH_INVALID",assertFailsWith<AppFailure> { repo.callFeature(id,"wallpaper_detail",mapOf("wallpaperId" to "../escape")) }.code)
        assertTrue(wire.requests.isEmpty())
    }

    @Test fun bothEpochsRejectReadsBeforeDispatchIncludingAccountScopedFeatures() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val repo=repository(p,wire); repo.load()
        val old=repo.captureFeatureIdentity(); repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE)
        assertFalse(repo.featureIdentityCurrent(old))
        assertEquals("STALE_RESULT",assertFailsWith<AppFailure> { repo.callFeature(old,"msg_list") }.code)
        val vehicle=repo.captureFeatureIdentity(); repo.selectAccount(syntheticB.id)
        assertEquals("STALE_RESULT",assertFailsWith<AppFailure> { repo.callFeature(vehicle,"nfc_list") }.code)
        assertTrue(wire.requests.isEmpty())
    }

    @Test fun lateReplyCannotPublishAfterSwitchAwayAndBackToSameVehicle() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val repo=repository(p,wire); repo.load()
        val captured=repo.captureFeatureIdentity(); val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
        wire.handler={ req -> if (req.endpointId=="msg_list") { entered.complete(Unit); release.await() }; wire.reply(req) }
        val task=async { runCatching { repo.callFeature(captured,"msg_list") } }
        entered.await(); repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE); repo.selectVehicle(syntheticA.id,SYNTHETIC_VEHICLE)
        release.complete(Unit)
        assertEquals("STALE_RESULT",(task.await().exceptionOrNull() as AppFailure).code)
        assertTrue(repo.state.value.responses.isEmpty()); assertEquals("",repo.state.value.error)
    }

    @Test fun everyMutationIncludingGetNeedsExplicitSingleUseConfirmation() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val repo=repository(p,wire); repo.load(); repo.refresh(); wire.requests.clear()
        val identity=repo.captureFeatureIdentity()
        for (endpoint in listOf("nfc_rename","msg_read_all","msg_del_all","adjust_by_share","signin_prize"))
            assertEquals("CONFIRMATION_REQUIRED",assertFailsWith<AppFailure> { repo.callFeature(identity,endpoint) }.code)
        val ticket=repo.prepareFeatureWrite(identity,"nfc_rename",body=nfcBody(identity.vin))
        assertTrue(wire.requests.isEmpty())
        assertTrue(repo.confirmFeatureWrite(ticket.id).ok); assertEquals(1,wire.requests.size)
        assertEquals("POST",wire.requests.single().method); assertEquals(nfcBody(identity.vin),wire.requests.single().body)
        assertEquals("CONFIRMATION_REQUIRED",assertFailsWith<AppFailure> { repo.confirmFeatureWrite(ticket.id) }.code)
        val get=repo.prepareFeatureWrite(identity,"msg_read_all")
        repo.confirmFeatureWrite(get.id)
        assertEquals("GET",wire.requests.last().method); assertEquals(mapOf("messageKind" to "3"),wire.requests.last().query)
    }

    @Test fun cancelledExpiredAndChangedIdentityTicketsCannotSend() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val repo=repository(p,wire); repo.load(); repo.refresh(); wire.requests.clear()
        val identity=repo.captureFeatureIdentity()
        val cancel=repo.prepareFeatureWrite(identity,"nfc_rename",body=nfcBody(identity.vin)); repo.cancelFeatureWrite(cancel.id)
        assertEquals("CONFIRMATION_REQUIRED",assertFailsWith<AppFailure> { repo.confirmFeatureWrite(cancel.id) }.code)
        val expired=repo.prepareFeatureWrite(identity,"nfc_rename",body=nfcBody(identity.vin)); p.now=expired.expiresAt
        assertEquals("CONFIRMATION_EXPIRED",assertFailsWith<AppFailure> { repo.confirmFeatureWrite(expired.id) }.code)
        val switched=repo.prepareFeatureWrite(identity,"nfc_rename",body=nfcBody(identity.vin)); repo.selectVehicle(syntheticB.id,SYNTHETIC_VEHICLE)
        assertFailsWith<AppFailure> { repo.confirmFeatureWrite(switched.id) }; assertTrue(wire.requests.isEmpty())
    }

    @Test fun rejectedOrCancelledWriteIsNeverAutomaticallyRetriedAndCannotChangeNewState() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val repo=repository(p,wire); repo.load(); repo.refresh(); wire.requests.clear()
        val id=repo.captureFeatureIdentity(); val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
        wire.handler={ req -> if (req.endpointId=="nfc_rename") { entered.complete(Unit); release.await() }; wire.reply(req) }
        val ticket=repo.prepareFeatureWrite(id,"nfc_rename",body=nfcBody(id.vin))
        val task=async { runCatching { repo.confirmFeatureWrite(ticket.id) } }; entered.await(); repo.selectAccount(syntheticB.id); release.complete(Unit)
        assertEquals("STALE_RESULT",(task.await().exceptionOrNull() as AppFailure).code)
        assertEquals(1,wire.requests.size); assertTrue(repo.state.value.responses.isEmpty()); assertEquals("",repo.state.value.error)
        assertEquals("CONFIRMATION_REQUIRED",assertFailsWith<AppFailure> { repo.confirmFeatureWrite(ticket.id) }.code)
    }

    @Test fun pricingPostReadsAcceptBodiesWithoutGrantingAnyMutation() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val repo=repository(p,wire); repo.load()
        val id=repo.captureFeatureIdentity(); val body=buildJsonObject { put("products",JsonArray(emptyList())) }
        repo.callFeature(id,"mall_cart_discount",body=body)
        assertEquals("POST",wire.requests.single().method); assertEquals(body,wire.requests.single().body)
        assertEquals("FEATURE_WRITE_REQUIRED",assertFailsWith<AppFailure> { repo.prepareFeatureWrite(id,"mall_cart_discount",body=body) }.code)
        assertEquals("CONFIRMATION_REQUIRED",assertFailsWith<AppFailure> { repo.callFeature(id,"mall_order_create",body=body) }.code)
    }

    @Test fun featureBatteryReadAppendsOnlyItsActualObservationAndPersistsIt() = runTest {
        val p=SyntheticPlatform(); val wire=SyntheticTransport(p); val store=SyntheticStore(AppSnapshotCodec.encode(syntheticState(false)))
        val repo=AppRepository(store,p,wire); repo.load(); val id=repo.captureFeatureIdentity()
        repo.callFeature(id,"battery_info")
        assertEquals(p.now,repo.state.value.updatedAt); assertEquals(73.25,repo.state.value.status?.voltage)
        assertEquals(1,repo.state.value.history.size); assertEquals(62.0,repo.state.value.history.single().soc)
        p.now+=10_000
        wire.handler={ req -> if (req.endpointId=="vehicle_home") AppReply(ok=true,code="10000",http=200,receivedAt=p.now,
            data=buildJsonObject { put("bmssoc",50) }) else wire.reply(req) }
        repo.callFeature(id,"vehicle_home")
        assertEquals(2,repo.state.value.history.size); assertNull(repo.state.value.history.last().voltage)
        assertEquals(50.0,repo.state.value.history.last().soc)
        assertEquals(2,AppSnapshotCodec.decode(store.value!!).history.size)
    }
}
