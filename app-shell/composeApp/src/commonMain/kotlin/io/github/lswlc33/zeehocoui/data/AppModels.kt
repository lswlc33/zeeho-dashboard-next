package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*

/** A single app-private snapshot. write MUST atomically replace or leave the previous value intact.
 * Never log values; max UTF-8 size is AppSnapshotCodec.MAX_BYTES. */
public interface SecureAppStore {
    public suspend fun read(): String?
    public suspend fun write(value: String)
}

/** Android stores may atomically bridge fresh account verification evidence with the snapshot write. */
public interface VerifiedSecureAppStore : SecureAppStore {
    public suspend fun writeVerified(value: String, verifiedAccountIds: Set<String>)
}

/** Stable retired identities and true authentication rejection are separate from cached membership data. */
public interface RetainedAccountSecureAppStore : SecureAppStore {
    public suspend fun retainedAccountId(userId: String): String?
    public suspend fun revokeVerifiedAccounts(accountIds: Set<String>)
}

/** Optional per-vehicle settings structure cache to eliminate cold-start layout jumps. */
public interface VehicleSettingsDiskCache {
    public fun readVehicleSettingsCache(key: String): String?
    public fun writeVehicleSettingsCache(key: String, value: String)
}

public interface AppPlatform {
    public fun nowMillis(): Long
    /** Cryptographically random identifier; no credentials or device identifiers. */
    public fun randomId(): String
    /** MD5 and SHA-1 are required by the existing server protocol (not password hashing). */
    public fun digest(algorithm: String, bytes: ByteArray): ByteArray
    /** Encrypt the vendor's cloud lock payload; unsupported hosts fail closed before sending. */
    public fun encryptUnlockSecret(vin: String, lockFlag: Int): String {
        throw AppFailure("UNSUPPORTED_UNLOCK")
    }
}

public class AppFailure(public val code: String) : IllegalStateException(code)

public data class AppAccount(
    val id: String, val token: String, val userid: String,
    val name: String = "", val confirmedName: String = "",
) {
    override fun toString(): String = "AppAccount(redacted)"
}

public data class AppVehicle(
    val vin: String, val name: String, val ownerAccountId: String,
    val raw: JsonObject = JsonObject(emptyMap()),
    /** Membership retained after a failed list read; it is display-only until reverified. */
    val retained: Boolean = false,
    val stale: Boolean = false,
) {
    val shared: Boolean get() = raw.text("sharedFlag") in setOf("1", "true") || raw.text("shared") == "true"
    override fun toString(): String = "AppVehicle(redacted)"
}

public data class AppReply(
    val ok: Boolean = false, val code: String = "", val message: String = "",
    val data: JsonElement? = null, val http: Int = 0, val auth: Boolean = false,
    val requestAt: Long = 0, val receivedAt: Long = 0,
    /** A retained response is display-only and must never authorize a write. */
    val retained: Boolean = false, val stale: Boolean = false,
) {
    public val live: Boolean get() = ok && !auth && !retained && !stale
    public fun obj(): JsonObject = data as? JsonObject ?: JsonObject(emptyMap())
    public fun array(): JsonArray = data as? JsonArray ?: JsonArray(emptyList())
    override fun toString(): String = "AppReply(ok=$ok,http=$http,auth=$auth,data=redacted)"
}

/** Nullable readings are unknown, never zero-filled or represented as computed capacity. */
public data class AppVehicleStatus(
    val observedAt: Long, val soc: Double? = null, val voltage: Double? = null,
    val temperatureC: Double? = null, val mileageKm: Double? = null,
    val raw: JsonObject = JsonObject(emptyMap()),
    /** True when the reading is retained after a failed detail refresh. */
    val stale: Boolean = false,
) { override fun toString(): String = "AppVehicleStatus(redacted)" }

/** Partitioned by BOTH active account and vehicle membership owner; samples are local observations. */
public data class AppHistorySample(
    val accountId: String, val ownerAccountId: String, val vin: String, val timeMs: Long,
    val voltage: Double? = null, val temperatureC: Double? = null, val soc: Double? = null,
) { override fun toString(): String = "AppHistorySample(redacted)" }

public data class AppImportPreview(val ticketId: String, val accountCount: Int, val expiresAt: Long)

public data class AppControlTicket(
    val id: String, val action: String, val ownerAccountId: String, val vin: String,
    val accountEpoch: Long, val vehicleEpoch: Long, val expiresAt: Long,
) { override fun toString(): String = "AppControlTicket(action=$action,redacted)" }

/** accepted describes only the cloud acknowledgement. Readback does not prove a physical action. */
public data class AppControlResult(
    val action: String, val phase: String, val sent: Boolean = false,
    val accepted: Boolean = false, val readback: AppReply? = null, val error: String = "",
)

public data class AppState(
    val accounts: List<AppAccount> = emptyList(), val currentAccountId: String = "",
    val vehicles: List<AppVehicle> = emptyList(), val selectedVin: String = "",
    val selectedVehicleAccountId: String = "", val responses: Map<String, AppReply> = emptyMap(),
    val busy: Boolean = false, val error: String = "", val accountsLoaded: Boolean = false,
    val accountEpoch: Long = 0, val vehicleEpoch: Long = 0, val updatedAt: Long = 0,
    val mapVisible: Boolean = false, val failedAccountIds: Set<String> = emptySet(),
    val vehicleListRefreshing: Boolean = false, val status: AppVehicleStatus? = null,
    val history: List<AppHistorySample> = emptyList(), val control: AppControlResult? = null,
) {
    val account: AppAccount? get() = accounts.firstOrNull { it.id == currentAccountId }
    /** Never borrow a same-VIN membership from a different owner. */
    val vehicle: AppVehicle? get() = vehicles.firstOrNull {
        it.vin == selectedVin && it.ownerAccountId == selectedVehicleAccountId
    }
    public fun obj(id: String): JsonObject = responses[id]?.obj() ?: JsonObject(emptyMap())
    public fun vehiclePickerVehicles(aggregate: Boolean): List<AppVehicle> {
        val candidates = if (aggregate) vehicles else vehicles.filter { it.ownerAccountId == currentAccountId }
        val ordered = candidates.sortedWith(compareBy<AppVehicle> { if (it.shared) 1 else 0 }
            .thenBy { it.ownerAccountId }.thenBy { it.vin })
        // Aggregation hides only duplicate memberships; the owner remains part of identity.
        return ordered.distinctBy { it.ownerAccountId to it.vin }
    }
    override fun toString(): String = "AppState(busy=$busy,redacted)"
}

public fun JsonObject.text(vararg keys: String, fallback: String = ""): String {
    for (key in keys) {
        val value = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
        if (!value.isNullOrBlank() && value != "null") return value
    }
    return fallback
}

internal fun JsonObject.number(vararg keys: String): Double? = keys.firstNotNullOfOrNull {
    (this[it] as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf(Double::isFinite)
}
