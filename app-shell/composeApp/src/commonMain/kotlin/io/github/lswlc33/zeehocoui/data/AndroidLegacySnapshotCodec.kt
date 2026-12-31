package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*

/** Android host transaction participant. All calls run on IO, must be idempotent and never log payloads.
 * prepare saves its own rollback journal before changing native files and returns the complete snapshot,
 * including any new retention metadata. It must not change the requested AppState projection.
 * commit publishes native authority only after the shared snapshot has passed durable readback.
 * rollback must also accept a transaction whose prepare never started. Preserve all source archives. */
public interface AndroidStorageBridge {
    public fun prepareLegacySnapshot(source: String): String = source
    public fun prepare(transactionId: String, previousSnapshot: String?, nextSnapshot: String): String
    public fun commit(transactionId: String, nextSnapshot: String)
    public fun rollback(transactionId: String, previousSnapshot: String?)
    /** True only when this participant has durably published exactly this canonical snapshot. */
    public fun isReconciled(snapshot: String): Boolean = false
}

/** Fresh server verification is a call argument, never a restorable field in snapshot JSON. */
public interface AndroidVerifiedStorageBridge : AndroidStorageBridge {
    public fun prepareVerified(transactionId: String, previousSnapshot: String?, nextSnapshot: String,
        verifiedAccountIds: Set<String>): String
}

/** Retained identity lookups and true auth revocations share the native transaction journal. */
public interface AndroidRetainedStorageBridge : AndroidStorageBridge {
    public fun retainedAccountId(userId: String): String?
    public fun prepareRevoked(transactionId: String, previousSnapshot: String?, nextSnapshot: String,
        accountIds: Set<String>): String
}

/** Lossless private-file compatibility, separate from user account-only imports.
 * Retired/proof rows preserve evidence; they never authorize a restored account or archived task. */
public object AndroidLegacySnapshotCodec {
    public const val SOURCE_DIGEST_KEY: String = "android.legacy-source-sha256.v1"
    private const val OBSOLETE_VERIFICATION_KEY = "android.verified-account-ids.v1"
    public const val MAX_TRANSACTION_BYTES: Int = AppSnapshotCodec.MAX_BYTES * 4 + 4096
    private const val MIN_RETAIN_MS = 30L * 24 * 60 * 60 * 1000
    private val idPattern = Regex("[A-Za-z0-9_-]{1,80}")
    private val digestPattern = Regex("[0-9a-f]{64}")
    private val managed = setOf("v", "active", "selectedVin", "selectedVehicleAccountId", "accounts",
        "vehicleMemberships", "history", AppSnapshotCodec.MAP_VISIBILITY_KEY, OBSOLETE_VERIFICATION_KEY, SOURCE_DIGEST_KEY)

    /** digest is SHA-256 over the supplied UTF-8 string, rendered as lowercase hex. */
    public fun migrate(source: String, digest: (String) -> String): String {
        val root = document(source)
        version(root)
        val accounts = root.array("accounts").map { item ->
            val row = item as? JsonObject ?: fail("LEGACY_FIELDS")
            val uid = row["userid"] as? JsonPrimitive ?: fail("ACCOUNT_USERID")
            val normalizedUid = if (uid.isString) uid.content else {
                if (uid is JsonNull || uid.booleanOrNull != null) fail("ACCOUNT_USERID")
                val raw = uid.content
                if (raw.contains('.') || raw.contains('e', true)) raw.toDoubleOrNull()?.takeIf(Double::isFinite)?.toString()
                    ?: fail("ACCOUNT_USERID")
                else raw.toLongOrNull()?.toString() ?: raw.toDoubleOrNull()?.takeIf(Double::isFinite)?.toString()
                    ?: fail("ACCOUNT_USERID")
            }
            JsonObject(row + mapOf("userid" to JsonPrimitive(normalizedUid),
                "token" to JsonPrimitive(AppCredentials.cleanToken(row.string("token")))))
        }
        val members = root.optionalArray("vehicleMemberships")
        // Older canonical files may need the host's verified NativeStore cache. Never guess an owner.
        val selected = root.optionalString("selectedVin")
        val owner = root.optionalString("selectedVehicleAccountId")
        val candidate = JsonObject((root - OBSOLETE_VERIFICATION_KEY) + mapOf(
            "accounts" to JsonArray(accounts), "vehicleMemberships" to members,
            "selectedVin" to JsonPrimitive(selected), "selectedVehicleAccountId" to JsonPrimitive(owner),
            "history" to root.optionalArray("history"),
            AppSnapshotCodec.MAP_VISIBILITY_KEY to JsonPrimitive(false),
        ))
        val state = AppSnapshotCodec.decode(candidate.toString())
        validateRetention(candidate, state.accounts, digest)
        return candidate.toString()
    }

