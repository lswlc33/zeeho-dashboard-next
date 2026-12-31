package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*
import kotlin.test.*

/** Synthetic-only legacy fixtures: no personal account, credential, VIN, location or captured file. */
class AndroidLegacySnapshotCodecTest {
    private val sourceDigest = "f".repeat(64)
    private val obsoleteEvidence = "android.verified-account-ids.v1"
    private val retainMs = 30L * 24 * 60 * 60 * 1000
    private val removedAt = 1_800_000_000_000L
    private fun uidDigest(id: String) = if (id == SYNTHETIC_UID_A) "a".repeat(64) else "b".repeat(64)
    private fun credentialDigest(token: String) = if (token == SYNTHETIC_TOKEN_A) "c".repeat(64) else "d".repeat(64)
    private fun digest(value: String): String = when {
        value.startsWith("coui-retained-uid-v1" + 0.toChar()) -> uidDigest(value.substringAfter(0.toChar()))
        value.startsWith("coui-active-proof-v1" + 0.toChar()) -> credentialDigest(value.substringAfter(0.toChar()))
        else -> error("Unexpected digest domain")
    }
    private fun proof(account: AppAccount): JsonObject = buildJsonObject {
        put("id", account.id); put("uidDigest", uidDigest(account.userid))
        put("credentialDigest", credentialDigest(account.token))
        put("vins", JsonArray(listOf(JsonPrimitive(SYNTHETIC_VEHICLE))))
        put("historyVins", JsonArray(listOf(JsonPrimitive(SYNTHETIC_VEHICLE), JsonPrimitive("SYNTHETIC_RETIRED_VEHICLE"))))
    }
    private fun retired(archiveId: String = "e".repeat(32)): JsonObject = buildJsonObject {
        put("id", "synthetic_retired"); put("uidDigest", "e".repeat(64))
        put("removedAt", removedAt); put("protectUntil", removedAt + retainMs)
        put("archiveId", archiveId); put("vehicleKeys", JsonArray(listOf(JsonPrimitive("scope:" + "e".repeat(64)))))
    }
    private fun legacy(): JsonObject {
        val state = syntheticState().copy(mapVisible = true)
        val original = Json.parseToJsonElement(AppSnapshotCodec.encode(state)).jsonObject
        val accounts = original.getValue("accounts").jsonArray.map { value ->
            val row = value.jsonObject
            JsonObject(row + ("syntheticAccountMetadata" to JsonPrimitive("keep-" + row.string("id"))))
        }
        val memberships = original.getValue("vehicleMemberships").jsonArray.map { value ->
            val row = value.jsonObject; val raw = row.getValue("vehicle").jsonObject
            JsonObject(row + ("vehicle" to JsonObject(raw + mapOf(
                "sharedFlag" to JsonPrimitive("1"), "syntheticOpaque" to buildJsonObject {
                    put("nested", JsonArray(listOf(JsonPrimitive(42), JsonNull, JsonPrimitive("合成😀"))))
                },
            ))))
        }
        return JsonObject(original + mapOf("accounts" to JsonArray(accounts), "vehicleMemberships" to JsonArray(memberships),
            "retired" to JsonArray(listOf(retired())), "proofs" to JsonArray(listOf(proof(syntheticA), proof(syntheticB))),
            "syntheticFuture" to buildJsonObject { put("pendingOperation", "archive-only"); put("version", 3) }))
    }
    private fun migrate(root: JsonObject): String = AndroidLegacySnapshotCodec.migrate(root.toString(), ::digest)
    private fun minimalLegacy(account: JsonObject): JsonObject = buildJsonObject {
        put("v", 1); put("active", syntheticA.id); put("accounts", JsonArray(listOf(account)))
    }
    private fun baseAccount(uid: JsonElement = JsonPrimitive(SYNTHETIC_UID_A), token: String = SYNTHETIC_TOKEN_A): JsonObject = buildJsonObject {
        put("id", syntheticA.id); put("token", token); put("userid", uid)
    }

