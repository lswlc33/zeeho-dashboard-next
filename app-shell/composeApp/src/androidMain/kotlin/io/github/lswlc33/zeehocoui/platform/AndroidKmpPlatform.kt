package io.github.lswlc33.zeehocoui.platform

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import io.github.lswlc33.zeehocoui.data.AndroidLegacySnapshotCodec
import io.github.lswlc33.zeehocoui.data.AndroidStorageBridge
import io.github.lswlc33.zeehocoui.data.AndroidVerifiedStorageBridge
import io.github.lswlc33.zeehocoui.data.AndroidRetainedStorageBridge
import io.github.lswlc33.zeehocoui.data.RetainedAccountSecureAppStore
import io.github.lswlc33.zeehocoui.data.AppCredentials
import io.github.lswlc33.zeehocoui.data.VehicleSettingsDiskCache
import io.github.lswlc33.zeehocoui.data.VerifiedSecureAppStore
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.safeStorageDiagnostic
import io.github.lswlc33.zeehocoui.data.AppPlatform
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppSnapshotCodec
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.KtorAppTransport
import io.github.lswlc33.zeehocoui.data.SecureAppStore
import io.github.lswlc33.zeehocoui.data.generatedProtocolCredentials
import io.github.lswlc33.zeehocoui.surfaces.PlatformSystemSurfaces
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesController
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val STORAGE_DIAGNOSTICS_TAG = "COUI_KMP_STORAGE"

private enum class StoreDiagnosticStage {
    READ_BEGIN, READ_COMPLETE, READ_FAILED, LOAD_RECOVERY, LOAD_SNAPSHOT, LOAD_LEGACY, LOAD_DIGEST,
    LOAD_LEGACY_PREPARE, LOAD_MIGRATION, LOAD_ARCHIVE, LOAD_COMMIT, WRITE_TRANSACTION_FAILED,
    TRANSACTION_PREPARE_FAILED, TRANSACTION_VALIDATE_FAILED, TRANSACTION_JOURNAL_FAILED,
    TRANSACTION_SNAPSHOT_FAILED, TRANSACTION_COMMIT_FAILED, RECOVERY_COMMIT_FAILED, ROLLBACK_FAILED,
}

/** Android implementations for the single shared KMP UI root. */
public class AndroidAppPlatform : AppPlatform {
    override fun nowMillis(): Long = System.currentTimeMillis()
    override fun randomId(): String = UUID.randomUUID().toString()
    override fun digest(algorithm: String, bytes: ByteArray): ByteArray = try {
        MessageDigest.getInstance(algorithm.replace("-", "")).digest(bytes)
    } catch (_: Exception) { throw AppFailure("DIGEST_ALGORITHM") }

    override fun encryptUnlockSecret(vin: String, lockFlag: Int): String {
        require(vin.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))) { "UNLOCK_VIN" }
        require(lockFlag in 0..1) { "UNLOCK_FLAG" }
        val plain = io.github.lswlc33.zeehocoui.data.appUnlockPlaintext(vin, lockFlag).encodeToByteArray()
        val key = "9dbc2cbf2ec327699301b495010316ec".toByteArray(StandardCharsets.US_ASCII)
        return try {
            Cipher.getInstance("AES/ECB/PKCS5Padding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
                Base64.encodeToString(doFinal(plain), Base64.NO_WRAP)
            }
        } catch (_: Exception) { throw AppFailure("UNLOCK_CRYPTO") }
        finally { plain.fill(0); key.fill(0) }
    }
}

