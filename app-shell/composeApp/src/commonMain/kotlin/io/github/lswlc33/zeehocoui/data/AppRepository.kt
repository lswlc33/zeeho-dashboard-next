package io.github.lswlc33.zeehocoui.data

import io.github.lswlc33.zeehocoui.vehicle.settings.*
import io.github.lswlc33.zeehocoui.ui.home.homeRideMonthResponseKey
import io.github.lswlc33.zeehocoui.ui.home.homeRideRequiredMonths
import io.github.lswlc33.zeehocoui.profile.profileNicknameFromResponses
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal const val PROFILE_SOCIAL_PAGE_SIZE = 20
private const val CORE_GARAGE_COALESCE_MS = 200L

/** Vehicle feed codes: idle, charging, full. Never infer idle from an unrecognised label. */
internal fun vehicleChargeState(obj: JsonObject?): Int? {
    if (obj == null) return null
    for (key in listOf("charging", "chargeState", "chargeStatus", "chargingStatus", "chargeCode",
        "chargeStateStr", "chargeText", "chargeStatusText", "chargeStateDesc")) {
        val value = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim() ?: continue
        when (value.lowercase()) {
            "false", "not charging", "未充电", "未在充电" -> return 0
            "true", "charging", "充电", "充电中", "正在充电" -> return 1
            "full", "charged", "fully charged", "充满", "已充满", "充电完成" -> return 2
        }
        when (value.toDoubleOrNull()) {
            0.0 -> return 0
            1.0 -> return 1
            2.0 -> return 2
        }
    }
    return null
}

internal fun profileSocialResponseKey(state: AppState, kind: String, page: Int): String =
    "profile:social:${state.accountEpoch}:${state.vehicleEpoch}:$kind:$page"

private fun profileSocialResponsePrefix(accountEpoch: Long, vehicleEpoch: Long, kind: String): String =
    "profile:social:$accountEpoch:$vehicleEpoch:$kind:"

internal fun profileSocialReplyIsUsable(kind: String, reply: AppReply, expectedUid: String): Boolean {
    if (kind !in setOf("posts", "fans", "follows") || !reply.ok || reply.auth || expectedUid.isBlank()) return false
    var current = reply.data ?: return false
    val owners = mutableListOf<JsonObject>()
    var depth = 0
    while (depth++ < 4) {
        val layer = current as? JsonObject ?: break
        owners += layer
        val nested = layer["data"]?.takeUnless { it is JsonNull } ?: break
        if (nested !is JsonObject && nested !is JsonArray) break
        current = nested
    }
    val wrongOwner = owners.any { layer ->
        listOf("uid", "userId", "userid").any { key ->
            layer[key]?.takeUnless { it is JsonNull }?.let { (it as? JsonPrimitive)?.content != expectedUid } == true
        }
    }
    if (wrongOwner) return false
    return when (current) {
        is JsonArray -> true
        is JsonObject -> listOf("list", "rows", "records", "data", "tzList").any { current[it] is JsonArray }
        else -> false
    }
}

internal fun profileSocialResponsesAfterReply(
    responses: Map<String, AppReply>,
    accountEpoch: Long,
    vehicleEpoch: Long,
    kind: String,
    page: Int,
    reply: AppReply,
    expectedUid: String,
): Map<String, AppReply> {
    if (page !in 1..10000 || !profileSocialReplyIsUsable(kind, reply, expectedUid)) return responses
    val prefix = profileSocialResponsePrefix(accountEpoch, vehicleEpoch, kind)
    return responses + ("$prefix$page" to reply)
}

internal fun profileSigninReplyIsUsable(reply: AppReply, expectedUid: String): Boolean {
    val payload = profileSigninPayload(reply, expectedUid) ?: return false
    return payload["integral"] != null || payload["nowSignDetailVos"] is JsonArray
}