    @Test fun migrationPreservesFullVehicleRawRetentionAndUnknownContentAndHidesMap() {
        val original = legacy(); val unchanged = original.toString(); val migrated = migrate(original)
        val root = AndroidLegacySnapshotCodec.snapshot(migrated)
        for (key in listOf("accounts", "vehicleMemberships", "retired", "proofs", "syntheticFuture"))
            assertEquals(original[key], root[key], "Preserve category $key")
        assertEquals(unchanged, original.toString())
        val state = AppSnapshotCodec.decode(migrated)
        assertEquals(2, state.vehicles.size); assertTrue(state.vehicles.all { it.shared })
        assertFalse(state.mapVisible); assertEquals(syntheticA.id, state.vehicle?.ownerAccountId)
        assertEquals("archive-only", root["syntheticFuture"]?.jsonObject?.string("pendingOperation"))
    }

    @Test fun invalidRowsAndDuplicateIdentitiesRejectTheWholeDocument() {
        val source = legacy(); val accounts = source.getValue("accounts").jsonArray; val members = source.getValue("vehicleMemberships").jsonArray
        val invalidMember = JsonObject(members.first().jsonObject + ("ownerAccountId" to JsonPrimitive("synthetic_missing")))
        val cases = listOf(
            JsonObject(source + ("accounts" to JsonArray(accounts + accounts.first()))),
            JsonObject(source + ("vehicleMemberships" to JsonArray(members + members.first()))),
            JsonObject(source + ("vehicleMemberships" to JsonArray(listOf(members.first(), JsonNull)))),
            JsonObject(source + ("vehicleMemberships" to JsonArray(listOf(invalidMember)))),
            JsonObject(source + ("proofs" to JsonPrimitive("invalid array"))),
            JsonObject(source + ("retired" to JsonArray(listOf(JsonNull)))),
        )
        for (candidate in cases) assertFailsWith<AppFailure> { migrate(candidate) }
        assertEquals(2, source.getValue("accounts").jsonArray.size)
        assertEquals(2, source.getValue("vehicleMemberships").jsonArray.size)
    }

    @Test fun invalidRetentionAndMismatchedProofNeverBecomeSuccessfulEmptyCollections() {
        val source = legacy()
        val badRetired = JsonObject(retired() + ("protectUntil" to JsonPrimitive(removedAt + retainMs - 1)))
        val badProof = JsonObject(proof(syntheticA) + ("credentialDigest" to JsonPrimitive("0".repeat(64))))
        val cases = listOf(
            JsonObject(source + ("retired" to JsonArray(listOf(badRetired)))),
            JsonObject(source + ("retired" to JsonArray(listOf(retired(), retired())))),
            JsonObject(source + ("proofs" to JsonArray(listOf(badProof)))),
            JsonObject(source + ("proofs" to JsonArray(listOf(proof(syntheticA), proof(syntheticA))))),
            JsonObject(source + ("proofs" to JsonArray(listOf(JsonObject(proof(syntheticA) + ("extra" to JsonPrimitive(true))))))),
        )
        for (candidate in cases) assertFailsWith<AppFailure> { migrate(candidate) }
    }

    @Test fun nativeCompatibilityNormalizesBearerAndNumericUidWithoutChangingStrings() {
        val inputs = listOf(JsonPrimitive(27) to "27", JsonPrimitive(27.5) to "27.5", Json.parseToJsonElement("1e3") to "1000.0",
            JsonPrimitive("00027") to "00027", JsonPrimitive(" synthetic uid ") to " synthetic uid ")
        for ((uid, expected) in inputs) {
            val source = minimalLegacy(baseAccount(uid, "  bEaReR  $SYNTHETIC_TOKEN_A  "))
            val account = AppSnapshotCodec.decode(migrate(source)).accounts.single()
            assertEquals(expected, account.userid); assertEquals(SYNTHETIC_TOKEN_A, account.token)
            assertEquals(uid, source.getValue("accounts").jsonArray.single().jsonObject["userid"])
        }
        for (uid in listOf(JsonPrimitive(true), JsonNull, JsonObject(emptyMap()), JsonPrimitive(""), JsonPrimitive("x".repeat(129))))
            assertFailsWith<AppFailure> { migrate(minimalLegacy(baseAccount(uid))) }
        assertFailsWith<AppFailure> { migrate(minimalLegacy(baseAccount(token = "synthetic invalid token"))) }
    }

