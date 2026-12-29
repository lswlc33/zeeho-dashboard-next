package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import kotlinx.serialization.json.JsonObject

/** A captured account and vehicle frame. A host must recheck both before committing a result. */
public data class SystemHostIdentity(
    val accountId: String, val accountEpoch: Long, val vin: String, val vehicleEpoch: Long, val ownerAccountId: String = "",
) {
    public fun matches(state: AppState): Boolean = accountId == state.currentAccountId &&
        accountEpoch == state.accountEpoch && vin == state.selectedVin && vehicleEpoch == state.vehicleEpoch &&
        ownerAccountId == state.vehicle?.ownerAccountId.orEmpty()

    override fun toString(): String = "SystemHostIdentity(redacted)"

    public companion object {
        public fun capture(state: AppState): SystemHostIdentity = SystemHostIdentity(
            state.currentAccountId, state.accountEpoch, state.selectedVin, state.vehicleEpoch, state.vehicle?.ownerAccountId.orEmpty(),
        )
    }
}

/** Platform services only. Reading a page must never request permission, root, or start work.
 * perform is called exclusively by an explicit control (and confirmation for destructive actions).
 * Payloads are transient; credentials and captured content must never enter logs or saved UI state.
 */
public interface SystemHostPort {
    public val repository: AppRepository? get() = null
    public val appVersionLabel: String? get() = null
    public val capabilities: Set<String>
    @Composable public fun aggregateVehicles(): Boolean = false
    @Composable public fun nearbyVehicleRssi(identity: AppFeatureIdentity?, hidden: Boolean): Int? = null
    public suspend fun saveAggregateVehicles(identity: SystemHostIdentity, aggregate: Boolean): Boolean = false
    @Composable public fun messageReadIds(identity: SystemHostIdentity): Set<String> = emptySet()
    /** Local display only; never calls the vendor's whole-inbox read endpoint. */
    public fun markMessagesRead(identity: SystemHostIdentity, ids: Set<String>) {}
    public suspend fun read(section: String, identity: SystemHostIdentity, args: JsonObject = JsonObject(emptyMap())): JsonObject
    public suspend fun perform(action: String, identity: SystemHostIdentity, args: JsonObject = JsonObject(emptyMap())): JsonObject
}

/** Hosts without Android system services still use the shared account UI. */
public open class RepositorySystemHostPort(override val repository: AppRepository? = null) : SystemHostPort {
    private var aggregate by mutableStateOf(false)
    private val localReads = mutableStateMapOf<String, Set<String>>()
    @Composable override fun aggregateVehicles(): Boolean = aggregate
    override suspend fun saveAggregateVehicles(identity: SystemHostIdentity, aggregate: Boolean): Boolean {
        if (repository?.state?.value?.let(identity::matches) != true) return false
        this.aggregate = aggregate
        return true
    }
    @Composable override fun messageReadIds(identity: SystemHostIdentity): Set<String> = localReads[identity.accountId].orEmpty()
    override fun markMessagesRead(identity: SystemHostIdentity, ids: Set<String>) {
        if (repository?.state?.value?.let(identity::matches) != true || identity.accountId.isBlank()) return
        localReads[identity.accountId] = (localReads[identity.accountId].orEmpty() + ids.filter { it.isNotBlank() && it.length <= 256 }).takeLastIds()
    }
    override val capabilities: Set<String> = setOf("tasks", "messages", "services", "capture_manual", "recovery_accounts")
    override suspend fun read(section: String, identity: SystemHostIdentity, args: JsonObject): JsonObject = JsonObject(emptyMap())
    override suspend fun perform(action: String, identity: SystemHostIdentity, args: JsonObject): JsonObject =
        throw UnsupportedOperationException("SYSTEM_CAPABILITY_UNAVAILABLE")
}

private fun Set<String>.takeLastIds(): Set<String> = toList().takeLast(1024).toSet()

public val LocalSystemHostPort = staticCompositionLocalOf<SystemHostPort> { RepositorySystemHostPort() }
