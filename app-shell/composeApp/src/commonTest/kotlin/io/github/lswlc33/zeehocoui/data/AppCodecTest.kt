package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic-only protocol fixtures. No personal account, credential or VIN. */
class AppCodecTest {
    @Test fun journalSharesTheFinalSnapshotLimitAndStableOrdering() {
        val state = syntheticState(false)
        val plain = AppSnapshotCodec.encode(state)
        val attempts = setOf("b".repeat(64), "a".repeat(64))
        val encoded = AppSnapshotCodec.encode(state, attempts)
        assertEquals(plain, AppSnapshotCodec.encode(state, emptySet()))
        assertFalse(AppFeatureUploadJournal.KEY in plain)
        assertEquals(attempts.sorted(), AppFeatureUploadJournal.decode(encoded).toList())
        assertEquals(AppSnapshotCodec.decode(plain), AppSnapshotCodec.decode(encoded))
        val vehicle = state.vehicles.single()
        val full = state.copy(vehicles = listOf(vehicle.copy(raw = buildJsonObject {
            put("padding", "x".repeat(AppSnapshotCodec.MAX_BYTES - plain.encodeToByteArray().size - 64))
        })))
        AppSnapshotCodec.encode(full)
        assertEquals("JSON_SIZE", assertFailsWith<AppFailure> { AppSnapshotCodec.encode(full, attempts) }.code)
    }