    @Test fun ownershipDigestUsesTheExistingNativeDomainSeparator() {
        val inputs = mutableListOf<String>()
        AndroidLegacySnapshotCodec.migrate(legacy().toString()) { value -> inputs += value; digest(value) }
        for (account in listOf(syntheticA, syntheticB)) {
            assertTrue(inputs.contains("coui-retained-uid-v1" + 0.toChar() + account.userid))
            assertTrue(inputs.contains("coui-active-proof-v1" + 0.toChar() + account.token))
        }
    }

    @Test fun legacyHydrationAllowsOnlyMissingMembershipsAndAnEmptyOwner() {
        val complete = legacy()
        val source = JsonObject(complete - "vehicleMemberships" + ("selectedVehicleAccountId" to JsonPrimitive("")))
        AndroidLegacySnapshotCodec.validateLegacyPreparation(source.toString(), complete.toString())
        assertEquals(2, AppSnapshotCodec.decode(migrate(complete)).vehicles.size)
        assertFailsWith<AppFailure> { migrate(source) }
        val alternatives = listOf(
            JsonObject(complete + ("accounts" to JsonArray(emptyList()))),
            JsonObject(complete + ("retired" to JsonArray(emptyList()))),
            JsonObject(complete + ("syntheticFuture" to JsonPrimitive("lost"))),
            JsonObject(complete + ("selectedVehicleAccountId" to JsonPrimitive(syntheticB.id))),
            JsonObject(complete + ("extraHydration" to JsonPrimitive(true))),
        )
        for (candidate in alternatives) assertFailsWith<AppFailure> {
            AndroidLegacySnapshotCodec.validateLegacyPreparation(complete.toString(), candidate.toString())
        }
    }

    @Test fun ordinaryWritesKeepRetentionMetadataButUseCurrentPrivacyAndSelection() {
        val old = migrate(legacy())
        val next = AppSnapshotCodec.encode(AppSnapshotCodec.decode(old).copy(mapVisible = true, selectedVehicleAccountId = syntheticB.id))
        val preserved = AndroidLegacySnapshotCodec.snapshot(AndroidLegacySnapshotCodec.preserve(old, next))
        for (key in listOf("retired", "proofs", "syntheticFuture", "accounts"))
            assertEquals(AndroidLegacySnapshotCodec.snapshot(old)[key], preserved[key], "Preserve $key")
        val state = AppSnapshotCodec.decode(preserved.toString())
        assertTrue(state.mapVisible); assertEquals(syntheticB.id, state.vehicle?.ownerAccountId)
    }

    @Test fun repositoryReencodeKeepsSourceDigestMarkerAndPreserveIsIdempotent() {
        val archived = AndroidLegacySnapshotCodec.withSourceDigest(migrate(legacy()), sourceDigest)
        val next = AppSnapshotCodec.encode(AppSnapshotCodec.decode(archived).copy(mapVisible = true))
        assertFalse(AndroidLegacySnapshotCodec.SOURCE_DIGEST_KEY in AndroidLegacySnapshotCodec.snapshot(next))

        val preserved = AndroidLegacySnapshotCodec.preserve(archived, next)
        assertEquals(JsonPrimitive(sourceDigest), AndroidLegacySnapshotCodec.snapshot(preserved)[AndroidLegacySnapshotCodec.SOURCE_DIGEST_KEY])
        assertEquals(preserved, AndroidLegacySnapshotCodec.preserve(preserved, next))

        val conflicting = JsonObject(AndroidLegacySnapshotCodec.snapshot(next) +
            (AndroidLegacySnapshotCodec.SOURCE_DIGEST_KEY to JsonPrimitive("0".repeat(64))))
        assertEquals("LEGACY_DIGEST", assertFailsWith<AppFailure> {
            AndroidLegacySnapshotCodec.preserve(archived, conflicting.toString())
        }.code)
    }