/** Atomic snapshot and native-authority transaction. Original legacy bytes remain in a private archive. */
public class AndroidSecureAppStore(
    context: Context,
    synchronizeNative: ((String) -> Unit)? = null,
    storageBridge: AndroidStorageBridge? = null,
) : VerifiedSecureAppStore, RetainedAccountSecureAppStore, VehicleSettingsDiskCache {
    private val app = context.applicationContext
    private val file = File(app.filesDir, "coui_kmp_snapshot_v1.json")
    private val vsCachePrefs by lazy { app.getSharedPreferences("coui_vs_struct_v1", Context.MODE_PRIVATE) }

    override fun readVehicleSettingsCache(key: String): String? =
        runCatching { vsCachePrefs.getString(key, null) }.getOrNull()

    override fun writeVehicleSettingsCache(key: String, value: String) {
        runCatching { vsCachePrefs.edit().putString(key, value).apply() }
    }
    private val lock = locks.computeIfAbsent(file.absolutePath) { Any() }
    private val atomic = AtomicFile(file)
    private val legacy = AtomicFile(File(app.filesDir, "coui_accounts_v1.json"))
    private val source = AtomicFile(File(app.filesDir, "coui_kmp_legacy_source_v1.json"))
    private val journal = AtomicFile(File(app.filesDir, "coui_kmp_snapshot_v1.pending.json"))
    private val bridge: AndroidStorageBridge? = storageBridge ?: synchronizeNative?.let { synchronize ->
        object : AndroidStorageBridge {
            override fun prepare(transactionId: String, previousSnapshot: String?, nextSnapshot: String): String = nextSnapshot
            override fun commit(transactionId: String, nextSnapshot: String) { synchronize(nextSnapshot) }
            override fun rollback(transactionId: String, previousSnapshot: String?) {
                synchronize(previousSnapshot ?: AppSnapshotCodec.encode(AppState()))
            }
        }
    }

    init { require(storageBridge == null || synchronizeNative == null) { "STORAGE_BRIDGE" } }

    override suspend fun read(): String? = withContext(Dispatchers.IO) {
        val caller = currentCoroutineContext()
        synchronized(lock) {
            caller.ensureActive()
            logStorageStage(StoreDiagnosticStage.READ_BEGIN)
            try { load(reconcile = true).also { logStorageStage(StoreDiagnosticStage.READ_COMPLETE) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                logStorageReadFailure(failure)
                if (failure is AppFailure && safeStorageDiagnostic(failure.code) != null) throw failure
                throw AppFailure("STORAGE_READ")
            }
        }
    }

    private fun logStorageStage(stage: StoreDiagnosticStage) {
        if ((app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            Log.w(STORAGE_DIAGNOSTICS_TAG, "STORE_" + stage.name)
    }

    private fun logStorageReadFailure(failure: Exception) {
        logStorageStage(StoreDiagnosticStage.READ_FAILED)
        if ((app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        Log.w(STORAGE_DIAGNOSTICS_TAG, "STORE_READ:" + storageFailureCode(failure))
    }

    private fun logStorageFailure(stage: StoreDiagnosticStage, failure: Exception) {
        if ((app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            Log.w(STORAGE_DIAGNOSTICS_TAG, "STORE_" + stage.name + ":" + storageFailureCode(failure))
    }

    /** Debug diagnostics accept fixed codes only; never log a message, path, transaction or snapshot. */
    private fun storageFailureCode(failure: Exception): String {
        val code = (failure as? AppFailure)?.code
        code?.let(::safeStorageDiagnostic)?.let { return it }
        if (code in setOf(
                "STORAGE_READ", "STORAGE_WRITE", "STORAGE_RECOVERY", "STORAGE_SOURCE",
                "STORAGE_JOURNAL", "STORAGE_BRIDGE", "STORAGE_SIZE", "STORAGE_READBACK",
                "STORAGE_DELETE", "STORAGE_VERIFICATION", "STORAGE_REVOCATION", "STORAGE_IDENTITY",
                "NATIVE_BRIDGE_TRANSACTION", "LEGACY_FIELDS", "LEGACY_VERSION", "LEGACY_DIGEST",
                "RETENTION_FIELDS", "RETENTION_CONFLICT", "RETENTION_PROOF",
            )) return code!!
        return when (failure) {
            is java.nio.charset.CharacterCodingException -> "STORAGE_ENCODING"
            is java.io.IOException -> "STORAGE_IO"
            is SecurityException -> "STORAGE_ACCESS"
            else -> "UNCLASSIFIED"
        }
    }

    /** Both read and first write archive legacy data before any participant may replace its projection. */
    private fun load(reconcile: Boolean): String? {
        logStorageStage(StoreDiagnosticStage.LOAD_RECOVERY)
        recoverPending()
        logStorageStage(StoreDiagnosticStage.LOAD_SNAPSHOT)
        val current = readAtomic(atomic, AppSnapshotCodec.MAX_BYTES)
        val currentRoot = current?.let { AndroidLegacySnapshotCodec.snapshot(it) }
        logStorageStage(StoreDiagnosticStage.LOAD_LEGACY)
        val archived = readAtomic(source, AppSnapshotCodec.MAX_BYTES)
        val original = archived ?: readAtomic(legacy, AppSnapshotCodec.MAX_BYTES)
        if (original == null) {
            if (currentRoot != null && AndroidLegacySnapshotCodec.SOURCE_DIGEST_KEY in currentRoot) throw AppFailure("STORAGE_SOURCE")
            if (current != null && reconcile && bridge != null) {
                logStorageStage(StoreDiagnosticStage.LOAD_COMMIT)
                return commit(AndroidLegacySnapshotCodec.withoutVerificationClaims(current), current)
            }
            return current
        }
        logStorageStage(StoreDiagnosticStage.LOAD_DIGEST)
        val sourceDigest = digest(original)
        val existingDigest = currentRoot?.get(AndroidLegacySnapshotCodec.SOURCE_DIGEST_KEY)
        if (current != null && existingDigest != null) {
            if (existingDigest != kotlinx.serialization.json.JsonPrimitive(sourceDigest) || archived == null) throw AppFailure("STORAGE_SOURCE")
            if (reconcile && bridge != null) {
                logStorageStage(StoreDiagnosticStage.LOAD_COMMIT)
                return commit(AndroidLegacySnapshotCodec.withoutVerificationClaims(current), current)
            }
            return current
        }
        // prepareLegacySnapshot is read-only: only a verified native membership cache may fill missing fields.
        logStorageStage(StoreDiagnosticStage.LOAD_LEGACY_PREPARE)
        val preparedLegacy = bridge?.prepareLegacySnapshot(original) ?: original
        AndroidLegacySnapshotCodec.validateLegacyPreparation(original, preparedLegacy)
        logStorageStage(StoreDiagnosticStage.LOAD_MIGRATION)
        val migrated = AndroidLegacySnapshotCodec.migrate(preparedLegacy, ::digest)
        logStorageStage(StoreDiagnosticStage.LOAD_ARCHIVE)
        if (archived == null) replaceAtomic(source, original, AppSnapshotCodec.MAX_BYTES)
        val candidate = if (current == null) AndroidLegacySnapshotCodec.withSourceDigest(migrated, sourceDigest)
            else AndroidLegacySnapshotCodec.attachLegacy(current, migrated, sourceDigest)
        logStorageStage(StoreDiagnosticStage.LOAD_COMMIT)
        return commit(candidate, current)
    }

    override suspend fun write(value: String) { transaction(value) }

    override suspend fun writeVerified(value: String, verifiedAccountIds: Set<String>) {
        writeTransaction(value, verifiedAccountIds.toSet())
    }

    override suspend fun retainedAccountId(userId: String): String? = withContext(Dispatchers.IO) {
        val caller = currentCoroutineContext()
        synchronized(lock) {
            caller.ensureActive()
            try {
                if (!AppCredentials.validUid(userId)) throw AppFailure("ACCOUNT_USERID")
                val previous = load(reconcile = false)
                val state = previous?.let { AppSnapshotCodec.decode(it) }
                val current = state?.accounts?.firstOrNull { it.userid == userId }?.id
                val retained = previous?.let { text ->
                    val root = AndroidLegacySnapshotCodec.snapshot(text)
                    (root["retired"] as? kotlinx.serialization.json.JsonArray)?.map { it as kotlinx.serialization.json.JsonObject }
                        ?.filter { (it["uidDigest"] as kotlinx.serialization.json.JsonPrimitive).content == digest("coui-retained-uid-v1" + 0.toChar() + userId) }
                        ?.maxByOrNull { (it["removedAt"] as kotlinx.serialization.json.JsonPrimitive).content.toLong() }
                        ?.get("id")?.let { (it as kotlinx.serialization.json.JsonPrimitive).content }
                }
                val native = (bridge as? AndroidRetainedStorageBridge)?.retainedAccountId(userId)
                val saved = current ?: retained
                if (saved != null && native != null && saved != native) throw AppFailure("STORAGE_IDENTITY")
                val id = saved ?: native
                if (id != null && (!Regex("[A-Za-z0-9_-]{1,80}").matches(id) || state?.accounts?.any { it.id == id && it.userid != userId } == true))
                    throw AppFailure("STORAGE_IDENTITY")
                id
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { throw AppFailure("STORAGE_READ") }
        }
    }

    override suspend fun revokeVerifiedAccounts(accountIds: Set<String>) {
        val requested = accountIds.toSet()
        if (requested.isEmpty()) return
        withContext(Dispatchers.IO) {
            val caller = currentCoroutineContext()
            synchronized(lock) {
                caller.ensureActive()
                try {
                    val previous = load(reconcile = false) ?: throw AppFailure("STORAGE_REVOCATION")
                    val revoked = AndroidLegacySnapshotCodec.validateRevocationAccounts(previous, requested)
                    val candidate = AndroidLegacySnapshotCodec.removeRevocationProofs(previous, revoked)
                    caller.ensureActive()
                    commit(candidate, previous, revokedAccountIds = revoked)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { throw AppFailure("STORAGE_WRITE") }
            }
        }
    }

    /** Archive hosts commit their full prepared snapshot here and reload the shared repository afterwards.
     * Categories outside this snapshot must participate in the injected bridge's rollback journal. */
    public suspend fun transaction(value: String): String = writeTransaction(value, emptySet())

    private suspend fun writeTransaction(value: String, verifiedAccountIds: Set<String>): String = withContext(Dispatchers.IO) {
        val caller = currentCoroutineContext()
        synchronized(lock) {
            caller.ensureActive()
            try {
                // Invalid next data must fail before migration or any host callback can mutate state.
                val requested = AndroidLegacySnapshotCodec.withoutVerificationClaims(value)
                val verified = AndroidLegacySnapshotCodec.validateVerifiedAccounts(requested, verifiedAccountIds)
                val previous = load(reconcile = false)
                val candidate = AndroidLegacySnapshotCodec.preserve(previous, requested)
                caller.ensureActive()
                commit(candidate, previous, verified)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                logStorageFailure(StoreDiagnosticStage.WRITE_TRANSACTION_FAILED, failure)
                throw AppFailure("STORAGE_WRITE")
            }
        }
    }

    private fun commit(candidate: String, previous: String?, verifiedAccountIds: Set<String> = emptySet(),
        revokedAccountIds: Set<String> = emptySet()): String {
        AndroidLegacySnapshotCodec.snapshot(candidate)
        if (verifiedAccountIds.intersect(revokedAccountIds).isNotEmpty()) throw AppFailure("STORAGE_BRIDGE")
        if (verifiedAccountIds.isNotEmpty() && bridge != null && bridge !is AndroidVerifiedStorageBridge) throw AppFailure("STORAGE_BRIDGE")
        if (revokedAccountIds.isNotEmpty() && bridge != null && bridge !is AndroidRetainedStorageBridge) throw AppFailure("STORAGE_BRIDGE")
        var transaction = AndroidLegacySnapshotCodec.Transaction(UUID.randomUUID().toString(), "prepare", previous, candidate)
        writeJournal(transaction)
        var failureStage = StoreDiagnosticStage.TRANSACTION_PREPARE_FAILED
        try {
            val prepared = when {
                revokedAccountIds.isNotEmpty() && bridge is AndroidRetainedStorageBridge ->
                    bridge.prepareRevoked(transaction.id, previous, candidate, revokedAccountIds)
                verifiedAccountIds.isNotEmpty() && bridge is AndroidVerifiedStorageBridge ->
                    bridge.prepareVerified(transaction.id, previous, candidate, verifiedAccountIds)
                else -> bridge?.prepare(transaction.id, previous, candidate) ?: candidate
            }
            failureStage = StoreDiagnosticStage.TRANSACTION_VALIDATE_FAILED
            val durable = AndroidLegacySnapshotCodec.withoutVerificationClaims(prepared)
            AndroidLegacySnapshotCodec.validatePrepared(candidate, durable)
            if (revokedAccountIds.isNotEmpty() && AndroidLegacySnapshotCodec.snapshot(durable)["proofs"] !=
                AndroidLegacySnapshotCodec.snapshot(AndroidLegacySnapshotCodec.removeRevocationProofs(durable, revokedAccountIds))["proofs"])
                throw AppFailure("STORAGE_REVOCATION")
            transaction = transaction.copy(phase = "commit", next = durable)
            failureStage = StoreDiagnosticStage.TRANSACTION_JOURNAL_FAILED
            writeJournal(transaction)
            failureStage = StoreDiagnosticStage.TRANSACTION_SNAPSHOT_FAILED
            replaceAtomic(atomic, durable, AppSnapshotCodec.MAX_BYTES)
            failureStage = StoreDiagnosticStage.TRANSACTION_COMMIT_FAILED
            bridge?.commit(transaction.id, durable)
            failureStage = StoreDiagnosticStage.TRANSACTION_JOURNAL_FAILED
            deleteAtomic(journal)
            return durable
        } catch (failure: Exception) {
            logStorageFailure(failureStage, failure)
            // Rollback intent is durable before either participant reverts; failed rollback remains recoverable.
            transaction = transaction.copy(phase = "rollback")
            writeJournal(transaction)
            rollback(transaction)
            throw AppFailure("STORAGE_WRITE")
        }
    }

    private fun recoverPending() {
        val pending = readAtomic(journal, AndroidLegacySnapshotCodec.MAX_TRANSACTION_BYTES) ?: return
        val transaction = AndroidLegacySnapshotCodec.decodeTransaction(pending)
        if (transaction.phase != "commit") { rollback(transaction); return }
        try {
            replaceAtomic(atomic, transaction.next, AppSnapshotCodec.MAX_BYTES)
            bridge?.commit(transaction.id, transaction.next)
            deleteAtomic(journal)
        } catch (failure: Exception) {
            logStorageFailure(StoreDiagnosticStage.RECOVERY_COMMIT_FAILED, failure)
            val reverting = transaction.copy(phase = "rollback")
            writeJournal(reverting)
            rollback(reverting)
            throw AppFailure("STORAGE_RECOVERY")
        }
    }

    private fun rollback(transaction: AndroidLegacySnapshotCodec.Transaction) {
        try {
            if (transaction.previous == null) deleteAtomic(atomic)
            else replaceAtomic(atomic, transaction.previous, AppSnapshotCodec.MAX_BYTES)
            bridge?.rollback(transaction.id, transaction.previous)
            deleteAtomic(journal)
        } catch (failure: Exception) {
            logStorageFailure(StoreDiagnosticStage.ROLLBACK_FAILED, failure)
            throw failure
        }
    }

    private fun writeJournal(transaction: AndroidLegacySnapshotCodec.Transaction) {
        replaceAtomic(journal, AndroidLegacySnapshotCodec.encodeTransaction(transaction), AndroidLegacySnapshotCodec.MAX_TRANSACTION_BYTES)
    }

    private fun exists(target: AtomicFile): Boolean = target.baseFile.exists() || File(target.baseFile.path + ".bak").exists()

    private fun readAtomic(target: AtomicFile, limit: Int): String? {
        if (!exists(target)) return null
        return target.openRead().use { input ->
            val bytes = readBounded(input, limit)
            try { StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString() }
            finally { bytes.fill(0) }
        }
    }

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
        try {
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) {
                    val single = input.read(); if (single < 0) break
                    if (output.size() == limit) throw AppFailure("STORAGE_SIZE")
                    output.write(single); continue
                }
                if (count > limit - output.size()) throw AppFailure("STORAGE_SIZE")
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        } finally { buffer.fill(0) }
    }

    private fun replaceAtomic(target: AtomicFile, value: String, limit: Int) {
        if (value.length > limit) throw AppFailure("STORAGE_SIZE")
        val encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value))
        val bytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
        if (bytes.size > limit) { bytes.fill(0); throw AppFailure("STORAGE_SIZE") }
        var stream: FileOutputStream? = null
        try {
            stream = target.startWrite()
            stream.write(bytes); stream.flush(); stream.fd.sync()
            target.finishWrite(stream); stream = null
            if (readAtomic(target, limit) != value) throw AppFailure("STORAGE_READBACK")
        } catch (failure: Exception) {
            if (stream != null) target.failWrite(stream)
            throw failure
        } finally { bytes.fill(0) }
    }

    private fun deleteAtomic(target: AtomicFile) {
        target.delete()
        if (exists(target) || File(target.baseFile.path + ".new").exists()) throw AppFailure("STORAGE_DELETE")
    }

    private fun digest(value: String): String {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        return try { MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') } }
        finally { bytes.fill(0) }
    }

    private companion object { val locks = ConcurrentHashMap<String, Any>() }
}

/** Explicit SAF exchange. Registration occurs during host onCreate before setContent; all IO runs off main. */
public class AndroidPlatformFileExchange(private val activity: ComponentActivity) : PlatformFileExchange {
    private class Request<T>(val continuation: CancellableContinuation<T>, val bytes: ByteArray? = null) {
        var cancelled = false
        var callbackReceived = false
        var worker: Job? = null
        var stream: Closeable? = null
    }
    private val lock = Any()
    private var importing: Request<String?>? = null
    private var exporting: Request<Boolean>? = null
    private var destroyed = false
    private val importPicker = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val request = synchronized(lock) { importing?.takeUnless { it.callbackReceived }?.also { it.callbackReceived = true } } ?: return@registerForActivityResult
        if (uri == null || !request.continuation.isActive) {
            if (request.continuation.isActive) request.continuation.resume(null)
            finish(request); return@registerForActivityResult
        }
        launch(request, "FILE_READ") { read(uri, request) }
    }
    private val exportPicker = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val request = synchronized(lock) { exporting?.takeUnless { it.callbackReceived }?.also { it.callbackReceived = true } } ?: return@registerForActivityResult
        if (uri == null || !request.continuation.isActive) {
            if (request.continuation.isActive) request.continuation.resume(false)
            finish(request); return@registerForActivityResult
        }
        launch(request, "FILE_WRITE") { write(uri, request); true }
    }

    init {
        activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                val requests = synchronized(lock) { destroyed = true; listOfNotNull(importing, exporting) }
                requests.forEach { request ->
                    request.continuation.cancel(); cancel(request)
                    if (synchronized(lock) { request.worker == null }) finish(request)
                }
            }
        })
    }

    override suspend fun importJson(): String? = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { continuation ->
            val request = Request(continuation)
            val accepted = synchronized(lock) {
                if (destroyed || importing != null || exporting != null) false else { importing = request; true }
            }
            if (!accepted) { continuation.resumeWithException(AppFailure("FILE_BUSY")); return@suspendCancellableCoroutine }
            continuation.invokeOnCancellation { cancel(request) }
            try { if (continuation.isActive) importPicker.launch(arrayOf("application/json", "text/plain")) else finish(request) }
            catch (_: Exception) { finish(request); if (continuation.isActive) continuation.resumeWithException(AppFailure("FILE_PICKER")) }
        }
    }

    override suspend fun exportJson(suggestedName: String, json: String): Boolean {
        var encoded: ByteArray? = null
        var owner: Request<Boolean>? = null
        try {
            // Keep the allocated buffer reachable even if cancellation wins the dispatcher return race.
            withContext(Dispatchers.IO) { encoded = encode(json) }
            val bytes = encoded ?: throw AppFailure("FILE_WRITE")
            return withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine { continuation ->
                    val request = Request(continuation, bytes).also { owner = it }
                    val accepted = synchronized(lock) {
                        if (destroyed || importing != null || exporting != null) false else { exporting = request; true }
                    }
                    if (!accepted) { continuation.resumeWithException(AppFailure("FILE_BUSY")); return@suspendCancellableCoroutine }
                    continuation.invokeOnCancellation { cancel(request) }
                    val name = suggestedName.takeIf { it.endsWith(".json", true) } ?: "$suggestedName.json"
                    try { if (continuation.isActive) exportPicker.launch(name) else finish(request) }
                    catch (_: Exception) { finish(request); if (continuation.isActive) continuation.resumeWithException(AppFailure("FILE_PICKER")) }
                }
            }
        } finally {
            // The worker owns its bytes until finally/onCompletion, including Activity destruction.
            val request = owner
            if (request == null || synchronized(lock) { request.worker == null || request.worker?.isCompleted == true }) encoded?.fill(0)
        }
    }

    private fun <T> launch(request: Request<T>, failureCode: String, action: suspend () -> T) {
        val worker = activity.lifecycleScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                active(request)
                val result = action()
                active(request)
                if (request.continuation.isActive) request.continuation.resume(result)
            } catch (cancelled: CancellationException) { request.continuation.cancel(cancelled); throw cancelled }
            catch (failure: Exception) {
                val code = (failure as? AppFailure)?.code?.takeIf { it in setOf("FILE_SIZE", "FILE_UTF8") } ?: failureCode
                if (request.continuation.isActive) request.continuation.resumeWithException(AppFailure(code))
            } finally { finish(request) }
        }
        synchronized(lock) { request.worker = worker; if (request.cancelled) worker.cancel() }
        worker.invokeOnCompletion { finish(request) }
        worker.start()
    }

    private suspend fun active(request: Request<*>) {
        currentCoroutineContext().ensureActive()
        if (synchronized(lock) { request.cancelled || destroyed }) throw CancellationException("File exchange cancelled")
    }

    private fun cancel(request: Request<*>) {
        val resource = synchronized(lock) {
            request.cancelled = true
            if (request.worker == null) request.bytes?.fill(0)
            request.worker?.cancel(); request.stream
        }
        // Keep a cancelled picker request as a tombstone until its callback arrives. It cannot consume a new request.
        if (resource != null) activity.lifecycleScope.launch(NonCancellable + Dispatchers.IO) { runCatching { resource.close() } }
    }

    private fun finish(request: Request<*>) {
        synchronized(lock) {
            if (importing === request) importing = null
            if (exporting === request) exporting = null
            request.stream = null
            request.bytes?.fill(0)
        }
    }

    private suspend fun read(uri: Uri, request: Request<*>): String {
        active(request)
        val input = activity.contentResolver.openInputStream(uri) ?: throw AppFailure("FILE_READ")
        synchronized(lock) { request.stream = input }
        input.use {
            val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
            try {
                while (true) {
                    active(request)
                    val count = it.read(buffer); if (count < 0) break
                    if (count > AppSnapshotCodec.MAX_BYTES - output.size()) throw AppFailure("FILE_SIZE")
                    output.write(buffer, 0, count)
                }
                active(request)
                val bytes = output.toByteArray()
                try { return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString() }
                catch (_: java.nio.charset.CharacterCodingException) { throw AppFailure("FILE_UTF8") }
                finally { bytes.fill(0) }
            } finally { buffer.fill(0) }
        }
    }

    private fun encode(json: String): ByteArray {
        if (json.length > AppSnapshotCodec.MAX_BYTES) throw AppFailure("FILE_SIZE")
        val encoded = try { StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(json)) }
        catch (_: java.nio.charset.CharacterCodingException) { throw AppFailure("FILE_UTF8") }
        return ByteArray(encoded.remaining()).also { encoded.get(it); if (it.size > AppSnapshotCodec.MAX_BYTES) { it.fill(0); throw AppFailure("FILE_SIZE") } }
    }

    private suspend fun write(uri: Uri, request: Request<*>) {
        active(request)
        val bytes = request.bytes ?: throw AppFailure("FILE_WRITE")
        val output = activity.contentResolver.openOutputStream(uri, "wt") ?: throw AppFailure("FILE_WRITE")
        synchronized(lock) { request.stream = output }
        output.use {
            var offset = 0
            while (offset < bytes.size) {
                active(request)
                val count = minOf(8192, bytes.size - offset)
                it.write(bytes, offset, count); offset += count
            }
            active(request); it.flush()
        }
    }
}

