package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import io.github.lswlc33.zeehocoui.data.AndroidLegacySnapshotCodec
import io.github.lswlc33.zeehocoui.data.AndroidVerifiedStorageBridge
import io.github.lswlc33.zeehocoui.data.AndroidRetainedStorageBridge
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

// Temporary MuMu diagnostics: debug builds emit fixed stages only.
private const val STORAGE_DIAGNOSTICS_TAG = "COUI_KMP_STORAGE"

private enum class NativeBridgeDiagnosticStage {
    LEGACY_PREPARE_FAILED, RETAINED_READ_FAILED, PREPARE_FAILED, COMMIT_FAILED, ROLLBACK_FAILED, SYNC_FAILED,
    COMMIT_TRANSACTION_MISSING, COMMIT_SNAPSHOT_MISMATCH, COMMIT_PHASE_MISMATCH,
}

/** Compare the complete strict JSON documents; spelling and object key order are not transaction content. */
internal fun nativeSnapshotJsonEquals(left: String, right: String): Boolean =
    AndroidLegacySnapshotCodec.snapshot(left) == AndroidLegacySnapshotCodec.snapshot(right)

/** Durable participant for the one AppRepository. It never constructs the retired Android repository.
 * Store serializes prepare -> shared durable readback -> commit, or rollback after failure.
 * Proofs may only be created from the live verified-account set supplied by writeVerified. */
internal class AndroidKmpNativeBridge(context: Context) : AndroidVerifiedStorageBridge, AndroidRetainedStorageBridge {
    private val app = context.applicationContext
    private val canonicalFile = File(app.filesDir, "coui_accounts_v1.json")
    private val canonical = AtomicFile(canonicalFile)
    private val journalFile = File(app.filesDir, "coui_kmp_native_bridge_v1.pending.json")
    private val journal = AtomicFile(journalFile)
    private val lock = locks.computeIfAbsent(app.filesDir.absolutePath) { Any() }
    private val storage = CouiAccountStorage(app)

    override fun prepareLegacySnapshot(source: String): String = safe(NativeBridgeDiagnosticStage.LEGACY_PREPARE_FAILED) {
        synchronized(lock) {
            AccountBackupCodec.parseStrict(source, CouiAccountStorage.MAX_BYTES)
            val root = JSONObject(source)
            if (!root.has("vehicleMemberships")) {
                val accounts = accountRows(root)
                // This helper checks exact stable id/token/uid against the canonical NativeStore route.
                val restored = restoreCouiRoutes(app, accounts)
                root.put("vehicleMemberships", JSONArray(restored.map { vehicle ->
                    JSONObject().put("ownerAccountId", vehicle.ownerAccountId).put("vehicle", vehicle.raw)
                }))
                val vin = root.optString("selectedVin", "")
                if (vin.isNotEmpty() && root.optString("selectedVehicleAccountId", "").isEmpty()) {
                    val owners = restored.filter { it.vin == vin }.map { it.ownerAccountId }.distinct()
                    check(owners.size == 1) { "NATIVE_LEGACY_SELECTION" }
                    root.put("selectedVehicleAccountId", owners.single())
                }
            }
            root.toString()
        }
    }

    override fun prepare(transactionId: String, previousSnapshot: String?, nextSnapshot: String): String =
        prepareVerified(transactionId, previousSnapshot, nextSnapshot, emptySet())

    override fun prepareVerified(
        transactionId: String, previousSnapshot: String?, nextSnapshot: String, verifiedAccountIds: Set<String>,
    ): String = prepareNative(transactionId, previousSnapshot, nextSnapshot, verifiedAccountIds, emptySet())

    override fun retainedAccountId(userId: String): String? = safe(NativeBridgeDiagnosticStage.RETAINED_READ_FAILED) {
        synchronized(lock) {
            val saved = storage.load()
            saved.accounts.firstOrNull { it.userid == userId }?.id ?: CouiAccountRetention.restoredId(saved, userId)
        }
    }