/** StateFlow is the sole published state. No constructor/load method sends requests or imports accounts. */
public class AppRepository(
    private val store: SecureAppStore, private val platform: AppPlatform, private val transport: AppTransport,
    private val snapshotDispatcher: CoroutineDispatcher? = null,
) {
    private val mutex = Mutex()
    private val authentication = Mutex()
    private val backgroundPoll = Mutex()
    private val foregroundPolls = MutableStateFlow(0)
    private val mutableState = MutableStateFlow(AppState())
    public val state: StateFlow<AppState> = mutableState.asStateFlow()
    private var initialized = false
    private var storageBroken = false
    @kotlin.concurrent.Volatile private var refreshSequence = 0L
    private var featureAttempts: Set<String> = emptySet()
    private var homeRideSequence = 0L
    private var profileSequence = 0L
    private var profileSigninSequence = 0L
    private val profileSocialSequences = MutableStateFlow<Map<String, Long>>(emptyMap())
    private var parkingSequence = 0L
    // Hiding is a session privacy deny, even when durable storage is slow or unavailable.
    private data class MapDisplayIntent(val version: Long = 0L, val hidden: Boolean = false)
    private val mapDisplayIntent = MutableStateFlow(MapDisplayIntent())
    // Readers include transport guards outside mutex. Publish immutable sets across dispatchers.
    private val verifiedRouteState = MutableStateFlow<Set<String>>(emptySet())
    private var verifiedRoutes: Set<String>
        get() = verifiedRouteState.value
        set(value) { verifiedRouteState.value = value }
    // A live preview can precede durable verification. Either change invalidates the projection;
    // read the latest state rather than pairing a queued vehicle with another session’s proof.
    internal val controlRouteUpdates: Flow<AppState> = combine(state, verifiedRouteState) { _, _ -> state.value }
    private val imports = mutableMapOf<String, PendingImport>()
    private val controls = mutableMapOf<String, Pair<AppControlTicket, Frame>>()
    // Proof is in-memory only. A restored empty vehicle cache is not a successful live empty list.
    private val settingsRouteState = MutableStateFlow<Set<String>>(emptySet())
    private data class SettingsReadCache(
        val identity: VehicleSettingsIdentity, val model: String, val capturedAt: Long, val read: VehicleSettingsRead,
    )
    private val settingsReadCache = MutableStateFlow<SettingsReadCache?>(null)
    private val settingsReadMutex = Mutex()
    private class SettingsReceipt(
        val repository: AppRepository, val frame: Frame, val identity: VehicleSettingsIdentity,
        val capturedAt: Long, val expiresAt: Long,
    ) : VehicleSettingsReceipt {
        override fun toString(): String = "VehicleSettingsReceipt(redacted)"
    }
    private class PendingFeatureWrite(
        val ticket: AppFeatureWriteTicket, val frame: Frame, val endpoint: AppFeatureEndpoint,
        val spec: AppFeatureRequestSpec, val multipart: AppFeatureMultipart? = null,
    )
    private val featureWrites = MutableStateFlow<Map<String, PendingFeatureWrite>>(emptyMap())
    private var controlPending = false

    private data class Frame(val accountEpoch: Long, val vehicleEpoch: Long, val account: AppAccount?, val vehicle: AppVehicle?, val owner: AppAccount?)
    private data class Verified(val token: String, val uid: String, val vehicles: JsonArray)
    private data class PendingImport(val rows: List<AppAccountCodec.Entry>, val frame: Frame, val expiresAt: Long)

    /** Restore, then refresh the cloud-backed state; storage errors remain retryable through later calls. */
    public suspend fun loadAndRefresh() {
        refreshGarage(startup = true)
    }

    /** A previous observation is display-only. Never reconstruct replies, routes or history from it. */
    private fun cachedStatus(restored: AppState): AppVehicleStatus? {
        val vehicle = restored.vehicle ?: return null
        val account = restored.account ?: return null
        val now = platform.nowMillis()
        val sample = restored.history.asSequence().filter {
            it.accountId == account.id && it.ownerAccountId == vehicle.ownerAccountId && it.vin == vehicle.vin &&
                it.timeMs in (now - AppSnapshotCodec.RETENTION_MS)..now
        }.maxByOrNull { it.timeMs } ?: return null
        val soc = sample.soc?.takeIf { it in 0.0..100.0 }
        val voltage = sample.voltage?.takeIf { it > 0.0 && it <= 300.0 }
        val temperature = sample.temperatureC?.takeIf { it != 0.0 && it in -50.0..150.0 }
        if (soc == null && voltage == null && temperature == null) return null
        return AppVehicleStatus(sample.timeMs, soc, voltage, temperature, stale = true)
    }

    private suspend fun <T> onSnapshotDispatcher(block: suspend () -> T): T =
        if (snapshotDispatcher == null) block() else withContext(snapshotDispatcher) { block() }

    public suspend fun load() {
        mutex.withLock {
            if (initialized) return
            try {
                val (restored, attempts, cached) = onSnapshotDispatcher {
                    val loaded = store.readWithRoot()
                    val root = loaded?.second ?: (loaded?.first ?: store.read())?.let(AppSnapshotCodec::parseRoot)
                    val restored = root?.let(AppSnapshotCodec::decodeRoot) ?: AppState(accountsLoaded = true)
                    val attempts = AppFeatureUploadJournal.decodeRoot(root)
                    val cached = cachedStatus(restored)
                    Triple(restored, attempts, cached)
                }
                currentCoroutineContext().ensureActive()
                mutableState.value = restored.copy(accountEpoch=state.value.accountEpoch+1,vehicleEpoch=state.value.vehicleEpoch+1,
                    status=cached, updatedAt=cached?.observedAt ?: 0L, mapVisible=restored.mapVisible && !mapDisplayIntent.value.hidden)
                featureAttempts=attempts
                storageBroken = false; initialized = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                storageBroken = true; initialized = false
                mutableState.value = mutableState.value.copy(error=storageReadFailureCode(failure),accountsLoaded=false)
            }
        }
    }

    private suspend fun ensureLoaded() {
        load()
        if (storageBroken) fail("STORAGE_UNAVAILABLE")
    }
    private fun frameLocked(): Frame {
        val s=state.value
        return Frame(s.accountEpoch,s.vehicleEpoch,s.account,s.vehicle,s.accounts.firstOrNull { it.id==s.vehicle?.ownerAccountId })
    }
    private fun currentLocked(f: Frame, vehicle: Boolean = true): Boolean {
        val s=state.value
        return s.accountEpoch==f.accountEpoch && (!vehicle || s.vehicleEpoch==f.vehicleEpoch) && s.account==f.account &&
            (!vehicle || (s.vehicle?.vin==f.vehicle?.vin && s.vehicle?.ownerAccountId==f.vehicle?.ownerAccountId &&
                s.vehicle?.retained==f.vehicle?.retained && s.vehicle?.stale==f.vehicle?.stale &&
                s.accounts.firstOrNull { it.id==f.owner?.id }==f.owner))
    }
    private fun requireCurrent(f: Frame, vehicle: Boolean = true) { if (!currentLocked(f,vehicle)) fail("STALE_RESULT") }

    /** Explicit import commit hook. The closure commits to this same store; no archived operation is run. */
    public suspend fun applyExternalSnapshot(
        identity: AppFeatureIdentity, prepareAndCommit: suspend (AppState) -> AppState,
    ) {
        ensureLoaded()
        mutex.withLock {
            if (!featureIdentityCurrent(identity)) fail("STALE_RESULT")
            currentCoroutineContext().ensureActive()
            val previous=state.value
            mutableState.value=advanced(previous).copy(busy=true)
            clearAccountWork()
            withContext(NonCancellable) {
                try {
                    val expected=prepareAndCommit(previous)
                    val raw=store.read() ?: fail("EXTERNAL_SNAPSHOT_READBACK")
                    val restored=AppSnapshotCodec.decode(raw)
                    if (AppSnapshotCodec.encode(restored)!=AppSnapshotCodec.encode(expected)) fail("EXTERNAL_SNAPSHOT_READBACK")
                    val attempts=featureAttempts+AppFeatureUploadJournal.decode(raw)
                    val next=advanced(restored.copy(accountsLoaded=true))
                    // Preserve upload tombstones even when the imported archive predates the journal.
                    if (attempts!=AppFeatureUploadJournal.decode(raw)) commitLocked(next,attempts=attempts)
                    else { featureAttempts=attempts; mutableState.value=next }
                    storageBroken=false; initialized=true
                } catch (failure: Exception) {
                    // The platform closure owns rollback; recover the actual committed canonical snapshot if available.
                    val raw=try { store.read() } catch (_: Exception) { null }
                    val restored=try { raw?.let(AppSnapshotCodec::decode) } catch (_: Exception) { null }
                    if (restored!=null) {
                        featureAttempts=featureAttempts+AppFeatureUploadJournal.decode(raw)
                        mutableState.value=advanced(restored).copy(error="EXTERNAL_SNAPSHOT_FAILED")
                    } else {
                        mutableState.value=advanced(previous).copy(error="EXTERNAL_SNAPSHOT_FAILED")
                        storageBroken=true; initialized=false
                    }
                    throw if (failure is AppFailure) failure else AppFailure("EXTERNAL_SNAPSHOT_FAILED")
                }
            }
        }
    }

    /** Local digest only; used by fixed-route feature clients to reserve a write before dispatch. */
    public fun featureSha256(bytes: ByteArray): String {
        if (bytes.size>20*1024*1024) fail("FEATURE_UPLOAD_SIZE")
        val digest=platform.digest("SHA-256",bytes)
        if (digest.size!=32) fail("FEATURE_UPLOAD_HASH")
        return digest.joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }
    }

    /** Hash tombstone only, without network or payload storage. A reservation is never an executable queue. */
    public suspend fun reserveFeatureAttempt(identity: AppFeatureIdentity, namespace: String, fingerprint: String): Boolean {
        ensureLoaded()
        if (namespace !in setOf("wallpaper_market", "audio_market") || !Regex("[0-9a-f]{64}").matches(fingerprint)) fail("FEATURE_ATTEMPT_INVALID")
        return mutex.withLock {
            if (!featureIdentityCurrent(identity)) fail("STALE_RESULT")
            val f=frameLocked()
            val account=f.account ?: fail("NO_ACCOUNT")
            val key=featureSha256(buildJsonObject {
                put("namespace",namespace); put("account",account.userid); put("owner",f.owner?.userid.orEmpty())
                put("vin",f.vehicle?.vin.orEmpty()); put("fingerprint",fingerprint)
            }.toString().encodeToByteArray())
            if (key in featureAttempts) return@withLock false
            commitLocked(state.value,attempts=AppFeatureUploadJournal.add(featureAttempts,key))
            true
        }
    }

    /** Capture local selection only. A caller must retain this value for the whole feature operation. */
    public fun captureFeatureIdentity(): AppFeatureIdentity = featureIdentity(state.value)

    public fun featureIdentityCurrent(identity: AppFeatureIdentity): Boolean =
        state.value.let { it.accountsLoaded && featureIdentity(it) == identity }

    private fun featureIdentity(s: AppState): AppFeatureIdentity = AppFeatureIdentity(
        s.account?.id.orEmpty(), s.vehicle?.ownerAccountId.orEmpty(), s.vehicle?.vin.orEmpty(), s.accountEpoch, s.vehicleEpoch)

    private fun featureFrameLocked(identity: AppFeatureIdentity, endpoint: AppFeatureEndpoint, write: Boolean): Frame {
        if (!featureIdentityCurrent(identity)) fail("STALE_RESULT")
        val f = frameLocked()
        if (f.account == null) fail("NO_ACCOUNT")
        if (endpoint.vehicle) {
            if (f.vehicle == null) fail("NO_VEHICLE")
            if (f.vehicle.retained || f.vehicle.stale) fail("VEHICLE_VERIFICATION_REQUIRED")
            if (f.owner == null) fail("VEHICLE_OWNER_MISSING")
            if (write && (state.value.vehicleListRefreshing || f.owner.id !in verifiedRoutes)) fail("VEHICLE_VERIFICATION_REQUIRED")
        }
        return f
    }

    /** Read only. Even account-scoped replies are discarded after a vehicle epoch change.
     * Mutations (including GET mutations) require prepareFeatureWrite and explicit UI confirmation. */
    public suspend fun callFeature(
        identity: AppFeatureIdentity, endpointId: String, params: Map<String, String> = emptyMap(), body: JsonObject? = null,
    ): AppReply {
        ensureLoaded()
        val endpoint = AppFeatureEndpoints.byId[endpointId] ?: fail("ENDPOINT_UNKNOWN")
        if (endpoint.write) fail("CONFIRMATION_REQUIRED")
        val captured = mutex.withLock {
            val f = featureFrameLocked(identity, endpoint, false)
            f to appFeatureRequestSpec(endpoint, params, body, state.value, platform.nowMillis())
        }
        return executeFeature(identity, endpoint, captured.first, captured.second)
    }

    /** No network effects. The dialog must call confirmFeatureWrite only after an explicit user action. */
    public suspend fun prepareFeatureWrite(
        identity: AppFeatureIdentity, endpointId: String, params: Map<String, String> = emptyMap(), body: JsonObject? = null,
    ): AppFeatureWriteTicket {
        ensureLoaded()
        val endpoint = AppFeatureEndpoints.byId[endpointId] ?: fail("ENDPOINT_UNKNOWN")
        if (!endpoint.write) fail("FEATURE_WRITE_REQUIRED")
        if (endpoint.upload) fail("MULTIPART_REQUIRED")
        return mutex.withLock {
            val f = featureFrameLocked(identity, endpoint, true)
            val spec = appFeatureRequestSpec(endpoint, params.toMap(), body, state.value, platform.nowMillis())
            prepareFeatureLocked(identity, endpoint, f, spec)
        }
    }

    public suspend fun prepareFeatureUpload(
        identity: AppFeatureIdentity, endpointId: String, fields: Map<String, String>, files: List<AppFeatureUploadFile>,
    ): AppFeatureWriteTicket {
        ensureLoaded()
        val endpoint = AppFeatureEndpoints.byId[endpointId] ?: fail("ENDPOINT_UNKNOWN")
        if (!endpoint.upload) fail("FEATURE_UPLOAD_UNSUPPORTED")
        return mutex.withLock {
            val f = featureFrameLocked(identity, endpoint, true)
            val multipart = appFeaturePrepareMultipart(endpoint.id, fields, files, f.vehicle!!.vin)
            try {
                val params = if (endpoint.id == "wallpaper_save") mapOf(
                    "vinNo" to f.vehicle!!.vin,
                    "wallpaperName" to multipart.fields.getValue("wallpaperName"),
                ) else emptyMap()
                val spec = appFeatureRequestSpec(endpoint, params, null, state.value, platform.nowMillis())
                prepareFeatureLocked(identity, endpoint, f, spec, multipart)
            } catch (failure: Exception) { multipart.files.forEach { it.bytes.fill(0) }; throw failure }
        }
    }

    private fun prepareFeatureLocked(
        identity: AppFeatureIdentity, endpoint: AppFeatureEndpoint, f: Frame, spec: AppFeatureRequestSpec,
        multipart: AppFeatureMultipart? = null,
    ): AppFeatureWriteTicket {
        val now = platform.nowMillis()
        pruneFeatureWrites(now)
        if (featureWrites.value.size >= 16) fail("FEATURE_CONFIRMATION_LIMIT")
        val ticket = AppFeatureWriteTicket(newId(), identity, endpoint.id, now + 120_000)
        featureWrites.update { previous -> previous + (ticket.id to PendingFeatureWrite(ticket, f, endpoint, spec, multipart)) }
        return ticket
    }

    private fun takeFeatureWrite(ticketId: String): PendingFeatureWrite? {
        while (true) {
            val previous=featureWrites.value
            val result=previous[ticketId] ?: return null
            if (featureWrites.compareAndSet(previous, previous-ticketId)) return result
        }
    }

    private fun wipeFeatureWrite(pending: PendingFeatureWrite) { pending.multipart?.files?.forEach { it.bytes.fill(0) } }

    private fun clearFeatureWrites() {
        while (true) {
            val previous=featureWrites.value
            if (featureWrites.compareAndSet(previous, emptyMap())) { previous.values.forEach(::wipeFeatureWrite); return }
        }
    }

    private fun pruneFeatureWrites(now: Long) {
        while (true) {
            val previous=featureWrites.value
            val retained=previous.filterValues { it.ticket.expiresAt>now && currentLocked(it.frame) }
            if (featureWrites.compareAndSet(previous, retained)) {
                previous.filterKeys { it !in retained }.values.forEach(::wipeFeatureWrite)
                return
            }
        }
    }

    /** Cancel a not-yet-confirmed request. Cancellation cannot undo a request already dispatched. */
    public fun cancelFeatureWrite(ticketId: String) { takeFeatureWrite(ticketId)?.let(::wipeFeatureWrite) }

    /** Consume before dispatch; errors, cancellation and an unknown result never replay this write. */
    public suspend fun confirmFeatureWrite(ticketId: String): AppReply {
        ensureLoaded()
        currentCoroutineContext().ensureActive()
        val pending=mutex.withLock { takeFeatureWrite(ticketId) ?: fail("CONFIRMATION_REQUIRED") }
        try {
            mutex.withLock {
                val now=platform.nowMillis()
                if (now>=pending.ticket.expiresAt || now<pending.ticket.expiresAt-120_000) fail("CONFIRMATION_EXPIRED")
                featureFrameLocked(pending.ticket.identity, pending.endpoint, true)
                requireCurrent(pending.frame)
                appFeatureValidateWrite(pending.endpoint.id, pending.spec.body, state.value)
                if (pending.multipart!=null) {
                    val fingerprint = onSnapshotDispatcher {
                        AppFeatureUploadJournal.fingerprint(platform, pending.endpoint.id,
                            pending.frame.owner!!.userid, pending.frame.vehicle!!.vin, pending.multipart)
                    }
                    val attempts=AppFeatureUploadJournal.add(featureAttempts, fingerprint)
                    // Reserve durably before handing bytes to the transport. Unknown/cancelled results keep the tombstone.
                    commitLocked(state.value, attempts=attempts)
                }
            }
            return executeFeature(pending.ticket.identity, pending.endpoint, pending.frame, pending.spec, pending.multipart)
        } finally { wipeFeatureWrite(pending) }
    }

    private suspend fun executeFeature(
        identity: AppFeatureIdentity, endpoint: AppFeatureEndpoint, f: Frame, spec: AppFeatureRequestSpec,
        multipart: AppFeatureMultipart? = null,
    ): AppReply = operation(f) {
        fun guard() {
            requireCurrent(f)
            if (!featureIdentityCurrent(identity)) fail("STALE_RESULT")
            if (endpoint.write && endpoint.vehicle && (state.value.vehicleListRefreshing || f.owner?.id !in verifiedRoutes)) fail("VEHICLE_VERIFICATION_REQUIRED")
        }
        val token = mutex.withLock { guard(); (if (endpoint.vehicle) f.owner else f.account)?.token ?: fail("NO_ACCOUNT") }
        val request = AppRequest(endpoint.id, spec.path, token, spec.query, endpoint.method, spec.body, endpoint.h5, multipart, ::guard)
        val reply = executeCaptured(request, f, ::guard)
        mutex.withLock {
            requireCurrent(f)
            if (!featureIdentityCurrent(identity)) fail("STALE_RESULT")
            // Keep the server envelope/data untouched. A write ACK never stands in for a subsequent read.
            val s=state.value
            val keyedResponses=when(endpoint.id) {
                "tire_sensor_setting" -> spec.query["id"]?.let { mapOf(("tire_sensor_setting:"+it) to reply) } ?: emptyMap()
                "user_growth_badge_detail" -> spec.query["badgeId"]?.let { mapOf(("user_growth_badge_detail:"+it) to reply) } ?: emptyMap()
                else -> emptyMap()
            }
            val responses = if (isAudioChoiceRequest(endpoint.id, spec.query)) s.responses
                else s.responses + (endpoint.id to reply) + keyedResponses
            var next=s.copy(responses=responses,
                error=if (reply.ok) "" else if (reply.auth) "AUTH_EXPIRED" else reply.code.ifEmpty { "FEATURE_REQUEST_FAILED" })
            if (reply.ok && endpoint.id in setOf("battery_info","vehicle_home") && reply.data is JsonObject) {
                val at=reply.receivedAt.takeIf { it>0 } ?: platform.nowMillis()
                next=next.copy(status=status(responses,at),updatedAt=at,history=appendHistory(s,f,
                    if (endpoint.id=="vehicle_home") reply.obj() else null,
                    if (endpoint.id=="battery_info") reply.obj() else null,
                    at.takeIf { endpoint.id=="vehicle_home" },at.takeIf { endpoint.id=="battery_info" }))
                publishObservationLocked(next)
            } else mutableState.value=next
        }
        reply
    }


    private suspend fun <T> operation(f: Frame? = null, relevant: () -> Boolean = { true }, block: suspend () -> T): T {
        ensureLoaded()
        val captured=f ?: mutex.withLock { frameLocked() }
        try { return block() }
        catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            mutex.withLock { if (currentLocked(captured) && relevant()) mutableState.value=state.value.copy(error="REQUEST_TIMEOUT",busy=false,vehicleListRefreshing=false) }
            fail("REQUEST_TIMEOUT")
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { mutex.withLock {
                if (currentLocked(captured) && relevant()) mutableState.value=state.value.copy(error="CANCELLED",busy=false,vehicleListRefreshing=false)
            } }
            throw cancelled
        } catch (failure: Exception) {
            val safe=(failure as? AppFailure)?.code ?: "OPERATION_FAILED"
            mutex.withLock { if (safe!="STALE_RESULT" && currentLocked(captured) && relevant()) mutableState.value=state.value.copy(error=safe,busy=false,vehicleListRefreshing=false) }
            throw if (failure is AppFailure) failure else AppFailure(safe)
        }
    }

    /** Caller holds mutex. Only an explicit, durably saved show can lift the session privacy deny. */
    private suspend fun commitLocked(next: AppState, verifiedAccountIds: Set<String> = emptySet(), attempts: Set<String> = featureAttempts,
        showMapVersion: Long? = null) {
        currentCoroutineContext().ensureActive()
        val showing = showMapVersion != null && showMapVersion == mapDisplayIntent.value.version
        val candidate = if (mapDisplayIntent.value.hidden && !showing) next.copy(mapVisible = false) else next
        val (bounded, text) = onSnapshotDispatcher { encodeSnapshotBounded(candidate, attempts) }
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            try {
                onSnapshotDispatcher {
                    if (verifiedAccountIds.isNotEmpty() && store is VerifiedSecureAppStore) store.writeVerified(text, verifiedAccountIds)
                    else store.write(text)
                }
            } catch (_: Exception) { fail("STORAGE_WRITE") }
            featureAttempts=attempts
            if (showing) mapDisplayIntent.update { intent -> if (intent.version == showMapVersion) intent.copy(hidden = false) else intent }
            mutableState.value=if (mapDisplayIntent.value.hidden) bounded.copy(mapVisible = false) else bounded
        }
    }
    /** If long-term history growth pushes a snapshot over MAX_BYTES, drop oldest history first so writes stay durable. */
    private fun encodeSnapshotBounded(candidate: AppState, attempts: Set<String>): Pair<AppState, String> {
        var current = candidate
        while (true) {
            try {
                return current to AppSnapshotCodec.encode(current, attempts)
            } catch (failure: AppFailure) {
                if (failure.code != "JSON_SIZE" || current.history.isEmpty()) throw failure
                val keep = current.history.size / 2
                current = current.copy(history = if (keep == 0) emptyList() else current.history.takeLast(keep))
            }
        }
    }
    private fun advanced(s: AppState): AppState {
        val cached = cachedStatus(s)
        return s.copy(mapVisible=s.mapVisible && !mapDisplayIntent.value.hidden, accountEpoch=state.value.accountEpoch+1,
            vehicleEpoch=state.value.vehicleEpoch+1,responses=emptyMap(),status=cached,updatedAt=cached?.observedAt ?: 0L,
            control=null,busy=false,vehicleListRefreshing=false,error="",failedAccountIds=emptySet(),
            accountFailures = s.accountFailures.filterKeys { id -> s.accounts.any { it.id == id } },
            accountRefreshPending = false)
    }
    private fun clearAccountWork() { clearFeatureWrites(); verifiedRoutes = emptySet(); rejectedWhileListing = null; settingsRouteState.value=emptySet(); imports.clear(); controls.clear(); refreshSequence++ }
    private fun choose(s: AppState): AppState {
        // Automatic selection is scoped to the active account. Never borrow another owner's VIN.
        val current=s.vehicle
        if (current != null && current.ownerAccountId == s.currentAccountId && !current.retained && !current.stale) return s
        val next=s.vehicles.firstOrNull { it.ownerAccountId==s.currentAccountId && !it.retained && !it.stale }
        return s.copy(selectedVin=next?.vin.orEmpty(),selectedVehicleAccountId=next?.ownerAccountId.orEmpty())
    }

    public suspend fun selectAccount(id: String) = operation {
        ensureLoaded()
        mutex.withLock {
            val old=state.value
            if (old.accounts.none { it.id==id }) fail("ACCOUNT_NOT_FOUND")
            if (old.currentAccountId==id) return@withLock
            val target=old.vehicles.firstOrNull { it.ownerAccountId==id && !it.retained && !it.stale }
            val next=advanced(old.copy(currentAccountId=id,selectedVin=target?.vin.orEmpty(),selectedVehicleAccountId=target?.ownerAccountId.orEmpty()))
            commitLocked(next.copy(accountRefreshPending = true)); clearAccountWork()
        }
    }

    public suspend fun selectVehicle(ownerId: String, vin: String) = operation {
        ensureLoaded()
        mutex.withLock {
            val s=state.value
            if (s.vehicles.none { it.ownerAccountId==ownerId && it.vin==vin && !it.retained && !it.stale }) fail("VEHICLE_NOT_FOUND")
            if (s.selectedVin==vin && s.selectedVehicleAccountId==ownerId) return@withLock
            val selected = s.copy(selectedVin=vin,selectedVehicleAccountId=ownerId,vehicleEpoch=s.vehicleEpoch+1,
                responses=emptyMap(),status=null,updatedAt=0L,control=null,busy=false,error="",vehicleListRefreshing=false)
            val cached = cachedStatus(selected)
            commitLocked(selected.copy(status=cached,updatedAt=cached?.observedAt ?: 0L))
            clearFeatureWrites(); controls.clear(); imports.clear(); rejectedWhileListing = null; refreshSequence++
        }
    }

    /** bindCar_v3 is account-scoped: the request never borrows a selected vehicle, and a new VIN joins the garage. */
    public suspend fun bindVehicle(
        frameNo: String, realName: String, idNumber: String, updateUserInfo: Boolean,
    ): AppVehicleBindResult {
        ensureLoaded()
        val identity = captureFeatureIdentity()
        if (identity.accountId.isEmpty()) fail("NO_ACCOUNT")
        val frame = frameNo.trim().uppercase()
        val body = buildJsonObject {
            put("frameNo", frame)
            put("realName", realName.trim())
            // The official request carries the plaintext ID; it stays in this local body only.
            put("idNumber", idNumber.trim().uppercase())
            put("isUpdateUserInfo", if (updateUserInfo) "1" else "0")
        }
        val reply = featureWriteOnce(identity, "bind_vehicle", body = body)
        if (!reply.ok) return AppVehicleBindResult(reply)
        // Never read a missing result flag as success: only the cloud's own result=true is an accept.
        val accepted = (reply.data as? JsonObject)?.get("result").flag() ?: fail("BIND_RESULT_UNKNOWN")
        if (!accepted) return AppVehicleBindResult(reply)
        // The acknowledgement is not the garage: re-read it before selecting the new membership.
        try { refresh() } catch (_: AppFailure) { }
        val listed = mutex.withLock {
            state.value.vehicles.any {
                it.ownerAccountId == identity.accountId && it.vin == frame && !it.stale && !it.retained
            }
        }
        if (listed) try { selectVehicle(identity.accountId, frame) } catch (_: AppFailure) { }
        return AppVehicleBindResult(reply, accepted = true, listed = listed)
    }

    /** The official unbind is one DELETE of carSet/{vin}: no application, photos, review or extra step. */
    public suspend fun unbindVehicle(ownerAccountId: String, vin: String): AppReply {
        ensureLoaded()
        val identity = captureFeatureIdentity()
        val vehicle = state.value.vehicle
        if (vehicle == null || identity.ownerAccountId != ownerAccountId || identity.vin != vin) fail("VEHICLE_NOT_CURRENT")
        if (vehicle.shared) fail("SHARED_VEHICLE_UNBIND")
        val reply = featureWriteOnce(identity, "car_unbind")
        if (!reply.ok) return reply
        // An unknown or false flag keeps the membership and the local data untouched.
        val removed = reply.data.flag() ?: fail("UNBIND_RESULT_UNKNOWN")
        if (!removed) fail("UNBIND_NOT_APPLIED")
        forgetVehicle(ownerAccountId, vin)
        try { refresh() } catch (_: AppFailure) { }
        return reply
    }

    /** Official carSet POST carries only the alias and plate of one VIN, so the plate is preserved verbatim. */
    public suspend fun updateVehicleAlias(ownerAccountId: String, vin: String, alias: String): AppReply {
        ensureLoaded()
        val identity = captureFeatureIdentity()
        val vehicle = state.value.vehicle
        if (vehicle == null || identity.ownerAccountId != ownerAccountId || identity.vin != vin) fail("VEHICLE_NOT_CURRENT")
        val name = alias.trim()
        if (name.isEmpty() || name.length > 20) fail("FEATURE_BODY_INVALID")
        val body = buildJsonObject {
            put("vinNo", vin); put("vehicleName", name); put("licensePlate", vehicle.raw.text("licensePlate"))
        }
        val reply = featureWriteOnce(identity, "car_set_save", body = body)
        if (reply.ok && reply.data.flag() == true) try { refresh() } catch (_: AppFailure) { }
        return reply
    }

    /** Prepare, re-check the captured identity, then confirm. Cancellation only blocks an unsent request. */
    internal suspend fun featureWriteOnce(
        identity: AppFeatureIdentity, endpointId: String,
        params: Map<String, String> = emptyMap(), body: JsonObject? = null,
    ): AppReply {
        if (!featureIdentityCurrent(identity)) fail("STALE_RESULT")
        val ticket = prepareFeatureWrite(identity, endpointId, params, body)
        if (!featureIdentityCurrent(identity)) { cancelFeatureWrite(ticket.id); fail("STALE_RESULT") }
        return confirmFeatureWrite(ticket.id)
    }

    /** Drop every local trace of one membership after the cloud confirmed its removal. */
    private suspend fun forgetVehicle(ownerAccountId: String, vin: String) {
        (store as? VehicleSettingsDiskCache)?.let { cache -> runCatching { cache.removeVehicleSettingsCache(ownerAccountId, vin) } }
        // Owner-scoped: another owner's membership of the same VIN keeps its own cached settings.
        settingsReadCache.update { cached ->
            if (cached?.identity?.vin == vin && cached.identity.ownerId == ownerAccountId) null else cached
        }
        mutex.withLock {
            val s = state.value
            if (s.vehicles.none { it.ownerAccountId == ownerAccountId && it.vin == vin }) return@withLock
            val dropped = s.selectedVehicleAccountId == ownerAccountId && s.selectedVin == vin
            val candidate = s.copy(
                vehicles = s.vehicles.filterNot { it.ownerAccountId == ownerAccountId && it.vin == vin },
                // Owner-scoped history: a different owner's membership of the same VIN is untouched.
                history = s.history.filterNot { it.ownerAccountId == ownerAccountId && it.vin == vin },
                selectedVin = if (dropped) "" else s.selectedVin,
                selectedVehicleAccountId = if (dropped) "" else s.selectedVehicleAccountId,
            )
            // advanced() bumps both epochs and clears the per-vehicle responses/status/control.
            commitLocked(advanced(choose(candidate)))
            clearAccountWork()
        }
    }

    public suspend fun removeAccount(id: String) = operation {
        ensureLoaded()
        mutex.withLock {
            val s=state.value
            if (s.accounts.none { it.id==id }) fail("ACCOUNT_NOT_FOUND")
            val accounts=s.accounts.filterNot { it.id==id }
            val candidate=s.copy(accounts=accounts,currentAccountId=s.currentAccountId.takeIf { it!=id } ?: accounts.firstOrNull()?.id.orEmpty(),
                vehicles=s.vehicles.filterNot { it.ownerAccountId==id },history=s.history.filterNot { it.accountId==id || it.ownerAccountId==id })
            commitLocked(advanced(choose(candidate))); clearAccountWork()
        }
    }

    public suspend fun setMapVisible(visible: Boolean) {
        val version = mapDisplayIntent.updateAndGet { it.copy(version = it.version + 1, hidden = if (visible) it.hidden else true) }.version
        if (!visible) {
            mutableState.update { it.copy(mapVisible = false) }
        }
        operation {
            ensureLoaded()
            mutex.withLock {
                if (version != mapDisplayIntent.value.version) return@withLock
                // A repeated hide must still retry persistence after an earlier storage failure.
                commitLocked(state.value.copy(mapVisible = visible, error = ""), showMapVersion = if (visible) version else null)
            }
        }
    }

    public suspend fun exportAccounts(): String = operation {
        ensureLoaded(); mutex.withLock { AppAccountCodec.encode(state.value.accounts) }
    }

    /** Explicit preflight only. No network/storage effects; ticket is one-use, expires in two minutes. */
    public suspend fun importAccounts(text: String): AppImportPreview = operation {
        ensureLoaded()
        val rows=AppAccountCodec.decode(text)
        mutex.withLock {
            val id=newId(); val expires=platform.nowMillis()+120_000
            imports.clear(); imports[id]=PendingImport(rows,frameLocked(),expires)
            AppImportPreview(id,rows.size,expires)
        }
    }

    /** Only invoke after the user confirms the preview. Every token/UID is verified before one durable commit. */
    public suspend fun confirmImport(ticketId: String) {
        ensureLoaded()
        val pending=mutex.withLock { imports.remove(ticketId) ?: fail("CONFIRMATION_REQUIRED") }
        operation(pending.frame) {
            if (platform.nowMillis()>=pending.expiresAt) fail("CONFIRMATION_EXPIRED")
            if (!authentication.tryLock()) fail("AUTH_BUSY")
            try {
                mutex.withLock { requireCurrent(pending.frame) }
                val verified=pending.rows.map { verify(it.token,it.userid,pending.frame) }
                saveVerified(verified,pending.frame,"")
            } finally { authentication.unlock() }
        }
    }

    public suspend fun addToken(tokenInput: String, userId: String = "", name: String = "") = operation {
        ensureLoaded()
        val token=AppCredentials.extractToken(tokenInput) ?: fail("TOKEN_INVALID")
        if (userId.isNotEmpty() && !AppCredentials.validUid(userId)) fail("USERID_INVALID")
        if (name.length>80 || name.any { it.code<32 || it.code==127 }) fail("ACCOUNT_NAME")
        if (!authentication.tryLock()) fail("AUTH_BUSY")
        try {
            val f=mutex.withLock { frameLocked() }
            operation(f) { saveVerified(listOf(verify(token,userId.takeIf { it.isNotEmpty() },f)),f,name.trim()) }
        } finally { authentication.unlock() }
    }

    private suspend fun verify(token: String, expectedUid: String?, f: Frame): Verified = withTimeout(16_000) {
        coroutineScope {
            val list=async { withTimeoutOrNull(8_000) { request("vehicle_list",token,f) } ?: fail("AUTH_TIMEOUT") }
            var uid: String?=null
            for (id in listOf("account_uid_like","account_uid_favorite","account_uid_activity")) {
                val reply=withTimeoutOrNull(4_000) { request(id,token,f) } ?: continue
                if (reply.auth) fail("AUTH_EXPIRED")
                if (reply.ok) uid=(reply.obj()["ps0004_01_004_VO"] as? JsonObject)?.text("id")
                    ?.takeIf { AppCredentials.validUid(it) && it!="0" }
                if (uid!=null) break
            }
            val identity=uid ?: fail("AUTH_IDENTITY")
            if (expectedUid!=null && expectedUid!=identity) fail("AUTH_IDENTITY_MISMATCH")
            val vehicles=list.await()
            if (vehicles.auth) fail("AUTH_EXPIRED")
            if (!vehicles.ok) fail(if (vehicles.code=="NETWORK_TIMEOUT") "AUTH_TIMEOUT" else "AUTH_VEHICLES")
            val array=vehicles.data as? JsonArray ?: fail("AUTH_VEHICLES")
            parseVehicles(array,"verification")
            Verified(token,identity,array)
        }
    }

    private suspend fun saveVerified(entries: List<Verified>, f: Frame, name: String) {
        mutex.withLock {
            requireCurrent(f)
            val old=state.value; val accounts=old.accounts.toMutableList(); var vehicles=old.vehicles
            for (entry in entries) {
                if (accounts.any { it.token==entry.token && it.userid!=entry.uid }) fail("ACCOUNT_CONFLICT")
                val existing=accounts.firstOrNull { it.userid==entry.uid }
                val retainedId=if (existing==null && store is RetainedAccountSecureAppStore) store.retainedAccountId(entry.uid) else null
                if (retainedId!=null && (!Regex("[A-Za-z0-9_-]{1,80}").matches(retainedId) || accounts.any { it.id==retainedId && it.userid!=entry.uid })) fail("ACCOUNT_CONFLICT")
                val account=existing?.copy(token=entry.token,name=name.ifEmpty { existing.name })
                    ?: AppAccount(retainedId ?: ("a_"+newId()),entry.token,entry.uid,name)
                if (existing==null) accounts+=account else accounts[accounts.indexOf(existing)]=account
                if (accounts.size>AppAccountCodec.MAX_ACCOUNTS) fail("ACCOUNT_LIMIT")
                vehicles=vehicles.filterNot { it.ownerAccountId==account.id }+parseVehicles(entry.vehicles,account.id)
            }
            val next=advanced(choose(old.copy(accounts=accounts,vehicles=vehicles,
                currentAccountId=old.currentAccountId.ifEmpty { accounts.firstOrNull()?.id.orEmpty() })))
            val verifiedAccountIds=entries.mapNotNull { entry -> accounts.firstOrNull { it.userid==entry.uid }?.id }.toSet()
            commitLocked(next.copy(accountFailures = next.accountFailures - verifiedAccountIds), verifiedAccountIds); clearAccountWork()
            for (entry in entries) accounts.firstOrNull { it.userid==entry.uid }?.let { verifiedRoutes+=it.id }
            settingsRouteState.value=verifiedRoutes.toSet()
        }
    }

    /** Only a fresh core observation may change the vehicle clock or add a history sample. */
    private fun mergeRefreshReply(s: AppState, frame: Frame, id: String, reply: AppReply): AppState {
        val previous = s.responses[id]
        val core = id == "vehicle_home" || id == "battery_info"
        val usable = reply.live && (!core || reply.data is JsonObject)
        if (usable && !freshObservation(reply, previous)) return s
        val accepted = if (usable) reply else
            (previous?.takeIf { it.ok && !it.auth } ?: reply).copy(retained = true, stale = true)
        val error = when {
            reply.auth -> "AUTH_EXPIRED"
            usable || s.error.isNotEmpty() -> s.error
            reply.ok -> "READ_FAILED"
            else -> reply.code.ifEmpty { "READ_FAILED" }
        }
        val next = s.copy(responses = s.responses + (id to accepted), error = error)
        if (!core || !usable) return next
        val home = next.responses["vehicle_home"]?.takeIf { it.ok && !it.auth }?.obj()
        val battery = next.responses["battery_info"]?.takeIf { it.ok && !it.auth }?.obj()
        val observed = reply.receivedAt.takeIf { it > 0 }
        val at = maxOf(s.updatedAt, observed ?: 0L)
        val isHome = id == "vehicle_home"
        val history = appendHistory(s, frame, if (isHome) home else null, if (!isHome) battery else null,
            observed.takeIf { isHome }, observed.takeUnless { isHome })
        return next.copy(status = status(next.responses, at), history = history, updatedAt = at)
    }

    private fun garageVehicles(array: JsonArray, owner: String): List<AppVehicle>? = try {
        parseVehicles(array, owner)
    } catch (failure: AppFailure) {
        if (failure.code != "VEHICLE_LIMIT" && failure.code != "VEHICLE_FIELDS") throw failure
        null // Reject the entire malformed list, not valid results for other accounts.
    }

    /** Only merge accounts for which this round has results. A separate owner+VIN pair never
     * confirms membership, even when both accounts happen to contain the same VIN. */
    private fun mergeGarage(
        s: AppState, replies: List<Pair<AppAccount, AppReply>>, pending: Boolean,
    ): Pair<AppState, Set<String>> {
        var vehicles = s.vehicles
        val failed = mutableSetOf<String>()
        val failures = s.accountFailures.toMutableMap()
        val verifiedIds = mutableSetOf<String>()
        val rejected = rejectedWhileListing.orEmpty()
        for ((account, reply) in replies) {
            val parsed = if (reply.live && reply.data is JsonArray && account.id !in rejected)
                garageVehicles(reply.data, account.id) else null
            if (parsed != null) {
                vehicles = vehicles.filterNot { it.ownerAccountId == account.id } + parsed
                verifiedIds += account.id
                failures.remove(account.id)
            } else {
                failed += account.id
                failures[account.id] = when {
                    reply.auth || account.id in rejected || failures[account.id] == AccountFailure.AuthExpired -> AccountFailure.AuthExpired
                    reply.code == "NETWORK" || reply.code == "NETWORK_TIMEOUT" -> AccountFailure.Network
                    reply.ok || reply.code == "RESPONSE_JSON" || reply.code == "RESPONSE_SIZE" -> AccountFailure.InvalidData
                    else -> AccountFailure.Service
                }
                vehicles = vehicles.map {
                    if (it.ownerAccountId == account.id) it.copy(retained = true, stale = true) else it
                }
            }
        }
        val error = when {
            rejected.isNotEmpty() || replies.any { it.second.auth } -> "AUTH_EXPIRED"
            failed.isNotEmpty() -> "VEHICLE_LIST_FAILED"
            else -> ""
        }
        return s.copy(vehicles = vehicles, failedAccountIds = failed, accountFailures = failures, vehicleListRefreshing = pending,
            error = error.ifEmpty { s.error }) to verifiedIds
    }

    public suspend fun refresh() = refreshGarage(startup = false)

    internal suspend fun refreshAfterAccountSwitch(epoch: Long) = refreshGarage(startup = false, switchedEpoch = epoch)

    private suspend fun refreshGarage(startup: Boolean, switchedEpoch: Long? = null) {
        val timing = currentCoroutineContext()[StartupTiming]
        timing?.mark(StartupTiming.Stage.REFRESH_STARTED)
        ensureLoaded()
        timing?.mark(StartupTiming.Stage.RESTORED)
        val start = mutex.withLock {
            val s = state.value
            // Any full refresh consumes this epoch’s request under the same lock as the serial.
            if (switchedEpoch != null && (s.accountEpoch != switchedEpoch || !s.accountRefreshPending)) return
            if (s.accounts.isEmpty()) { mutableState.value = s.copy(busy = false, vehicleListRefreshing = false, error = ""); return }
            val serial = ++refreshSequence
            rejectedWhileListing = mutableSetOf()
            settingsRouteState.value = emptySet()
            mutableState.value = s.copy(busy = true, vehicleListRefreshing = true, error = "", accountRefreshPending = false)
            Triple(frameLocked(), serial, s.accounts)
        }
        val (f, serial, accounts) = start
        fun guard() { if (serial != refreshSequence) fail("STALE_RESULT") }
        operation(f, relevant = { serial == refreshSequence }) {
            try {
                withTimeout(25_000) {
                    // All jobs belong to this timeout. Exiting a nested coroutineScope here would
                    // implicitly join the slowest detail before even verifying the garage.
                    val primaryIds = setOfNotNull(f.account?.id, f.owner?.id)
                    val lists = accounts.associate { a -> a.id to async { a to request("vehicle_list", a.token, f, guard = ::guard) } }
                    val core = listOf("vehicle_home", "battery_info")
                    val prefetched = if (f.vehicle != null && !f.vehicle.retained && !f.vehicle.stale && f.owner != null) {
                        core.associateWith { id -> async {
                            try { request(id, f.owner.token, f, guard = ::guard) }
                            catch (failure: AppFailure) {
                                // The garage itself may replace the selected membership while this read finishes.
                                if (failure.code != "STALE_RESULT") throw failure
                                null
                            }
                        } }
                    } else emptyMap()
                    // On startup the selected membership can be verified and committed without
                    // waiting for unrelated accounts. Keep the full refresh and write gates open.
                    val allLists = async {
                        lists.values.awaitAll().also { timing?.mark(StartupTiming.Stage.ALL_LISTS) }
                    }
                    val primary = if (startup && prefetched.isNotEmpty() && primaryIds.size < lists.size) {
                        primaryIds.map { lists.getValue(it) }.awaitAll()
                    } else emptyList()
                    val ownerList = primary.firstOrNull { it.first.id == f.owner?.id }?.second?.data as? JsonArray
                    val canSplit = ownerList != null && lists.values.any { !it.isCompleted } &&
                        primary.all { (_, reply) -> reply.live && reply.data is JsonArray } &&
                        garageVehicles(ownerList, checkNotNull(f.owner).id)?.any { it.vin == f.vehicle?.vin } == true
                    val published = mutableSetOf<String>()
                    suspend fun saveWithLivePreview(
                        next: AppState,
                        verifiedIds: Set<String> = emptySet(),
                        publishing: Set<String> = emptySet(),
                    ) {
                        val before = state.value
                        // Show fresh verified observations at once, but keep durable history at its
                        // previous revision until the one write succeeds. A failed save must not leave
                        // a live preview that implies the write succeeded.
                        val preview = publishing.isNotEmpty() && !(mapDisplayIntent.value.hidden && next.mapVisible)
                        if (preview) {
                            mutableState.value = next.copy(history = before.history)
                            if (timing != null) publishing.forEach { id -> recordPublication(timing, id, next) }
                        }
                        try {
                            commitLocked(next, verifiedIds)
                        } catch (failure: Exception) {
                            if (preview) mutableState.value = before
                            throw failure
                        }
                        if (!preview && timing != null) publishing.forEach { id -> recordPublication(timing, id, next) }
                    }
                    suspend fun acceptGarage(replies: List<Pair<AppAccount, AppReply>>, pending: Boolean): Triple<Frame, Boolean, Boolean>? = mutex.withLock {
                        timing?.mark(StartupTiming.Stage.GARAGE_LOCKED)
                        requireCurrent(f); guard(); currentCoroutineContext().ensureActive()
                        val s = state.value
                        val (garage, verifiedIds) = mergeGarage(s, replies, pending)
                        // A concurrent owner request can reject the credential between list return
                        // and this lock acquisition. In that case keep the original full-list path.
                        if (pending && (!verifiedIds.containsAll(primaryIds) || garage.vehicle == null)) return@withLock null
                        var next = garage
                        // Keep an explicitly selected owner+VIN (including aggregate mode). A failed
                        // list is display-only. Only a missing membership may trigger a new selection.
                        if (next.vehicle == null) next = choose(next)
                        val changed = next.selectedVin != s.selectedVin || next.selectedVehicleAccountId != s.selectedVehicleAccountId
                        if (changed) {
                            next = next.copy(vehicleEpoch = s.vehicleEpoch + 1, responses = emptyMap(), status = null, updatedAt = 0L, control = null)
                            val cached = cachedStatus(next)
                            next = next.copy(status = cached, updatedAt = cached?.observedAt ?: 0L)
                            controls.clear(); imports.clear()
                        }
                        val verified = next.vehicle != null && next.selectedVehicleAccountId in verifiedIds
                        val reuse = verified && !changed && next.selectedVehicleAccountId == f.owner?.id && next.selectedVin == f.vehicle?.vin
                        if (reuse) {
                            // Fold already completed observations into the required garage write.
                            for ((id, job) in prefetched) if (job.isCompleted) {
                                val reply = job.await() ?: fail("STALE_RESULT")
                                next = mergeRefreshReply(next, f, id, reply)
                                published += id
                            }
                        } else prefetched.values.forEach { it.cancel() }
                        timing?.mark(StartupTiming.Stage.GARAGE_COMMIT)
                        saveWithLivePreview(next, verifiedIds, published)
                        timing?.mark(StartupTiming.Stage.GARAGE_SAVED)
                        // Loading another account, or a failed list, must not revoke an owner
                        // already verified in this session. Auth rejection removes the route
                        // explicitly; account/vehicle switches invalidate captured tickets.
                        verifiedRoutes = verifiedRoutes + verifiedIds
                        if (!pending) {
                            settingsRouteState.value = verifiedRoutes
                            rejectedWhileListing = null
                        }
                        Triple(frameLocked(), verified, reuse)
                    }
                    val early = if (canSplit) acceptGarage(primary, pending = true) else null
                    // Wait for the list itself before opening the coalescing window: on a real launch
                    // the selected vehicle's home/battery replies follow its garage list, not the
                    // other way around. Opening the window first lets it expire while the list is
                    // still in flight, leaving the core replies to be persisted again after the write.
                    val listed = if (early == null) allLists.await() else null
                    if (early == null && startup && prefetched.isNotEmpty()) {
                        // Give prompt core replies a short chance to join the required garage write;
                        // a slow detail never delays verification beyond this window and is published
                        // when it arrives.
                        withTimeoutOrNull(CORE_GARAGE_COALESCE_MS) {
                            prefetched.values.forEach { it.join() }
                        }
                    }
                    timing?.mark(StartupTiming.Stage.CORE_WAIT_END)
                    val split = early != null
                    val (nextFrame, verified, reuse) = early ?: checkNotNull(acceptGarage(checkNotNull(listed), pending = false))
                    suspend fun publishAll(replies: List<Pair<String, AppReply>>) {
                        mutex.withLock {
                            requireCurrent(nextFrame); guard(); currentCoroutineContext().ensureActive()
                            val before = state.value
                            var next = before
                            val accepted = mutableListOf<String>()
                            for ((id, reply) in replies) {
                                val merged = mergeRefreshReply(next, nextFrame, id, reply)
                                if (merged !== next) accepted += id
                                next = merged
                            }
                            // Responses, progress and status are transient. Only history is durable here.
                            if (next.history != before.history) saveWithLivePreview(next, publishing = accepted.toSet())
                            else {
                                if (next !== before) mutableState.value = next
                                if (timing != null) for (id in accepted) recordPublication(timing, id, next)
                            }
                        }
                    }
                    suspend fun publish(id: String, reply: AppReply) = publishAll(listOf(id to reply))
                    val secondary = buildList {
                        if (verified) { add("ride_home"); add("tire_monitor"); add("vehicle_set_info"); add("ota_records") }
                        if (nextFrame.account != null) { add("user_info"); add("integral_total") }
                    }.map { id -> launch {
                        val account = if (AppEndpoints.all.getValue(id).vehicle) nextFrame.owner else nextFrame.account
                        publish(id, request(id, account?.token ?: fail("NO_ACCOUNT"), nextFrame, guard = ::guard))
                    } }
                    if (verified) {
                        val remaining = core.filter { it !in published }
                        val batched = if (reuse && remaining.size > 1 &&
                            remaining.all { prefetched[it]?.isCompleted == true }) {
                            remaining.map { id -> id to (prefetched.getValue(id).await() ?: fail("STALE_RESULT")) }
                        } else null
                        if (batched != null) publishAll(batched)
                        else remaining.map { id -> launch {
                            val job = if (reuse) prefetched[id] else null
                            val reply = if (job != null) job.await() ?: fail("STALE_RESULT")
                                else request(id, nextFrame.owner!!.token, nextFrame, guard = ::guard)
                            publish(id, reply)
                        } }.joinAll()
                    }
                    mutex.withLock {
                        requireCurrent(nextFrame); guard(); currentCoroutineContext().ensureActive()
                        mutableState.value = state.value.copy(busy = false)
                    }
                    // The caller's initialTask stays busy through the full first request, including secondary cards.
                    secondary.joinAll()
                    if (split) {
                        val complete = allLists.await()
                        mutex.withLock {
                            requireCurrent(nextFrame); guard(); currentCoroutineContext().ensureActive()
                            val (garage, verifiedIds) = mergeGarage(state.value, complete, pending = false)
                            val final = if (garage.selectedVehicleAccountId in verifiedIds) garage else
                                garage.copy(responses = emptyMap(), status = null, updatedAt = 0L)
                            commitLocked(final, verifiedIds)
                            verifiedRoutes = verifiedRoutes + verifiedIds
                            settingsRouteState.value = verifiedRoutes
                            rejectedWhileListing = null
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) { mutex.withLock {
                    if (serial == refreshSequence) {
                        rejectedWhileListing = null
                        mutableState.value = state.value.copy(busy = false, vehicleListRefreshing = false)
                    }
                } }
            }
        }
    }

    /** iOS lock-screen sampling only publishes live observations. Its ledger and surfaces observe StateFlow. */
    public suspend fun refreshBackground(): Long {
        currentCoroutineContext().ensureActive()
        val (frame, serial) = mutex.withLock {
            val s = state.value
            if (s.busy || s.vehicleListRefreshing || controlPending || authentication.isLocked || foregroundPolls.value > 0)
                fail("BACKGROUND_BUSY")
            val capture = frameLocked()
            if (capture.account == null) fail("NO_ACCOUNT")
            val vehicle = capture.vehicle ?: fail("NO_VEHICLE")
            val owner = capture.owner ?: fail("VEHICLE_OWNER_MISSING")
            if (vehicle.retained || vehicle.stale || owner.id !in verifiedRoutes) fail("VEHICLE_VERIFICATION_REQUIRED")
            if (!backgroundPoll.tryLock()) fail("BACKGROUND_BUSY")
            capture to refreshSequence
        }
        try {
            val owner = frame.owner!!
            fun guard() {
                requireCurrent(frame)
                if (serial != refreshSequence) fail("STALE_RESULT")
                if (owner.id !in verifiedRoutes) fail("AUTH_EXPIRED")
            }
            val started = platform.nowMillis()
            val replies = coroutineScope {
                listOf("vehicle_home", "battery_info").map { id -> async {
                    id to request(id, owner.token, frame, guard = ::guard)
                } }.awaitAll().toMap()
            }
            return mutex.withLock {
                currentCoroutineContext().ensureActive()
                guard()
                val before = state.value
                if (before.busy || before.vehicleListRefreshing || controlPending || authentication.isLocked)
                    fail("BACKGROUND_BUSY")
                val latest = platform.nowMillis() + 30_000L
                val accepted = replies.filter { (id, reply) ->
                    if (!reply.live || reply.receivedAt !in started..latest || reply.requestAt > reply.receivedAt ||
                        !freshObservation(reply, before.responses[id])) return@filter false
                    val data = reply.data as? JsonObject ?: return@filter false
                    val cell = (data["batteryInfoList"] as? JsonArray)?.firstOrNull() as? JsonObject
                    listOfNotNull(data, cell).any { source ->
                        vehicleChargeState(source) != null ||
                            source.number("bmssoc", "soc", "SOC")?.let { it in 0.0..100.0 } == true ||
                            source.number("voltage", "bmsVoltage", "batteryVoltage")?.let { it in 1.0..200.0 } == true ||
                            source.number("current")?.let { it in -500.0..500.0 } == true ||
                            source.number("power")?.let { it in -30_000.0..30_000.0 } == true ||
                            source.number("totalRideMile", "totalMileage", "mileage")?.let { it >= 0 } == true
                    }
                }
                val sampledAt = accepted.values.maxOfOrNull { it.receivedAt } ?: fail("READ_FAILED")
                val responses = before.responses + accepted
                val at = maxOf(before.updatedAt, sampledAt)
                mutableState.value = before.copy(responses = responses, updatedAt = at, status = status(responses, at))
                sampledAt
            }
        } finally {
            backgroundPoll.unlock()
        }
    }

    /** These updates change only transient replies, status and history. Only history goes to disk. */
    private suspend fun publishObservationLocked(next: AppState) {
        if (next.history != state.value.history) return commitLocked(next)
        currentCoroutineContext().ensureActive()
        mutableState.update { current -> if (current.mapVisible == next.mapVisible) next else next.copy(mapVisible = current.mapVisible) }
    }

    /** Foreground status polling never reloads the garage or replaces successful unrelated responses. */
    public suspend fun refreshForeground() {
        ensureLoaded()
        val (frame, serial) = mutex.withLock {
            val capture = frameLocked()
            if (backgroundPoll.isLocked || state.value.busy || state.value.vehicleListRefreshing ||
                capture.vehicle == null || capture.owner?.id !in verifiedRoutes) return
            foregroundPolls.update { it + 1 }
            capture to refreshSequence
        }
        fun guard() { requireCurrent(frame); if (serial != refreshSequence) fail("STALE_RESULT") }
        try {
            val started = platform.nowMillis()
            val replies = coroutineScope {
                listOf("vehicle_home", "battery_info", "tire_monitor", "ride_home").map { id -> async {
                    id to request(id, frame.owner!!.token, frame, guard = ::guard)
                } }.awaitAll().toMap()
            }
            mutex.withLock {
                guard(); currentCoroutineContext().ensureActive()
                if (state.value.busy || state.value.vehicleListRefreshing) return
                val before = state.value
                val core = listOf("vehicle_home", "battery_info")
                val successful = replies.filter { (id, reply) ->
                    reply.live && (id !in core || reply.data is JsonObject) && freshObservation(reply, before.responses[id])
                }
                if (successful.isEmpty()) return
                val responses = (before.responses + successful).toMutableMap()
                val home = successful["vehicle_home"]?.obj()
                val battery = successful["battery_info"]?.obj()
                val homeAt = successful["vehicle_home"]?.receivedAt?.takeIf { it > 0 }
                val batteryAt = successful["battery_info"]?.receivedAt?.takeIf { it > 0 }
                val at = maxOf(before.updatedAt, homeAt ?: 0L, batteryAt ?: 0L)
                val hasCore = home != null || battery != null
                if (hasCore) for (id in core) {
                    if (id in successful) continue
                    val reply = replies.getValue(id)
                    val previous = before.responses[id]
                    val attempt = if (!reply.live && reply.requestAt == 0L && reply.receivedAt == 0L)
                        reply.copy(requestAt = started, receivedAt = started) else reply
                    if (freshObservation(attempt, previous)) {
                        // Keep parking data and its original clock, but not as a live lock/SOC source.
                        responses[id] = (previous?.takeIf { it.ok && !it.auth } ?: reply).copy(retained = true, stale = true)
                    }
                }
                val nextStatus = if (hasCore) status(responses, at) else before.status
                publishObservationLocked(before.copy(responses = responses, status = nextStatus, updatedAt = at,
                    history = appendHistory(before, frame, home, battery, homeAt, batteryAt)))
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Failed background reads retain the last accepted values without UI state changes. */ }
        finally { foregroundPolls.update { it - 1 } }
    }

    /** Profile reads publish independently and never borrow another month or identity's responses. */
    public suspend fun refreshProfile(localMonth: String) {
        if (!Regex("[0-9]{4}-(0[1-9]|1[0-2])").matches(localMonth)) fail("MONTH_REQUIRED")
        ensureLoaded()
        val (frame, sequence) = mutex.withLock {
            val captured = frameLocked()
            if (captured.account == null) return
            captured to ++profileSequence
        }
        fun guard() { requireCurrent(frame); if (sequence != profileSequence) fail("STALE_RESULT") }
        val ids = buildList {
            addAll(listOf("user_info", "account_uid_like", "integral_total", "signin_count", "user_growth_level", "user_growth_equity", "user_growth_statistic", "user_growth_badge_list"))
            if (frame.vehicle != null && frame.owner != null) addAll(listOf("vehicle_home", "service_recharge", "analyse"))
        }
        coroutineScope {
            ids.map { id -> launch {
                val account = if (AppEndpoints.all.getValue(id).vehicle) frame.owner else frame.account
                val reply = request(id, account?.token ?: fail("NO_ACCOUNT"), frame, guard = ::guard,
                    queryOverride = if (id == "analyse") mapOf("month" to localMonth.replace('-', '.')) else emptyMap())
                val detail = if (id == "signin_count" && !reply.auth &&
                    profileSigninPayload(reply, account.userid)?.signinDays("count", "signCount") == null)
                    readProfileSignin(frame, account.token, localMonth, ::guard) else null
                mutex.withLock {
                    guard(); currentCoroutineContext().ensureActive()
                    val key = if (id == "analyse") "profile:analyse:" + localMonth else "profile:" + id
                    val before = state.value
                    val transientFailure = !reply.ok && !reply.auth && detail?.ok != true && detail?.auth != true
                    val accepted = if (transientFailure) before.responses[key]?.takeIf { it.ok } ?: reply else reply
                    var responses = before.responses + (key to accepted)
                    if (detail != null && (detail.ok || detail.auth) && detail.receivedAt >= (responses["profile:signin_info"]?.receivedAt ?: 0)) {
                        responses = responses + ("profile:signin_info" to detail)
                    }
                    mutableState.value = before.copy(responses = responses)
                }
            } }.joinAll()
        }
        // Publish a verified nickname only after every profile request has joined. Updating an
        // AppAccount changes the value compared by currentLocked; doing it per reply would make
        // sibling responses look stale. This final atomic commit still requires the captured
        // account object, account epoch and profile sequence to be current.
        mutex.withLock {
            guard(); currentCoroutineContext().ensureActive()
            val before = state.value
            val captured = frame.account ?: return@withLock
            val nickname = profileNicknameFromResponses(before)
                .filterNot { it.code < 32 || it.code == 127 }.trim().take(80)
            if (nickname.isBlank()) return@withLock
            val accounts = before.accounts.map { saved ->
                if (saved.id == captured.id && saved.userid == captured.userid && saved.token == captured.token &&
                    saved.confirmedName != nickname) saved.copy(confirmedName = nickname) else saved
            }
            if (accounts != before.accounts) {
                val responses = before.responses
                commitLocked(before.copy(accounts = accounts))
                // Durable snapshots intentionally omit transient replies; keep this refresh response cache live.
                mutableState.value = state.value.copy(responses = responses)
            }
        }
    }

    /** Loads one page only while its social sheet is open. Replies are scoped to both identity epochs. */
    public suspend fun refreshProfileSocial(kind: String, page: Int = 1, cursor: String = ""): AppReply {
        ensureLoaded()
        if (kind !in setOf("posts", "fans", "follows") || page !in 1..10000) fail("PROFILE_SOCIAL_REQUEST_INVALID")
        val endpointId = when (kind) {
            "posts" -> if (page == 1) "mine_article" else "mine_article_more"
            "fans" -> "mine_fans"
            else -> "mine_follows"
        }
        if ((kind == "posts" && ((page == 1 && cursor.isNotEmpty()) || (page > 1 && cursor.isBlank()))) ||
            (kind != "posts" && cursor.isNotEmpty()) || cursor.length > 256 || cursor.any { it.code < 32 || it.code == 127 }) {
            fail("PROFILE_SOCIAL_REQUEST_INVALID")
        }
        val params = when (kind) {
            "posts" -> if (page == 1) emptyMap() else mapOf("cursor" to cursor)
            else -> mapOf("page" to page.toString(), "pageSize" to PROFILE_SOCIAL_PAGE_SIZE.toString())
        }
        val (frame, sequence, token) = mutex.withLock {
            val captured = frameLocked()
            val account = captured.account ?: fail("NO_ACCOUNT")
            if (account.token.isBlank()) fail("NO_ACCOUNT")
            val serial = profileSocialSequences.value[kind] ?: 0L
            if (serial == Long.MAX_VALUE) fail("SEQUENCE_EXHAUSTED")
            val nextSerial = serial + 1
            profileSocialSequences.value = profileSocialSequences.value + (kind to nextSerial)
            Triple(captured, nextSerial, account.token)
        }
        fun guard() {
            requireCurrent(frame)
            if (sequence != profileSocialSequences.value[kind]) fail("STALE_RESULT")
        }
        val endpoint = AppFeatureEndpoints.byId[endpointId] ?: fail("ENDPOINT_UNKNOWN")
        if (endpoint.method != "GET" || endpoint.write || endpoint.vehicle) fail("PROFILE_SOCIAL_ENDPOINT_INVALID")
        val spec = mutex.withLock {
            guard()
            currentCoroutineContext().ensureActive()
            appFeatureRequestSpec(endpoint, params, null, state.value, platform.nowMillis())
        }
        val reply = executeCaptured(
            AppRequest(endpoint.id, spec.path, token, spec.query, endpoint.method, spec.body, endpoint.h5, guard = ::guard),
            frame, ::guard,
        )
        mutex.withLock {
            guard()
            currentCoroutineContext().ensureActive()
            val current = state.value
            val responses = profileSocialResponsesAfterReply(
                current.responses, frame.accountEpoch, frame.vehicleEpoch, kind, page, reply, frame.account?.userid.orEmpty(),
            )
            if (responses !== current.responses) mutableState.value = current.copy(responses = responses)
        }
        return reply
    }

    /** Sign-in calendar is fetched only while its sheet is open; the month and identity are bound to the request. */
    public suspend fun refreshProfileSignin(localMonth: String): AppReply {
        if (!Regex("[0-9]{4}-(0[1-9]|1[0-2])").matches(localMonth)) fail("MONTH_REQUIRED")
        ensureLoaded()
        val (frame, sequence, token) = mutex.withLock {
            val captured = frameLocked()
            val account = captured.account ?: fail("NO_ACCOUNT")
            if (account.token.isBlank()) fail("NO_ACCOUNT")
            Triple(captured, ++profileSigninSequence, account.token)
        }
        fun guard() {
            requireCurrent(frame)
            if (sequence != profileSigninSequence) fail("STALE_RESULT")
        }
        val reply = readProfileSignin(frame, token, localMonth, ::guard)
        mutex.withLock {
            guard(); currentCoroutineContext().ensureActive()
            if (!reply.ok || reply.auth) return@withLock
            val current = state.value
            mutableState.value = current.copy(responses = current.responses + ("profile:signin_info" to reply))
        }
        return reply
    }

    private suspend fun readProfileSignin(frame: Frame, token: String, localMonth: String, guard: () -> Unit): AppReply {
        val endpoint = AppFeatureEndpoints.byId["signin_info"] ?: fail("ENDPOINT_UNKNOWN")
        if (endpoint.method != "GET" || endpoint.write || endpoint.vehicle) fail("PROFILE_SIGNIN_ENDPOINT_INVALID")
        val spec = mutex.withLock {
            guard(); currentCoroutineContext().ensureActive()
            appFeatureRequestSpec(endpoint, mapOf("month" to localMonth), null, state.value, platform.nowMillis())
        }
        return executeCaptured(
            AppRequest(endpoint.id, spec.path, token, spec.query, endpoint.method, spec.body, endpoint.h5, guard = guard),
            frame, guard,
        )
    }

    internal fun parkingMapVisit(identity: AppFeatureIdentity, current: (ParkingMapVisit) -> Boolean): ParkingMapVisit =
        ParkingMapVisit(identity) { current(it) && featureIdentityCurrent(identity) }

    internal fun homeParkingVisit(identity: AppFeatureIdentity): ParkingMapVisit {
        val version = mapDisplayIntent.value.version
        return parkingMapVisit(identity) { state.value.mapVisible && version == mapDisplayIntent.value.version }
    }

    /** A visible parking page refreshes only its owner's position; failures keep the current point. */
    public suspend fun refreshParkingPosition(identity: AppFeatureIdentity, visit: ParkingMapVisit) {
        ensureLoaded()
        val (frame, sequence) = mutex.withLock {
            if (!visit.allows(identity)) return
            val captured = frameLocked()
            if (captured.vehicle == null || captured.owner == null) return
            captured to ++parkingSequence
        }
        fun guard() {
            requireCurrent(frame)
            if (sequence != parkingSequence || !visit.allows(identity)) fail("STALE_RESULT")
        }
        try {
            val reply = request("vehicle_home", frame.owner!!.token, frame, guard = ::guard)
            if (!reply.ok || reply.auth || reply.data !is JsonObject) return
            mutex.withLock {
                guard(); currentCoroutineContext().ensureActive()
                val previous = state.value
                val existing = previous.responses["vehicle_home"]
                if (!freshObservation(reply, existing)) return
                val at = reply.receivedAt.takeIf { it > 0 } ?: platform.nowMillis()
                val updatedAt = maxOf(previous.updatedAt, at)
                val responses = previous.responses + ("vehicle_home" to reply)
                val next = previous.copy(responses = responses,
                    status = status(responses, updatedAt), updatedAt = updatedAt,
                    history = appendHistory(previous, frame, reply.obj(), null, at, null))
                publishObservationLocked(next)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* A silent refresh never replaces a verified point or creates an error banner. */ }
    }

    /** The Home host supplies its local date; only the months intersecting those seven days are read. */
    public suspend fun refreshHomeRideMonths(today: String) {
        val months = homeRideRequiredMonths(today)
        if (months.isEmpty()) return
        ensureLoaded()
        val (frame, serial, rideSerial) = mutex.withLock {
            val frame = frameLocked()
            if (frame.vehicle == null || frame.owner?.id !in verifiedRoutes) return
            val now = platform.nowMillis()
            if (months.all { month -> state.value.responses[homeRideMonthResponseKey(month)]?.let {
                it.ok && !it.auth && it.receivedAt > 0 && now - it.receivedAt in 0 until 300_000L
            } == true }) return
            Triple(frame, refreshSequence, ++homeRideSequence)
        }
        fun guard() { if (serial != refreshSequence || rideSerial != homeRideSequence) fail("STALE_RESULT") }
        coroutineScope { months.map { month -> async {
            val key = homeRideMonthResponseKey(month)
            val reply = request("ride_month", frame.owner?.token ?: fail("NO_ACCOUNT"), frame,
                guard = ::guard, queryOverride = mapOf("month" to month.replace('-', '.')))
            mutex.withLock {
                requireCurrent(frame); guard(); currentCoroutineContext().ensureActive()
                mutableState.value = state.value.copy(responses = state.value.responses
                    .filterKeys { !it.startsWith("ride_month:") || it.removePrefix("ride_month:") in months } + (key to reply))
            }
        } }.awaitAll() }
    }

    private suspend fun captureMediaFrame(isCurrent: (() -> Boolean)?): Frame = mutex.withLock {
        if (isCurrent != null && !isCurrent()) fail("STALE_RESULT")
        val f=frameLocked()
        if (f.account==null) fail("NO_ACCOUNT")
        if (f.vehicle==null) fail("NO_VEHICLE")
        if (f.owner==null) fail("VEHICLE_OWNER_MISSING")
        f
    }

    /** Load custom audio using the selected owner account and discard late identity results. */
    public suspend fun loadCustomAudio(
        settingFlag: String = "1", vehicleAction: String = "", isCurrent: (() -> Boolean)? = null,
    ): AppReply {
        ensureLoaded()
        if (settingFlag.length > 32 || vehicleAction.length > 128 ||
            settingFlag.any { it.code < 32 } || vehicleAction.any { it.code < 32 }) fail("MEDIA_QUERY_INVALID")
        val f=captureMediaFrame(isCurrent)
        return operation(f) {
            fun guard() {
                requireCurrent(f)
                if (isCurrent != null && !isCurrent()) fail("STALE_RESULT")
            }
            val reply=request("custom_audio_list",f.owner!!.token,f,guard=::guard,
                queryOverride=mapOf("settingFlag" to settingFlag,"vehicleAction" to vehicleAction))
            mutex.withLock {
                guard()
                mutableState.value=state.value.copy(responses=state.value.responses+("custom_audio_list" to reply))
            }
            reply
        }
    }

    /** Delete one custom audio item and publish success only after a fresh list confirms its absence. */
    public suspend fun deleteCustomAudio(audioId: String, isCurrent: (() -> Boolean)? = null): AppReply {
        ensureLoaded()
        if (!Regex("[0-9]{1,30}").matches(audioId) || audioId.all { it=='0' }) fail("MEDIA_AUDIO_ID_INVALID")
        val f=captureMediaFrame(isCurrent)
        return operation(f) {
            fun guard() {
                requireCurrent(f)
                if (isCurrent != null && !isCurrent()) fail("STALE_RESULT")
            }
            val deleted=request("custom_audio_delete",f.owner!!.token,f,
                body=buildJsonObject {
                    put("vinNo",f.vehicle!!.vin); put("audioId",audioId); put("cacheAudioId","")
                },guard=::guard)
            if (!deleted.ok) {
                mutex.withLock { guard(); mutableState.value=state.value.copy(responses=state.value.responses+("custom_audio_delete" to deleted)) }
                return@operation deleted
            }
            val listed=request("custom_audio_list",f.owner!!.token,f,guard=::guard)
            val present=customAudioContains(listed.data,audioId)
            mutex.withLock {
                guard()
                mutableState.value=state.value.copy(responses=state.value.responses+
                    ("custom_audio_list" to listed)+("custom_audio_delete" to deleted))
            }
            if (!listed.ok || present != false) AppReply(ok=false,code="DELETE_UNVERIFIED",data=listed.data,
                http=listed.http,auth=listed.auth,requestAt=deleted.requestAt,receivedAt=listed.receivedAt)
            else deleted
        }
    }

    /** An explicit click verifies only the selected owner's membership if this session has no proof yet. */
    public suspend fun prepareControlForUser(action: String): AppControlTicket {
        ensureLoaded()
        if (action !in setOf("horn", "seat", "loud", "lock", "unlock")) fail("UNSUPPORTED_ACTION")
        val frame = mutex.withLock {
            val captured = frameLocked()
            if (captured.vehicle == null) fail("NO_VEHICLE")
            val owner = captured.owner ?: fail("VEHICLE_OWNER_MISSING")
            if (owner.id in verifiedRoutes) null else captured
        }
        if (frame != null) {
            val owner = frame.owner ?: fail("VEHICLE_OWNER_MISSING")
            val reply = request("vehicle_list", owner.token, frame)
            mutex.withLock {
                requireCurrent(frame); currentCoroutineContext().ensureActive()
                if (!reply.ok || reply.auth || reply.data !is JsonArray) fail(if (reply.auth) "AUTH_EXPIRED" else "VEHICLE_VERIFICATION_REQUIRED")
                val members = parseVehicles(reply.data, owner.id)
                if (members.none { it.ownerAccountId == owner.id && it.vin == frame.vehicle?.vin }) fail("VEHICLE_VERIFICATION_REQUIRED")
                val current = state.value
                commitLocked(current.copy(vehicles = current.vehicles.filterNot { it.ownerAccountId == owner.id } + members), setOf(owner.id))
                verifiedRoutes += owner.id
                settingsRouteState.value = verifiedRoutes.toSet()
            }
        }
        return prepareControl(action)
    }

    /** Only known command bodies below are supported; no general arbitrary write API exists.
     * Preparation is local and user-visible; a denied click must not clear another operation's
     * loading/busy flags the way a failed network operation may. */
    internal fun verifiedControlRoute(vehicle: AppVehicle): Boolean =
        vehicle.ownerAccountId in verifiedRoutes && !vehicle.retained && !vehicle.stale && !state.value.vehicleListRefreshing

    public suspend fun prepareControl(action: String, fromWidget: Boolean = false): AppControlTicket {
        ensureLoaded()
        if (action !in setOf("horn","seat","loud","lock","unlock")) fail("UNSUPPORTED_ACTION")
        return mutex.withLock {
            val f=frameLocked(); val vehicle=f.vehicle ?: fail("NO_VEHICLE")
            val owner=f.owner ?: fail("VEHICLE_OWNER_MISSING")
            if (owner.id !in verifiedRoutes) fail("VEHICLE_VERIFICATION_REQUIRED")
            if (controlPending) fail("CONTROL_PENDING")
            if (fromWidget && (!verifiedControlRoute(vehicle) || controls.values.any { it.first.expiresAt > platform.nowMillis() }))
                fail("CONTROL_PENDING")
            val ticket=AppControlTicket(newId(),action,owner.id,vehicle.vin,f.accountEpoch,f.vehicleEpoch,platform.nowMillis()+30_000)
            controls.clear(); controls[ticket.id]=ticket to f
            mutableState.value=state.value.copy(control=AppControlResult(action,"PREPARED"),error="")
            ticket
        }
    }

    internal suspend fun cancelControlReview(ticketId: String) {
        mutex.withLock { controls.remove(ticketId) }
    }

    public suspend fun confirmControl(ticketId: String): AppControlResult {
        ensureLoaded()
        val captured=mutex.withLock {
            val pair=controls.remove(ticketId) ?: fail("CONFIRMATION_REQUIRED")
            requireCurrent(pair.second)
            if (platform.nowMillis()>=pair.first.expiresAt) fail("CONFIRMATION_EXPIRED")
            if (controlPending) fail("CONTROL_PENDING")
            if (pair.first.ownerAccountId !in verifiedRoutes) fail("VEHICLE_VERIFICATION_REQUIRED")
            controlPending=true
            pair
        }
        val ticket=captured.first; val f=captured.second
        var sent=false; var accepted=false
        suspend fun publish(result: AppControlResult) { mutex.withLock { if (currentLocked(f)) mutableState.value=state.value.copy(control=result,error=result.error) } }
        try {
            return withTimeout(25_000) {
                val owner=f.owner ?: fail("VEHICLE_OWNER_MISSING")
                val vin=f.vehicle?.vin ?: fail("NO_VEHICLE")
                mutex.withLock { requireCurrent(f); currentCoroutineContext().ensureActive() }
                fun dispatched() {
                    sent=true
                    if (currentLocked(f)) mutableState.value=state.value.copy(control=AppControlResult(ticket.action,"SENDING",sent=true))
                }
                suspend fun send(id: String, body: JsonObject? = null): AppReply =
                    request(id,owner.token,f,body,onDispatch=::dispatched)
                val reply=when (ticket.action) {
                    "horn" -> {
                        val point=buildJsonObject {
                            put("eventId",11631)
                            put("param",buildJsonObject { put("vinNo",vin); put("functionCode","LOUDLY_SEARCH_CAR"); put("type","LOW") }.toString())
                            put("uuid",""); put("zeehoParamTypeBO",JsonNull)
                        }
                        val first=send("car_cmd",point)
                        if (!first.ok) first else send("car_horn")
                    }
                    "lock", "unlock" -> {
                        val flag = if (ticket.action == "unlock") 1 else 0
                        // Crypto is fallible and must finish before even the preliminary command can leave.
                        val secret = platform.encryptUnlockSecret(vin, flag).takeIf { it.isNotBlank() } ?: fail("UNLOCK_ENCRYPTION")
                        mutex.withLock { requireCurrent(f); currentCoroutineContext().ensureActive() }
                        val point = buildJsonObject {
                            put("eventId", 11631)
                            put("param", buildJsonObject {
                                put("vinNo", vin)
                                put("functionCode", "ON_AND_OFF")
                                put("type", if (flag == 1) "ON" else "OFF")
                            }.toString())
                            put("uuid", "")
                            put("zeehoParamTypeBO", JsonNull)
                        }
                        val first = send("car_cmd", point)
                        if (!first.ok) first else send("net_unlock", buildJsonObject {
                            put("secret", secret)
                            put("vinNo", vin)
                            put("lockFlag", flag)
                        })
                    }
                    "seat" -> send("set_property2",buildJsonObject {
                        put("commond","28"); put("commondParam","1"); put("relatedFunctions",JsonNull); put("vcu",vin); put("version","v2")
                    })
                    "loud" -> send("car_ctrl_v2",buildJsonObject { put("param","4"); put("vin",vin) })
                    else -> fail("UNSUPPORTED_ACTION")
                }
                accepted=reply.ok
                publish(AppControlResult(ticket.action,"READING_BACK",sent=true,accepted=accepted))
                val readId=when (ticket.action) {
                    "seat" -> "vehicle_set_info"
                    "lock", "unlock" -> "vcu_lock_status"
                    else -> "vehicle_home"
                }
                val readback=request(readId,owner.token,f)
                val unknown=(!reply.ok && reply.http==0) || !readback.ok
                val result=AppControlResult(ticket.action,if (unknown) "OUTCOME_UNKNOWN" else if (accepted) "ACKNOWLEDGED" else "FAILED",
                    sent=true,accepted=accepted,readback=readback,error=when { unknown -> "CONTROL_OUTCOME_UNKNOWN"; !accepted -> reply.code.ifEmpty { "CONTROL_REJECTED" }; else -> "" })
                mutex.withLock {
                    requireCurrent(f)
                    mutableState.value=state.value.copy(control=result,error=result.error,responses=state.value.responses+(readId to readback))
                }
                result
            }
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            val result=AppControlResult(ticket.action,if (sent) "OUTCOME_UNKNOWN" else "FAILED",sent,accepted,
                error=if (sent) "CONTROL_OUTCOME_UNKNOWN" else "REQUEST_TIMEOUT")
            publish(result); return result
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { publish(AppControlResult(ticket.action,if (sent) "OUTCOME_UNKNOWN" else "FAILED",sent,accepted,error=if (sent) "CONTROL_OUTCOME_UNKNOWN" else "CANCELLED")) }
            throw cancelled
        } catch (failure: Exception) {
            val result=AppControlResult(ticket.action,if (sent) "OUTCOME_UNKNOWN" else "FAILED",sent,accepted,
                error=if (sent) "CONTROL_OUTCOME_UNKNOWN" else (failure as? AppFailure)?.code ?: "CONTROL_FAILED")
            publish(result); return result
        } finally { withContext(NonCancellable) { mutex.withLock { controlPending=false } } }
    }

    private suspend fun request(
        id: String, token: String, f: Frame, body: JsonObject? = null,
        guard: () -> Unit = {}, queryOverride: Map<String, String> = emptyMap(), onDispatch: () -> Unit = {},
    ): AppReply {
        currentCoroutineContext().ensureActive()
        val endpoint=AppEndpoints.all[id] ?: fail("ENDPOINT_UNKNOWN")
        mutex.withLock { requireCurrent(f); guard(); currentCoroutineContext().ensureActive() }
        val path=endpoint.path.replace("{vin}",f.vehicle?.vin.orEmpty()).replace("{uid}",encodePath(f.account?.userid.orEmpty()))
            .replace("{userId}",encodePath(f.account?.userid.orEmpty()))
        val query=when (id) {
            "ride_home", "ota_records", "service_recharge" -> mapOf("vinNo" to (f.vehicle?.vin ?: fail("NO_VEHICLE")))
            "tire_monitor" -> mapOf("sensorType" to "EXTERNAL", "vinNo" to (f.vehicle?.vin ?: fail("NO_VEHICLE")))
            "ride_month", "analyse" -> mapOf("vinNo" to (f.vehicle?.vin ?: fail("NO_VEHICLE")),
                "month" to (queryOverride["month"] ?: fail("MONTH_REQUIRED")))
            "vehicle_set_items" -> mapOf("homepageInvoke" to "1", "vinNo" to (f.vehicle?.vin ?: fail("NO_VEHICLE")))
            "custom_audio_list" -> mapOf("vinNo" to (f.vehicle?.vin ?: fail("NO_VEHICLE")),
                "settingFlag" to queryOverride["settingFlag"].orEmpty().ifEmpty { "1" },
                "vehicleAction" to queryOverride["vehicleAction"].orEmpty())
            "charge_power_options" -> mapOf("flag" to "0", "vinNo" to (f.vehicle?.vin ?: fail("NO_VEHICLE")))
            "user_growth_statistic", "user_growth_badge_list", "user_growth_task_catalog" ->
                mapOf("userId" to (f.account?.userid ?: fail("NO_ACCOUNT")))
            "user_growth_tasks" -> mapOf(
                "page" to queryOverride["page"].orEmpty().ifEmpty { "1" },
                "pageSize" to queryOverride["pageSize"].orEmpty().ifEmpty { "20" },
                "userId" to (f.account?.userid ?: fail("NO_ACCOUNT")))
            "user_growth_badge_detail" -> mapOf(
                "badgeId" to (queryOverride["badgeId"] ?: fail("FEATURE_PARAM_REQUIRED")),
                "userId" to (f.account?.userid ?: fail("NO_ACCOUNT")))
            else -> emptyMap()
        }
        fun currentGuard() { requireCurrent(f); guard() }
        return executeCaptured(AppRequest(id,path,token,query,endpoint.method,body,endpoint.h5,guard=::currentGuard),f,::currentGuard,onDispatch)
    }

    /** An older request cannot replace a newer accepted observation just because its batch completed later. */
    private fun freshObservation(incoming: AppReply, current: AppReply?): Boolean {
        if (current == null || !current.ok || current.auth) return true
        if (incoming.requestAt > 0 && current.requestAt > 0 && incoming.requestAt != current.requestAt)
            return incoming.requestAt > current.requestAt
        return current.receivedAt <= 0 || incoming.receivedAt >= current.receivedAt
    }

    // Under mutex, record rejections before releasing the response to any caller. A concurrent
    // vehicle list must not reauthorize that same credential in the same refresh round.
    private var rejectedWhileListing: MutableSet<String>? = null

    private fun recordPublication(timing: StartupTiming, id: String, next: AppState) {
        if (next.responses[id]?.live != true) return
        when (id) {
            "vehicle_home" -> timing.mark(StartupTiming.Stage.HOME_PUBLISHED)
            "battery_info" -> timing.mark(StartupTiming.Stage.BATTERY_PUBLISHED)
        }
    }

    private suspend fun executeCaptured(request: AppRequest, f: Frame, guard: () -> Unit = {}, onDispatch: () -> Unit = {}): AppReply {
        currentCoroutineContext().ensureActive()
        mutex.withLock { requireCurrent(f); guard(); currentCoroutineContext().ensureActive(); onDispatch() }
        guard()
        val token=request.token
        val timing = currentCoroutineContext()[StartupTiming]
        if (timing != null) when (request.endpointId) {
            "vehicle_list" -> timing.mark(StartupTiming.Stage.LIST_START)
            "vehicle_home" -> timing.mark(StartupTiming.Stage.HOME_START)
            "battery_info" -> timing.mark(StartupTiming.Stage.BATTERY_START)
        }
        val result=try { transport.execute(request) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: AppFailure) { throw failure }
            catch (_: Exception) { AppReply(code="NETWORK",receivedAt=platform.nowMillis()) }
        if (timing != null) when (request.endpointId) {
            "vehicle_list" -> {
                timing.mark(StartupTiming.Stage.LIST_END)
                if (f.owner?.token == token) timing.mark(StartupTiming.Stage.OWNER_LIST_END)
            }
            "vehicle_home" -> timing.mark(StartupTiming.Stage.HOME_END)
            "battery_info" -> timing.mark(StartupTiming.Stage.BATTERY_END)
        }
        currentCoroutineContext().ensureActive()
        if (result.auth) {
            // Auth rejection mutates shared routing state and must be serialized with commits.
            mutex.withLock {
                requireCurrent(f); guard(); currentCoroutineContext().ensureActive()
                val rejected=state.value.accounts.filter { it.token==token }.map { it.id }.toSet()
                rejectedWhileListing?.addAll(rejected)
                if (rejected.isNotEmpty()) {
                    val current = state.value
                    mutableState.value = current.copy(accountFailures = current.accountFailures +
                        rejected.associateWith { AccountFailure.AuthExpired })
                }
                verifiedRoutes -= rejected
                settingsRouteState.value=settingsRouteState.value-rejected
                controls.entries.removeAll { it.value.first.ownerAccountId in rejected }
                if (rejected.isNotEmpty() && store is RetainedAccountSecureAppStore) withContext(NonCancellable) {
                    try { store.revokeVerifiedAccounts(rejected) } catch (_: Exception) { fail("AUTH_REVOCATION_FAILED") }
                }
            }
        } else {
            // A normal reply only needs the immutable frame and refresh serial. Keeping this check
            // lock-free lets completed responses finish while a long durable write holds the mutex;
            // callers still revalidate under the mutex before publishing or changing state.
            requireCurrent(f); guard(); currentCoroutineContext().ensureActive()
        }
        return result
    }

    /** Shared settings owns its page coroutine; creating a port only projects local state. */
    public fun vehicleSettingsPort(scope: CoroutineScope, onOpen: (String) -> Unit): VehicleSettingsPort {
        val repository=this
        return object : VehicleSettingsPort {
            private var platformSession: io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSession? = null
            private var platformJob: Job? = null
            private val platformReadback = MutableStateFlow(io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSnapshot())
            private var displayPlatformReadback = io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSnapshot()
            private var displayPlatformModel = ""
            override val state: StateFlow<VehicleSettingsState> = combine(repository.state, settingsRouteState, platformReadback) { current, routes, readback ->
                val base = settingsState(current, routes)
                val live = readback.currentFor(base.identity)
                base.copy(platform = live, local = if (live.localPreferencesSupported)
                    live.local + ("capability.localPreferences" to "supported") else base.local)
            }.stateIn(scope, SharingStarted.Eagerly, settingsState(repository.state.value, settingsRouteState.value))

            // Owner-scoped: the same VIN may also be a shared membership of another account.
            private fun diskCacheKey(identity: VehicleSettingsIdentity, model: String): String =
                "vs_" + identity.ownerId + "_" + identity.vin + "_" + model

            private fun loadDiskCache(identity: VehicleSettingsIdentity, model: String): VehicleSettingsRead? {
                val disk = store as? VehicleSettingsDiskCache ?: return null
                val raw = disk.readVehicleSettingsCache(diskCacheKey(identity, model)) ?: return null
                return runCatching {
                    val obj = Json.parseToJsonElement(raw).jsonObject
                    val items = obj["items"] as? JsonArray ?: return null
                    val info = obj["info"] as? JsonObject ?: return null
                    val powers = obj["powers"]
                    val home = obj["home"] as? JsonObject
                    VehicleSettingsRead(
                        items = VehicleSettingsReply(ok = true, data = items),
                        info = VehicleSettingsReply(ok = true, data = info),
                        powers = VehicleSettingsReply(ok = powers != null, data = powers),
                        home = VehicleSettingsReply(ok = home != null, data = home),
                    )
                }.getOrNull()
            }

            private fun saveDiskCache(identity: VehicleSettingsIdentity, model: String, read: VehicleSettingsRead) {
                val disk = store as? VehicleSettingsDiskCache ?: return
                val items = read.items.data as? JsonArray ?: return
                val info = read.info.data as? JsonObject ?: return
                runCatching {
                    val payload = buildJsonObject {
                        put("items", items)
                        put("info", info)
                        read.powers.data?.let { put("powers", it) }
                        (read.home.data as? JsonObject)?.let { put("home", it) }
                    }.toString()
                    disk.writeVehicleSettingsCache(diskCacheKey(identity, model), payload)
                }
            }

            override fun cachedRead(identity: VehicleSettingsIdentity): VehicleSettingsRead? {
                val current = repository.state.value
                if (!current.accountsLoaded || current.vehicle == null || settingsIdentity(current) != identity) return null
                val model = appVehicleSettingsModel(current)
                val cached = settingsReadCache.value
                if (cached != null && cached.identity == identity && cached.model == model) return cached.read
                // Hydrate persisted structure on cold start with capturedAt=0 so first frame is complete
                // while background read() still refreshes live values silently.
                val restored = loadDiskCache(identity, model) ?: return null
                settingsReadCache.value = SettingsReadCache(identity, model, 0L, restored)
                return restored
            }

            override suspend fun read(identity: VehicleSettingsIdentity, force: Boolean): VehicleSettingsRead = settingsReadMutex.withLock {
                currentCoroutineContext().ensureActive()
                val current = repository.state.value
                if (!current.accountsLoaded || current.vehicle == null || settingsIdentity(current) != identity) fail("STALE_RESULT")
                val model = appVehicleSettingsModel(current)
                val cached = settingsReadCache.value
                val now = platform.nowMillis()
                if (!force && cached != null && cached.identity == identity && cached.model == model &&
                    cached.capturedAt > 0L && now >= cached.capturedAt && now - cached.capturedAt < 300_000L) return@withLock cached.read
                val read = CouiVehicleSettingsLoader.load { action, values ->
                    call(action, identity, null, values, isCurrent = { settingsIdentity(repository.state.value) == identity })
                }
                currentCoroutineContext().ensureActive()
                mutex.withLock {
                    if (settingsIdentity(repository.state.value) != identity || appVehicleSettingsModel(repository.state.value) != model) fail("STALE_RESULT")
                    if (read.items.ok && !read.items.auth && read.items.data is JsonArray &&
                        read.info.ok && !read.info.auth && read.info.data is JsonObject) {
                        settingsReadCache.value = SettingsReadCache(identity, model, platform.nowMillis(), read)
                        saveDiskCache(identity, model, read)
                    }
                }
                read
            }

            override fun cachedPlatformReadback(identity: VehicleSettingsIdentity): io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSnapshot {
                val current = repository.state.value
                return if (settingsIdentity(current) == identity && displayPlatformModel == appVehicleSettingsModel(current))
                    displayPlatformReadback.currentFor(identity) else io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSnapshot(identity = identity)
            }

            override fun cachePlatformReadback(snapshot: io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSnapshot) {
                val current = repository.state.value
                if (snapshot.identity == settingsIdentity(current)) {
                    displayPlatformReadback = snapshot
                    displayPlatformModel = appVehicleSettingsModel(current)
                    platformReadback.value = snapshot
                }
            }

            override fun attachPlatform(session: io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSession) {
                if (session.identity != settingsIdentity(repository.state.value)) return
                platformJob?.cancel()
                platformSession = session
                val first = session.state.value.currentFor(session.identity)
                if (first.localPreferencesSupported) cachePlatformReadback(first)
                else platformReadback.value = cachedPlatformReadback(session.identity)
                platformJob = scope.launch {
                    session.state.collect { readback ->
                        if (platformSession === session && settingsIdentity(repository.state.value) == session.identity &&
                            (readback.localPreferencesSupported || readback.tires != null || readback.tireResult != null || readback.meterBattery != null))
                            cachePlatformReadback(readback.currentFor(session.identity))
                    }
                }
            }

            override fun detachPlatform(session: io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSession) {
                if (platformSession !== session) return
                platformJob?.cancel(); platformJob = null; platformSession = null
                // Display cache survives, but a detached session has no active platform capability.
                platformReadback.value = io.github.lswlc33.zeehocoui.platform.VehicleSettingsPlatformSnapshot()
            }

            override suspend fun captureReceipt(identity: VehicleSettingsIdentity): VehicleSettingsReceipt? {
                currentCoroutineContext().ensureActive()
                return mutex.withLock {
                    if (!settingsWritable(identity)) return@withLock null
                    val now=platform.nowMillis()
                    SettingsReceipt(repository, frameLocked(), identity, now, now+30_000)
                }
            }

            override fun validReceipt(identity: VehicleSettingsIdentity, receipt: VehicleSettingsReceipt): Boolean =
                validSettingsReceipt(identity, receipt)

            override suspend fun call(
                action: String, identity: VehicleSettingsIdentity, receipt: VehicleSettingsReceipt?,
                values: Map<String, String>, body: JsonObject?, isCurrent: () -> Boolean,
            ): VehicleSettingsReply {
                currentCoroutineContext().ensureActive()
                val endpoint=AppEndpoints.all[action] ?: fail("ENDPOINT_UNKNOWN")
                val write=endpoint.method!="GET"
                if (!endpoint.vehicle || (write && body==null)) fail("UNSUPPORTED_SETTING_ACTION")
                if (!write && action !in setOf("vehicle_set_items", "vehicle_set_info", "vehicle_home", "charge_power_options"))
                    fail("UNSUPPORTED_SETTING_ACTION")
                val allowed=if (action=="charge_power_options") mapOf("flag" to "0") else emptyMap()
                if (values.any { (key,value) -> allowed[key]!=value } || !write && body!=null) fail("SETTING_REQUEST_INVALID")
                val captured=mutex.withLock {
                    if (!isCurrent() || settingsIdentity(repository.state.value)!=identity) fail("STALE_RESULT")
                    val f=frameLocked()
                    if (!repository.state.value.accountsLoaded || f.account==null) fail("NO_ACCOUNT")
                    if (f.vehicle==null) fail("NO_VEHICLE")
                    if (f.owner==null) fail("VEHICLE_OWNER_MISSING")
                    if (write && (receipt==null || !validSettingsReceipt(identity,receipt))) fail("CONFIRMATION_REQUIRED")
                    f
                }
                val safeBody=if (write) mutex.withLock {
                    requireCurrent(captured)
                    AppVehicleSettingsBody.validate(action,body,captured.vehicle!!.vin,repository.state.value)
                } else null
                fun guard() {
                    requireCurrent(captured)
                    if (!isCurrent() || settingsIdentity(repository.state.value)!=identity) fail("STALE_RESULT")
                    if (receipt!=null && !validSettingsReceipt(identity,receipt)) fail("CONFIRMATION_EXPIRED")
                    if (write && !settingsWritable(identity)) fail("VEHICLE_VERIFICATION_REQUIRED")
                }
                val reply=request(action,captured.owner!!.token,captured,safeBody,::guard)
                currentCoroutineContext().ensureActive()
                mutex.withLock {
                    requireCurrent(captured)
                    if (!isCurrent() || settingsIdentity(repository.state.value)!=identity) fail("STALE_RESULT")
                    if (!reply.auth) guard()
                    // Publish only fresh reads. A write acknowledgement is never a fabricated readback.
                    if (write && reply.ok) settingsReadCache.value = null
                    if (!write) {
                        val before = repository.state.value
                        val accepted = if (!reply.ok && !reply.auth) before.responses[action]?.takeIf { it.ok } ?: reply else reply
                        mutableState.value = before.copy(responses = before.responses + (action to accepted))
                    }
                }
                return VehicleSettingsReply(reply.ok,reply.data,reply.code,reply.auth)
            }

            override fun open(destination: String, focus: String?) {
                val now=repository.state.value
                if (!now.accountsLoaded || now.account==null || now.vehicle==null) return
                val known=CouiVehicleSettingCatalog.entries.any { it.destination==destination } ||
                    CouiVehicleSettingCatalog.entries.any { it.actionRef.destination==destination }
                if (known) onOpen(destination + focus?.takeIf { it.isNotBlank() }?.let { "?focus=$it" }.orEmpty())
            }

            override suspend fun setLocal(
                key: String, value: String, identity: VehicleSettingsIdentity, receipt: VehicleSettingsReceipt,
            ): Boolean {
                currentCoroutineContext().ensureActive()
                val session = platformSession ?: return false
                val registered = CouiVehicleSettingCatalog.entries.any {
                    it.kind == VehicleEntryKind.LocalSetting && it.actionRef.localKey == key
                }
                fun current() = platformSession === session && session.identity == identity &&
                    validSettingsReceipt(identity, receipt)
                if (!registered || !current()) return false
                val saved = session.setLocal(key, value, ::current)
                currentCoroutineContext().ensureActive()
                if (!current()) return false
                // The adapter publishes only the durable preference readback, never the requested value.
                val readback = session.state.value.currentFor(identity)
                platformReadback.value = readback
                return saved && readback.localPreferencesSupported && readback.local[key] == value
            }
        }
    }

    private fun settingsIdentity(s: AppState): VehicleSettingsIdentity {
        val owner=s.accounts.firstOrNull { it.id==s.vehicle?.ownerAccountId }
        // Revisions are opaque epoch labels, never token/userid hashes or credentials.
        return VehicleSettingsIdentity(s.account?.id.orEmpty(),owner?.id.orEmpty(),s.vehicle?.vin.orEmpty(),
            s.accountEpoch,s.vehicleEpoch,
            if (s.account==null) "" else "account:"+s.accountEpoch,
            if (owner==null) "" else "owner:"+s.accountEpoch+":"+s.vehicleEpoch)
    }

    private fun settingsState(s: AppState, routes: Set<String>): VehicleSettingsState {
        val vehicle=s.vehicle
        val verified=vehicle!=null && vehicle.ownerAccountId in routes
        val preview=s.accountsLoaded && s.accounts.isEmpty()
        return VehicleSettingsState(identity=settingsIdentity(s),
            model=if (verified) appVehicleSettingsModel(s) else "",
            shared=vehicle?.shared==true, accountsLoaded=s.accountsLoaded, preview=preview,
            noVehicleConfirmed=preview,
            battery=s.responses["battery_info"]?.takeIf { it.ok }?.data as? JsonObject,
            local=mapOf("capability.localPreferences" to "unsupported"))
    }

    private fun settingsWritable(identity: VehicleSettingsIdentity): Boolean {
        val s=state.value
        return s.accountsLoaded && !s.vehicleListRefreshing && s.account!=null && s.vehicle!=null &&
            s.vehicle!!.ownerAccountId in settingsRouteState.value && settingsIdentity(s)==identity
    }

    private fun validSettingsReceipt(identity: VehicleSettingsIdentity, receipt: VehicleSettingsReceipt): Boolean {
        val captured=receipt as? SettingsReceipt ?: return false
        val now=platform.nowMillis()
        return captured.repository===this && captured.identity==identity && now>=captured.capturedAt &&
            now<captured.expiresAt && currentLocked(captured.frame) && settingsWritable(identity)
    }

    private fun customAudioContains(data: JsonElement?, target: String): Boolean? {
        val rows=data as? JsonArray ?: (data as? JsonObject)?.let { it["audioList"] as? JsonArray ?: it["list"] as? JsonArray } ?: return null
        for (element in rows) {
            val row=element as? JsonObject ?: return null
            val id=row.text("id").ifEmpty { row.text("audioId") }
            if (id==target) return true
        }
        return false
    }

    private fun parseVehicles(array: JsonArray, owner: String): List<AppVehicle> {
        if (array.size>200) fail("VEHICLE_LIMIT")
        val seen=mutableSetOf<String>()
        return array.mapNotNull { element ->
            val row=element as? JsonObject ?: fail("VEHICLE_FIELDS")
            val vin=row.text("vinNo").trim()
            if (!AppSnapshotCodec.validVin(vin)) fail("VEHICLE_FIELDS")
            if (!seen.add(vin)) null else AppVehicle(vin,row.text("vehicleName"),owner,row,retained=false,stale=false)
        }
    }
    private fun status(responses: Map<String, AppReply>, at: Long): AppVehicleStatus {
        val home = responses["vehicle_home"]?.takeIf { it.live }
        val battery = responses["battery_info"]?.takeIf { it.live }
        return status(home?.obj(), battery?.obj(), at, (battery?.receivedAt ?: 0L) > (home?.receivedAt ?: 0L))
    }

    // Equal-time history samples retain dashboard precedence; newer valid SOC wins across sources.
    private fun status(home: JsonObject?, battery: JsonObject?, at: Long, batteryFirst: Boolean = false): AppVehicleStatus {
        val homeSoc = home?.number("bmssoc")?.takeIf { it in 0.0..100.0 }
        val pack = (battery?.get("batteryInfoList") as? JsonArray)?.firstOrNull() as? JsonObject
        val batterySoc = listOfNotNull(battery?.number("bmssoc"), battery?.number("soc"), pack?.number("soc"))
            .firstOrNull { it in 0.0..100.0 }
        return AppVehicleStatus(at,
            soc = if (batteryFirst) batterySoc ?: homeSoc else homeSoc ?: batterySoc,
            voltage=listOfNotNull(battery?.number("voltage","bmsVoltage"),
                home?.number("voltage","bmsVoltage"), battery?.let { batteryNumber(it,"voltage") }).firstOrNull { it > 0.0 && it <= 300.0 },
            temperatureC=listOfNotNull(battery?.let { batteryNumber(it,"batteryTemp") }, battery?.number("temp"),
                home?.number("batteryTemp","temp")).firstOrNull { it != 0.0 && it in -50.0..150.0 },
            mileageKm=home?.number("totalRideMile","totalMileage","mileage")?.takeIf { it>=0 },
            raw=home ?: JsonObject(emptyMap()))
    }
    private fun batteryNumber(battery: JsonObject, key: String): Double? = battery.number(key)
        ?: ((battery["batteryInfoList"] as? JsonArray)?.firstOrNull() as? JsonObject)?.number(key)
    private fun appendHistory(
        s: AppState, f: Frame, home: JsonObject?, battery: JsonObject?, homeAt: Long?, batteryAt: Long?,
    ): List<AppHistorySample> {
        val now=platform.nowMillis()
        val retained = s.history.filterTo(ArrayList(s.history.size + 2)) {
            it.timeMs >= now - AppSnapshotCodec.RETENTION_MS && it.timeMs <= now + 60_000
        }
        val account=f.account ?: return retained; val vehicle=f.vehicle ?: return retained; val owner=f.owner ?: return retained
        val observations=linkedMapOf<Long,AppVehicleStatus>()
        fun observe(at: Long?, homeSource: JsonObject?, batterySource: JsonObject?) {
            if (at==null || at<=0 || at>now+60_000 || at<now-AppSnapshotCodec.RETENTION_MS) return
            observations[at]=status(homeSource,batterySource,at)
        }
        if (homeAt!=null && homeAt==batteryAt) observe(homeAt,home,battery)
        else { observe(homeAt,home,null); observe(batteryAt,null,battery) }
        val samples=observations.mapNotNull { (at,value) ->
            if (value.voltage==null && value.temperatureC==null && value.soc==null) null
            else AppHistorySample(account.id,owner.id,vehicle.vin,at,value.voltage,value.temperatureC,value.soc)
        }
        if (samples.isEmpty()) return retained
        // Snapshots already enforce unique history keys. Only the two incoming readings can collide.
        for (sample in samples) {
            val index = retained.indexOfLast { it.timeMs == sample.timeMs && it.vin == sample.vin &&
                it.accountId == sample.accountId && it.ownerAccountId == sample.ownerAccountId }
            if (index < 0) {
                retained.add(sample)
                continue
            }
            val old = retained[index]
            retained[index] = sample.copy(voltage = sample.voltage ?: old.voltage,
                temperatureC = sample.temperatureC ?: old.temperatureC, soc = sample.soc ?: old.soc)
        }
        if ((1 until retained.size).any { retained[it - 1].timeMs > retained[it].timeMs }) retained.sortBy { it.timeMs }
        return if (retained.size > AppSnapshotCodec.MAX_HISTORY) retained.takeLast(AppSnapshotCodec.MAX_HISTORY) else retained
    }
    private fun newId(): String {
        val id=platform.randomId().replace("-","")
        if (!Regex("[A-Za-z0-9_]{16,64}").matches(id)) fail("RANDOM_ID")
        return id
    }
    private fun encodePath(value: String): String = value.encodeToByteArray().joinToString("") {
        val n=it.toInt() and 255
        if (n in 65..90 || n in 97..122 || n in 48..57 || n in listOf(45,46,95,126)) n.toChar().toString()
        else "%"+n.toString(16).uppercase().padStart(2,'0')
    }
}

/** Server booleans arrive as true/false or "true"/"false"; anything else is unknown, never success. */
private fun JsonElement?.flag(): Boolean? = (this as? JsonPrimitive)?.let { value ->
    if (value is JsonNull) null
    else if (value.isString) when (value.content.trim().lowercase()) {
        "true", "1" -> true
        "false", "0" -> false
        else -> null
    } else value.booleanOrNull
}