/** Shared-system-surface persistence owned by the Android host. */
public class AndroidPlatformSystemSurfaces(context: Context) : PlatformSystemSurfaces {
    private val preferences = context.applicationContext.getSharedPreferences("coui_system_surfaces", Context.MODE_PRIVATE)
    // Widget/notification surface hosting remains in the legacy service until its KMP adapter is migrated.
    override val supported: Boolean = false
    override suspend fun synchronize(payload: String): String {
        if (payload.length > AppSnapshotCodec.MAX_BYTES) throw AppFailure("SURFACE_PAYLOAD")
        preferences.edit().putString("payload", payload).apply(); return payload
    }
    override fun pollAction(): String? = preferences.getString("pending_action", null)?.also {
        preferences.edit().remove("pending_action").apply()
    }
}

public class AndroidKmpRuntime(
    activity: ComponentActivity,
    public val secureStore: AndroidSecureAppStore = AndroidSecureAppStore(activity),
) : AutoCloseable {
    public val platform = AndroidAppPlatform()
    public val transport = KtorAppTransport(
        HttpClient(OkHttp) { expectSuccess = false; followRedirects = false }, platform, generatedProtocolCredentials())
    public val repository = AppRepository(secureStore, platform, transport, snapshotDispatcher = Dispatchers.Default)
    public val files = AndroidPlatformFileExchange(activity)
    private val nativeSurfaces = AndroidPlatformSystemSurfaces(activity)
    public val surfaces = SystemSurfacesController(repository, nativeSurfaces, platform, generatedProtocolCredentials())
    override fun close() { surfaces.stop(); transport.close() }
}