    override fun prepareRevoked(
        transactionId: String, previousSnapshot: String?, nextSnapshot: String, accountIds: Set<String>,
    ): String = prepareNative(transactionId, previousSnapshot, nextSnapshot, emptySet(), accountIds)

    private fun prepareNative(
        transactionId: String, previousSnapshot: String?, nextSnapshot: String, verifiedAccountIds: Set<String>, revokedAccountIds: Set<String>,
    ): String = safe(NativeBridgeDiagnosticStage.PREPARE_FAILED) {
        synchronized(lock) {
            transactionId(transactionId)
            val requested = AndroidLegacySnapshotCodec.inspect(nextSnapshot)
            val nextState = requested.state
            check((verifiedAccountIds + revokedAccountIds).all { id -> nextState.accounts.any { it.id == id } }) { "NATIVE_VERIFIED_ACCOUNT" }
            check(verifiedAccountIds.intersect(revokedAccountIds).isEmpty()) { "NATIVE_VERIFIED_ACCOUNT" }
            val existing = try { readJournal() } catch (_: Exception) { journal.delete(); null }
            if (existing?.optString("id") == transactionId) {
                check(existing.getString("requested") == digest(nextSnapshot)) { "NATIVE_TRANSACTION_MISMATCH" }
                existing.optString("final", "").takeIf { it.isNotEmpty() }?.let { return@synchronized it }
                // A process interruption during prepare must roll back before another attempt.
                error("NATIVE_PREPARE_INCOMPLETE")
            }
            if (existing != null && existing.optString("phase") !in setOf("committed", "rolled_back")) {
                // Recover an orphaned native bridge journal whose outer store journal was already cleared.
                rollbackJournalLocked(existing)
            }
            val original = try { readAtomic(canonical, CouiAccountStorage.MAX_BYTES) } catch (_: Exception) { null }
            val previous = try { storage.load() } catch (_: Exception) { CouiAccountStorage.Snapshot(emptyList(), "", "") }
            val pool = PanelStore.readState(app, AccountPool.KEY)
            check(pool.available) { "NATIVE_POOL_READ" }
            val authRaw = try { AndroidKmpNativeAuth.raw(app) } catch (_: Exception) {
                AndroidKmpNativeAuth.restore(app, null); null
            }
            val baseline = JSONObject().put("v", 1).put("id", transactionId).put("phase", "prepare")
                .put("requested", digest(nextSnapshot)).put("legacy", original ?: JSONObject.NULL).put("revoked", JSONArray(revokedAccountIds.toList()))
                .put("pool", pool.value ?: JSONObject.NULL).put("native", nativeProjection())
                .put("auth", authRaw ?: JSONObject.NULL).put("removed", JSONArray())
            writeAtomic(journal, baseline.toString(), MAX_JOURNAL_BYTES)
            val accounts = nextState.accounts.map { CouiAccount(it.id, it.token, it.userid, it.name, it.confirmedName) }
            check(accounts.none { account -> previous.accounts.any { it.id == account.id && it.userid != account.userid } }) { "NATIVE_ACCOUNT_NAMESPACE" }
            val removed = previous.accounts.filter { old -> accounts.none { it.id == old.id && it.userid == old.userid } }
            // The initial before-image already records an empty removal set.
            if (removed.isNotEmpty()) {
                baseline.put("removed", JSONArray(removed.map { it.id }))
                writeAtomic(journal, baseline.toString(), MAX_JOURNAL_BYTES)
            }
            removed.forEach { CouiAccountRetention.beginRemoval(app, it.id) }
            val retired = previous.retired.toMutableList()
            if (removed.isNotEmpty()) NativeStore.retentionLocked(app) {
                removed.forEach { account ->
                    val frozen = CouiAccountRetention.freeze(app, account,
                        previous.vehicles.orEmpty().filter { it.ownerAccountId == account.id }.map { it.vin })
                    retired += frozen
                    // Each completed freeze is durable before preparing the next account.
                    baseline.put("frozen", JSONArray(retired.map(CouiAccountRetention::retiredJson)))
                    writeAtomic(journal, baseline.toString(), MAX_JOURNAL_BYTES)
                }
            }
            baseline.put("authNext", AndroidKmpNativeAuth.prepare(app, accounts, verifiedAccountIds, revokedAccountIds))
            // Keep the history tree out of org.json. Only the native-owned metadata needs conversion.
            val incomingRetired = requested.metadataRows("retired").map(CouiAccountRetention::decodeRetired)
            val retiredJson = JSONArray((retired + incomingRetired).distinctBy { it.archiveId }.map(CouiAccountRetention::retiredJson)).toString()
            val proofs = previous.proofs.filter { proof -> proof.id !in verifiedAccountIds && proof.id !in revokedAccountIds &&
                accounts.any { CouiAccountRetention.matches(proof, it) } }.toMutableList()
            // New principals and replaced credentials require this transaction's verified vehicle list.
            for (id in verifiedAccountIds) {
                val account = accounts.first { it.id == id }
                val vins = nextState.vehicles.filter { it.ownerAccountId == id }.map { it.vin }
                proofs += CouiAccountRetention.mergeHistory(previous, CouiAccountRetention.verified(account, vins))
            }
            val proofsJson = JSONArray(proofs.map(CouiAccountRetention::proofJson)).toString()
            val final = AndroidLegacySnapshotCodec.enrichPreparedSnapshot(nextSnapshot, retiredJson, proofsJson)
            val checked = AndroidLegacySnapshotCodec.inspect(final)
            check(checked.state == nextState) { "NATIVE_PROJECTION_CHANGED" }
            snapshot(checked) // Cross-check credential-bound retention metadata before shared commit.
            baseline.put("final", final).put("phase", "prepared")
            writeAtomic(journal, baseline.toString(), MAX_JOURNAL_BYTES)
            final
        }
    }