    @Test fun explicitRetentionRowsMergeAndConflictsAreRejected() {
        val old = AndroidLegacySnapshotCodec.snapshot(migrate(legacy()))
        val next = JsonObject(old + ("retired" to JsonArray(listOf(retired("0".repeat(32))))))
        val merged = AndroidLegacySnapshotCodec.snapshot(AndroidLegacySnapshotCodec.preserve(old.toString(), next.toString()))
        assertEquals(2, merged.getValue("retired").jsonArray.size)
        val changedRetired = JsonObject(retired() + ("protectUntil" to JsonPrimitive(removedAt + retainMs + 1)))
        val conflict = JsonObject(old + ("retired" to JsonArray(listOf(changedRetired))))
        assertEquals("RETENTION_CONFLICT", assertFailsWith<AppFailure> { AndroidLegacySnapshotCodec.preserve(old.toString(), conflict.toString()) }.code)
    }

    @Test fun attachingLegacyRepairsTheEarlierLossyProjectionWithoutRevivingAccountsOrEnablingMap() {
        val migrated = migrate(legacy())
        val projected = AppSnapshotCodec.encode(syntheticState().copy(mapVisible = true))
        val repaired = AndroidLegacySnapshotCodec.attachLegacy(projected, migrated, sourceDigest)
        val root = AndroidLegacySnapshotCodec.snapshot(repaired)
        assertEquals(legacy()["vehicleMemberships"], root["vehicleMemberships"])
        assertEquals(legacy()["retired"], root["retired"]); assertEquals(legacy()["proofs"], root["proofs"])
        assertTrue(AppSnapshotCodec.decode(repaired).mapVisible)
        val removed = AndroidLegacySnapshotCodec.attachLegacy(AppSnapshotCodec.encode(AppState()), migrated, sourceDigest)
        assertTrue(AppSnapshotCodec.decode(removed).accounts.isEmpty())
        assertTrue(AppSnapshotCodec.decode(removed).vehicles.isEmpty()); assertFalse(AppSnapshotCodec.decode(removed).mapVisible)
        assertEquals(legacy()["retired"], AndroidLegacySnapshotCodec.snapshot(removed)["retired"])
    }

    @Test fun nativePreparedSlashEscapesMayReserializeWithoutChangingAnySnapshotContent() {
        val opaque = buildJsonObject {
            put("url", "https://synthetic.invalid/archive/entry")
            put("nested", JsonArray(listOf(JsonPrimitive("a/b"), JsonNull, JsonPrimitive(7))))
        }
        val root = JsonObject(AndroidLegacySnapshotCodec.snapshot(migrate(legacy())) + ("syntheticWire" to opaque))
        // Android org.json writes escaped slashes; the shared store writes Kotlin JSON.
        val prepared = root.toString().replace("/", "\\/")
        val durable = AndroidLegacySnapshotCodec.withoutVerificationClaims(prepared)
        assertNotEquals(prepared, durable)
        assertEquals(root, AndroidLegacySnapshotCodec.snapshot(durable))
        AndroidLegacySnapshotCodec.validatePrepared(prepared, durable)

        val changed = JsonObject(root + ("syntheticWire" to JsonObject(opaque + ("url" to JsonPrimitive("https://synthetic.invalid/changed")))))
        assertEquals(AppSnapshotCodec.decode(durable), AppSnapshotCodec.decode(changed.toString()))
        assertEquals("STORAGE_BRIDGE", assertFailsWith<AppFailure> {
            AndroidLegacySnapshotCodec.validatePrepared(prepared, changed.toString())
        }.code)
    }

