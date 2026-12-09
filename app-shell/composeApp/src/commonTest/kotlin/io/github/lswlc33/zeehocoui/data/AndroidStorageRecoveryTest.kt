package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

/** Synthetic snapshots only: exercise production codecs across writes and persisted recovery boundaries. */
class AndroidStorageRecoveryTest {
    private val digest = "f".repeat(64)
    private val sourceKey = AndroidLegacySnapshotCodec.SOURCE_DIGEST_KEY
    private val opaque = buildJsonObject {
        put("url", "https://synthetic.invalid/retained/source")
        put("pendingOperation", "archive-only")
        put("values", JsonArray(listOf(JsonPrimitive("合成/😀"), JsonPrimitive(17))))
    }

    private fun archived(): String = JsonObject(
        AndroidLegacySnapshotCodec.snapshot(AppSnapshotCodec.encode(syntheticState())) +
            ("syntheticRetained" to opaque),
    ).toString()

    @Test fun repositoryProjectionAndNativeReserializationKeepSourceAcrossRepeatedRecovery() {
        val original = archived()
        var durable = AndroidLegacySnapshotCodec.withSourceDigest(original, digest)
        for (round in 1..8) {
            val restored = AppSnapshotCodec.decode(durable)
            val requested = AppSnapshotCodec.encode(restored.copy(mapVisible = round % 2 == 0))
            // Ordinary repository writes intentionally encode AppState, which has no Android metadata.
            assertFalse(sourceKey in AndroidLegacySnapshotCodec.snapshot(requested))
            val candidate = AndroidLegacySnapshotCodec.preserve(durable, requested)
            val prepared = AndroidLegacySnapshotCodec.enrichPreparedSnapshot(candidate, "[]", "[]").replace("/", "\\/")
            val next = AndroidLegacySnapshotCodec.withoutVerificationClaims(prepared)
            AndroidLegacySnapshotCodec.validatePrepared(candidate, next)
            val journal = AndroidLegacySnapshotCodec.encodeTransaction(
                AndroidLegacySnapshotCodec.Transaction("synthetic_write_$round", "commit", durable, next),
            )
            val recovered = AndroidLegacySnapshotCodec.decodeTransaction(journal)
            assertEquals(durable, recovered.previous)
            assertEquals(JsonPrimitive(digest), AndroidLegacySnapshotCodec.snapshot(recovered.next)[sourceKey])
            assertEquals(opaque, AndroidLegacySnapshotCodec.snapshot(recovered.next)["syntheticRetained"])
            assertEquals(round % 2 == 0, AppSnapshotCodec.decode(recovered.next).mapVisible)
            durable = recovered.next
        }
    }

    @Test fun earlierProjectionMissingMarkerCanRecoverWithoutOverwritingCurrentSelection() {
        val original = archived()
        val source = AndroidLegacySnapshotCodec.withSourceDigest(original, digest)
        val currentState = AppSnapshotCodec.decode(source).copy(
            currentAccountId = syntheticB.id, selectedVehicleAccountId = syntheticB.id, mapVisible = true,
        )
        val earlierProjection = AppSnapshotCodec.encode(currentState)
        assertFalse(sourceKey in AndroidLegacySnapshotCodec.snapshot(earlierProjection))
        val repaired = AndroidLegacySnapshotCodec.attachLegacy(earlierProjection, source, digest)
        var durable = repaired
        repeat(4) {
            val projected = AppSnapshotCodec.encode(AppSnapshotCodec.decode(durable))
            durable = AndroidLegacySnapshotCodec.preserve(durable, projected)
            assertEquals(AndroidLegacySnapshotCodec.snapshot(repaired), AndroidLegacySnapshotCodec.snapshot(durable))
        }
        assertEquals(currentState, AppSnapshotCodec.decode(durable))
        assertEquals(JsonPrimitive(digest), AndroidLegacySnapshotCodec.snapshot(durable)[sourceKey])
        assertEquals(opaque, AndroidLegacySnapshotCodec.snapshot(durable)["syntheticRetained"])
    }

    @Test fun rollbackJournalKeepsPreviousBytesAndRejectsConflictingSourceInsteadOfRepairingItAway() {
        val previous = AndroidLegacySnapshotCodec.withSourceDigest(archived(), digest)
        val candidate = AndroidLegacySnapshotCodec.preserve(previous,
            AppSnapshotCodec.encode(AppSnapshotCodec.decode(previous).copy(mapVisible = true)))
        assertNotEquals(previous, candidate)
        val pending = AndroidLegacySnapshotCodec.encodeTransaction(
            AndroidLegacySnapshotCodec.Transaction("synthetic_rollback", "rollback", previous, candidate),
        )
        val recovered = AndroidLegacySnapshotCodec.decodeTransaction(pending)
        assertEquals("rollback", recovered.phase)
        assertEquals(previous, recovered.previous)
        assertEquals(candidate, recovered.next)
        val conflicting = AndroidLegacySnapshotCodec.withSourceDigest(candidate, "0".repeat(64))
        assertEquals("LEGACY_DIGEST", assertFailsWith<AppFailure> {
            AndroidLegacySnapshotCodec.preserve(previous, conflicting)
        }.code)
        assertFailsWith<AppFailure> { AndroidLegacySnapshotCodec.decodeTransaction(pending.dropLast(1)) }
        assertEquals(previous, recovered.previous)
        assertEquals(opaque, AndroidLegacySnapshotCodec.snapshot(recovered.previous!!)["syntheticRetained"])
    }