    override fun commit(transactionId: String, nextSnapshot: String) = safe(NativeBridgeDiagnosticStage.COMMIT_FAILED) {
        synchronized(lock) {
            transactionId(transactionId)
            val saved = readJournal()
            if (saved == null || saved.getString("id") != transactionId) {
                debugStorageStage(NativeBridgeDiagnosticStage.COMMIT_TRANSACTION_MISSING)
                error("NATIVE_TRANSACTION_MISSING")
            }
            if (saved.optString("phase") !in setOf("prepared", "committed")) {
                debugStorageStage(NativeBridgeDiagnosticStage.COMMIT_PHASE_MISMATCH)
                error("NATIVE_TRANSACTION_MISMATCH")
            }
            // org.json escapes slashes; the shared store reserializes through kotlinx JSON.
            // Compare every parsed field, including unknown data and retained proofs.
            if (!nativeSnapshotJsonEquals(saved.getString("final"), nextSnapshot)) {
                debugStorageStage(NativeBridgeDiagnosticStage.COMMIT_SNAPSHOT_MISMATCH)
                error("NATIVE_TRANSACTION_MISMATCH")
            }
            val removed = saved.getJSONArray("removed")
            // The shared store's durable canonical text is what a future cold start will read.
            val committedDigest = digest(nextSnapshot)
            if (saved.optString("phase") == "committed") {
                syncLocked(nextSnapshot, saved.getJSONArray("authNext"))
                for (i in 0 until removed.length()) CouiAccountRetention.endRemoval(app, removed.getString(i))
                if (saved.optString("committedDigest") != committedDigest) {
                    saved.put("committedDigest", committedDigest)
                    writeAtomic(journal, saved.toString(), MAX_JOURNAL_BYTES)
                }
                return@synchronized
            }
            for (i in 0 until removed.length()) CouiAccountRetention.beginRemoval(app, removed.getString(i))
            syncLocked(nextSnapshot, saved.getJSONArray("authNext"))
            // Revocation happens after canonical publication, so stale routes cannot authorize a request.
            for (i in 0 until removed.length()) NativeStore.revokeRemovedAccount(app, removed.getString(i))
            // syncLocked already projected and checked this exact session unless revocation changed it.
            if (removed.length() > 0) projectSession(snapshot(nextSnapshot))
            saved.put("phase", "committed").put("committedDigest", committedDigest)
            writeAtomic(journal, saved.toString(), MAX_JOURNAL_BYTES)
            for (i in 0 until removed.length()) CouiAccountRetention.endRemoval(app, removed.getString(i))
        }
    }