    /** A host may hydrate only a missing membership cache or an empty selected-owner field.
     * Original account, vehicle, retention and unknown fields must remain equal as JSON values. */
    public fun validateLegacyPreparation(source: String, prepared: String) {
        val before = document(source); val after = document(prepared)
        for ((key, value) in before) {
            if (key == "selectedVehicleAccountId" && value == JsonPrimitive("") && key in after) continue
            if (after[key] != value) fail("LEGACY_PREPARATION")
        }
        if (after.keys.any { it !in before && it !in setOf("vehicleMemberships", "selectedVehicleAccountId") }) fail("LEGACY_PREPARATION")
    }

    /** Strips the obsolete JSON evidence format. Only the typed live-verification call is trusted. */
    public fun withoutVerificationClaims(value: String): String = Checks().stripClaims(value)

    public fun validateVerifiedAccounts(value: String, verifiedAccountIds: Set<String>): Set<String> =
        Checks().verifiedAccounts(value, verifiedAccountIds)

    public fun validateRevocationAccounts(value: String, accountIds: Set<String>): Set<String> {
        val ids = AppSnapshotCodec.decode(value).accounts.map { it.id }.toSet()
        if (!accountIds.all { Regex("[A-Za-z0-9_-]{1,80}").matches(it) && it in ids }) fail("STORAGE_REVOCATION")
        return accountIds.toSet()
    }

    /** Removes only the requested proof rows while preserving every other canonical field and source extension. */
    public fun removeRevocationProofs(value: String, accountIds: Set<String>): String {
        val root = snapshot(value)
        validateRevocationAccounts(value, accountIds)
        val proofs = root.optionalArray("proofs").filter { element ->
            val row = element as? JsonObject ?: fail("RETENTION_FIELDS")
            row.string("id") !in accountIds
        }
        return JsonObject(root + ("proofs" to JsonArray(proofs))).toString().also { snapshot(it) }
    }

    /** Native JSON serializers may rewrite numeric spellings (48.0 -> 48) or lose opaque precision.
     * Merge only native-owned metadata into the strict requested tree; never round-trip its fields through org.json. */
    public fun enrichPreparedSnapshot(requested: String, retiredJson: String, proofsJson: String): String {
        val checks = Checks()
        val candidate = checks.stripClaims(requested)
        val root = checks.document(candidate).root
        val retired = StrictJson.parse(retiredJson, AppSnapshotCodec.MAX_BYTES) as? JsonArray ?: fail("RETENTION_FIELDS")
        val proofs = StrictJson.parse(proofsJson, AppSnapshotCodec.MAX_BYTES) as? JsonArray ?: fail("RETENTION_FIELDS")
        val prepared = JsonObject(root + mapOf("retired" to retired, "proofs" to proofs)).toString()
        checks.validate(candidate, prepared)
        return prepared
    }

    /** A participant may enrich retention metadata without changing the requested state or dropping content. */
    public fun validatePrepared(candidate: String, prepared: String) = Checks().validate(candidate, prepared)

