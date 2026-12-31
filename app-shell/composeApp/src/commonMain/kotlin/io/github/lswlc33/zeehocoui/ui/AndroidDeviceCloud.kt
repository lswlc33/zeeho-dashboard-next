package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.lswlc33.zeehocoui.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal interface AndroidDeviceFeatureClient {
    val identity: AppFeatureIdentity
    fun isCurrent(): Boolean
    fun isActive(): Boolean
    suspend fun read(endpoint: String, params: Map<String, String> = emptyMap()): AppReply
    /** Only a confirmed UI operation or the bounded cleanup of that operation may call this. */
    suspend fun write(endpoint: String, body: JsonObject? = null, params: Map<String, String> = emptyMap(), cleanup: Boolean = false): AppReply
}

private class RepositoryDeviceFeatureClient(
    private val repository: AppRepository, override val identity: AppFeatureIdentity,
) : AndroidDeviceFeatureClient {
    var attached = true
    override fun isCurrent() = runCatching { repository.featureIdentityCurrent(identity) }.getOrDefault(false)
    override fun isActive() = attached && isCurrent()
    private fun requireCurrent(cleanup: Boolean = false) {
        if (!isCurrent() || !attached && !cleanup) throw AppFailure("STALE_RESULT")
    }
    override suspend fun read(endpoint: String, params: Map<String, String>): AppReply {
        requireCurrent()
        val result = repository.callFeature(identity, endpoint, params)
        currentCoroutineContext().ensureActive(); requireCurrent()
        return result
    }
    override suspend fun write(endpoint: String, body: JsonObject?, params: Map<String, String>, cleanup: Boolean): AppReply {
        requireCurrent(cleanup)
        if (cleanup && (endpoint != "set_property" || body?.text("commond") != "91" ||
                body.text("commondParam") != "1" || body.text("vcu") != identity.vin)) throw AppFailure("STALE_RESULT")
        val ticket = repository.prepareFeatureWrite(identity, endpoint, params, body)
        return try {
            currentCoroutineContext().ensureActive(); requireCurrent(cleanup)
            repository.confirmFeatureWrite(ticket.id).also { requireCurrent(cleanup) }
        } finally { repository.cancelFeatureWrite(ticket.id) }
    }
}

internal class AndroidDeviceCloudHandle(repository: AppRepository, val identity: AppFeatureIdentity) {
    private val client = RepositoryDeviceFeatureClient(repository, identity)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val shares = AndroidDeviceShareAccess(client)
    val nfc = AndroidDeviceNfcAccess(client)
    fun active() = client.isActive()
    suspend fun read(endpoint: String, params: Map<String, String> = emptyMap()) = client.read(endpoint, params).deviceChecked()
    fun close() {
        client.attached = false
        scope.cancel()
        // A previous cleanup can have failed before leaving the page. It remains restricted to 91/1.
        if (nfc.needsCleanup && !nfc.isLearning) {
            val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            cleanup.launch { try { nfc.stopLearning() } finally { cleanup.cancel() } }
        }
    }
}
internal val LocalAndroidDeviceCloud = staticCompositionLocalOf<AndroidDeviceCloudHandle?> { null }

internal fun AppReply.deviceChecked(write: Boolean = false): AppReply {
    if (!ok || auth || code in setOf("STALE", "STALE_RESULT") || write && data == JsonPrimitive(false))
        throw AppFailure(if (code in setOf("STALE", "STALE_RESULT")) "STALE_RESULT" else "DEVICE_REQUEST_FAILED")
    return this
}
internal fun deviceRows(reply: AppReply, vin: String): List<JsonObject> {
    val array = reply.deviceChecked().data as? JsonArray ?: throw AppFailure("DEVICE_INVALID_DATA")
    return array.map { item ->
        val row = item as? JsonObject ?: throw AppFailure("DEVICE_INVALID_DATA")
        if (row.text("vinNo", "vin").let { it.isNotBlank() && it != vin }) throw AppFailure("STALE_RESULT")
        row
    }
}

internal class AndroidDeviceShareAccess(private val client: AndroidDeviceFeatureClient) {
    suspend fun load(): List<AndroidDeviceShareRow> = deviceRows(client.read("car_share_list"), client.identity.vin).map(::androidDeviceShareRow)
    suspend fun save(row: AndroidDeviceShareRow): List<AndroidDeviceShareRow> {
        if (!row.phone.trim().matches(Regex("[0-9]{11}"))) throw AppFailure("DEVICE_INVALID_PHONE")
        client.write("car_share_save", androidDeviceShareBody(row, client.identity.vin)).deviceChecked(write = true)
        return load()
    }
    suspend fun cancel(row: AndroidDeviceShareRow): List<AndroidDeviceShareRow> {
        if (row.phone.isBlank() || row.userId.isBlank()) throw AppFailure("DEVICE_INVALID_DATA")
        client.write("car_share_cancel", params = mapOf("sharePhone" to row.phone, "sharedUserId" to row.userId)).deviceChecked(write = true)
        return load()
    }
}