    override fun isReconciled(snapshot: String): Boolean = synchronized(lock) {
        val saved = try { readJournal() } catch (_: Exception) { null } ?: return@synchronized false
        if (saved.optString("phase") != "committed" || saved.isNull("final")) return@synchronized false
        val committed = saved.optString("committedDigest", "")
        if (committed.isNotEmpty()) return@synchronized committed == digest(snapshot)
        // Journals from builds before the digest existed still hold the full prepared snapshot.
        try { nativeSnapshotJsonEquals(saved.getString("final"), snapshot) }
        catch (_: Exception) { false }
    }

    override fun rollback(transactionId: String, previousSnapshot: String?) = safe(NativeBridgeDiagnosticStage.ROLLBACK_FAILED) {
        synchronized(lock) {
            transactionId(transactionId)
            val saved = try { readJournal() } catch (_: Exception) { journal.delete(); return@synchronized } ?: return@synchronized
            if (saved.optString("id") != transactionId || saved.optString("phase") == "rolled_back") return@synchronized
            rollbackJournalLocked(saved)
        }
    }

    private fun rollbackJournalLocked(saved: JSONObject) {
        val old = if (saved.isNull("legacy")) null else saved.getString("legacy")
        if (old == null) {
            canonical.delete()
            check(!canonicalFile.exists()) { "NATIVE_ROLLBACK" }
        } else writeAtomic(canonical, old, CouiAccountStorage.MAX_BYTES)
        val pool = if (saved.isNull("pool")) null else saved.getString("pool")
        check(if (pool == null) PanelStore.remove(app, AccountPool.KEY) else PanelStore.put(app, AccountPool.KEY, pool)) { "NATIVE_POOL_ROLLBACK" }
        val savedAuth = if (saved.isNull("auth")) null else saved.getString("auth")
        try { AndroidKmpNativeAuth.restore(app, savedAuth) } catch (_: Exception) { AndroidKmpNativeAuth.restore(app, null) }
        runCatching { storage.load() } // Restore canonical authority before checking the saved native route.
        val removed = saved.optJSONArray("removed") ?: JSONArray()
        for (i in 0 until removed.length()) CouiAccountRetention.endRemoval(app, removed.getString(i))
        if (saved.has("native") && !saved.isNull("native")) NativeStore.updateSessionV2Durable(app, saved.getJSONObject("native"))
        saved.put("phase", "rolled_back")
        writeAtomic(journal, saved.toString(), MAX_JOURNAL_BYTES)
    }

    /** Compatibility callback. Use storageBridge=this for verified writes and account retirement. */
    fun sync(snapshotJson: String) = safe(NativeBridgeDiagnosticStage.SYNC_FAILED) { synchronized(lock) { syncLocked(snapshotJson) } }