    /** Keeps unsupported root metadata and row extensions when the repository re-encodes AppState. */
    public fun preserve(previous: String?, next: String): String = preserve(previous, next, Checks())

    internal fun preserve(previous: String?, next: String, checks: Checks): String {
        val clean = checks.stripClaims(next)
        val incoming = checks.document(clean).root
        if (previous == null) return clean
        val old = checks.document(previous).root
        val oldAccounts = old.array("accounts").associateBy { (it as JsonObject).string("id") }
        val accounts = incoming.array("accounts").map { item ->
            val row = item as JsonObject
            val before = oldAccounts[row.string("id")] as? JsonObject
            if (before != null && before.string("userid") == row.string("userid") && before.string("token") == row.string("token"))
                JsonObject(before + row) else row
        }
        if (SOURCE_DIGEST_KEY in old && SOURCE_DIGEST_KEY in incoming && old[SOURCE_DIGEST_KEY] != incoming[SOURCE_DIGEST_KEY]) fail("LEGACY_DIGEST")
        // AppSnapshotCodec.encode omits this managed marker; keep it from the archive on ordinary writes.
        val sourceDigestFallback = if (SOURCE_DIGEST_KEY in incoming) emptyMap<String, JsonElement>()
            else old[SOURCE_DIGEST_KEY]?.let { mapOf(SOURCE_DIGEST_KEY to it) } ?: emptyMap()
        val result = JsonObject(old.filterKeys { it !in managed } + incoming + retention(old, incoming) +
            ("accounts" to JsonArray(accounts)) + sourceDigestFallback)
        return result.toString().also { checks.document(it) }
    }

    /** Completes metadata preservation for an installation that already wrote an earlier KMP projection.
     * Current accounts/selection/privacy remain authoritative; source data is separately archived intact. */
    public fun attachLegacy(current: String, legacy: String, sourceDigest: String): String {
        if (!digestPattern.matches(sourceDigest)) fail("LEGACY_DIGEST")
        val old = snapshot(legacy)
        val next = snapshot(preserve(legacy, current))
        val owners = next.array("accounts").associate { item ->
            val row = item as JsonObject; row.string("id") to row.string("userid")
        }
        val sourceOwners = old.array("accounts").associate { item ->
            val row = item as? JsonObject ?: fail("LEGACY_FIELDS"); row.string("id") to (row["userid"] as JsonPrimitive).content
        }
        val sourceVehicles = old.optionalArray("vehicleMemberships").associate { item ->
            val row = item as? JsonObject ?: fail("LEGACY_FIELDS")
            (row.string("ownerAccountId") to (row["vehicle"] as JsonObject).string("vinNo")) to row
        }
        val vehicles = next.optionalArray("vehicleMemberships").map { item ->
            val row = item as JsonObject; val owner = row.string("ownerAccountId"); val raw = row["vehicle"] as JsonObject
            val source = sourceVehicles[owner to raw.string("vinNo")]?.get("vehicle") as? JsonObject
            if (source != null && owners[owner] == sourceOwners[owner]) JsonObject(row + ("vehicle" to JsonObject(source + raw))) else row
        }
        return JsonObject(old.filterKeys { it !in managed } + next + mapOf(
            "vehicleMemberships" to JsonArray(vehicles), SOURCE_DIGEST_KEY to JsonPrimitive(sourceDigest),
        )).toString().also { snapshot(it) }
    }

    public fun withSourceDigest(snapshot: String, digest: String): String {
        if (!digestPattern.matches(digest)) fail("LEGACY_DIGEST")
        return JsonObject(this.snapshot(snapshot) + (SOURCE_DIGEST_KEY to JsonPrimitive(digest))).toString().also { this.snapshot(it) }
    }

    /** Both views come from the same bounded, duplicate-key rejecting parse. */
    public class CheckedSnapshot internal constructor(val root: JsonObject, val state: AppState) {
        override fun toString(): String = "CheckedSnapshot(redacted)"
    }