    @Test fun backupRoundTripHasOnlyCompatibilityFieldsAndDeduplicatesExactly() {
        val encoded=syntheticBackup(syntheticA,syntheticA)
        assertEquals(listOf(AppAccountCodec.Entry(SYNTHETIC_TOKEN_A,SYNTHETIC_UID_A)),AppAccountCodec.decode(encoded))
        val keys=Json.parseToJsonElement(encoded).jsonArray.first().jsonObject.keys
        assertEquals(setOf("token","userid"),keys);assertFalse(encoded.contains(syntheticA.id))
    }
    @Test fun backupRejectsDuplicateKeysEvenEscapedAndWrongTypes() {
        val bad=listOf(
            """[{"token":"$SYNTHETIC_TOKEN_A","token":"$SYNTHETIC_TOKEN_B","userid":"$SYNTHETIC_UID_A"}]""",
            """[{"token":"$SYNTHETIC_TOKEN_A","to\u006ben":"$SYNTHETIC_TOKEN_B","userid":"$SYNTHETIC_UID_A"}]""",
            """[{"token":"$SYNTHETIC_TOKEN_A","userid":123}]""",
            """[{"token":"$SYNTHETIC_TOKEN_A","userid":"$SYNTHETIC_UID_A","extra":true}]""",
            """[{"token":null,"userid":"$SYNTHETIC_UID_A"}]""")
        for (value in bad) assertFailsWith<AppFailure> { AppAccountCodec.decode(value) }
    }
    @Test fun backupRejectsConflictingOwnersAndPartialOrTrailingJson() {
        assertEquals("BACKUP_TOKEN_OWNER_CONFLICT",assertFailsWith<AppFailure> {
            AppAccountCodec.decode("""[{"token":"$SYNTHETIC_TOKEN_A","userid":"$SYNTHETIC_UID_A"},{"token":"$SYNTHETIC_TOKEN_A","userid":"$SYNTHETIC_UID_B"}]""")
        }.code)
        for (text in listOf("[]","{}","[",syntheticBackup(syntheticA)+"true",syntheticBackup(syntheticA).dropLast(1)+",]"))
            assertFailsWith<AppFailure> { AppAccountCodec.decode(text) }
    }
    @Test fun strictJsonRejectsInvalidUnicodeControlDepthAndUtf8Size() {
        for (text in listOf("\"\uD800\"","\"\\uD800\"","\"a\nb\"","[01]","[1e]","[+1]","[NaN]","{\"x\":1,}"))
            assertFailsWith<AppFailure> { StrictJson.parse(text) }
        assertFailsWith<AppFailure> { StrictJson.parse("[".repeat(34)+"0"+"]".repeat(34)) }
        assertFailsWith<AppFailure> { StrictJson.parse("\""+"合".repeat(20)+"\"",32) }
        assertEquals("😀",StrictJson.parse("\"\\uD83D\\uDE00\"").jsonPrimitive.content)
    }
    @Test fun strictJsonAllowsEscapesWithoutChangingStringContent() {
        assertEquals("synthetic\\path\n\t/\"",StrictJson.parse("\"synthetic\\\\path\\n\\t\\/\\\"\"").jsonPrimitive.content)
    }
    @Test fun tokenExtractionHonorsAccessTokenPriorityAndRejectsAmbiguityAndRefreshFallback() {
        assertEquals(SYNTHETIC_TOKEN_A,AppCredentials.extractToken("Authorization: Bearer $SYNTHETIC_TOKEN_A"))
        assertEquals(SYNTHETIC_TOKEN_A,AppCredentials.extractToken("{\"access_token\":\"$SYNTHETIC_TOKEN_A\",\"refresh_token\":\"$SYNTHETIC_TOKEN_B\"}"))
        assertEquals(SYNTHETIC_TOKEN_A,AppCredentials.extractToken("access_token=SYNTHETIC%5FONLY_TOKEN_ALPHA"))
        assertNull(AppCredentials.extractToken("access_token=$SYNTHETIC_TOKEN_A access_token=$SYNTHETIC_TOKEN_B"))
        assertNull(AppCredentials.extractToken("access_token=bad Authorization: Bearer $SYNTHETIC_TOKEN_A"))
        assertNull(AppCredentials.extractToken("refresh_token=11111111-2222-3333-4444-555555555555"))
    }
    @Test fun malformedBackupTokenAndUseridNeverNormalizeIntoDifferentAccount() {
        for (uid in listOf("", "\\u0000", "\\r", "x".repeat(129))) {
            val json="""[{"token":"$SYNTHETIC_TOKEN_A","userid":"$uid"}]"""
            assertFailsWith<AppFailure> { AppAccountCodec.decode(json) }
        }
        assertFailsWith<AppFailure> { AppAccountCodec.decode("""[{"token":"$SYNTHETIC_TOKEN_A\n","userid":"$SYNTHETIC_UID_A"}]""") }
    }
    @Test fun snapshotPreservesBothOwnersSameVinPrivacyAndUnknownReadings() {
        val original=syntheticState().copy(mapVisible=true,history=listOf(AppHistorySample(syntheticA.id,syntheticB.id,SYNTHETIC_VEHICLE,1_800_000_000_000,soc=40.0)))
        val decoded=AppSnapshotCodec.decode(AppSnapshotCodec.encode(original))
        assertEquals(2,decoded.vehicles.size);assertTrue(decoded.mapVisible);assertEquals(syntheticA.id,decoded.vehicle?.ownerAccountId)
        assertNull(decoded.history.single().voltage);assertNull(decoded.history.single().temperatureC)
        // The same VIN under another owner is a distinct membership and must keep its own selection mark.
        assertEquals(2,decoded.vehiclePickerVehicles(true).size);assertEquals(1,decoded.vehiclePickerVehicles(false).size)
        val otherOwner = decoded.vehiclePickerVehicles(true).first { it.ownerAccountId == syntheticB.id }
        assertTrue(otherOwner.vin == SYNTHETIC_VEHICLE)
    }
    @Test fun snapshotRejectsDanglingOwnerSelectionDuplicateIdentityAndNonfiniteSamples() {
        assertFailsWith<AppFailure> { AppSnapshotCodec.encode(syntheticState().copy(selectedVehicleAccountId="synthetic_missing")) }
        assertFailsWith<AppFailure> { AppSnapshotCodec.encode(syntheticState().copy(accounts=listOf(syntheticA,syntheticA))) }
        assertFailsWith<AppFailure> { AppSnapshotCodec.encode(syntheticState().copy(history=listOf(AppHistorySample(syntheticA.id,syntheticB.id,SYNTHETIC_VEHICLE,1,soc=Double.NaN)))) }
    }
    @Test fun snapshotDefaultsMapPrivacyToHiddenAndNeverPersistsTransientReplies() {
        val root=Json.parseToJsonElement(AppSnapshotCodec.encode(syntheticState(false))).jsonObject
        for (key in listOf("history","vehicleMemberships")) assertFailsWith<AppFailure> {
            AppSnapshotCodec.decode(JsonObject(root+mapOf(key to JsonPrimitive("synthetic corrupt array"))).toString())
        }
        val state=syntheticState(false).copy(responses=mapOf("synthetic" to AppReply(true,"10000",data=JsonPrimitive("synthetic transient response"))))
        val text=AppSnapshotCodec.encode(state)
        assertFalse(text.contains("synthetic transient response"));assertFalse(AppSnapshotCodec.decode(text).mapVisible)
        val withoutPrivacy=JsonObject(Json.parseToJsonElement(text).jsonObject.filterKeys { it!=AppSnapshotCodec.MAP_VISIBILITY_KEY }).toString()
        assertFalse(AppSnapshotCodec.decode(withoutPrivacy).mapVisible)
    }
    @Test fun sensitiveModelsHaveRedactedStringRepresentations() {
        val text=listOf(syntheticA,syntheticState(),syntheticState().vehicles.first(),AppAccountCodec.Entry(SYNTHETIC_TOKEN_A,SYNTHETIC_UID_A),
            AppRequest("synthetic","/synthetic",SYNTHETIC_TOKEN_A),AppReply(data=JsonPrimitive(SYNTHETIC_TOKEN_A)),
            AppControlTicket("synthetic_ticket","seat",syntheticA.id,SYNTHETIC_VEHICLE,1,1,1)).joinToString()
        for (sensitive in listOf(SYNTHETIC_TOKEN_A,SYNTHETIC_UID_A,SYNTHETIC_VEHICLE)) assertFalse(text.contains(sensitive))
    }
    @Test fun signerUsesRawSortedQueryBodyThenSha1HexAndMd5AndH5Contract() {
        val p=SyntheticPlatform();val creds=AppProtocolCredentials("synthetic-app","synthetic-secret","synthetic-h5","synthetic-h5-secret")
        val signer=AppRequestSigner(p,creds);val query=mapOf("z" to "合成 a+b&c","empty" to "","a" to "1")
        val signature=signer.sign(query,"{\"synthetic\":true}")
        assertEquals("a=1&z=合成 a+b&c",signer.query(query));assertEquals("7f0042",signature.sign)
        assertEquals("SHA-1",p.digests[0].first);assertEquals("a=1&z=合成 a+b&c{\"synthetic\":true}"+signature.param+"synthetic-secret",p.digests[0].second)
        assertEquals("MD5" to "01234567",p.digests[1])
        p.digests.clear();val h5=signer.sign(emptyMap(),"synthetic ignored body",h5=true)
        assertEquals(h5.param+"synthetic-secret",p.digests.first().second)
        p.digests.clear();val signin=signer.sign(emptyMap(),"synthetic signin body",h5=true,signin=true)
        assertTrue(signin.param.startsWith("appId=synthetic-h5&"));assertEquals("synthetic signin body"+signin.param+"synthetic-h5-secret",p.digests.first().second)
    }
    @Test fun missingProtocolInputFailsImmediately() {
        assertEquals("PROTOCOL_CONFIGURATION",assertFailsWith<AppFailure> { AppProtocolCredentials("","synthetic","synthetic","synthetic") }.code)
    }
}