    /** State observer only refreshes an already-durable, identity-matching native projection. */
    fun bind(repository: AppRepository, scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        var projected: AppState? = null
        repository.state.collect { state ->
            if (!state.accountsLoaded) { projected = null; return@collect }
            // Do not reload the account file and commit preferences for every transient card or
            // progress emission. Keep no replies/history, and retry after a failed projection.
            val identity = AppState(accounts = state.accounts, currentAccountId = state.currentAccountId,
                selectedVin = state.selectedVin, selectedVehicleAccountId = state.selectedVehicleAccountId,
                vehicles = state.vehicles, accountEpoch = state.accountEpoch, vehicleEpoch = state.vehicleEpoch)
            if (identity == projected) return@collect
            try {
                synchronized(lock) {
                    val durable = storage.load()
                    if (!sameIdentity(state, durable)) return@synchronized
                    // failedAccountIds also includes timeouts; those must not revoke verified routes.
                    projectSession(durable)
                    projected = identity
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Durable store transactions surface failures and retry; never invent success. */ }
        }
    }

    private fun syncLocked(text: String, rejected: JSONArray? = null) {
        val next = snapshot(text)
        if (rejected != null) {
            val desired = JSONObject().put("v", 1).put("accounts", rejected).toString()
            val current = try { AndroidKmpNativeAuth.raw(app) } catch (_: Exception) { null }
            if (current != desired) AndroidKmpNativeAuth.write(app, rejected)
        }
        storage.save(next)
        check(storage.load().hasSameContentAs(next)) { "NATIVE_CANONICAL_READBACK" }
        projectPool(next)
        projectSession(next)
    }

    private fun nativeProjection(): JSONObject {
        val current = NativeStore.snapshot(app)
        val routes = JSONArray(NativeStore.vehicleSessions(app).map { route ->
            JSONObject().put("vin", route.vin).put("name", route.name).put("accountId", route.vehicleAccountId)
                .put("token", route.vehicleToken).put("uid", route.vehicleUid)
        })
        return JSONObject().put("accountId", current.accountId).put("token", current.token).put("uid", current.uid)
            .put("vin", current.vin).put("name", current.name).put("vehicles", routes)
            .put("vehicleAccountId", current.vehicleAccountId).put("vehicleToken", current.vehicleToken).put("vehicleUid", current.vehicleUid)
    }

    private fun projectPool(next: CouiAccountStorage.Snapshot) {
        val before = PanelStore.readState(app, AccountPool.KEY)
        check(before.available) { "NATIVE_POOL_READ" }
        val root = before.value?.let(::JSONObject) ?: JSONObject()
        check(!root.has("v") || root.optDouble("v") == 1.0) { "NATIVE_POOL_VERSION" }
        val oldRows = root.optJSONArray("accounts") ?: JSONArray()
        val old = (0 until oldRows.length()).map { oldRows.getJSONObject(it) }.associateBy { it.optString("id") }
        val rows = JSONArray()
        for (account in next.accounts) {
            val oldRow = old[account.id]?.takeIf { row ->
                val uid = row.opt("uid")?.toString().orEmpty()
                uid == account.userid
            }
            val row = oldRow?.let { JSONObject(it.toString()) } ?: CouiAccountRetention.accountPreferences(app, account.id)
            row.put("id", account.id).put("token", account.token).put("uid", account.userid).put("label", account.name)
            if (!row.has("noSign")) row.put("noSign", false)
            if (!row.has("addedAt")) row.put("addedAt", System.currentTimeMillis())
            row.put("invalidAt", if (AndroidKmpNativeAuth.allowed(app, account.id)) 0L
                else row.optLong("invalidAt").takeIf { it > 0 } ?: System.currentTimeMillis())
            rows.put(row)
        }
        root.put("v", 1).put("active", next.activeId).put("accounts", rows)
        val value = root.toString()
        if (before.value != value) {
            check(PanelStore.put(app, AccountPool.KEY, value)) { "NATIVE_POOL_COMMIT" }
            val read = PanelStore.readState(app, AccountPool.KEY)
            check(read.available && read.value == value) { "NATIVE_POOL_READBACK" }
        }
    }

    private fun projectSession(saved: CouiAccountStorage.Snapshot) {
        val account = saved.accounts.firstOrNull { it.id == saved.activeId && AndroidKmpNativeAuth.allowed(app, it.id) }
        val allowed = saved.vehicles.orEmpty().filter { vehicle ->
            val owner = saved.accounts.firstOrNull { it.id == vehicle.ownerAccountId }
            owner != null && AndroidKmpNativeAuth.allowed(app, owner.id) && saved.proofs.any { CouiAccountRetention.matches(it, owner) && vehicle.vin in it.vins }
        }
        val selected = allowed.firstOrNull { it.vin == saved.selectedVin && it.ownerAccountId == saved.selectedVehicleAccountId }
        val routes = JSONArray()
        for ((vin, members) in allowed.groupBy { it.vin }) {
            // Native execution is VIN-addressed. Only an explicit selected owner or one unique owner may win.
            val vehicle = members.firstOrNull { vin == saved.selectedVin && it.ownerAccountId == saved.selectedVehicleAccountId }
                ?: members.singleOrNull() ?: continue
            val owner = saved.accounts.first { it.id == vehicle.ownerAccountId }
            routes.put(JSONObject().put("vin", vin).put("name", vehicle.name).put("accountId", owner.id)
                .put("token", owner.token).put("uid", owner.userid))
        }
        val owner = saved.accounts.firstOrNull { it.id == selected?.ownerAccountId }
        val doc = JSONObject().put("accountId", saved.activeId.ifEmpty { "coui_empty" })
            .put("token", account?.token.orEmpty()).put("uid", account?.userid.orEmpty())
            .put("vin", selected?.vin.orEmpty()).put("name", selected?.name.orEmpty()).put("vehicles", routes)
            .put("vehicleAccountId", owner?.id.orEmpty()).put("vehicleToken", owner?.token.orEmpty()).put("vehicleUid", owner?.userid.orEmpty())
        val accepted = NativeStore.updateSessionV2Durable(app, doc)
        check(accepted.accountId == doc.getString("accountId") && accepted.token == doc.getString("token") &&
            accepted.uid == doc.getString("uid") && accepted.vin == doc.getString("vin") &&
            accepted.vehicleAccountId == doc.getString("vehicleAccountId") && accepted.vehicleToken == doc.getString("vehicleToken") &&
            accepted.vehicleUid == doc.getString("vehicleUid")) { "NATIVE_SESSION_READBACK" }
    }

    private fun AndroidLegacySnapshotCodec.CheckedSnapshot.metadataRows(key: String): List<JSONObject> {
        val rows = root[key] ?: return emptyList()
        return (rows as kotlinx.serialization.json.JsonArray).map { JSONObject(it.toString()) }
    }

    private fun snapshot(text: String) = snapshot(AndroidLegacySnapshotCodec.inspect(text))

    private fun snapshot(checked: AndroidLegacySnapshotCodec.CheckedSnapshot): CouiAccountStorage.Snapshot {
        val state = checked.state
        val accounts = state.accounts.map { CouiAccount(it.id, it.token, it.userid, it.name, it.confirmedName) }
        val retired = checked.metadataRows("retired").map(CouiAccountRetention::decodeRetired)
        val proofs = checked.metadataRows("proofs").map(CouiAccountRetention::decodeProof)
        check(proofs.all { proof -> accounts.any { CouiAccountRetention.matches(proof, it) } }) { "NATIVE_RETENTION_PROOF" }
        check(retired.all { row -> accounts.none { it.id == row.id && CouiAccountRetention.uidDigest(it.userid) != row.uidDigest } }) { "NATIVE_RETENTION_RECORD" }
        return CouiAccountStorage.Snapshot(accounts, state.currentAccountId, state.selectedVin, state.selectedVehicleAccountId,
            state.vehicles.map { CouiVehicle(it.vin, it.name, it.ownerAccountId, JSONObject(it.raw.toString())) }, retired, proofs)
    }

    private fun sameIdentity(state: AppState, saved: CouiAccountStorage.Snapshot): Boolean =
        state.currentAccountId == saved.activeId && state.selectedVin == saved.selectedVin &&
            state.selectedVehicleAccountId == saved.selectedVehicleAccountId &&
            state.accounts.map { listOf(it.id, it.token, it.userid) } == saved.accounts.map { listOf(it.id, it.token, it.userid) } &&
            state.vehicles.map { it.ownerAccountId to it.vin }.toSet() == saved.vehicles.orEmpty().map { it.ownerAccountId to it.vin }.toSet()

    private fun accountRows(root: JSONObject): List<CouiAccount> {
        val rows = root.getJSONArray("accounts")
        return (0 until rows.length()).map { i -> rows.getJSONObject(i).let {
            CouiAccount(it.getString("id"), it.getString("token"), it.get("userid").toString(), it.optString("name"), it.optString("confirmedName"))
        } }
    }

    private fun readJournal(): JSONObject? = readAtomic(journal, MAX_JOURNAL_BYTES)?.let(::JSONObject)
    private fun transactionId(value: String) { check(Regex("[A-Za-z0-9_-]{1,80}").matches(value)) { "NATIVE_TRANSACTION_ID" } }
    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun readAtomic(file: AtomicFile, limit: Int): String? {
        check(!Files.isSymbolicLink(file.baseFile.toPath())) { "NATIVE_STORAGE_PATH" }
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        val bytes = file.openRead().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                check(out.size() + count <= limit) { "NATIVE_STORAGE_SIZE" }
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        }
        return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }
    private fun writeAtomic(file: AtomicFile, text: String, limit: Int) {
        check(!Files.isSymbolicLink(file.baseFile.toPath())) { "NATIVE_STORAGE_PATH" }
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        check(bytes.size <= limit) { "NATIVE_STORAGE_SIZE" }
        var output: java.io.FileOutputStream? = null
        try {
            output = file.startWrite()
            output.write(bytes); output.flush(); output.fd.sync()
            file.finishWrite(output); output = null
            check(readAtomic(file, limit) == text) { "NATIVE_STORAGE_READBACK" }
        } catch (failure: Exception) {
            if (output != null) file.failWrite(output)
            throw failure
        }
    }
    private fun debugStorageStage(stage: NativeBridgeDiagnosticStage) {
        if (BuildConfig.DEBUG) Log.w(STORAGE_DIAGNOSTICS_TAG, "BRIDGE_" + stage.name)
    }