    public fun inspect(text: String): CheckedSnapshot {
        val root = document(text)
        val state = AppSnapshotCodec.decodeRoot(root)
        validateRetention(root)
        root[SOURCE_DIGEST_KEY]?.let { value ->
            val primitive = value as? JsonPrimitive ?: fail("LEGACY_DIGEST")
            if (!primitive.isString || !digestPattern.matches(primitive.content)) fail("LEGACY_DIGEST")
        }
        return CheckedSnapshot(root, state)
    }

    public fun snapshot(text: String): JsonObject = inspect(text).root

    /** Owned by one synchronous storage transaction. Never shared between calls or kept by the store. */
    internal class Checks {
        private val checked = mutableMapOf<String, CheckedSnapshot>()
        fun document(text: String): CheckedSnapshot = checked.getOrPut(text) { inspect(text) }

        fun stripClaims(text: String): String {
            val root = document(text).root
            // Canonicalize even when no field was removed. Android JSON can escape slashes.
            val normalized = if (OBSOLETE_VERIFICATION_KEY in root) JsonObject(root - OBSOLETE_VERIFICATION_KEY) else root
            return normalized.toString()
        }

        fun verifiedAccounts(text: String, ids: Set<String>): Set<String> {
            val accounts = document(text).state.accounts
            if (!ids.all { id -> accounts.any { it.id == id } }) fail("STORAGE_VERIFICATION")
            return ids.toSet()
        }

        fun validate(candidate: String, prepared: String) {
            val before = document(candidate)
            val after = document(prepared)
            if (before.state != after.state) fail("STORAGE_BRIDGE")
            for ((key, value) in before.root) {
                if (key != "retired" && key != "proofs" && after.root[key] != value) fail("STORAGE_BRIDGE")
            }
            if (!after.root.optionalArray("retired").containsAll(before.root.optionalArray("retired"))) fail("STORAGE_BRIDGE")
        }
    }

    public data class Transaction(val id: String, val phase: String, val previous: String?, val next: String) {
        override fun toString(): String = "AndroidStorageTransaction(redacted)"
    }

    public fun encodeTransaction(value: Transaction): String = encodeTransaction(value, Checks())

    internal fun encodeTransaction(value: Transaction, checks: Checks): String {
        if (!Regex("[A-Za-z0-9_-]{1,80}").matches(value.id) || value.phase !in setOf("prepare", "commit", "rollback")) fail("STORAGE_JOURNAL")
        value.previous?.let { checks.document(it) }
        checks.document(value.next)
        return buildJsonObject {
            put("v", 1); put("id", value.id); put("phase", value.phase)
            put("previous", value.previous?.let(::JsonPrimitive) ?: JsonNull); put("next", value.next)
        }.toString().also { if (it.encodeToByteArray().size > MAX_TRANSACTION_BYTES) fail("STORAGE_SIZE") }
    }

    public fun decodeTransaction(text: String): Transaction {
        val root = StrictJson.parse(text, MAX_TRANSACTION_BYTES) as? JsonObject ?: fail("STORAGE_JOURNAL")
        if (root.keys != setOf("v", "id", "phase", "previous", "next")) fail("STORAGE_JOURNAL")
        version(root)
        val previous = if (root["previous"] is JsonNull) null else root.string("previous")
        return Transaction(root.string("id"), root.string("phase"), previous, root.string("next")).also { encodeTransaction(it) }
    }

    private fun retention(before: JsonObject, after: JsonObject): Map<String, JsonElement> {
        val out = linkedMapOf<String, JsonElement>()
        for ((key, identity) in listOf("retired" to "archiveId", "proofs" to "id")) {
            if (key !in before && key !in after) continue
            val rows = linkedMapOf<String, JsonElement>()
            for (element in before.optionalArray(key) + after.optionalArray(key)) {
                val row = element as? JsonObject ?: fail("RETENTION_FIELDS")
                val id = row.string(identity)
                val previous = rows[id]
                if (previous != null && previous != row) fail("RETENTION_CONFLICT")
                rows[id] = row
            }
            out[key] = JsonArray(rows.values.toList())
        }
        return out
    }

