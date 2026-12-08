package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.staticCompositionLocalOf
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
    public val capabilities: Set<String>
    public suspend fun read(section: String, identity: SystemHostIdentity, args: JsonObject = JsonObject(emptyMap())): JsonObject
    public suspend fun perform(action: String, identity: SystemHostIdentity, args: JsonObject = JsonObject(emptyMap())): JsonObject
}

/** Hosts without Android system services still use the shared account UI. */
public open class RepositorySystemHostPort(override val repository: AppRepository? = null) : SystemHostPort {
    override val capabilities: Set<String> = setOf("tasks", "messages", "services", "capture_manual", "recovery_accounts")
    override suspend fun read(section: String, identity: SystemHostIdentity, args: JsonObject): JsonObject = JsonObject(emptyMap())
    override suspend fun perform(action: String, identity: SystemHostIdentity, args: JsonObject): JsonObject =
        throw UnsupportedOperationException("SYSTEM_CAPABILITY_UNAVAILABLE")
}

public val LocalSystemHostPort = staticCompositionLocalOf<SystemHostPort> { RepositorySystemHostPort() }