    @Test fun nativeRetentionEnrichmentPreservesIntegralHistoryDoublesThatPreviouslyFailedValidation() {
        val state = syntheticState(false).copy(history = listOf(AppHistorySample(
            syntheticA.id, syntheticA.id, SYNTHETIC_VEHICLE, 1_800_000_000_000L,
            voltage = 48.0, temperatureC = null, soc = 69.0,
        )))
        val candidate = AndroidLegacySnapshotCodec.withSourceDigest(AppSnapshotCodec.encode(state), digest)
        // Reproduce Android JSONObject.numberToString: integral Doubles lose their .0 suffix.
        val lossyNative = candidate.replace("\"v\":48.0", "\"v\":48").replace("\"soc\":69.0", "\"soc\":69")
        assertNotEquals(candidate, lossyNative)
        assertEquals(AppSnapshotCodec.decode(candidate), AppSnapshotCodec.decode(lossyNative))
        assertEquals("STORAGE_BRIDGE", assertFailsWith<AppFailure> {
            AndroidLegacySnapshotCodec.validatePrepared(candidate, lossyNative)
        }.code)
        val prepared = AndroidLegacySnapshotCodec.enrichPreparedSnapshot(candidate, "[]", "[]")
        val before = AndroidLegacySnapshotCodec.snapshot(candidate)
        val after = AndroidLegacySnapshotCodec.snapshot(prepared)
        assertEquals(before["history"], after["history"])
        assertEquals(before[sourceKey], after[sourceKey])
        AndroidLegacySnapshotCodec.validatePrepared(candidate, prepared)
        val pending = AndroidLegacySnapshotCodec.Transaction("synthetic_history_commit", "commit", candidate, prepared)
        assertEquals(prepared, AndroidLegacySnapshotCodec.decodeTransaction(AndroidLegacySnapshotCodec.encodeTransaction(pending)).next)
    }

    @Test fun nativeRetentionEnrichmentKeepsRawVehicleAndOpaquePrecisionAndExplicitNulls() {
        val raw = Json.parseToJsonElement("""{"voltage":73.0,"scale":1e3,"counter":9007199254740993,"precise":123.000000000000001,"optional":null,"negativeZero":-0.0}""").jsonObject
        val initial = syntheticState(false)
        val state = initial.copy(vehicles = initial.vehicles.map { it.copy(raw = raw) })
        val source = AndroidLegacySnapshotCodec.snapshot(AppSnapshotCodec.encode(state))
        val candidate = AndroidLegacySnapshotCodec.withSourceDigest(JsonObject(source + ("syntheticPrecision" to raw)).toString(), digest)
        val prepared = AndroidLegacySnapshotCodec.enrichPreparedSnapshot(candidate, "[]", "[]")
        val before = AndroidLegacySnapshotCodec.snapshot(candidate)
        val after = AndroidLegacySnapshotCodec.snapshot(prepared)
        for ((key, value) in before) assertEquals(value, after[key], "Preserve requested category $key")
        assertEquals("9007199254740993", after.getValue("syntheticPrecision").jsonObject.getValue("counter").toString())
        assertEquals(JsonNull, after.getValue("syntheticPrecision").jsonObject["optional"])
        val altered = JsonObject(after + ("syntheticPrecision" to JsonObject(raw + ("counter" to JsonPrimitive(9007199254740992L)))))
        assertEquals(AppSnapshotCodec.decode(prepared), AppSnapshotCodec.decode(altered.toString()))
        assertEquals("STORAGE_BRIDGE", assertFailsWith<AppFailure> {
            AndroidLegacySnapshotCodec.validatePrepared(candidate, altered.toString())
        }.code)
    }

    @Test fun nativeRetentionEnrichmentRejectsDroppedRetiredRowsAndMalformedMetadata() {
        val removedAt = 1_800_000_000_000L
        val retired = buildJsonObject {
            put("id", "synthetic_retired"); put("uidDigest", "e".repeat(64))
            put("removedAt", removedAt); put("protectUntil", removedAt + 30L * 24 * 60 * 60 * 1000)
            put("archiveId", "e".repeat(32))
            put("vehicleKeys", JsonArray(listOf(JsonPrimitive("scope:" + "e".repeat(64)))))
        }
        val rows = JsonArray(listOf(retired))
        val candidate = JsonObject(AndroidLegacySnapshotCodec.snapshot(archived()) + ("retired" to rows)).toString()
        assertEquals("STORAGE_BRIDGE", assertFailsWith<AppFailure> {
            AndroidLegacySnapshotCodec.enrichPreparedSnapshot(candidate, "[]", "[]")
        }.code)
        val prepared = AndroidLegacySnapshotCodec.enrichPreparedSnapshot(candidate, rows.toString(), "[]")
        assertEquals(rows, AndroidLegacySnapshotCodec.snapshot(prepared)["retired"])
        for (bad in listOf("{}", "[null]")) assertFailsWith<AppFailure> {
            AndroidLegacySnapshotCodec.enrichPreparedSnapshot(candidate, rows.toString(), bad)
        }
    }
}