/** Preserve the server's full permanent-share body and unrelated permissions when editing. */
internal fun androidDeviceShareBody(row: AndroidDeviceShareRow, vin: String): JsonObject = buildJsonObject {
    listOf("abnormalRideRule", "addrPosition", "carUserId", "eco", "endTime", "endTimestamp", "firstClaimType",
        "naturalMode", "nickName", "phone", "radius", "recordExpireTime", "rideRangeName", "rideRangeRule",
        "rideTimeFrom", "rideTimeTo", "shareEndDate", "shareMode", "shareName", "shareStartDate", "shareUserId",
        "shareUserNickName", "sport", "userAvatar", "userName", "userPhone", "vehicleName").forEach { put(it, "") }
    put("abnormalRideStatus", if (row.abnormalRide) "1" else "0"); put("allowUnregistered", true)
    put("beforeSetUserFlag", "0"); put("id", row.id); put("isOrNotContinue", "0")
    put("positioning", if (row.positioning) "1" else "0"); put("rideHistory", if (row.rideHistory) "1" else "0")
    put("qrCodeInfo", JsonNull); put("registerStatus", 1); put("registered", JsonNull)
    listOf("remainingTime", "residualSeconds", "shareHours", "status", "useDays").forEach { put(it, 0) }
    put("rideRangeStatus", "0"); put("scalingRatio", row.scalingRatio); put("sharePhone", row.phone.trim())
    put("shareType", "permanent"); put("vinNo", vin)
}

internal enum class AndroidDeviceNfcStage { Idle, Starting, Waiting, Stopping, Naming }
internal class AndroidDeviceNfcAccess(
    private val client: AndroidDeviceFeatureClient, private val pollMs: Long = 2_000,
    private val timeoutMs: Long = 90_000, private val cleanupTimeoutMs: Long = 12_000,
) {
    var needsCleanup = false
        private set
    var isLearning = false
        private set
    private val cleanupMutex = Mutex()
    suspend fun load(): List<AndroidDeviceNfcRow> = deviceRows(client.read("nfc_list"), client.identity.vin).map(::androidDeviceNfcRow)
    private fun property(command: String, value: String) = buildJsonObject {
        put("commond", command); put("commondParam", value); put("relatedFunctions", JsonNull)
        put("vcu", client.identity.vin); put("version", "v2")
    }
    private suspend fun nameCard(id: String, name: String) {
        val clean = name.trim()
        if (id.isBlank() || clean.isEmpty() || clean.length > 20) throw AppFailure("DEVICE_INVALID_NAME")
        client.write("nfc_rename", buildJsonObject { put("nfcId", id); put("nfcName", clean); put("vinNo", client.identity.vin) }).deviceChecked(write = true)
    }
    suspend fun rename(row: AndroidDeviceNfcRow, name: String): List<AndroidDeviceNfcRow> {
        check(!isLearning && !needsCleanup); nameCard(row.id, name); return load()
    }
    suspend fun remove(row: AndroidDeviceNfcRow): List<AndroidDeviceNfcRow> {
        check(!isLearning && !needsCleanup)
        if (row.slot.toIntOrNull()?.let { it > 0 } != true) throw AppFailure("DEVICE_MISSING_SLOT")
        client.write("set_property", property("92", row.slot)).deviceChecked(write = true)
        return load()
    }
    /** One UI confirmation authorizes enter/poll/exit/default-name. Exit always precedes naming. */
    suspend fun learn(defaultName: (String) -> String, onStage: (AndroidDeviceNfcStage) -> Unit): Boolean {
        check(client.isActive() && !isLearning && !needsCleanup)
        isLearning = true
        var card: Pair<String, String>? = null
        fun stage(value: AndroidDeviceNfcStage) { if (client.isActive()) onStage(value) }
        try {
            try {
                withTimeout(timeoutMs) {
                    stage(AndroidDeviceNfcStage.Starting)
                    needsCleanup = true // even an interrupted enter may already have reached the vehicle
                    client.write("set_property", property("91", "0")).deviceChecked(write = true)
                    stage(AndroidDeviceNfcStage.Waiting)
                    while (card == null) {
                        val reply = client.read("nfc_write_status")
                        if (reply.auth) throw AppFailure("DEVICE_REQUEST_FAILED")
                        if (reply.ok) {
                            val data = reply.data as? JsonObject ?: throw AppFailure("DEVICE_INVALID_DATA")
                            val status = data.text("status").toIntOrNull()
                            if (status == 1 || data.text("errCode").let { it.isNotBlank() && it != "0" } || data.text("errMsg").isNotBlank()) throw AppFailure("DEVICE_LEARN_FAILED")
                            when (status) {
                                0 -> { val id = data.text("nfcId"); if (id.isBlank()) throw AppFailure("DEVICE_INVALID_DATA"); card = id to data.text("nfcNo") }
                                2 -> Unit
                                else -> throw AppFailure("DEVICE_INVALID_DATA")
                            }
                        }
                        if (card == null) delay(pollMs)
                    }
                }
            } catch (timeout: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive(); throw AppFailure("DEVICE_LEARN_TIMEOUT")
            } finally { stage(AndroidDeviceNfcStage.Stopping); stopLearning() }
            currentCoroutineContext().ensureActive()
            if (!client.isActive()) throw AppFailure("STALE_RESULT")
            if (needsCleanup) throw AppFailure("DEVICE_EXIT_FAILED")
            val learned = checkNotNull(card)
            stage(AndroidDeviceNfcStage.Naming)
            return try { nameCard(learned.first, defaultName(learned.second)); true }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (!client.isActive()) throw AppFailure("STALE_RESULT"); false }
        } finally { isLearning = false; stage(AndroidDeviceNfcStage.Idle) }
    }
    suspend fun stopLearning(): Boolean = withContext(NonCancellable) { cleanupMutex.withLock {
        if (!needsCleanup) return@withLock true
        if (!client.isCurrent()) return@withLock false
        val stopped = withTimeoutOrNull(cleanupTimeoutMs) {
            repeat(2) {
                try { client.write("set_property", property("91", "1"), cleanup = true).deviceChecked(write = true); return@withTimeoutOrNull true }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { if (!client.isCurrent()) return@withTimeoutOrNull false }
            }
            false
        } == true
        if (stopped) needsCleanup = false
        stopped
    } }
}