    @Test fun preparedBridgeOutputCannotDropUnknownContentRetiredRowsOrChangeVisibleState() {
        val before = AndroidLegacySnapshotCodec.snapshot(migrate(legacy()))
        val candidates = listOf(
            JsonObject(before - "syntheticFuture"),
            JsonObject(before + (AppSnapshotCodec.MAP_VISIBILITY_KEY to JsonPrimitive(true))),
            JsonObject(before + ("retired" to JsonArray(emptyList()))),
            Json.parseToJsonElement(AppSnapshotCodec.encode(AppSnapshotCodec.decode(before.toString()))).jsonObject,
        )
        for (candidate in candidates) assertFailsWith<AppFailure> { AndroidLegacySnapshotCodec.validatePrepared(before.toString(), candidate.toString()) }
        val updatedProof = JsonObject(proof(syntheticA) + ("credentialDigest" to JsonPrimitive("0".repeat(64))))
        val enriched = JsonObject(before + ("proofs" to JsonArray(listOf(updatedProof, proof(syntheticB)))))
        AndroidLegacySnapshotCodec.validatePrepared(before.toString(), enriched.toString())
    }

    @Test fun restoredVerificationClaimsAreDiscardedAndTypedVerificationMustNameCurrentAccounts() {
        val root = AndroidLegacySnapshotCodec.snapshot(migrate(legacy()))
        val forged = JsonObject(root + (obsoleteEvidence to JsonArray(listOf(JsonPrimitive(syntheticA.id)))))
        assertFalse(obsoleteEvidence in AndroidLegacySnapshotCodec.snapshot(AndroidLegacySnapshotCodec.preserve(forged.toString(), forged.toString())))
        assertFalse(obsoleteEvidence in AndroidLegacySnapshotCodec.snapshot(migrate(JsonObject(legacy() + (obsoleteEvidence to JsonPrimitive("forged"))))))
        assertEquals(setOf(syntheticA.id), AndroidLegacySnapshotCodec.validateVerifiedAccounts(root.toString(), setOf(syntheticA.id)))
        assertTrue(AndroidLegacySnapshotCodec.validateVerifiedAccounts(root.toString(), emptySet()).isEmpty())
        assertEquals("STORAGE_VERIFICATION", assertFailsWith<AppFailure> {
            AndroidLegacySnapshotCodec.validateVerifiedAccounts(root.toString(), setOf("synthetic_missing"))
        }.code)
    }

    @Test fun journalRoundTripPreservesExactRollbackAndPreparedSnapshotsInEveryRecoveryPhase() {
        val before = migrate(legacy()); val next = AndroidLegacySnapshotCodec.preserve(before,
            AppSnapshotCodec.encode(AppSnapshotCodec.decode(before).copy(mapVisible = true)))
        for (phase in listOf("prepare", "commit", "rollback")) for (previous in listOf(null, before)) {
            val transaction = AndroidLegacySnapshotCodec.Transaction("synthetic_transaction", phase, previous, next)
            assertEquals(transaction, AndroidLegacySnapshotCodec.decodeTransaction(AndroidLegacySnapshotCodec.encodeTransaction(transaction)))
            assertEquals("AndroidStorageTransaction(redacted)", transaction.toString())
        }
        val good = AndroidLegacySnapshotCodec.Transaction("synthetic_transaction", "commit", before, next)
        for (bad in listOf(good.copy(id = "../escape"), good.copy(phase = "done"), good.copy(previous = "{}"), good.copy(next = "{}")))
            assertFailsWith<AppFailure> { AndroidLegacySnapshotCodec.encodeTransaction(bad) }
        val encoded = AndroidLegacySnapshotCodec.encodeTransaction(good)
        assertFailsWith<AppFailure> { AndroidLegacySnapshotCodec.decodeTransaction(encoded.dropLast(1)) }
        assertFailsWith<AppFailure> { AndroidLegacySnapshotCodec.decodeTransaction(encoded.dropLast(1) + ",\"phase\":\"rollback\"}") }
    }