    private fun document(text: String): JsonObject = StrictJson.parse(text, AppSnapshotCodec.MAX_BYTES) as? JsonObject ?: fail("LEGACY_FIELDS")
    private fun version(root: JsonObject) {
        val version = root["v"] as? JsonPrimitive ?: fail("LEGACY_VERSION")
        if (version.isString || version.intOrNull != 1) fail("LEGACY_VERSION")
    }
    private fun JsonObject.array(key: String): JsonArray = this[key] as? JsonArray ?: fail("LEGACY_FIELDS")
    private fun JsonObject.optionalArray(key: String): JsonArray = if (key in this) array(key) else JsonArray(emptyList())
    private fun JsonObject.optionalString(key: String): String = if (key in this) string(key) else ""
    private fun JsonObject.long(key: String): Long = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: fail("RETENTION_FIELDS")
    private fun strings(row: JsonObject, key: String): List<String> = row.array(key).map {
        val value = it as? JsonPrimitive ?: fail("RETENTION_FIELDS")
        if (!value.isString) fail("RETENTION_FIELDS")
        value.content
    }.also { if (it.size > 1000 || it.distinct().size != it.size) fail("RETENTION_FIELDS") }

    private fun validateRetention(root: JsonObject, accounts: List<AppAccount>? = null, digest: ((String) -> String)? = null) {
        val retiredIds = mutableSetOf<String>()
        root.optionalArray("retired").forEach { item ->
            val row = item as? JsonObject ?: fail("RETENTION_FIELDS")
            if (row.keys != setOf("id", "uidDigest", "removedAt", "protectUntil", "archiveId", "vehicleKeys")) fail("RETENTION_FIELDS")
            val id = row.string("id"); val uid = row.string("uidDigest"); val archive = row.string("archiveId")
            val removed = row.long("removedAt"); val until = row.long("protectUntil")
            if (!idPattern.matches(id) || !digestPattern.matches(uid) || !Regex("[0-9a-f]{32}").matches(archive) || !retiredIds.add(archive) ||
                removed <= 0 || removed > Long.MAX_VALUE - MIN_RETAIN_MS || until < removed + MIN_RETAIN_MS ||
                strings(row, "vehicleKeys").any { !Regex("scope:[0-9a-f]{64}").matches(it) }) fail("RETENTION_RECORD")
            if (accounts != null && digest != null && accounts.any { it.id == id && digest(("coui-retained-uid-v1" + 0.toChar()) + it.userid) != uid }) fail("RETENTION_RECORD")
        }
        val proofIds = mutableSetOf<String>()
        root.optionalArray("proofs").forEach { item ->
            val row = item as? JsonObject ?: fail("RETENTION_FIELDS")
            val fields = setOf("id", "uidDigest", "credentialDigest", "vins")
            if (row.keys != fields && row.keys != fields + "historyVins") fail("RETENTION_FIELDS")
            val id = row.string("id"); val uid = row.string("uidDigest"); val credential = row.string("credentialDigest")
            val vins = strings(row, "vins"); val history = if ("historyVins" in row) strings(row, "historyVins") else vins
            if (!idPattern.matches(id) || !proofIds.add(id) || !digestPattern.matches(uid) || !digestPattern.matches(credential) ||
                !history.containsAll(vins) || history.any { !AppSnapshotCodec.validVin(it) }) fail("RETENTION_PROOF")
            if (accounts != null && digest != null && accounts.none { it.id == id &&
                digest(("coui-retained-uid-v1" + 0.toChar()) + it.userid) == uid &&
                digest(("coui-active-proof-v1" + 0.toChar()) + it.token) == credential }) fail("RETENTION_PROOF")
        }
    }
}