    /** Exact allowlist: exception messages may contain credentials or file contents. */
    private fun diagnosticFailureCode(failure: Exception): String {
        val code = if (failure is AppFailure) failure.code else failure.message
        if (code in setOf(
                "NATIVE_LEGACY_SELECTION", "NATIVE_VERIFIED_ACCOUNT", "NATIVE_TRANSACTION_MISMATCH",
                "NATIVE_PREPARE_INCOMPLETE", "NATIVE_TRANSACTION_PENDING", "NATIVE_POOL_READ",
                "NATIVE_ACCOUNT_NAMESPACE", "NATIVE_PROJECTION_CHANGED", "NATIVE_TRANSACTION_MISSING",
                "NATIVE_ROLLBACK", "NATIVE_POOL_ROLLBACK", "NATIVE_CANONICAL_READBACK",
                "NATIVE_POOL_VERSION", "NATIVE_POOL_COMMIT", "NATIVE_POOL_READBACK",
                "NATIVE_SESSION_COMMIT", "NATIVE_SESSION_READBACK", "NATIVE_RETENTION_PROOF",
                "NATIVE_RETENTION_RECORD", "NATIVE_TRANSACTION_ID", "NATIVE_STORAGE_PATH",
                "NATIVE_STORAGE_SIZE", "NATIVE_STORAGE_READBACK", "NATIVE_BRIDGE_TRANSACTION",
                "LEGACY_FIELDS", "LEGACY_VERSION", "LEGACY_DIGEST", "SNAPSHOT_FIELDS", "SNAPSHOT_VERSION",
                "RETENTION_FIELDS", "RETENTION_CONFLICT", "RETENTION_PROOF",
            )) return code!!
        return when (failure) {
            is java.nio.charset.CharacterCodingException -> "NATIVE_STORAGE_ENCODING"
            is java.io.IOException -> "NATIVE_STORAGE_IO"
            is SecurityException -> "NATIVE_STORAGE_ACCESS"
            is org.json.JSONException -> "NATIVE_STORAGE_JSON"
            else -> "UNCLASSIFIED"
        }
    }

    private inline fun <T> safe(stage: NativeBridgeDiagnosticStage, block: () -> T): T = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: Exception) {
        debugStorageStage(stage)
        if (BuildConfig.DEBUG) Log.w(STORAGE_DIAGNOSTICS_TAG, "BRIDGE_" + stage.name + ":" + diagnosticFailureCode(failure))
        throw AppFailure("NATIVE_BRIDGE_TRANSACTION")
    }

    companion object {
        private const val MAX_JOURNAL_BYTES = 8 * 1024 * 1024
        private val locks = ConcurrentHashMap<String, Any>()
    }
}