    @Test fun strictUnicodeDuplicateKeysDepthAndUtf8SizeApplyToPreservedOpaqueFields() {
        val source = legacy().toString()
        for (bad in listOf(source + "true", source.dropLast(1) + ",\"v\":1}",
            source.dropLast(1) + ",\"opaque\":\"\uD800\"}",
            source.dropLast(1) + ",\"opaque\":" + "[".repeat(34) + "0" + "]".repeat(34) + "}"))
            assertFailsWith<AppFailure> { AndroidLegacySnapshotCodec.migrate(bad, ::digest) }
        val tooLarge = JsonObject(legacy() + ("syntheticLarge" to JsonPrimitive("合".repeat(400_000))))
        assertTrue(tooLarge.toString().length < AppSnapshotCodec.MAX_BYTES)
        assertFailsWith<AppFailure> { migrate(tooLarge) }
    }

    @Test fun authRevocationRemovesOnlyRequestedProofsAndKeepsAllSourceAndHistoryMetadata() {
        val before = AndroidLegacySnapshotCodec.snapshot(migrate(legacy()))
        val revoked = AndroidLegacySnapshotCodec.removeRevocationProofs(before.toString(), setOf(syntheticA.id))
        val after = AndroidLegacySnapshotCodec.snapshot(revoked)
        assertEquals(listOf(proof(syntheticB)), after.getValue("proofs").jsonArray.toList())
        for ((key, value) in before) if (key != "proofs") assertEquals(value, after[key], "Keep $key")
        assertEquals(AppSnapshotCodec.decode(before.toString()), AppSnapshotCodec.decode(revoked))
        AndroidLegacySnapshotCodec.validatePrepared(before.toString(), revoked)
        assertEquals(revoked, AndroidLegacySnapshotCodec.removeRevocationProofs(revoked, setOf(syntheticA.id)))
        assertEquals("STORAGE_REVOCATION", assertFailsWith<AppFailure> {
            AndroidLegacySnapshotCodec.removeRevocationProofs(before.toString(), setOf("synthetic_missing"))
        }.code)
        val transaction = AndroidLegacySnapshotCodec.Transaction("synthetic_auth_revocation", "commit", before.toString(), revoked)
        val recovered = AndroidLegacySnapshotCodec.decodeTransaction(AndroidLegacySnapshotCodec.encodeTransaction(transaction))
        assertEquals(after["proofs"], AndroidLegacySnapshotCodec.snapshot(recovered.next)["proofs"])
        assertEquals(before["proofs"], AndroidLegacySnapshotCodec.snapshot(recovered.previous!!)["proofs"])
    }

    @Test fun attemptedUploadTombstonesRemainDurableAcrossRepositoryProjectionAndExplicitUpdates() {
        val key = "feature.upload-attempts.v1"
        val first = JsonArray(listOf(JsonPrimitive("1".repeat(64))))
        val before = JsonObject(AndroidLegacySnapshotCodec.snapshot(migrate(legacy())) + (key to first)).toString()
        val projected = AppSnapshotCodec.encode(AppSnapshotCodec.decode(before).copy(mapVisible = true))
        assertEquals(first, AndroidLegacySnapshotCodec.snapshot(AndroidLegacySnapshotCodec.preserve(before, projected))[key])
        val appended = JsonArray(first + JsonPrimitive("2".repeat(64)))
        val explicit = JsonObject(Json.parseToJsonElement(projected).jsonObject + (key to appended)).toString()
        assertEquals(appended, AndroidLegacySnapshotCodec.snapshot(AndroidLegacySnapshotCodec.preserve(before, explicit))[key])
    }

    @Test fun repeatedMigrationAndProjectionRepairAreIdempotentAndDigestConflictsFailClosed() {
        val first = migrate(legacy()); assertEquals(first, AndroidLegacySnapshotCodec.migrate(first, ::digest))
        val attached = AndroidLegacySnapshotCodec.attachLegacy(first, first, sourceDigest)
        assertEquals(attached, AndroidLegacySnapshotCodec.attachLegacy(attached, first, sourceDigest))
        assertEquals(attached, AndroidLegacySnapshotCodec.preserve(attached, attached))
        val conflicting = AndroidLegacySnapshotCodec.withSourceDigest(first, "0".repeat(64))
        assertFailsWith<AppFailure> { AndroidLegacySnapshotCodec.preserve(attached, conflicting) }
    }
}
